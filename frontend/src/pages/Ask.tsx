import { useEffect, useMemo, useRef, useState } from "react";
import {
  AlertCircle,
  Check,
  Clock,
  History as HistoryIcon,
  MessageSquarePlus,
  RotateCcw,
  Search,
  Send,
  Sparkles,
  Square,
  ThumbsDown,
  ThumbsUp,
  Wallet,
} from "lucide-react";
import { get, put, streamSse } from "../api";
import CostEstimate from "../components/CostEstimate";
import DetailModePicker from "../components/DetailModePicker";
import ModelPicker from "../components/ModelPicker";
import ReadableJsonAnswer from "../components/ReadableJsonAnswer";
import { Alert } from "../components/ui/alert";
import { Badge, ProviderBadge } from "../components/ui/badge";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "../components/ui/card";
import { Input, Label, Textarea } from "../components/ui/input";
import { NativeSelect } from "../components/ui/select";
import { Skeleton } from "../components/ui/skeleton";
import { useToast } from "../components/ui/toast";
import {
  friendlyAskError,
  humanizeFieldName,
  sortAskRuns,
  validateAskInputs,
  variableHelp,
  variableLabel,
  variableType,
} from "../lib/ask";
import { cn } from "../lib/utils";
import type {
  AskSpend,
  ConsumerPrompt,
  Experiment,
  Model,
  Page,
  PromptVariable,
  ResponseDetail,
  Run,
} from "../types";
import { Empty, ErrorBox, Spinner, fmtDate, fmtNum, fmtUsd, useLoad } from "../ui";

interface AskTurn {
  localKey: string;
  experimentId: number | null;
  promptId: number;
  promptName: string;
  category?: string | null;
  outputFormat: "TEXT" | "JSON";
  responseDetail?: ResponseDetail;
  inputs: { name: string; label: string; value: string }[];
  rawValues: Record<string, string>;
  modelIds: number[];
  runs: Run[];
  streaming: boolean;
  complete: boolean;
}

function initialValuesFor(vars: PromptVariable[]): Record<string, string> {
  const out: Record<string, string> = {};
  for (const v of vars) out[v.name] = v.defaultValue ?? "";
  return out;
}

function formatDuration(ms: number | null): string {
  if (ms === null || ms === undefined) return "—";
  return ms >= 1000 ? `${(ms / 1000).toFixed(2)}s` : `${ms}ms`;
}

export default function Ask() {
  const { success, error: toastError, info } = useToast();

  const prompts = useLoad(() => get<ConsumerPrompt[]>("/api/ask/prompts"), []);
  const models = useLoad(() => get<Model[]>("/api/models"), []);
  const spend = useLoad(() => get<AskSpend>("/api/ask/spend"), []);

  const [tab, setTab] = useState<"ask" | "history">("ask");
  const [search, setSearch] = useState("");
  const [categoryFilter, setCategoryFilter] = useState("ALL");

  const [selectedPromptId, setSelectedPromptId] = useState<number | null>(null);
  const [values, setValues] = useState<Record<string, string>>({});
  const [touched, setTouched] = useState(false);
  const [modelIds, setModelIds] = useState<number[]>([]);
  const [detail, setDetail] = useState<ResponseDetail>("MEDIUM");
  const [turns, setTurns] = useState<AskTurn[]>([]);
  const [busy, setBusy] = useState(false);
  const [runError, setRunError] = useState<unknown>(null);

  const [historySelectedId, setHistorySelectedId] = useState<number | null>(null);
  const historyList = useLoad(
    () => (tab === "history" ? get<Page<any>>("/api/experiments", { mine: true, size: 20 }) : Promise.resolve(null)),
    [tab, turns.length],
  );
  const historyDetail = useLoad(
    () => (tab === "history" && historySelectedId ? get<Experiment>(`/api/ask/experiments/${historySelectedId}`) : Promise.resolve(null)),
    [tab, historySelectedId],
  );

  const abortRef = useRef<AbortController | null>(null);
  const retryAbortRef = useRef<AbortController | null>(null);
  const formTopRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => () => {
    abortRef.current?.abort();
    retryAbortRef.current?.abort();
  }, []);

  const usableModels = useMemo(() => (models.data ?? []).filter((m) => m.usable), [models.data]);

  const categories = useMemo(() => {
    const set = new Set<string>();
    for (const p of prompts.data ?? []) {
      if (p.category?.trim()) set.add(p.category.trim());
    }
    return ["ALL", ...Array.from(set).sort()];
  }, [prompts.data]);

  const filteredPrompts = useMemo(() => {
    const q = search.trim().toLowerCase();
    return (prompts.data ?? []).filter((p) => {
      if (categoryFilter !== "ALL" && (p.category ?? "") !== categoryFilter) return false;
      if (!q) return true;
      return (
        p.name.toLowerCase().includes(q) ||
        (p.description ?? "").toLowerCase().includes(q) ||
        (p.category ?? "").toLowerCase().includes(q)
      );
    });
  }, [prompts.data, search, categoryFilter]);

  const selectedPrompt = useMemo(
    () => (prompts.data ?? []).find((p) => p.id === selectedPromptId) ?? null,
    [prompts.data, selectedPromptId],
  );

  // Select the first approved prompt and up to 2 default models when first landing on /ask.
  useEffect(() => {
    if (!selectedPromptId && prompts.data && prompts.data.length > 0) {
      const first = prompts.data[0];
      setSelectedPromptId(first.id);
      setValues(initialValuesFor(first.variables));
      setTouched(false);
    }
  }, [prompts.data, selectedPromptId]);

  useEffect(() => {
    if (modelIds.length === 0 && usableModels.length > 0) {
      setModelIds(usableModels.slice(0, Math.min(2, usableModels.length)).map((m) => m.id));
    }
  }, [usableModels]); // eslint-disable-line react-hooks/exhaustive-deps

  const selectPrompt = (p: ConsumerPrompt) => {
    setSelectedPromptId(p.id);
    setValues(initialValuesFor(p.variables));
    setTouched(false);
    setRunError(null);
  };

  const clientErrors = useMemo(
    () => (selectedPrompt ? validateAskInputs(selectedPrompt.variables, values) : {}),
    [selectedPrompt, values],
  );
  const hasValidationErrors = Object.keys(clientErrors).length > 0;

  const estimateBody = useMemo(() => {
    if (!selectedPrompt || modelIds.length === 0 || hasValidationErrors) return null;
    return {
      promptId: selectedPrompt.id,
      values,
      modelIds,
      responseDetail: detail,
    };
  }, [selectedPrompt, values, modelIds, hasValidationErrors, detail]);

  async function submitAsk(override?: {
    prompt?: ConsumerPrompt;
    customValues?: Record<string, string>;
    customModels?: number[];
  }) {
    const prompt = override?.prompt ?? selectedPrompt;
    const rawValues = override?.customValues ?? values;
    const selectedModels = override?.customModels ?? modelIds;
    if (!prompt) return;

    setTouched(true);
    const errors = validateAskInputs(prompt.variables, rawValues);
    if (Object.keys(errors).length > 0) {
      toastError("Please fix the highlighted fields");
      return;
    }
    if (selectedModels.length === 0) {
      toastError("Select at least one model");
      return;
    }
    if (selectedModels.length > 6) {
      toastError("Select at most 6 models");
      return;
    }

    abortRef.current?.abort();
    const ac = new AbortController();
    abortRef.current = ac;

    const turnKey = `${Date.now()}-${Math.random().toString(36).slice(2, 7)}`;
    const snapshotInputs = prompt.variables.map((v) => ({
      name: v.name,
      label: variableLabel(v),
      value: (rawValues[v.name] ?? "").trim(),
    }));

    const placeholderTurn: AskTurn = {
      localKey: turnKey,
      experimentId: null,
      promptId: prompt.id,
      promptName: prompt.name,
      category: prompt.category,
      outputFormat: prompt.outputFormat,
      responseDetail: detail,
      inputs: snapshotInputs.filter((i) => i.value !== ""),
      rawValues: { ...rawValues },
      modelIds: [...selectedModels],
      runs: [],
      streaming: true,
      complete: false,
    };

    setTurns((prev) => [...prev, placeholderTurn]);
    setBusy(true);
    setRunError(null);

    try {
      await streamSse<any>(
        "/api/experiments/stream",
        { promptId: prompt.id, values: rawValues, modelIds: selectedModels, responseDetail: detail },
        {
          signal: ac.signal,
          onEvent: (ev) => {
            if (ev.type === "init" && ev.experiment) {
              const exp = ev.experiment as Experiment;
              setTurns((prev) =>
                prev.map((t) =>
                  t.localKey === turnKey
                    ? {
                        ...t,
                        experimentId: exp.id,
                        outputFormat: exp.outputFormat,
                        runs: exp.runs.map((r) => ({ ...r, status: "RUNNING", streaming: true, responseText: "" })),
                      }
                    : t,
                ),
              );
            } else if (ev.type === "delta" && ev.runId) {
              setTurns((prev) =>
                prev.map((t) =>
                  t.localKey === turnKey
                    ? {
                        ...t,
                        runs: t.runs.map((r) =>
                          r.id === ev.runId
                            ? {
                                ...r,
                                status: "RUNNING",
                                streaming: true,
                                responseText: (r.responseText ?? "") + (ev.text ?? ""),
                                ttftMs: ev.ttftMs ?? r.ttftMs,
                              }
                            : r,
                        ),
                      }
                    : t,
                ),
              );
            } else if ((ev.type === "done" || ev.type === "error") && ev.run) {
              const finished: Run = { ...ev.run, streaming: false, ttftMs: ev.ttftMs ?? ev.run.ttftMs };
              setTurns((prev) =>
                prev.map((t) => {
                  if (t.localKey !== turnKey) return t;
                  const nextRuns = t.runs.map((r) => (r.id === finished.id ? finished : r));
                  const complete = nextRuns.every((r) => r.status !== "PENDING" && r.status !== "RUNNING");
                  return { ...t, runs: nextRuns, complete, streaming: !complete };
                }),
              );
            } else if (ev.type === "complete") {
              setTurns((prev) =>
                prev.map((t) => (t.localKey === turnKey ? { ...t, complete: true, streaming: false } : t)),
              );
            }
          },
        },
      );
      spend.reload();
    } catch (e) {
      if ((e as Error)?.name === "AbortError") {
        info("Stopped streaming answers");
      } else {
        setRunError(e);
        toastError("Could not complete request");
        setTurns((prev) => prev.filter((t) => t.localKey !== turnKey || t.experimentId !== null));
      }
      setTurns((prev) =>
        prev.map((t) => (t.localKey === turnKey ? { ...t, complete: true, streaming: false } : t)),
      );
    } finally {
      if (abortRef.current === ac) abortRef.current = null;
      setBusy(false);
    }
  }

  async function retryRun(turnKey: string | null, oldRunId: number) {
    retryAbortRef.current?.abort();
    const ac = new AbortController();
    retryAbortRef.current = ac;
    let spawnedRunId: number | null = null;

    const patchRuns = (fn: (runs: Run[]) => Run[]) => {
      if (turnKey) {
        setTurns((prev) =>
          prev.map((t) => {
            if (t.localKey !== turnKey) return t;
            const runs = fn(t.runs);
            return { ...t, runs, complete: runs.every((r) => r.status !== "PENDING" && r.status !== "RUNNING") };
          }),
        );
      } else if (historyDetail.data) {
        const runs = fn(historyDetail.data.runs);
        historyDetail.setData({
          ...historyDetail.data,
          runs,
          complete: runs.every((r) => r.status !== "PENDING" && r.status !== "RUNNING"),
        });
      }
    };

    try {
      await streamSse<any>(`/api/runs/${oldRunId}/retry/stream`, undefined, {
        signal: ac.signal,
        onEvent: (ev) => {
          if (ev.type === "init" && ev.run) {
            const newRun: Run = { ...ev.run, status: "RUNNING", streaming: true, responseText: "" };
            spawnedRunId = newRun.id;
            info("Retrying model", newRun.modelDisplayName);
            patchRuns((runs) =>
              runs.map((r) => (r.id === oldRunId ? { ...r, superseded: true } : r)).concat(newRun),
            );
          } else if (ev.type === "delta" && (spawnedRunId !== null || ev.runId)) {
            const targetId = spawnedRunId ?? ev.runId;
            patchRuns((runs) =>
              runs.map((r) =>
                r.id === targetId
                  ? { ...r, status: "RUNNING", streaming: true, responseText: (r.responseText ?? "") + (ev.text ?? "") }
                  : r,
              ),
            );
          } else if ((ev.type === "done" || ev.type === "error") && ev.run) {
            const finished: Run = { ...ev.run, streaming: false };
            patchRuns((runs) => runs.map((r) => (r.id === finished.id ? finished : r)));
          }
        },
      });
      spend.reload();
    } catch (e) {
      if ((e as Error)?.name !== "AbortError") toastError("Retry failed");
    }
  }

  async function submitRating(
    turnKey: string | null,
    runId: number,
    rating: 1 | -1 | 0,
    comment: string | null,
  ) {
    try {
      const updated = await put<Run>(`/api/runs/${runId}/rating`, { rating, comment });
      if (turnKey) {
        setTurns((prev) =>
          prev.map((t) =>
            t.localKey === turnKey
              ? { ...t, runs: t.runs.map((r) => (r.id === runId ? { ...r, myVote: updated.myVote, myComment: updated.myComment } : r)) }
              : t,
          ),
        );
      } else if (historyDetail.data) {
        historyDetail.setData({
          ...historyDetail.data,
          runs: historyDetail.data.runs.map((r) =>
            r.id === runId ? { ...r, myVote: updated.myVote, myComment: updated.myComment } : r,
          ),
        });
      }
      if (rating === 1) success("Thanks for the rating");
      else if (rating === -1) success("Feedback sent to prompt authors");
    } catch {
      toastError("Could not save feedback");
    }
  }

  function handleAskAgain(t: AskTurn) {
    const match = (prompts.data ?? []).find((p) => p.id === t.promptId);
    if (match) {
      setSelectedPromptId(match.id);
      setValues({ ...initialValuesFor(match.variables), ...t.rawValues });
    }
    setModelIds(t.modelIds);
    if (t.responseDetail) setDetail(t.responseDetail);
    setTouched(false);
    setTab("ask");
    formTopRef.current?.scrollIntoView({ behavior: "smooth", block: "start" });
  }

  if (prompts.loading || models.loading) {
    return (
      <div className="space-y-4">
        <Skeleton className="h-20 w-full" />
        <Skeleton className="h-44 w-full" />
        <Skeleton className="h-64 w-full" />
      </div>
    );
  }

  return (
    <div className="mx-auto max-w-6xl space-y-6">
      {/* Header + Mode switcher */}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="flex items-center gap-2 text-[24px] font-semibold m-0">
            <Sparkles className="h-5 w-5 text-[var(--accent)]" />
            Ask
          </h1>
          <p className="mt-1 text-[13px] text-[var(--text-muted)]">
            Choose an approved assistant, enter your details, and compare clear answers across AI models.
          </p>
        </div>

        <div className="inline-flex rounded-[8px] border border-[var(--border)] bg-[var(--panel)] p-1">
          <button
            type="button"
            onClick={() => setTab("ask")}
            className={cn(
              "inline-flex items-center gap-1.5 rounded-[6px] px-3 py-1.5 text-[13px] font-medium border-0 cursor-pointer transition-colors",
              tab === "ask"
                ? "bg-[var(--accent)] text-[var(--accent-fg)]"
                : "bg-transparent text-[var(--text-muted)] hover:text-[var(--text)]",
            )}
          >
            <MessageSquarePlus className="h-3.5 w-3.5" />
            Ask
          </button>
          <button
            type="button"
            onClick={() => setTab("history")}
            className={cn(
              "inline-flex items-center gap-1.5 rounded-[6px] px-3 py-1.5 text-[13px] font-medium border-0 cursor-pointer transition-colors",
              tab === "history"
                ? "bg-[var(--accent)] text-[var(--accent-fg)]"
                : "bg-transparent text-[var(--text-muted)] hover:text-[var(--text)]",
            )}
          >
            <HistoryIcon className="h-3.5 w-3.5" />
            My history
          </button>
        </div>
      </div>

      {/* Top Spend Panel */}
      <SpendPanel spend={spend.data} error={spend.error} />

      <ErrorBox error={prompts.error || models.error || runError} />

      {tab === "history" ? (
        <div className="grid grid-cols-1 gap-4 lg:grid-cols-[320px_1fr]">
          <Card className="overflow-hidden">
            <CardHeader className="border-b border-[var(--border)] pb-3">
              <CardTitle>Your past runs</CardTitle>
            </CardHeader>
            <div className="max-h-[560px] overflow-y-auto p-2 space-y-1">
              {historyList.loading && !historyList.data && (
                <div className="p-4 flex justify-center"><Spinner /></div>
              )}
              {historyList.data && historyList.data.items.length === 0 && (
                <Empty>You haven&apos;t asked anything yet.</Empty>
              )}
              {historyList.data?.items.map((item: any) => {
                const active = historySelectedId === item.id;
                return (
                  <button
                    key={item.id}
                    type="button"
                    onClick={() => setHistorySelectedId(item.id)}
                    className={cn(
                      "w-full rounded-[8px] border px-3 py-2.5 text-left transition-colors cursor-pointer bg-transparent",
                      active
                        ? "border-[var(--accent)] bg-[var(--accent-soft)]"
                        : "border-transparent hover:bg-[var(--panel-subtle)]",
                    )}
                  >
                    <div className="truncate text-[13px] font-medium text-[var(--text)]">
                      {item.promptName || item.title}
                    </div>
                    <div className="mt-1 flex flex-wrap items-center gap-2 font-mono text-[11px] tabular-nums text-[var(--text-muted)]">
                      <span>{item.succeeded}/{item.runCount} ok</span>
                      <span>·</span>
                      <span>{fmtUsd(item.totalCost)}</span>
                      <span>·</span>
                      <span>{fmtDate(item.createdAt)}</span>
                    </div>
                  </button>
                );
              })}
            </div>
          </Card>

          <div className="min-w-0">
            {!historySelectedId ? (
              <Card>
                <CardContent className="py-12 text-center text-[13px] text-[var(--text-muted)]">
                  Select a past request on the left to inspect its question and readable answers.
                </CardContent>
              </Card>
            ) : historyDetail.loading ? (
              <Card><CardContent className="py-10 flex justify-center"><Spinner /></CardContent></Card>
            ) : historyDetail.error ? (
              <ErrorBox error={historyDetail.error} />
            ) : historyDetail.data ? (
              <TurnView
                turn={{
                  localKey: `hist-${historyDetail.data.id}`,
                  experimentId: historyDetail.data.id,
                  promptId: historyDetail.data.promptId ?? 0,
                  promptName: historyDetail.data.promptName || historyDetail.data.title,
                  category: prompts.data?.find((p) => p.id === historyDetail.data?.promptId)?.category,
                  outputFormat: historyDetail.data.outputFormat,
                  inputs: Object.entries(historyDetail.data.variableValues ?? {}).map(([k, val]) => {
                    const matchedPrompt = prompts.data?.find((p) => p.id === historyDetail.data?.promptId);
                    const matchedVar = matchedPrompt?.variables.find((v) => v.name === k);
                    return {
                      name: k,
                      label: matchedVar ? variableLabel(matchedVar) : humanizeFieldName(k),
                      value: String(val),
                    };
                  }),
                  rawValues: Object.fromEntries(
                    Object.entries(historyDetail.data.variableValues ?? {}).map(([k, v]) => [k, String(v)]),
                  ),
                  modelIds: historyDetail.data.runs.filter((r) => !r.superseded).map((r) => r.modelId),
                  runs: historyDetail.data.runs,
                  streaming: false,
                  complete: historyDetail.data.complete,
                }}
                onRetry={(runId) => retryRun(null, runId)}
                onRate={(runId, vote, comment) => submitRating(null, runId, vote, comment)}
              />
            ) : null}
          </div>
        </div>
      ) : (
        <div className="space-y-6">
          {/* Conversation thread so earlier runs stay visible when Ask again is used */}
          {turns.length > 0 && (
            <div className="space-y-6">
              {turns.map((turn, idx) => (
                <TurnView
                  key={turn.localKey}
                  turn={turn}
                  index={idx + 1}
                  onAskAgain={() => handleAskAgain(turn)}
                  onCancelStream={() => abortRef.current?.abort()}
                  onRetry={(runId) => retryRun(turn.localKey, runId)}
                  onRate={(runId, vote, comment) => submitRating(turn.localKey, runId, vote, comment)}
                />
              ))}
            </div>
          )}

          {/* Request composer */}
          <div ref={formTopRef} className="space-y-4">
            {/* Step 1: Approved Prompt Picker */}
            <Card>
              <CardHeader className="border-b border-[var(--border)] pb-3">
                <div className="flex flex-wrap items-center justify-between gap-3">
                  <CardTitle>1. Pick what you need help with</CardTitle>
                  <div className="relative w-full sm:w-64">
                    <Search className="pointer-events-none absolute left-2.5 top-2.5 h-3.5 w-3.5 text-[var(--text-muted)]" />
                    <Input
                      aria-label="Search approved prompts"
                      placeholder="Search tasks…"
                      value={search}
                      onChange={(e) => setSearch(e.target.value)}
                      className="pl-8"
                    />
                  </div>
                </div>
                {categories.length > 2 && (
                  <div className="mt-2.5 flex flex-wrap gap-1.5">
                    {categories.map((cat) => (
                      <button
                        key={cat}
                        type="button"
                        onClick={() => setCategoryFilter(cat)}
                        className={cn(
                          "rounded-full border px-2.5 py-0.5 text-[11.5px] font-medium cursor-pointer transition-colors",
                          categoryFilter === cat
                            ? "border-[var(--accent)] bg-[var(--accent-soft)] text-[var(--accent)]"
                            : "border-[var(--border)] bg-transparent text-[var(--text-muted)] hover:text-[var(--text)]",
                        )}
                      >
                        {cat === "ALL" ? "All categories" : cat}
                      </button>
                    ))}
                  </div>
                )}
              </CardHeader>
              <CardContent>
                {filteredPrompts.length === 0 ? (
                  <Empty>No approved assistants match your search.</Empty>
                ) : (
                  <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2 lg:grid-cols-3">
                    {filteredPrompts.map((p) => {
                      const active = p.id === selectedPromptId;
                      return (
                        <button
                          key={p.id}
                          type="button"
                          onClick={() => selectPrompt(p)}
                          className={cn(
                            "flex flex-col items-start justify-between gap-2 rounded-[10px] border p-3.5 text-left transition-all cursor-pointer",
                            active
                              ? "border-[var(--accent)] bg-[var(--accent-soft)] shadow-sm"
                              : "border-[var(--border)] bg-[var(--panel)] hover:border-[var(--border-strong)]",
                          )}
                        >
                          <div className="w-full space-y-1.5">
                            <div className="flex items-start justify-between gap-2">
                              <span className="font-semibold text-[13.5px] text-[var(--text)]">{p.name}</span>
                              {active && <Check className="h-4 w-4 shrink-0 text-[var(--accent)]" />}
                            </div>
                            {p.category && (
                              <Badge tone="neutral">{p.category}</Badge>
                            )}
                            {p.description && (
                              <p className="m-0 text-[12px] leading-snug text-[var(--text-muted)] line-clamp-3">
                                {p.description}
                              </p>
                            )}
                          </div>
                          <div className="text-[11px] text-[var(--text-muted)]">
                            {p.outputFormat === "JSON" ? "Structured answer" : "Written answer"} · {p.variables.length} field{p.variables.length === 1 ? "" : "s"}
                          </div>
                        </button>
                      );
                    })}
                  </div>
                )}
              </CardContent>
            </Card>

            {/* Step 2 & 3: Input Form + Model Choice side by side */}
            {selectedPrompt && (
              <div className="grid grid-cols-1 items-start gap-4 lg:grid-cols-[1.2fr_0.9fr]">
                <Card>
                  <CardHeader className="border-b border-[var(--border)] pb-3">
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <CardTitle>2. Enter details — {selectedPrompt.name}</CardTitle>
                      {selectedPrompt.category && <Badge tone="accent">{selectedPrompt.category}</Badge>}
                    </div>
                  </CardHeader>
                  <CardContent className="space-y-4">
                    {selectedPrompt.variables.length === 0 ? (
                      <div className="text-[13px] text-[var(--text-muted)]">
                        No inputs needed — pick models on the right and click Get answers.
                      </div>
                    ) : (
                      selectedPrompt.variables.map((v) => {
                        const fieldId = `ask-field-${selectedPrompt.id}-${v.name}`;
                        const label = variableLabel(v);
                        const help = variableHelp(v);
                        const type = variableType(v);
                        const val = values[v.name] ?? "";
                        const err = touched ? clientErrors[v.name] : undefined;

                        return (
                          <div key={v.name} className="space-y-1.5">
                            <Label htmlFor={fieldId}>
                              <span>{label}</span>
                              {v.required && <span className="ml-1 text-[var(--error)]">*</span>}
                              {!v.required && (
                                <span className="ml-1.5 text-[11px] font-normal text-[var(--text-muted)]">(optional)</span>
                              )}
                            </Label>

                            {type === "LONG_TEXT" ? (
                              <Textarea
                                id={fieldId}
                                rows={4}
                                value={val}
                                onChange={(e) => setValues({ ...values, [v.name]: e.target.value })}
                                placeholder={v.defaultValue ?? `Enter ${label.toLowerCase()}…`}
                              />
                            ) : type === "NUMBER" ? (
                              <Input
                                id={fieldId}
                                type="number"
                                step="any"
                                value={val}
                                onChange={(e) => setValues({ ...values, [v.name]: e.target.value })}
                                placeholder={v.defaultValue ?? "0"}
                              />
                            ) : type === "DATE" ? (
                              <Input
                                id={fieldId}
                                type="date"
                                value={val}
                                onChange={(e) => setValues({ ...values, [v.name]: e.target.value })}
                              />
                            ) : type === "SELECT" ? (
                              <NativeSelect
                                id={fieldId}
                                value={val}
                                onChange={(e) => setValues({ ...values, [v.name]: e.target.value })}
                              >
                                <option value="">— Choose {label.toLowerCase()} —</option>
                                {(v.options ?? []).map((opt) => (
                                  <option key={opt} value={opt}>
                                    {opt}
                                  </option>
                                ))}
                              </NativeSelect>
                            ) : type === "BOOLEAN" ? (
                              <div className="flex flex-wrap items-center gap-2" role="group" aria-label={label}>
                                {(["Yes", "No"] as const).map((choice) => {
                                  const selected =
                                    val.trim().toLowerCase() === choice.toLowerCase() ||
                                    (choice === "Yes" && val.trim().toLowerCase() === "true") ||
                                    (choice === "No" && val.trim().toLowerCase() === "false");
                                  return (
                                    <Button
                                      key={choice}
                                      type="button"
                                      size="sm"
                                      variant={selected ? "default" : "outline"}
                                      onClick={() => setValues({ ...values, [v.name]: choice })}
                                    >
                                      {choice}
                                    </Button>
                                  );
                                })}
                                {!v.required && val && (
                                  <Button
                                    type="button"
                                    size="sm"
                                    variant="ghost"
                                    onClick={() => setValues({ ...values, [v.name]: "" })}
                                  >
                                    Clear
                                  </Button>
                                )}
                              </div>
                            ) : (
                              <Input
                                id={fieldId}
                                type="text"
                                value={val}
                                onChange={(e) => setValues({ ...values, [v.name]: e.target.value })}
                                placeholder={v.defaultValue ?? `Enter ${label.toLowerCase()}…`}
                              />
                            )}

                            {help && <div className="text-[11.5px] text-[var(--text-muted)]">{help}</div>}
                            {err && (
                              <div className="flex items-center gap-1 text-[11.5px] text-[var(--error)]">
                                <AlertCircle className="h-3 w-3 shrink-0" />
                                <span>{err}</span>
                              </div>
                            )}
                          </div>
                        );
                      })
                    )}
                  </CardContent>
                </Card>

                <Card>
                  <CardHeader className="border-b border-[var(--border)] pb-3">
                    <CardTitle>3. Choose models ({modelIds.length}/6)</CardTitle>
                  </CardHeader>
                  <CardContent className="space-y-4">
                    <ModelPicker
                      models={usableModels}
                      selected={modelIds}
                      onChange={setModelIds}
                      max={6}
                    />

                    <DetailModePicker
                      value={detail}
                      onChange={setDetail}
                      format={selectedPrompt.outputFormat}
                      disabled={busy}
                    />

                    <CostEstimate
                      body={estimateBody}
                      disabled={busy}
                    />

                    <div className="flex flex-wrap items-center gap-2 pt-1">
                      <Button
                        type="button"
                        variant="default"
                        disabled={busy || modelIds.length === 0}
                        onClick={() => submitAsk()}
                        className="flex-1"
                      >
                        <Send className="h-3.5 w-3.5" />
                        <span>{busy ? "Getting answers…" : turns.length > 0 ? "Ask again" : "Get answers"}</span>
                      </Button>
                      {busy && (
                        <Button type="button" variant="outline" onClick={() => abortRef.current?.abort()}>
                          <Square className="h-3.5 w-3.5" />
                          <span>Stop</span>
                        </Button>
                      )}
                    </div>
                  </CardContent>
                </Card>
              </div>
            )}
          </div>
        </div>
      )}
    </div>
  );
}

function SpendPanel({ spend, error }: { spend: AskSpend | null; error: unknown }) {
  if (error) return <ErrorBox error={error} />;
  if (!spend) return null;

  const hasBudget = spend.budgetLimitUsd !== null && spend.budgetLimitUsd !== undefined;
  const pctUsed = Math.min(100, Math.max(0, spend.percentUsed ?? 0));
  const pctLeft = spend.percentLeft ?? 0;

  return (
    <Card className="border-[var(--border)] bg-[var(--panel)]">
      <CardContent className="py-3.5 space-y-2">
        <div className="flex flex-wrap items-center justify-between gap-2 text-[13px]">
          <div className="flex flex-wrap items-center gap-2">
            <Wallet className="h-4 w-4 text-[var(--accent)]" />
            <span className="font-medium text-[var(--text)]">
              {hasBudget ? (
                <>
                  This month: <strong className="font-mono">{fmtUsd(spend.spentUsd)}</strong> spent of{" "}
                  <strong className="font-mono">{fmtUsd(spend.budgetLimitUsd)}</strong> budget (
                  <strong className="font-mono">{pctLeft.toFixed(1).replace(/\.0$/, "")}%</strong> left)
                </>
              ) : (
                <>
                  This month: <strong className="font-mono">{fmtUsd(spend.spentUsd)}</strong> spent
                </>
              )}
            </span>
            {spend.state === "WARNING" && <Badge tone="warning">Near limit</Badge>}
            {spend.state === "EXCEEDED" && <Badge tone="error">Over limit</Badge>}
          </div>

          <div className="font-mono text-[12px] tabular-nums text-[var(--text-muted)]">
            {fmtNum(spend.totalTokens)} tokens used this month
            {spend.countsDemoSpend ? " · demo mode" : ""}
          </div>
        </div>

        {hasBudget && (
          <div className="h-1.5 w-full overflow-hidden rounded-full bg-[var(--panel-subtle)]">
            <div
              className={cn(
                "h-full rounded-full transition-all",
                spend.state === "EXCEEDED"
                  ? "bg-[var(--error)]"
                  : spend.state === "WARNING"
                    ? "bg-[var(--warning)]"
                    : "bg-[var(--success)]",
              )}
              style={{ width: `${Math.max(2, pctUsed)}%` }}
            />
          </div>
        )}
      </CardContent>
    </Card>
  );
}

function TurnView({
  turn,
  index,
  onAskAgain,
  onCancelStream,
  onRetry,
  onRate,
}: {
  turn: AskTurn;
  index?: number;
  onAskAgain?: () => void;
  onCancelStream?: () => void;
  onRetry: (runId: number) => void;
  onRate: (runId: number, rating: 1 | -1 | 0, comment: string | null) => Promise<void>;
}) {
  const sortedRuns = useMemo(() => sortAskRuns(turn.runs), [turn.runs]);

  return (
    <section className="space-y-3 rounded-[12px] border border-[var(--border)] bg-[var(--panel-subtle)]/35 p-4">
      {/* Consumer question bubble */}
      <div className="flex justify-end">
        <div className="w-full max-w-2xl rounded-[12px] border border-[var(--accent)]/30 bg-[var(--accent-soft)] px-4 py-3 space-y-2">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex flex-wrap items-center gap-2">
              {index !== undefined && (
                <span className="font-mono text-[11px] font-semibold text-[var(--accent)]">#{index}</span>
              )}
              <span className="text-[13.5px] font-semibold text-[var(--text)]">{turn.promptName}</span>
              {turn.category && <Badge tone="neutral">{turn.category}</Badge>}
            </div>
            <div className="flex items-center gap-2">
              {turn.streaming && onCancelStream && (
                <Button size="sm" variant="outline" onClick={onCancelStream}>
                  <Square className="h-3 w-3" /> Stop
                </Button>
              )}
              {onAskAgain && (
                <Button size="sm" variant="outline" onClick={onAskAgain}>
                  Ask again
                </Button>
              )}
            </div>
          </div>

          {turn.inputs.length > 0 && (
            <dl className="m-0 space-y-1 border-t border-[var(--accent)]/15 pt-2 text-[12.5px]">
              {turn.inputs.map((inp) => (
                <div key={inp.name} className="grid grid-cols-1 gap-0.5 sm:grid-cols-[140px_1fr]">
                  <dt className="font-medium text-[var(--text-muted)]">{inp.label}</dt>
                  <dd className="m-0 whitespace-pre-wrap break-words text-[var(--text)]">
                    {inp.value.length > 360 ? inp.value.slice(0, 357) + "…" : inp.value}
                  </dd>
                </div>
              ))}
            </dl>
          )}
        </div>
      </div>

      {/* Sorted Answer Cards */}
      {sortedRuns.length === 0 ? (
        <Card>
          <CardContent className="py-6 flex items-center gap-2 text-[13px] text-[var(--text-muted)]">
            <Spinner /> Asking models…
          </CardContent>
        </Card>
      ) : (
        <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
          {sortedRuns.map((run) => (
            <AskAnswerCard
              key={run.id}
              run={run}
              format={turn.outputFormat}
              onRetry={() => onRetry(run.id)}
              onRate={(rating, comment) => onRate(run.id, rating, comment)}
            />
          ))}
        </div>
      )}
    </section>
  );
}

function AskAnswerCard({
  run,
  format,
  onRetry,
  onRate,
}: {
  run: Run;
  format: "TEXT" | "JSON";
  onRetry: () => void;
  onRate: (rating: 1 | -1 | 0, comment: string | null) => Promise<void>;
}) {
  const [commentOpen, setCommentOpen] = useState(false);
  const [commentText, setCommentText] = useState(run.myComment ?? "");
  const [savingVote, setSavingVote] = useState(false);

  useEffect(() => {
    setCommentText(run.myComment ?? "");
  }, [run.myComment]);

  const finished = run.status === "SUCCEEDED" || run.status === "FAILED" || run.status === "TIMEOUT";
  const failed = run.status === "FAILED" || run.status === "TIMEOUT";

  const handleThumb = async (vote: 1 | -1) => {
    if (savingVote) return;
    setSavingVote(true);
    try {
      if (vote === 1) {
        setCommentOpen(false);
        await onRate(run.myVote === 1 ? 0 : 1, null);
      } else {
        if (run.myVote === -1 && !commentOpen) {
          setCommentOpen(true);
        } else {
          await onRate(-1, commentText.trim() || null);
          setCommentOpen(true);
        }
      }
    } finally {
      setSavingVote(false);
    }
  };

  return (
    <Card className={cn("flex flex-col", failed && "border-[var(--error)]/40 bg-[var(--error-soft)]/10")}>
      <CardHeader className="flex flex-row items-center justify-between gap-2 border-b border-[var(--border)] pb-2.5">
        <div className="flex min-w-0 items-center gap-2">
          <span className="truncate font-semibold text-[13.5px] text-[var(--text)]">{run.modelDisplayName}</span>
          <ProviderBadge
            providerCode={run.providerCode}
            modelIdentifier={run.modelIdentifier}
            displayName={run.modelDisplayName}
          />
        </div>
        <div className="flex items-center gap-1.5 shrink-0">
          {run.streaming ? (
            <Badge tone="accent">Answering…</Badge>
          ) : run.status === "PENDING" || run.status === "RUNNING" ? (
            <Badge tone="neutral">Waiting…</Badge>
          ) : failed ? (
            <Badge tone="error">Unavailable</Badge>
          ) : null}
        </div>
      </CardHeader>

      <CardContent className="flex flex-1 flex-col justify-between gap-3 pt-3">
        {run.status === "PENDING" ? (
          <div className="flex items-center gap-2 text-[13px] text-[var(--text-muted)]">
            <Clock className="h-3.5 w-3.5" /> Waiting for response…
          </div>
        ) : failed ? (
          <Alert tone="error" className="space-y-2">
            <div className="text-[13px]">{friendlyAskError(run)}</div>
            <div>
              <Button size="sm" variant="outline" onClick={onRetry}>
                <RotateCcw className="h-3.5 w-3.5" /> Retry
              </Button>
            </div>
          </Alert>
        ) : (
          <ReadableJsonAnswer run={run} format={format} />
        )}

        {/* Card footer: model, cost, tokens, response time + 👍 / 👎 */}
        <div className="space-y-2 border-t border-[var(--border)] pt-2.5">
          <div className="flex flex-wrap items-center justify-between gap-2 text-[11.5px] text-[var(--text-muted)]">
            <div className="flex flex-wrap items-center gap-2 font-mono tabular-nums">
              <span>{run.modelDisplayName}</span>
              <span>·</span>
              <span>{run.cost ? fmtUsd(run.cost.totalCost) : "—"}</span>
              <span>·</span>
              <span>{run.usage ? `${fmtNum(run.usage.totalTokens)} tok` : "— tok"}</span>
              <span>·</span>
              <span>{formatDuration(run.latencyMs)}</span>
            </div>

            {finished && (
              <div className="flex items-center gap-1">
                <button
                  type="button"
                  disabled={savingVote}
                  onClick={() => handleThumb(1)}
                  aria-label="Thumbs up"
                  title="Helpful answer"
                  className={cn(
                    "inline-flex items-center gap-1 rounded-[6px] border px-2 py-1 text-[11.5px] cursor-pointer transition-colors",
                    run.myVote === 1
                      ? "border-[var(--success)] bg-[var(--success-soft)] text-[var(--success)]"
                      : "border-[var(--border)] bg-transparent text-[var(--text-muted)] hover:text-[var(--text)]",
                  )}
                >
                  <ThumbsUp className="h-3 w-3" />
                </button>
                <button
                  type="button"
                  disabled={savingVote}
                  onClick={() => handleThumb(-1)}
                  aria-label="Thumbs down"
                  title="Report issue or leave feedback"
                  className={cn(
                    "inline-flex items-center gap-1 rounded-[6px] border px-2 py-1 text-[11.5px] cursor-pointer transition-colors",
                    run.myVote === -1
                      ? "border-[var(--error)] bg-[var(--error-soft)] text-[var(--error)]"
                      : "border-[var(--border)] bg-transparent text-[var(--text-muted)] hover:text-[var(--text)]",
                  )}
                >
                  <ThumbsDown className="h-3 w-3" />
                </button>
              </div>
            )}
          </div>

          {commentOpen && (
            <div className="flex flex-wrap items-center gap-2 pt-1">
              <Input
                value={commentText}
                maxLength={500}
                onChange={(e) => setCommentText(e.target.value)}
                placeholder="Optional note: what should improve? (sent to prompt authors)"
                className="flex-1 text-[12px]"
              />
              <Button
                size="sm"
                variant="outline"
                disabled={savingVote}
                onClick={async () => {
                  setSavingVote(true);
                  try {
                    await onRate(-1, commentText.trim() || null);
                    setCommentOpen(false);
                  } finally {
                    setSavingVote(false);
                  }
                }}
              >
                Save note
              </Button>
              <Button
                size="sm"
                variant="ghost"
                disabled={savingVote}
                onClick={async () => {
                  setSavingVote(true);
                  try {
                    await onRate(0, null);
                    setCommentText("");
                    setCommentOpen(false);
                  } finally {
                    setSavingVote(false);
                  }
                }}
              >
                Clear
              </Button>
            </div>
          )}
        </div>
      </CardContent>
    </Card>
  );
}
