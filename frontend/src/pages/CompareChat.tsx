import { Suspense, lazy, useEffect, useRef, useState } from "react";
import { useNavigate, useParams } from "react-router-dom";
import {
  AlertTriangle,
  Archive,
  ArchiveRestore,
  BarChart3,
  BookMarked,
  Check,
  Copy,
  Download,
  FlaskConical,
  MessageSquare,
  Minus,
  MoreHorizontal,
  PenLine,
  Pencil,
  Plus,
  RotateCcw,
  Scale,
  Send,
  Settings as SettingsIcon,
  Square,
  Star,
  ThumbsDown,
  ThumbsUp,
  Trash2,
  X,
} from "lucide-react";
import { get, patch, post, put, streamSse } from "../api";
import { useAuth } from "../auth";
import AnswerView from "../components/AnswerView";
import Markdown from "../components/Markdown";
import ModelPicker from "../components/ModelPicker";
import { Alert } from "../components/ui/alert";
import { Badge as UiBadge, ProviderBadge } from "../components/ui/badge";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle, SectionLabel } from "../components/ui/card";
import { Input, Label, Textarea } from "../components/ui/input";
import { NativeSelect } from "../components/ui/select";
import { Skeleton, StatGridSkeleton, TableSkeleton } from "../components/ui/skeleton";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";
import { Tabs, TabsList, TabsTrigger } from "../components/ui/tabs";
import { useToast } from "../components/ui/toast";
import { cn, providerKind } from "../lib/utils";
import type {
  CompareReply,
  CompareSession,
  CompareSessionDetail,
  CompareStats,
  CompareTurn,
  CompareUsage,
  EvalSuiteDetail,
  GoldenItem,
  Model,
  Page,
  Prompt,
} from "../types";
import { Badge, Empty, ErrorBox, NoModels, Spinner, download, fmtDate, fmtNum, fmtUsd, useLoad } from "../ui";

const CompareCharts = lazy(() => import("../components/charts/CompareCharts"));

/**
 * Compare chat: renders one card window per selected model side by side, plus an optional
 * "My Answer (Golden)" window where a user or admin can write or customize their own preferred
 * answer for each question. Any model response can also be edited inline and added to the golden set.
 */
export default function CompareChat() {
  const { sessionId } = useParams();
  const { has } = useAuth();
  const isAdmin = has("ADMIN");
  const nav = useNavigate();
  const sid = sessionId ? Number(sessionId) : null;
  const [showArchived, setShowArchived] = useState(false);
  const [allTeam, setAllTeam] = useState(false);
  const sessions = useLoad(
    () => get<CompareSession[]>("/api/compare-chats", { includeArchived: showArchived, allTeam: isAdmin && allTeam }),
    [showArchived, allTeam, isAdmin]
  );
  const models = useLoad(() => get<Model[]>("/api/models"), []);
  const [creating, setCreating] = useState(false);

  return (
    <div className="space-y-5">
      <div className="space-y-1">
        <h2 className="font-serif text-[22px] font-semibold tracking-tight text-[var(--text)]">
          Compare Chat
        </h2>
        <p className="max-w-3xl text-[13px] leading-relaxed text-[var(--text-muted)]">
          Ask one question and get side-by-side answers in one window per selected model. Edit any response inline,
          promote the winning answer to your golden set, or author your own answer in the{" "}
          <span className="font-medium text-[var(--text)]">My Answer</span> window.
        </p>
      </div>

      <div className="flex flex-col gap-5 lg:flex-row lg:items-start">
        {/* Left rail: comparison sessions */}
        <Card className="w-full shrink-0 lg:w-[272px]">
          <CardHeader className="flex-row items-center justify-between space-y-0 pb-3">
            <CardTitle>Comparisons</CardTitle>
            <Button
              size="sm"
              onClick={() => {
                setCreating(true);
                nav("/compare");
              }}
            >
              <Plus className="h-3.5 w-3.5" />
              New
            </Button>
          </CardHeader>
          <CardContent className="space-y-3">
            <div className="space-y-2 border-b border-[var(--border)] pb-3 text-[12.5px] text-[var(--text-muted)]">
              <label className="flex cursor-pointer items-center gap-2 select-none">
                <input
                  type="checkbox"
                  className="h-3.5 w-3.5 rounded border-[var(--border-strong)] accent-[var(--accent)]"
                  checked={showArchived}
                  onChange={(e) => setShowArchived(e.target.checked)}
                />
                <span>Show archived</span>
              </label>
              {isAdmin && (
                <label className="flex cursor-pointer items-center gap-2 select-none">
                  <input
                    type="checkbox"
                    className="h-3.5 w-3.5 rounded border-[var(--border-strong)] accent-[var(--accent)]"
                    checked={allTeam}
                    onChange={(e) => setAllTeam(e.target.checked)}
                  />
                  <span>All team comparisons</span>
                </label>
              )}
            </div>

            <ErrorBox error={sessions.error} />

            {sessions.loading ? (
              <div className="space-y-2">
                <Skeleton className="h-14 w-full" />
                <Skeleton className="h-14 w-full" />
                <Skeleton className="h-14 w-full" />
              </div>
            ) : (sessions.data ?? []).length === 0 ? (
              <Empty>No comparisons yet.</Empty>
            ) : (
              <ul className="max-h-[420px] space-y-1.5 overflow-y-auto pr-0.5">
                {(sessions.data ?? []).map((s) => {
                  const active = s.id === sid && !creating;
                  return (
                    <li key={s.id}>
                      <button
                        type="button"
                        onClick={() => {
                          setCreating(false);
                          nav(`/compare/${s.id}`);
                        }}
                        className={cn(
                          "w-full rounded-[6px] border px-3 py-2 text-left transition-colors",
                          active
                            ? "border-[var(--accent-border)] bg-[var(--accent-soft)] text-[var(--text)]"
                            : "border-transparent bg-transparent hover:border-[var(--border)] hover:bg-[var(--panel-subtle)]"
                        )}
                      >
                        <div className="flex items-center justify-between gap-1.5">
                          <span
                            className={cn(
                              "truncate text-[13px] font-medium",
                              active ? "text-[var(--accent)]" : "text-[var(--text)]"
                            )}
                          >
                            {s.title}
                          </span>
                          {s.archived && <Badge value="ARCHIVED" />}
                        </div>
                        <div className="mt-1 font-mono text-[11px] text-[var(--text-muted)]">
                          {s.modelIds.length} models · {s.turnCount} q · {s.goldenCount} golden
                          {allTeam && s.ownerName ? ` · ${s.ownerName}` : ""}
                        </div>
                      </button>
                    </li>
                  );
                })}
              </ul>
            )}

            <div className="border-t border-[var(--border)] pt-3">
              <Button
                variant="ghost"
                size="sm"
                className="w-full justify-start text-[12px] text-[var(--text-muted)] hover:text-[var(--accent)]"
                onClick={() => {
                  setCreating(false);
                  nav("/compare");
                }}
              >
                <BarChart3 className="h-3.5 w-3.5" />
                Global scoreboard
              </Button>
            </div>
          </CardContent>
        </Card>

        {/* Main area */}
        <div className="min-w-0 flex-1">
          {creating || (!sid && (sessions.data ?? []).length === 0 && !sessions.loading) ? (
            <NewSession
              models={models.data ?? []}
              loading={models.loading}
              onCreated={(s) => {
                setCreating(false);
                sessions.reload();
                nav(`/compare/${s.id}`);
              }}
            />
          ) : sid ? (
            <Session
              key={sid}
              id={sid}
              allModels={models.data ?? []}
              allTeam={isAdmin && allTeam}
              onChanged={sessions.reload}
            />
          ) : (
            <Scoreboard sessionId={null} />
          )}
        </div>
      </div>
    </div>
  );
}

// ------------------------------------------------------------------ Provider marker (desaturated, no gradient)

function ProviderDot({
  providerCode,
  identifier,
  displayName,
}: {
  providerCode?: string;
  identifier?: string;
  displayName?: string;
}) {
  const kind = providerKind(providerCode ?? `${identifier ?? ""} ${displayName ?? ""}`);
  const color =
    kind === "anthropic"
      ? "bg-[var(--prov-anthropic-text)]"
      : kind === "gemini"
        ? "bg-[var(--prov-gemini-text)]"
        : kind === "openai"
          ? "bg-[var(--prov-openai-text)]"
          : "bg-[var(--text-muted)]";
  return <span className={cn("inline-block h-2 w-2 shrink-0 rounded-full", color)} aria-hidden="true" />;
}

// ------------------------------------------------------------------ New comparison setup

function NewSession({
  models,
  loading,
  onCreated,
}: {
  models: Model[];
  loading: boolean;
  onCreated: (s: CompareSession) => void;
}) {
  const { has } = useAuth();
  const toast = useToast();
  const usable = models.filter((m) => m.usable);
  const promptsLoad = useLoad(() => get<Page<Prompt>>("/api/prompts", { size: 100 }), []);
  const executablePrompts = (promptsLoad.data?.items ?? []).filter((p) => p.canExecute);
  const [picked, setPicked] = useState<number[]>([]);
  const [judge, setJudge] = useState<number | "">("");
  const [promptId, setPromptId] = useState<number | "">("");
  const [system, setSystem] = useState("");
  const [err, setErr] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    if (picked.length === 0 && usable.length >= 2) {
      setPicked(usable.slice(0, Math.min(3, usable.length)).map((m) => m.id));
    }
  }, [usable.length]); // eslint-disable-line react-hooks/exhaustive-deps

  if (loading) return <Spinner />;
  if (usable.length === 0) return <NoModels admin={has("ADMIN")} />;

  return (
    <Card>
      <CardHeader>
        <SectionLabel>Setup</SectionLabel>
        <CardTitle>New comparison</CardTitle>
        <CardDescription>Select 2 to 6 models to chat side by side and optionally assign an LLM judge.</CardDescription>
      </CardHeader>
      <CardContent className="space-y-4">
        <div className="space-y-1.5">
          <SectionLabel>Models to compare (2 to 6 windows)</SectionLabel>
          <ModelPicker models={models} selected={picked} onChange={setPicked} max={6} />
        </div>

        <div>
          <Label htmlFor="cmp-new-judge">Judge model (optional)</Label>
          <NativeSelect
            id="cmp-new-judge"
            value={judge}
            onChange={(e) => setJudge(e.target.value ? Number(e.target.value) : "")}
          >
            <option value="">No judge: grade with your own votes, edits, and golden picks</option>
            {usable.map((m) => (
              <option key={m.id} value={m.id}>
                {m.displayName} ({m.providerCode})
              </option>
            ))}
          </NativeSelect>
        </div>

        {judge !== "" && picked.includes(judge) && (
          <Alert tone="warn">
            This judge is also one of the contestants. Pick a non-competing model when possible.
          </Alert>
        )}

        <div>
          <Label htmlFor="cmp-new-prompt">Linked prompt (optional)</Label>
          <NativeSelect
            id="cmp-new-prompt"
            value={promptId}
            onChange={(e) => {
              const pid = e.target.value ? Number(e.target.value) : "";
              setPromptId(pid);
              if (pid !== "") {
                const chosen = executablePrompts.find((p) => p.id === pid);
                if (chosen?.currentVersion && !system.trim()) {
                  setSystem(chosen.currentVersion.systemInstructions);
                }
              }
            }}
          >
            <option value="">— No linked prompt (custom system prompt) —</option>
            {executablePrompts.map((p) => (
              <option key={p.id} value={p.id}>
                {p.name} (v{p.currentVersion?.versionNumber}, {p.status.toLowerCase()})
              </option>
            ))}
          </NativeSelect>
        </div>

        <div>
          <Label htmlFor="cmp-new-system">System prompt (optional, sent to every model)</Label>
          <Textarea
            id="cmp-new-system"
            rows={3}
            value={system}
            onChange={(e) => setSystem(e.target.value)}
            placeholder="e.g. You are a concise assistant for Indian tax questions."
          />
        </div>

        <ErrorBox error={err} />

        <div className="flex justify-end">
          <Button
            disabled={busy || picked.length < 2}
            onClick={async () => {
              setBusy(true);
              setErr(null);
              try {
                const s = await post<CompareSession>("/api/compare-chats", {
                  modelIds: picked,
                  judgeModelId: judge || null,
                  promptId: promptId === "" ? null : promptId,
                  systemPrompt: system,
                });
                toast.success("Comparison created");
                onCreated(s);
              } catch (e) {
                setErr(e);
              } finally {
                setBusy(false);
              }
            }}
          >
            {picked.length < 2
              ? "Pick at least 2 models"
              : busy
                ? "Starting…"
                : `Start comparing ${picked.length} models`}
          </Button>
        </div>
      </CardContent>
    </Card>
  );
}

// ------------------------------------------------------------------ Active Compare Session

type Tab = "chat" | "scores" | "golden" | "settings";

function Session({
  id,
  allModels,
  allTeam,
  onChanged,
}: {
  id: number;
  allModels: Model[];
  allTeam: boolean;
  onChanged: () => void;
}) {
  const toast = useToast();
  const d = useLoad(() => get<CompareSessionDetail>(`/api/compare-chats/${id}`), [id]);
  const [turns, setTurns] = useState<CompareTurn[]>([]);
  const [tab, setTab] = useState<Tab>("chat");
  const [question, setQuestion] = useState("");
  const [autoJudge, setAutoJudge] = useState(false);
  const [showMyWindow, setShowMyWindow] = useState(true);
  const [showColumnMeta, setShowColumnMeta] = useState(false);
  const [err, setErr] = useState<unknown>(null);
  const [sending, setSending] = useState(false);
  const [statsTick, setStatsTick] = useState(0);

  // Per-reply inline edit & feedback comment state
  const [editingReplyId, setEditingReplyId] = useState<number | null>(null);
  const [replyDraft, setReplyDraft] = useState("");
  const [savingReply, setSavingReply] = useState(false);
  const [copiedKey, setCopiedKey] = useState<string | null>(null);
  const [commentReplyId, setCommentReplyId] = useState<number | null>(null);
  const [commentDraft, setCommentDraft] = useState("");
  const [savingComment, setSavingComment] = useState(false);
  const [askingKey, setAskingKey] = useState<string | null>(null);

  // Per-turn "My Answer" inline edit state (in the extra window)
  const [editingTurnId, setEditingTurnId] = useState<number | null>(null);
  const [myAnswerDraft, setMyAnswerDraft] = useState("");
  const [savingMyAnswer, setSavingMyAnswer] = useState(false);
  const [judgingTurnId, setJudgingTurnId] = useState<number | null>(null);

  const feedRefs = useRef<(HTMLDivElement | null)[]>([]);
  const abortRef = useRef<AbortController | null>(null);

  useEffect(() => () => abortRef.current?.abort(), [id]);

  useEffect(() => {
    if (d.data) setTurns(d.data.turns);
  }, [d.data]);

  useEffect(() => {
    for (const el of feedRefs.current) {
      if (el) el.scrollTop = el.scrollHeight;
    }
  }, [turns.length]);

  useEffect(() => {
    if (!d.data) return;
    for (const t of d.data.turns) {
      for (const r of t.replies) {
        if (r.status === "RUNNING") void runAnswer(t.id, r.modelId, false);
      }
    }
  }, [d.data]); // eslint-disable-line react-hooks/exhaustive-deps

  const updateTurn = (t: CompareTurn) => setTurns((ts) => ts.map((x) => (x.id === t.id ? t : x)));
  const updateReply = (r: CompareReply) =>
    setTurns((ts) =>
      ts.map((t) => {
        if (t.id !== r.turnId) return t;
        const exists = t.replies.some((x) => x.modelId === r.modelId);
        return {
          ...t,
          replies: exists ? t.replies.map((x) => (x.modelId === r.modelId ? r : x)) : [...t.replies, r],
        };
      })
    );

  async function askModelForTurn(turnId: number, modelId: number) {
    const k = `${turnId}-${modelId}`;
    setAskingKey(k);
    setErr(null);
    try {
      const r = await post<CompareReply>(`/api/compare-chats/turns/${turnId}/ask-model/${modelId}`);
      updateReply(r);
      setStatsTick((x) => x + 1);
      toast.success(`Asked ${r.modelDisplayName}`);
    } catch (e) {
      setErr(e);
    } finally {
      setAskingKey((prev) => (prev === k ? null : prev));
    }
  }

  async function runAnswer(turnId: number, modelId: number, retry: boolean): Promise<CompareReply | null> {
    if (retry) {
      setTurns((ts) =>
        ts.map((t) =>
          t.id === turnId
            ? {
                ...t,
                replies: t.replies.map((x) =>
                  x.modelId === modelId
                    ? { ...x, status: "RUNNING" as const, content: "", ttftMs: null, streaming: true, errorMessage: null }
                    : x
                ),
              }
            : t
        )
      );
    }
    let finished: CompareReply | null = null;
    try {
      await streamSse<any>(`/api/compare-chats/turns/${turnId}/answers/${modelId}/stream`, undefined, {
        query: { retry },
        onEvent: (ev) => {
          if (ev.type === "delta") {
            setTurns((ts) =>
              ts.map((t) =>
                t.id === turnId
                  ? {
                      ...t,
                      replies: t.replies.map((x) =>
                        x.modelId === modelId
                          ? {
                              ...x,
                              status: "RUNNING",
                              streaming: true,
                              content: (x.content ?? "") + (ev.text ?? ""),
                              ttftMs: ev.ttftMs ?? x.ttftMs,
                            }
                          : x
                      ),
                    }
                  : t
              )
            );
          } else if ((ev.type === "done" || ev.type === "error") && ev.reply) {
            const reply: CompareReply = { ...ev.reply, streaming: false, ttftMs: ev.ttftMs ?? ev.reply.ttftMs };
            finished = reply;
            updateReply(reply);
          }
        },
      });
      if (!finished) {
        finished = await post<CompareReply>(`/api/compare-chats/turns/${turnId}/answers/${modelId}`, undefined, { retry });
        updateReply(finished);
      }
      return finished;
    } catch (e) {
      if ((e as Error)?.name !== "AbortError") setErr(e);
      return null;
    }
  }

  async function judgeTurn(turnId: number) {
    setJudgingTurnId(turnId);
    try {
      updateTurn(await post<CompareTurn>(`/api/compare-chats/turns/${turnId}/judge`, {}));
      setStatsTick((x) => x + 1);
      toast.success("Judge verdict updated");
    } catch (e) {
      setErr(e);
    } finally {
      setJudgingTurnId(null);
    }
  }

  function cancelAsk() {
    abortRef.current?.abort();
    abortRef.current = null;
    setSending(false);
    setTimeout(() => d.reload(), 150);
  }

  async function ask() {
    const q = question.trim();
    if (!q || sending || d.data?.session.archived) return;
    abortRef.current?.abort();
    const ac = new AbortController();
    abortRef.current = ac;
    setSending(true);
    setErr(null);

    let streamedTurnId: number | null = null;
    const completedByModel = new Map<number, CompareReply>();

    try {
      await streamSse<any>(`/api/compare-chats/${id}/turns/stream`, { question: q }, {
        signal: ac.signal,
        onEvent: (ev) => {
          if (ev.type === "init" && ev.turn) {
            const initTurn: CompareTurn = {
              ...ev.turn,
              replies: (ev.turn.replies as CompareReply[]).map((r) => ({ ...r, streaming: r.status === "RUNNING" })),
            };
            streamedTurnId = initTurn.id;
            setQuestion("");
            setTurns((ts) => [...ts, initTurn]);
            onChanged();
          } else if (ev.type === "delta" && streamedTurnId !== null) {
            setTurns((ts) =>
              ts.map((t) =>
                t.id === streamedTurnId
                  ? {
                      ...t,
                      replies: t.replies.map((x) =>
                        x.id === ev.replyId || (!ev.replyId && x.modelId === ev.modelId)
                          ? {
                              ...x,
                              status: "RUNNING",
                              streaming: true,
                              content: (x.content ?? "") + (ev.text ?? ""),
                              ttftMs: ev.ttftMs ?? x.ttftMs,
                            }
                          : x
                      ),
                    }
                  : t
              )
            );
          } else if ((ev.type === "done" || ev.type === "error") && ev.reply) {
            const finalReply: CompareReply = {
              ...ev.reply,
              streaming: false,
              ttftMs: ev.ttftMs ?? ev.reply.ttftMs,
            };
            completedByModel.set(finalReply.modelId, finalReply);
            updateReply(finalReply);
          }
        },
      });

      if (streamedTurnId !== null && !ac.signal.aborted) {
        const expectedModels = (d.data?.models ?? []).map((m) => m.id);
        const missing = expectedModels.filter((mid) => !completedByModel.has(mid));
        if (missing.length > 0) {
          const rest = await Promise.all(missing.map((mid) => runAnswer(streamedTurnId!, mid, false)));
          for (const r of rest) if (r) completedByModel.set(r.modelId, r);
        }
        const okCount = Array.from(completedByModel.values()).filter((r) => r.status === "COMPLETE").length;
        if (autoJudge && d.data?.session.judgeModelId && okCount >= 2) {
          await judgeTurn(streamedTurnId);
        }
        setStatsTick((x) => x + 1);
      }
    } catch (e) {
      if ((e as Error)?.name === "AbortError") {
        toast.info("Stopped streaming");
      } else {
        setErr(e);
      }
    } finally {
      if (abortRef.current === ac) abortRef.current = null;
      setSending(false);
    }
  }

  async function updateColumnModels(nextIds: number[]) {
    setErr(null);
    try {
      await patch(`/api/compare-chats/${id}`, { modelIds: nextIds });
      d.reload();
      onChanged();
    } catch (e) {
      setErr(e);
    }
  }

  async function saveEditedReply(r: CompareReply, content: string, reset: boolean) {
    setSavingReply(true);
    setErr(null);
    try {
      const updated = await put<CompareReply>(`/api/compare-chats/answers/${r.id}`, { content, reset });
      updateReply(updated);
      setEditingReplyId(null);
      toast.success(reset ? "Response reset to original" : "Response edited");
      d.reload();
    } catch (e) {
      setErr(e);
    } finally {
      setSavingReply(false);
    }
  }

  async function markBest(turnId: number, modelId: number | null) {
    setErr(null);
    try {
      const updated = await put<CompareTurn>(`/api/compare-chats/turns/${turnId}/best`, { modelId });
      if (updated) updateTurn(updated);
      setStatsTick((x) => x + 1);
      toast.success(modelId === null ? "Removed from golden set" : "Marked as golden best");
      d.reload();
      onChanged();
    } catch (e) {
      setErr(e);
    }
  }

  async function saveMyAnswer(turnId: number, answer: string, bestModelId: number | null) {
    setSavingMyAnswer(true);
    setErr(null);
    try {
      const updated = await put<CompareTurn>(`/api/compare-chats/turns/${turnId}/golden`, {
        goldenAnswer: answer,
        bestModelId,
      });
      if (updated) updateTurn(updated);
      setEditingTurnId(null);
      setStatsTick((x) => x + 1);
      toast.success("Golden answer saved");
      d.reload();
      onChanged();
    } catch (e) {
      setErr(e);
    } finally {
      setSavingMyAnswer(false);
    }
  }

  async function rateReply(r: CompareReply, rating: number, comment?: string | null) {
    setErr(null);
    try {
      const updated = await put<CompareReply>(`/api/compare-chats/answers/${r.id}/rating`, {
        rating,
        comment: comment ?? null,
      });
      updateReply(updated);
      setStatsTick((x) => x + 1);
      return updated;
    } catch (e) {
      setErr(e);
      return null;
    }
  }

  if (d.loading && !d.data) return <Spinner />;
  if (d.error) return <ErrorBox error={d.error} />;
  if (!d.data) return null;

  const { session, models, judgeModel } = d.data;
  const usable = allModels.filter((m) => m.usable);
  const availableToAdd = usable.filter((u) => !session.modelIds.includes(u.id));
  const activeIdSet = new Set(models.map((m) => m.id));
  const historicalMap = new Map<number, { modelId: number; providerCode: string; modelIdentifier: string; displayName: string }>();
  for (const t of turns) {
    for (const r of t.replies) {
      if (!activeIdSet.has(r.modelId) && !historicalMap.has(r.modelId)) {
        historicalMap.set(r.modelId, {
          modelId: r.modelId,
          providerCode: r.providerCode,
          modelIdentifier: r.modelIdentifier,
          displayName: r.modelDisplayName,
        });
      }
    }
  }
  const historicalModels = Array.from(historicalMap.values());
  const windowCount = models.length + (showMyWindow ? 1 : 0);
  const gridCols = `repeat(${windowCount}, minmax(290px, 1fr))`;

  const renderReplyCard = (t: CompareTurn, r: CompareReply, historical = false) => {
    const isBest = t.bestModelId === r.modelId;
    const isJudgeBest = t.judgeBestModelId === r.modelId;
    const isEditing = editingReplyId === r.id;
    const copyId = `r-${r.id}`;

    return (
      <div
        key={`${t.id}-${r.id}`}
        className={cn(
          "space-y-2.5 rounded-[8px] border p-3 transition-colors",
          isBest
            ? "border-[var(--accent)] bg-[var(--accent-soft)]/35"
            : r.status === "FAILED"
              ? "border-[var(--error)]/40 bg-[var(--error-soft)]/35"
              : "border-[var(--border)] bg-[var(--panel)]"
        )}
      >
        {/* Prompt pill */}
        <div className="flex justify-end">
          <div className="max-w-[92%] rounded-[6px] border border-[var(--border)] bg-[var(--panel-subtle)] px-2.5 py-1.5 text-[12.5px] text-[var(--text)]">
            {t.question}
          </div>
        </div>

        {/* Model header + badges + score bar */}
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex min-w-0 items-center gap-1.5 text-[12.5px] font-semibold text-[var(--text)]">
            <ProviderDot
              providerCode={r.providerCode}
              identifier={r.modelIdentifier}
              displayName={r.modelDisplayName}
            />
            <span className="truncate">{r.modelDisplayName}</span>
          </div>
          <div className="flex flex-wrap items-center gap-1">
            {historical && <UiBadge tone="muted">Previous model</UiBadge>}
            {r.demo && <Badge value="DEMO" />}
            {r.edited && <Badge value="EDITED" tone="warn" title="Edited in compare mode" />}
            {r.judgeScore !== null && (
              <span
                title={r.judgeReason ?? ""}
                className="inline-flex items-center gap-1.5 rounded-[4px] border border-[var(--border)] bg-[var(--panel-subtle)] px-1.5 py-0.5 font-mono text-[10.5px] font-medium text-[var(--text)]"
              >
                <span className="h-1 w-8 overflow-hidden rounded-full bg-[var(--border)]">
                  <span
                    className={cn(
                      "block h-full rounded-full",
                      r.judgeScore >= 4
                        ? "bg-[var(--success)]"
                        : r.judgeScore >= 3
                          ? "bg-[var(--warning)]"
                          : "bg-[var(--error)]"
                    )}
                    style={{ width: `${Math.min(100, (r.judgeScore / 5) * 100)}%` }}
                  />
                </span>
                <span>{r.judgeScore}/5</span>
              </span>
            )}
            {isJudgeBest && (
              <UiBadge tone="neutral">
                <Scale className="h-2.5 w-2.5" />
                Judge pick
              </UiBadge>
            )}
            {isBest && (
              <UiBadge tone="accent">
                <Star className="h-2.5 w-2.5 fill-current" />
                Best
              </UiBadge>
            )}
          </div>
        </div>

        {showColumnMeta && (
          <div className="font-mono text-[11px] text-[var(--text-muted)]">{r.modelIdentifier}</div>
        )}

        {r.status === "RUNNING" &&
          (r.content ? (
            <div className="space-y-1.5">
              <div className="text-[13px] leading-relaxed whitespace-pre-wrap text-[var(--text)]">
                {r.content}
                <span className="streaming-cursor" aria-hidden="true" />
              </div>
              {r.ttftMs !== null && r.ttftMs !== undefined && (
                <div className="font-mono text-[10.5px] text-[var(--text-muted)]">TTFT {fmtNum(r.ttftMs)} ms</div>
              )}
            </div>
          ) : (
            <div className="py-2">
              <Spinner label="Generating…" />
            </div>
          ))}

        {r.status === "FAILED" && (
          <Alert tone="error" className="space-y-2">
            <div>{r.errorMessage}</div>
            <Button
              size="sm"
              variant="outline"
              disabled={session.archived}
              onClick={() => void runAnswer(t.id, r.modelId, true)}
            >
              <RotateCcw className="h-3 w-3" />
              Retry this model
            </Button>
          </Alert>
        )}

        {r.status === "COMPLETE" && !isEditing && (
          <AnswerView
            text={r.content}
            defaultMode="text"
            storageKey={`compare-reply-${r.id}`}
            downloadFilename={`${r.modelDisplayName.toLowerCase().replace(/[^a-z0-9]+/g, "-")}-turn-${t.id}.json`}
            maxHeightClass="max-h-80"
          />
        )}

        {r.status === "COMPLETE" && isEditing && (
          <div className="space-y-2">
            <Textarea
              rows={5}
              value={replyDraft}
              onChange={(e) => setReplyDraft(e.target.value)}
            />
            <div className="flex flex-wrap items-center gap-1.5">
              <Button
                size="sm"
                disabled={savingReply || !replyDraft.trim()}
                onClick={() => void saveEditedReply(r, replyDraft, false)}
              >
                {savingReply ? "Saving…" : "Save edit"}
              </Button>
              <Button size="sm" variant="outline" onClick={() => setEditingReplyId(null)}>
                Cancel
              </Button>
              {r.edited && (
                <Button
                  size="sm"
                  variant="ghost"
                  disabled={savingReply}
                  onClick={() => void saveEditedReply(r, "", true)}
                >
                  Reset original
                </Button>
              )}
            </div>
          </div>
        )}

        {r.judgeReason && (
          <div className="border-l-2 border-[var(--border-strong)] pl-2.5 text-[12px] text-[var(--text-muted)]">
            <span className="font-medium text-[var(--text)]">Judge:</span> {r.judgeReason}
          </div>
        )}

        {r.status === "COMPLETE" && (
          <div className="flex flex-wrap items-center justify-between gap-2 border-t border-[var(--border)] pt-2">
            <div className="flex flex-wrap items-center gap-1">
              <Button
                size="icon"
                variant="ghost"
                className="h-7 w-7"
                title="Copy response"
                onClick={async () => {
                  await navigator.clipboard.writeText(r.content);
                  setCopiedKey(copyId);
                  toast.info("Copied reply");
                  setTimeout(() => setCopiedKey((p) => (p === copyId ? null : p)), 1200);
                }}
              >
                {copiedKey === copyId ? (
                  <Check className="h-3.5 w-3.5 text-[var(--success)]" />
                ) : (
                  <Copy className="h-3.5 w-3.5" />
                )}
              </Button>

              <Button
                size="icon"
                variant="ghost"
                disabled={session.archived}
                className={cn("h-7 w-7", isEditing && "bg-[var(--accent-soft)] text-[var(--accent)]")}
                title="Edit this response"
                onClick={() => {
                  setEditingReplyId(r.id);
                  setReplyDraft(r.content);
                }}
              >
                <Pencil className="h-3.5 w-3.5" />
              </Button>

              <Button
                size="icon"
                variant="ghost"
                disabled={session.archived}
                className={cn(
                  "h-7 w-7",
                  r.userRating === 1 && "bg-[var(--success-soft)] text-[var(--success)]"
                )}
                title="Thumbs up"
                onClick={() => {
                  if (commentReplyId === r.id) setCommentReplyId(null);
                  void rateReply(r, r.userRating === 1 ? 0 : 1, null);
                }}
              >
                <ThumbsUp className="h-3.5 w-3.5" />
              </Button>

              <Button
                size="icon"
                variant="ghost"
                disabled={session.archived}
                className={cn(
                  "h-7 w-7",
                  r.userRating === -1 && "bg-[var(--error-soft)] text-[var(--error)]"
                )}
                title="Thumbs down"
                onClick={() => {
                  if (r.userRating === -1) {
                    if (commentReplyId === r.id) setCommentReplyId(null);
                    void rateReply(r, 0, null);
                  } else {
                    setCommentReplyId(r.id);
                    setCommentDraft(r.userComment ?? "");
                    void rateReply(r, -1, r.userComment ?? null);
                  }
                }}
              >
                <ThumbsDown className="h-3.5 w-3.5" />
              </Button>

              <Button
                size="sm"
                variant={isBest ? "default" : "outline"}
                disabled={session.archived}
                className="h-7 px-2 text-[11.5px]"
                title="Add or remove this answer in your golden set"
                onClick={() => void markBest(t.id, isBest ? null : r.modelId)}
              >
                <Star className={cn("h-3 w-3", isBest && "fill-current")} />
                {isBest ? "In golden" : "Add to golden"}
              </Button>

              <Button
                size="icon"
                variant="ghost"
                className="h-7 w-7"
                title="Download response"
                onClick={() =>
                  download(
                    `${r.modelDisplayName.toLowerCase().replace(/[^a-z0-9]+/g, "-")}-turn-${t.id}.md`,
                    r.content,
                    "text/markdown"
                  )
                }
              >
                <Download className="h-3.5 w-3.5" />
              </Button>
            </div>

            <div className="flex flex-wrap items-center gap-2 font-mono text-[11px] tabular-nums text-[var(--text-muted)]">
              {r.ttftMs !== null && r.ttftMs !== undefined && (
                <span title="Time to first token">TTFT {fmtNum(r.ttftMs)} ms</span>
              )}
              <span>{r.latencyMs !== null ? `${fmtNum(r.latencyMs)} ms` : "—"}</span>
              {showColumnMeta && <span>{usageLine(r.usage)}</span>}
              {r.usage?.totalCost !== null && r.usage?.totalCost !== undefined && (
                <span>{fmtUsd(r.usage.totalCost)}</span>
              )}
            </div>
          </div>
        )}

        {r.status === "COMPLETE" && r.userRating === -1 && commentReplyId === r.id && (
          <div className="space-y-1.5 rounded-[6px] border border-[var(--border)] bg-[var(--panel-subtle)] p-2">
            <Textarea
              rows={2}
              maxLength={500}
              disabled={session.archived || savingComment}
              value={commentDraft}
              onChange={(e) => setCommentDraft(e.target.value.slice(0, 500))}
              placeholder="What went wrong or could be improved? (optional, max 500 chars)"
              className="text-[12px]"
            />
            <div className="flex flex-wrap items-center justify-between gap-2">
              <span className="font-mono text-[10.5px] text-[var(--text-muted)]">
                {commentDraft.length}/500
              </span>
              <div className="flex items-center gap-1.5">
                <Button
                  size="sm"
                  variant="outline"
                  className="h-6 px-2 text-[11px]"
                  onClick={() => setCommentReplyId(null)}
                >
                  Done
                </Button>
                <Button
                  size="sm"
                  disabled={session.archived || savingComment || commentDraft.length > 500}
                  className="h-6 px-2 text-[11px]"
                  onClick={async () => {
                    setSavingComment(true);
                    const res = await rateReply(r, -1, commentDraft);
                    setSavingComment(false);
                    if (res) {
                      setCommentReplyId(null);
                      toast.success("Feedback note saved");
                    }
                  }}
                >
                  {savingComment ? "Saving…" : "Save note"}
                </Button>
              </div>
            </div>
          </div>
        )}

        {r.status === "COMPLETE" && r.userRating === -1 && commentReplyId !== r.id && (
          <div className="flex flex-wrap items-center justify-between gap-2 rounded-[6px] border border-[var(--error)]/25 bg-[var(--error-soft)]/30 px-2.5 py-1.5 text-[11.5px]">
            <span className="min-w-0 flex-1 text-[var(--text)]">
              {r.userComment ? (
                <>
                  <span className="font-medium text-[var(--error)]">Feedback:</span> {r.userComment}
                </>
              ) : (
                <span className="text-[var(--text-muted)]">Thumbs down recorded</span>
              )}
            </span>
            {!session.archived && (
              <Button
                size="sm"
                variant="ghost"
                className="h-6 px-2 text-[11px]"
                onClick={() => {
                  setCommentReplyId(r.id);
                  setCommentDraft(r.userComment ?? "");
                }}
              >
                {r.userComment ? "Edit note" : "Add note"}
              </Button>
            )}
          </div>
        )}
      </div>
    );
  };

  return (
    <div className="space-y-4">
      {/* Compact top header */}
      <Card>
        <CardContent className="space-y-3 pt-4">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="flex min-w-0 flex-wrap items-center gap-2">
              <h3 className="truncate font-serif text-[18px] font-semibold tracking-tight text-[var(--text)]">
                {session.title}
              </h3>
              {session.archived && <Badge value="ARCHIVED" />}
              {session.promptName && <UiBadge tone="accent">Prompt: {session.promptName}</UiBadge>}
              {session.ownerName && <UiBadge tone="muted">{session.ownerName}</UiBadge>}
              {judgeModel ? (
                <>
                  <UiBadge tone="accent">
                    <Scale className="h-3 w-3" />
                    Judge: {judgeModel.displayName}
                  </UiBadge>
                  {session.selfJudged && (
                    <UiBadge tone="warning" title="The judge model is also answering in this comparison, which may bias scores.">
                      <AlertTriangle className="h-3 w-3" />
                      Self-judged
                    </UiBadge>
                  )}
                </>
              ) : (
                <UiBadge tone="muted">No judge</UiBadge>
              )}
            </div>

            <div className="flex flex-wrap items-center gap-2">
              {tab === "chat" && models.length < 6 && availableToAdd.length > 0 && (
                <NativeSelect
                  value=""
                  disabled={session.archived}
                  title="Add another model column (up to 6)"
                  className="h-8 w-auto min-w-[140px] text-[12.5px]"
                  onChange={(e) => {
                    const pickedId = Number(e.target.value);
                    if (!pickedId) return;
                    void updateColumnModels([...session.modelIds, pickedId]);
                  }}
                >
                  <option value="">+ Add model ({models.length}/6)</option>
                  {availableToAdd.map((u) => (
                    <option key={u.id} value={u.id}>
                      {u.displayName} ({u.providerCode})
                    </option>
                  ))}
                </NativeSelect>
              )}

              {tab === "chat" && (
                <Button
                  size="sm"
                  variant={showMyWindow ? "secondary" : "outline"}
                  onClick={() => setShowMyWindow((v) => !v)}
                  title="Show or hide your own answer window alongside the model windows"
                  className={cn(showMyWindow && "border-[var(--accent-border)] bg-[var(--accent-soft)] text-[var(--accent)]")}
                >
                  {showMyWindow ? <Check className="h-3.5 w-3.5" /> : <Plus className="h-3.5 w-3.5" />}
                  My Answer window
                </Button>
              )}

              <Tabs value={tab} onValueChange={(v) => setTab(v as Tab)}>
                <TabsList>
                  <TabsTrigger value="chat" className="gap-1.5 text-[12px]">
                    <MessageSquare className="h-3.5 w-3.5" />
                    Chat ({models.length})
                  </TabsTrigger>
                  <TabsTrigger value="scores" className="gap-1.5 text-[12px]">
                    <BarChart3 className="h-3.5 w-3.5" />
                    Scoreboard
                  </TabsTrigger>
                  <TabsTrigger value="golden" className="gap-1.5 text-[12px]">
                    <BookMarked className="h-3.5 w-3.5" />
                    Golden ({session.goldenCount})
                  </TabsTrigger>
                  <TabsTrigger value="settings" className="gap-1.5 text-[12px]">
                    <SettingsIcon className="h-3.5 w-3.5" />
                    Settings
                  </TabsTrigger>
                </TabsList>
              </Tabs>
            </div>
          </div>

          {tab === "chat" && <StatsStrip sessionId={id} tick={statsTick} />}
        </CardContent>
      </Card>

      {tab === "chat" && (
        <div className="space-y-4">
          <ErrorBox error={err} onClose={() => setErr(null)} />

          {/* Side-by-side N model windows + optional My Answer window */}
          <div className="overflow-x-auto pb-1">
            <div className="grid gap-3" style={{ gridTemplateColumns: gridCols }}>
              {models.map((m, colIdx) => {
                const unused = usable.filter((u) => !session.modelIds.includes(u.id));
                return (
                  <div
                    key={m.id}
                    className="flex flex-col overflow-hidden rounded-[8px] border border-[var(--border)] bg-[var(--panel)]"
                  >
                    {/* Column header */}
                    <div className="flex items-center justify-between gap-2 border-b border-[var(--border)] bg-[var(--panel-subtle)] px-3 py-2">
                      <div className="flex min-w-0 flex-1 items-center gap-2">
                        <ProviderDot
                          providerCode={m.providerCode}
                          identifier={m.modelIdentifier}
                          displayName={m.displayName}
                        />
                        <NativeSelect
                          value={m.id}
                          disabled={session.archived}
                          title={`Switch model (${m.modelIdentifier})`}
                          className="h-7 truncate border-transparent bg-transparent px-1.5 text-[13px] font-medium hover:border-[var(--border)]"
                          onChange={(e) => {
                            const pickedId = Number(e.target.value);
                            if (!pickedId || pickedId === m.id) return;
                            void updateColumnModels(session.modelIds.map((x, i) => (i === colIdx ? pickedId : x)));
                          }}
                        >
                          <option value={m.id}>{m.displayName}</option>
                          {unused.map((u) => (
                            <option key={u.id} value={u.id}>
                              {u.displayName}
                            </option>
                          ))}
                        </NativeSelect>
                      </div>

                      <div className="flex shrink-0 items-center gap-0.5">
                        <Button
                          size="icon"
                          variant="ghost"
                          className={cn("h-7 w-7", showColumnMeta && "bg-[var(--accent-soft)] text-[var(--accent)]")}
                          title="Toggle model ID & token details"
                          onClick={() => setShowColumnMeta((v) => !v)}
                        >
                          <MoreHorizontal className="h-3.5 w-3.5" />
                        </Button>
                        {models.length > 2 && (
                          <Button
                            size="icon"
                            variant="ghost"
                            disabled={session.archived}
                            className="h-7 w-7"
                            title={`Remove ${m.displayName} window`}
                            onClick={() => void updateColumnModels(session.modelIds.filter((x) => x !== m.id))}
                          >
                            <Minus className="h-3.5 w-3.5" />
                          </Button>
                        )}
                        {colIdx === models.length - 1 && models.length < 6 && unused.length > 0 && (
                          <Button
                            size="icon"
                            variant="ghost"
                            disabled={session.archived}
                            className="h-7 w-7"
                            title={`Add ${unused[0].displayName} window`}
                            onClick={() => void updateColumnModels([...session.modelIds, unused[0].id])}
                          >
                            <Plus className="h-3.5 w-3.5" />
                          </Button>
                        )}
                      </div>
                    </div>

                    {/* Feed */}
                    <div
                      ref={(el) => {
                        feedRefs.current[colIdx] = el;
                      }}
                      className="flex h-[560px] flex-col gap-3 overflow-y-auto p-3"
                    >
                      {turns.length === 0 && (
                        <div className="space-y-2 rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] p-3">
                          <div className="flex justify-end">
                            <div className="rounded-[6px] border border-[var(--border)] bg-[var(--panel)] px-2.5 py-1 text-[12px] text-[var(--text-muted)]">
                              Your prompt will appear here
                            </div>
                          </div>
                          <div className="flex items-center gap-1.5 text-[12px] font-medium text-[var(--text)]">
                            <ProviderDot
                              providerCode={m.providerCode}
                              identifier={m.modelIdentifier}
                              displayName={m.displayName}
                            />
                            <span>{m.displayName}</span>
                          </div>
                          <p className="text-[12.5px] text-[var(--text-muted)]">
                            Ask a question below to generate this model&apos;s answer side by side.
                          </p>
                        </div>
                      )}

                      {turns.map((t) => {
                        const r = t.replies.find((x) => x.modelId === m.id);
                        if (!r) {
                          return (
                            <div
                              key={t.id}
                              className="space-y-2 rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] p-3"
                            >
                              <div className="flex justify-end">
                                <div className="max-w-[90%] rounded-[6px] border border-[var(--border)] bg-[var(--panel)] px-2.5 py-1.5 text-[12.5px] text-[var(--text)]">
                                  {t.question}
                                </div>
                              </div>
                              <div className="flex items-center gap-1.5 text-[12px] font-medium text-[var(--text)]">
                                <ProviderDot
                                  providerCode={m.providerCode}
                                  identifier={m.modelIdentifier}
                                  displayName={m.displayName}
                                />
                                <span>{m.displayName}</span>
                              </div>
                              <p className="text-[12px] text-[var(--text-muted)]">
                                Model window added after this question was asked.
                              </p>
                              <Button
                                size="sm"
                                variant="outline"
                                disabled={session.archived || askingKey === `${t.id}-${m.id}`}
                                onClick={() => void askModelForTurn(t.id, m.id)}
                              >
                                <Plus className="h-3 w-3" />
                                {askingKey === `${t.id}-${m.id}` ? "Asking…" : "Ask new model this question"}
                              </Button>
                            </div>
                          );
                        }

                        return renderReplyCard(t, r, false);
                      })}
                    </div>
                  </div>
                );
              })}

              {/* Extra Window: User's / Admin's Own Preferred Answer (Golden Set) */}
              {showMyWindow && (
                <div className="flex flex-col overflow-hidden rounded-[8px] border border-[var(--border-strong)] bg-[var(--panel)]">
                  <div className="flex items-center justify-between gap-2 border-b border-[var(--border)] bg-[var(--panel-subtle)] px-3 py-2">
                    <div className="flex items-center gap-2 text-[13px] font-semibold text-[var(--text)]">
                      <PenLine className="h-3.5 w-3.5 text-[var(--accent)]" />
                      <span>My Answer (Golden set)</span>
                    </div>
                    <Button
                      size="icon"
                      variant="ghost"
                      className="h-7 w-7"
                      title="Hide My Answer window"
                      onClick={() => setShowMyWindow(false)}
                    >
                      <Minus className="h-3.5 w-3.5" />
                    </Button>
                  </div>

                  <div
                    ref={(el) => {
                      feedRefs.current[models.length] = el;
                    }}
                    className="flex h-[560px] flex-col gap-3 overflow-y-auto p-3"
                  >
                    {turns.length === 0 && (
                      <div className="space-y-2 rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] p-3">
                        <div className="flex justify-end">
                          <div className="rounded-[6px] border border-[var(--border)] bg-[var(--panel)] px-2.5 py-1 text-[12px] text-[var(--text-muted)]">
                            Your prompt will appear here
                          </div>
                        </div>
                        <div className="flex items-center gap-1.5 text-[12px] font-medium text-[var(--text)]">
                          <PenLine className="h-3.5 w-3.5 text-[var(--accent)]" />
                          <span>Your Own / Preferred Answer</span>
                        </div>
                        <p className="text-[12.5px] text-[var(--text-muted)]">
                          Write your own response to any question here, or select a model&apos;s answer to customize and
                          store in the golden set.
                        </p>
                      </div>
                    )}

                    {turns.map((t) => {
                      const pickedReply = t.bestModelId ? t.replies.find((x) => x.modelId === t.bestModelId) : undefined;
                      const currentGolden = t.goldenAnswer ?? pickedReply?.content ?? "";
                      const isEditing = editingTurnId === t.id;
                      const hasGolden = t.goldenSource !== "NONE" && currentGolden.trim().length > 0;

                      return (
                        <div
                          key={t.id}
                          className={cn(
                            "space-y-2.5 rounded-[8px] border p-3 transition-colors",
                            hasGolden
                              ? "border-[var(--accent)] bg-[var(--accent-soft)]/35"
                              : "border-[var(--border)] bg-[var(--panel)]"
                          )}
                        >
                          <div className="flex justify-end">
                            <div className="max-w-[92%] rounded-[6px] border border-[var(--border)] bg-[var(--panel-subtle)] px-2.5 py-1.5 text-[12.5px] text-[var(--text)]">
                              {t.question}
                            </div>
                          </div>

                          <div className="flex flex-wrap items-center justify-between gap-2">
                            <div className="flex items-center gap-1.5 text-[12.5px] font-semibold text-[var(--text)]">
                              <PenLine className="h-3.5 w-3.5 text-[var(--accent)]" />
                              <span>My / Golden Answer</span>
                            </div>
                            {t.goldenSource !== "NONE" && (
                              <Badge
                                value={
                                  t.goldenSource === "MODEL" && pickedReply
                                    ? `from ${pickedReply.modelDisplayName}`
                                    : t.goldenSource
                                }
                                tone={t.goldenSource === "EDITED" ? "warn" : "ok"}
                              />
                            )}
                          </div>

                          {!isEditing && hasGolden && (
                            <div className="text-[13px] leading-relaxed text-[var(--text)]">
                              <Markdown text={currentGolden} />
                            </div>
                          )}

                          {!isEditing && !hasGolden && (
                            <p className="text-[12.5px] text-[var(--text-muted)]">
                              No preferred answer saved yet. Click{" "}
                              <span className="font-medium text-[var(--text)]">Write my answer</span> below or{" "}
                              <span className="font-medium text-[var(--text)]">Add to golden</span> on any model window.
                            </p>
                          )}

                          {isEditing && (
                            <div className="space-y-2">
                              <Textarea
                                rows={5}
                                value={myAnswerDraft}
                                placeholder="Write your own ideal answer for this question…"
                                onChange={(e) => setMyAnswerDraft(e.target.value)}
                              />
                              <div className="flex flex-wrap items-center gap-1.5">
                                <Button
                                  size="sm"
                                  disabled={savingMyAnswer || !myAnswerDraft.trim()}
                                  onClick={() => void saveMyAnswer(t.id, myAnswerDraft, t.bestModelId)}
                                >
                                  {savingMyAnswer ? "Saving…" : "Save to golden set"}
                                </Button>
                                <Button size="sm" variant="outline" onClick={() => setEditingTurnId(null)}>
                                  Cancel
                                </Button>
                              </div>
                            </div>
                          )}

                          {!isEditing && (
                            <div className="flex items-center justify-between gap-2 border-t border-[var(--border)] pt-2">
                              <div className="flex items-center gap-1.5">
                                <Button
                                  size="sm"
                                  variant="outline"
                                  disabled={session.archived}
                                  className="h-7 px-2 text-[11.5px]"
                                  onClick={() => {
                                    setEditingTurnId(t.id);
                                    setMyAnswerDraft(currentGolden);
                                  }}
                                >
                                  <Pencil className="h-3 w-3" />
                                  {hasGolden ? "Edit my answer" : "Write my answer"}
                                </Button>
                                {hasGolden && (
                                  <Button
                                    size="icon"
                                    variant="ghost"
                                    disabled={session.archived}
                                    className="h-7 w-7 text-[var(--error)] hover:bg-[var(--error-soft)]"
                                    title="Remove from golden set"
                                    onClick={() => void markBest(t.id, null)}
                                  >
                                    <X className="h-3.5 w-3.5" />
                                  </Button>
                                )}
                              </div>
                            </div>
                          )}
                        </div>
                      );
                    })}
                  </div>
                </div>
              )}
            </div>
          </div>

          {/* Earlier answers kept from models removed or swapped out of the active set */}
          {historicalModels.length > 0 && (
            <Card>
              <CardHeader className="py-3">
                <SectionLabel>Earlier turns preserved</SectionLabel>
                <CardTitle>Previous models (removed or swapped)</CardTitle>
              </CardHeader>
              <CardContent className="pt-0">
                <div className="grid gap-3 md:grid-cols-2 lg:grid-cols-3">
                  {historicalModels.map((hm) => {
                    const prevTurns = turns.filter((t) => t.replies.some((r) => r.modelId === hm.modelId));
                    return (
                      <div
                        key={hm.modelId}
                        className="flex flex-col overflow-hidden rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)]/30"
                      >
                        <div className="flex items-center justify-between gap-2 border-b border-[var(--border)] bg-[var(--panel-subtle)] px-3 py-2">
                          <div className="flex min-w-0 items-center gap-1.5 text-[13px] font-medium text-[var(--text)]">
                            <ProviderDot
                              providerCode={hm.providerCode}
                              identifier={hm.modelIdentifier}
                              displayName={hm.displayName}
                            />
                            <span className="truncate">{hm.displayName}</span>
                          </div>
                          <UiBadge tone="muted">Removed</UiBadge>
                        </div>
                        <div className="flex max-h-[420px] flex-col gap-3 overflow-y-auto p-3">
                          {prevTurns.map((t) => renderReplyCard(t, t.replies.find((x) => x.modelId === hm.modelId)!, true))}
                        </div>
                      </div>
                    );
                  })}
                </div>
              </CardContent>
            </Card>
          )}
          {/* Quick preference vote bar once all models finish on the latest turn */}
          {(() => {
            const latest = turns[turns.length - 1];
            if (!latest) return null;
            const anyRunning = latest.replies.some((r) => r.status === "RUNNING");
            const completed = latest.replies.filter((r) => r.status === "COMPLETE");
            if (anyRunning || completed.length < 2) return null;
            return (
              <div className="flex flex-wrap items-center justify-between gap-2 rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] px-3 py-2.5">
                <div className="flex items-center gap-2 text-[12.5px]">
                  <span className="font-medium text-[var(--text)]">Which answer do you prefer?</span>
                  <span className="font-mono text-[11px] text-[var(--text-muted)]">Q{turns.length}</span>
                </div>
                <div className="flex flex-wrap items-center gap-1.5">
                  {completed.map((r) => {
                    const picked = latest.bestModelId === r.modelId;
                    return (
                      <Button
                        key={r.id}
                        size="sm"
                        variant={picked ? "default" : "outline"}
                        disabled={session.archived}
                        className="h-7 px-2.5 text-[12px]"
                        onClick={() => void markBest(latest.id, picked ? null : r.modelId)}
                      >
                        <Star className={cn("h-3 w-3", picked && "fill-current")} />
                        <span>{r.modelDisplayName}</span>
                      </Button>
                    );
                  })}
                  {latest.bestModelId !== null && (
                    <Button
                      size="sm"
                      variant="ghost"
                      disabled={session.archived}
                      className="h-7 px-2 text-[11.5px] text-[var(--text-muted)]"
                      onClick={() => void markBest(latest.id, null)}
                    >
                      Clear
                    </Button>
                  )}
                </div>
              </div>
            );
          })()}

          {/* Judge verdicts strip */}
          {turns.some(
            (t) =>
              t.judgeStatus !== "NONE" ||
              (!!session.judgeModelId && t.replies.filter((r) => r.status === "COMPLETE").length >= 2)
          ) && (
            <Card>
              <CardHeader className="py-3">
                <SectionLabel>Automated evaluation</SectionLabel>
                <CardTitle>Judge verdicts</CardTitle>
              </CardHeader>
              <CardContent className="divide-y divide-[var(--border)] pt-0">
                {turns.map((t, idx) => {
                  const running = t.replies.some((r) => r.status === "RUNNING");
                  const doneCount = t.replies.filter((r) => r.status === "COMPLETE").length;
                  const judgeBest = t.replies.find((r) => r.modelId === t.judgeBestModelId);
                  if (t.judgeStatus === "NONE" && (!session.judgeModelId || running || doneCount < 2)) return null;
                  return (
                    <div key={t.id} className="flex flex-wrap items-center justify-between gap-3 py-2.5 text-[12.5px]">
                      <div className="min-w-0 flex-1">
                        <span className="font-mono font-semibold text-[var(--text)]">Q{idx + 1}</span>{" "}
                        {t.selfJudged && (
                          <UiBadge tone="warning" className="mr-1.5 align-middle" title="The judge evaluated its own answer on this turn">
                            <AlertTriangle className="h-3 w-3" />
                            Self-judged
                          </UiBadge>
                        )}
                        {t.judgeStatus === "DONE" && (
                          <span className="text-[var(--text)]">
                            {judgeBest ? (
                              <>
                                Winner: <span className="font-semibold text-[var(--accent)]">{judgeBest.modelDisplayName}</span>.{" "}
                              </>
                            ) : (
                              "No winner. "
                            )}
                            <span className="text-[var(--text-muted)]">{t.judgeSummary}</span>
                            {t.judgeUsage && (
                              <span className="ml-2 font-mono text-[11px] text-[var(--text-muted)]">
                                {fmtNum(t.judgeUsage.totalTokens)} tok
                                {t.judgeUsage.totalCost !== null ? ` · ${fmtUsd(t.judgeUsage.totalCost)}` : ""}
                              </span>
                            )}
                          </span>
                        )}
                        {t.judgeStatus === "FAILED" && <span className="text-[var(--error)]">{t.judgeError}</span>}
                        {t.judgeStatus === "NONE" && (
                          <span className="text-[var(--text-muted)]">Ready to judge ({doneCount} completed replies)</span>
                        )}
                      </div>
                      {session.judgeModelId && !running && doneCount >= 2 && (
                        <Button
                          size="sm"
                          variant="outline"
                          disabled={judgingTurnId === t.id || session.archived}
                          onClick={() => void judgeTurn(t.id)}
                        >
                          <Scale className="h-3.5 w-3.5" />
                          {judgingTurnId === t.id ? "Judging…" : t.judgeStatus === "NONE" ? "Judge answers" : "Judge again"}
                        </Button>
                      )}
                    </div>
                  );
                })}
              </CardContent>
            </Card>
          )}

          {/* Bottom prompt composer */}
          <Card>
            <CardContent className="space-y-3 pt-4">
              {session.archived && (
                <Alert tone="warn">
                  This comparison is archived. Restore it in Settings to ask questions or modify answers.
                </Alert>
              )}
              <Textarea
                rows={2}
                value={question}
                placeholder="Ask all models a question… (Enter to send, Shift+Enter for a new line)"
                disabled={session.archived}
                onChange={(e) => setQuestion(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === "Enter" && !e.shiftKey) {
                    e.preventDefault();
                    void ask();
                  }
                }}
              />
              <div className="flex flex-wrap items-center justify-between gap-3">
                <label className="flex cursor-pointer items-center gap-2 text-[12.5px] text-[var(--text-muted)] select-none">
                  <input
                    type="checkbox"
                    className="h-3.5 w-3.5 rounded border-[var(--border-strong)] accent-[var(--accent)]"
                    checked={autoJudge}
                    disabled={!session.judgeModelId || session.archived}
                    onChange={(e) => setAutoJudge(e.target.checked)}
                  />
                  <span>
                    {session.judgeModelId
                      ? "Judge every question automatically"
                      : "Pick a judge model in Settings to auto-grade"}
                  </span>
                </label>
                <div className="flex items-center gap-2">
                  {sending && (
                    <Button variant="outline" onClick={cancelAsk}>
                      <Square className="h-3.5 w-3.5" />
                      Stop
                    </Button>
                  )}
                  <Button disabled={sending || !question.trim() || session.archived} onClick={() => void ask()}>
                    <Send className="h-3.5 w-3.5" />
                    {sending ? "Streaming…" : `Ask ${models.length} models`}
                  </Button>
                </div>
              </div>
            </CardContent>
          </Card>
        </div>
      )}

      {tab === "scores" && <Scoreboard sessionId={id} tick={statsTick} />}

      {tab === "golden" && (
        <Card>
          <CardContent className="pt-5">
            <Golden
              sessionId={id}
              allTeam={allTeam}
              onChanged={() => {
                d.reload();
                onChanged();
                setStatsTick((x) => x + 1);
              }}
            />
          </CardContent>
        </Card>
      )}

      {tab === "settings" && (
        <Card>
          <CardContent className="pt-5">
            <SessionSettings
              detail={d.data}
              allModels={allModels}
              onSaved={() => {
                d.reload();
                onChanged();
              }}
            />
          </CardContent>
        </Card>
      )}
    </div>
  );
}

function usageLine(u: CompareUsage | null) {
  if (!u) return "—";
  return `${fmtNum(u.inputTokens)} in / ${fmtNum(u.outputTokens)} out`;
}

// ------------------------------------------------------------------ Stats Strip & Scoreboard

function StatsStrip({ sessionId, tick }: { sessionId: number; tick: number }) {
  const s = useLoad(() => get<CompareStats>("/api/compare-chats/stats", { sessionId }), [sessionId, tick]);
  if (!s.data || s.data.models.length === 0) return null;
  return (
    <div className="grid gap-2 border-t border-[var(--border)] pt-3 sm:grid-cols-2 lg:grid-cols-3">
      {s.data.models.map((m) => (
        <div
          key={m.modelId}
          title={m.modelIdentifier}
          className="flex flex-col gap-0.5 rounded-[6px] border border-[var(--border)] bg-[var(--panel-subtle)] px-3 py-2 text-[12px]"
        >
          <div className="flex items-center justify-between gap-2">
            <div className="flex min-w-0 items-center gap-1.5 font-medium text-[var(--text)]">
              <ProviderDot providerCode={m.providerCode} identifier={m.modelIdentifier} displayName={m.displayName} />
              <span className="truncate">{m.displayName}</span>
            </div>
            <span className="font-mono text-[11px] tabular-nums text-[var(--text-muted)]">
              {m.avgJudgeScore !== null ? `${m.avgJudgeScore.toFixed(1)}/5` : "unjudged"}
            </span>
          </div>
          <div className="flex flex-wrap items-center gap-2 font-mono text-[11px] tabular-nums text-[var(--text-muted)]">
            <span className="inline-flex items-center gap-0.5">
              <Star className="h-3 w-3 text-[var(--accent)]" />
              {m.userBestPicks}
            </span>
            <span className="inline-flex items-center gap-0.5">
              <ThumbsUp className="h-3 w-3" />
              {m.thumbsUp}
            </span>
            <span>·</span>
            <span>{m.avgLatencyMs !== null ? `${fmtNum(Math.round(m.avgLatencyMs))} ms` : "—"}</span>
            <span>·</span>
            <span>{fmtNum(m.totalTokens)} tok</span>
            <span>·</span>
            <span className="text-[var(--text)]">{fmtUsd(m.cost)}</span>
          </div>
        </div>
      ))}
    </div>
  );
}

function Scoreboard({ sessionId, tick }: { sessionId: number | null; tick?: number }) {
  const s = useLoad(
    () => get<CompareStats>("/api/compare-chats/stats", { sessionId: sessionId ?? undefined }),
    [sessionId, tick]
  );

  if (s.loading && !s.data) {
    return (
      <div className="space-y-4">
        <StatGridSkeleton count={5} />
        <TableSkeleton rows={4} cols={8} />
      </div>
    );
  }
  if (s.error) return <ErrorBox error={s.error} />;
  if (!s.data) return null;
  const st = s.data;

  return (
    <div className="space-y-5">
      <div>
        <SectionLabel>Scoreboard</SectionLabel>
        <h3 className="mt-0.5 font-serif text-[19px] font-semibold tracking-tight text-[var(--text)]">
          {sessionId ? "Scoreboard for this comparison" : "Scoreboard across all comparisons"}
        </h3>
      </div>

      {/* KPI Cards */}
      <div className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-6">
        {!sessionId && (
          <Card className="p-3.5">
            <SectionLabel>Comparisons</SectionLabel>
            <div className="mt-1 font-mono text-[20px] font-semibold tabular-nums text-[var(--text)]">
              {fmtNum(st.sessions)}
            </div>
          </Card>
        )}
        <Card className="p-3.5">
          <SectionLabel>Questions asked</SectionLabel>
          <div className="mt-1 font-mono text-[20px] font-semibold tabular-nums text-[var(--text)]">
            {fmtNum(st.turns)}
          </div>
        </Card>
        <Card className="p-3.5">
          <SectionLabel>Judged</SectionLabel>
          <div className="mt-1 font-mono text-[20px] font-semibold tabular-nums text-[var(--text)]">
            {fmtNum(st.judgedTurns)}
          </div>
        </Card>
        <Card className="p-3.5">
          <SectionLabel>Golden answers</SectionLabel>
          <div className="mt-1 font-mono text-[20px] font-semibold tabular-nums text-[var(--text)]">
            {fmtNum(st.goldenTurns)}
          </div>
        </Card>
        <Card className="p-3.5" title="How often the judge picked the same best answer as you.">
          <SectionLabel>Judge agreement</SectionLabel>
          <div className="mt-1 font-mono text-[20px] font-semibold tabular-nums text-[var(--text)]">
            {st.judgeUserAgreement === null ? "—" : `${Math.round(st.judgeUserAgreement * 100)}%`}
          </div>
          <div className="mt-0.5 text-[11px] text-[var(--text-muted)]">{st.agreementTurns} compared</div>
        </Card>
        <Card className="p-3.5">
          <SectionLabel>Judge spend</SectionLabel>
          <div className="mt-1 font-mono text-[20px] font-semibold tabular-nums text-[var(--text)]">
            {fmtUsd(st.judgeCost)}
          </div>
          <div className="mt-0.5 font-mono text-[11px] tabular-nums text-[var(--text-muted)]">
            {fmtNum(st.judgeCalls)} calls · {fmtNum(st.judgeTokens)} tok
          </div>
        </Card>
      </div>

      {/* Lazy Recharts charts */}
      {st.models.length > 0 && (
        <Suspense
          fallback={
            <div className="grid gap-4 lg:grid-cols-2">
              <Skeleton className="h-72 w-full" />
              <Skeleton className="h-72 w-full" />
            </div>
          }
        >
          <CompareCharts models={st.models} />
        </Suspense>
      )}

      {/* Table */}
      <Card>
        <CardHeader className="flex-row items-center justify-between gap-2 space-y-0">
          <div>
            <SectionLabel>Model breakdown</SectionLabel>
            <CardTitle>Leaderboard</CardTitle>
          </div>
          {st.selfJudged && (
            <UiBadge tone="warning" title="At least one contestant model also acted as the LLM judge on its own answers.">
              <AlertTriangle className="h-3 w-3" />
              Self-judged
            </UiBadge>
          )}
        </CardHeader>
        <CardContent className="p-0">
          {st.models.length === 0 ? (
            <div className="p-4">
              <Empty>No answers yet.</Empty>
            </div>
          ) : (
            <Table>
              <TableHeader>
                <TableRow className="hover:bg-transparent">
                  <TableHead className="w-10">#</TableHead>
                  <TableHead>Model</TableHead>
                  <TableHead className="text-right">Best picks</TableHead>
                  <TableHead className="text-right">Avg judge</TableHead>
                  <TableHead className="text-right">Judge wins</TableHead>
                  <TableHead className="text-right">Votes</TableHead>
                  <TableHead className="text-right">Answered</TableHead>
                  <TableHead className="text-right">Failed</TableHead>
                  <TableHead className="text-right">Avg latency</TableHead>
                  <TableHead className="text-right">Tokens (in / out)</TableHead>
                  <TableHead className="text-right">Est. cost</TableHead>
                  <TableHead className="text-right">Avg length</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {st.models.map((m, i) => (
                  <TableRow key={m.modelId}>
                    <TableCell className="font-mono text-[12px] text-[var(--text-muted)]">{i + 1}</TableCell>
                    <TableCell>
                      <div className="flex flex-wrap items-center gap-1.5">
                        <ProviderBadge providerCode={m.providerCode} />
                        <span className="font-medium text-[var(--text)]">{m.displayName}</span>
                        {m.selfJudged && (
                          <UiBadge tone="warning" title="This model judged at least one turn where it also answered">
                            <AlertTriangle className="h-3 w-3" />
                            Self-judged
                          </UiBadge>
                        )}
                      </div>
                      <div className="mt-0.5 font-mono text-[11px] text-[var(--text-muted)]">
                        {m.modelIdentifier}
                      </div>
                    </TableCell>
                    <TableCell className="text-right font-mono text-[12px] font-medium tabular-nums text-[var(--accent)]">
                      {m.userBestPicks}
                    </TableCell>
                    <TableCell className="text-right font-mono text-[12px] tabular-nums">
                      <div>{m.avgJudgeScore !== null ? `${m.avgJudgeScore.toFixed(2)}/5` : "—"}</div>
                      <div className="text-[11px] text-[var(--text-muted)]">{m.judged} judged</div>
                    </TableCell>
                    <TableCell className="text-right font-mono text-[12px] tabular-nums">{m.judgeWins}</TableCell>
                    <TableCell className="text-right font-mono text-[12px] tabular-nums">
                      <span className="text-[var(--success)]">+{m.thumbsUp}</span>
                      <span className="mx-1 text-[var(--text-muted)]">/</span>
                      <span className="text-[var(--error)]">-{m.thumbsDown}</span>
                    </TableCell>
                    <TableCell className="text-right font-mono text-[12px] tabular-nums">{m.answers}</TableCell>
                    <TableCell
                      className={cn(
                        "text-right font-mono text-[12px] tabular-nums",
                        m.failed ? "font-semibold text-[var(--error)]" : "text-[var(--text-muted)]"
                      )}
                    >
                      {m.failed}
                    </TableCell>
                    <TableCell className="text-right font-mono text-[12px] tabular-nums">
                      {m.avgLatencyMs !== null ? `${fmtNum(Math.round(m.avgLatencyMs))} ms` : "—"}
                    </TableCell>
                    <TableCell className="text-right font-mono text-[12px] tabular-nums">
                      {fmtNum(m.inputTokens)} / {fmtNum(m.outputTokens)}
                    </TableCell>
                    <TableCell className="text-right font-mono text-[12px] tabular-nums">{fmtUsd(m.cost)}</TableCell>
                    <TableCell className="text-right font-mono text-[12px] tabular-nums">
                      {m.avgAnswerChars !== null ? `${fmtNum(Math.round(m.avgAnswerChars))} chars` : "—"}
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          )}
        </CardContent>
      </Card>

      <Alert tone="info">
        <div className="space-y-1">
          <div className="font-semibold text-[var(--text)]">How answers are graded and curated</div>
          <ul className="list-disc space-y-0.5 pl-4 text-[12.5px]">
            <li>
              <span className="font-medium text-[var(--text)]">LLM judge (reference-free):</span> compares anonymised
              answers A, B, C and scores 1–5 for correctness, helpfulness, and clarity.
            </li>
            <li>
              <span className="font-medium text-[var(--text)]">Editable responses &amp; My Answer window:</span> edit any
              model answer inline, mark your preferred answer as golden, or author your own reference answer.
            </li>
            <li>
              <span className="font-medium text-[var(--text)]">Export to LLM Evals:</span> turn curated golden Q&amp;A
              pairs into an automated regression suite.
            </li>
          </ul>
        </div>
      </Alert>
    </div>
  );
}

// ------------------------------------------------------------------ Golden Set (prefer, edit, or add manually)

function Golden({ sessionId, allTeam, onChanged }: { sessionId: number; allTeam: boolean; onChanged: () => void }) {
  const { has } = useAuth();
  const toast = useToast();
  const nav = useNavigate();
  const [scope, setScope] = useState<"session" | "all">("session");
  const g = useLoad(
    () =>
      get<GoldenItem[]>("/api/compare-chats/golden", {
        sessionId: scope === "session" ? sessionId : undefined,
        allTeam,
      }),
    [sessionId, scope, allTeam]
  );
  const [name, setName] = useState("");
  const [err, setErr] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  const [addingManual, setAddingManual] = useState(false);
  const [manualQ, setManualQ] = useState("");
  const [manualA, setManualA] = useState("");
  const [manualBusy, setManualBusy] = useState(false);

  const [editTurnId, setEditTurnId] = useState<number | null>(null);
  const [editDraft, setEditDraft] = useState("");
  const [editBusy, setEditBusy] = useState(false);

  const items = g.data ?? [];
  const jsonl = () =>
    items
      .map((x) =>
        JSON.stringify({
          question: x.question,
          earlier_questions: x.earlierQuestions,
          reference_answer: x.referenceAnswer,
          reference_model: x.bestModelName,
          golden_source: x.goldenSource,
          source: `compare-chat ${x.sessionId}/turn ${x.turnId}`,
        })
      )
      .join("\n");

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <SectionLabel>Curated references</SectionLabel>
          <h3 className="mt-0.5 font-serif text-[18px] font-semibold tracking-tight text-[var(--text)]">
            Golden set
          </h3>
        </div>
        <div className="flex flex-wrap items-center gap-3">
          <Button size="sm" variant={addingManual ? "outline" : "default"} onClick={() => setAddingManual((v) => !v)}>
            {addingManual ? <X className="h-3.5 w-3.5" /> : <Plus className="h-3.5 w-3.5" />}
            {addingManual ? "Close manual form" : "Add manual golden Q&A"}
          </Button>
          <div className="flex items-center gap-3 text-[12.5px] text-[var(--text-muted)]">
            <label className="flex cursor-pointer items-center gap-1.5 select-none">
              <input
                type="radio"
                className="accent-[var(--accent)]"
                checked={scope === "session"}
                onChange={() => setScope("session")}
              />
              <span>This comparison</span>
            </label>
            <label className="flex cursor-pointer items-center gap-1.5 select-none">
              <input
                type="radio"
                className="accent-[var(--accent)]"
                checked={scope === "all"}
                onChange={() => setScope("all")}
              />
              <span>All comparisons</span>
            </label>
          </div>
        </div>
      </div>

      <p className="text-[12.5px] text-[var(--text-muted)]">
        Includes model answers marked as golden, edited model responses, answers authored in the{" "}
        <span className="font-medium text-[var(--text)]">My Answer</span> window, and manual Q&amp;A pairs.
      </p>

      {addingManual && (
        <div className="space-y-3 rounded-[8px] border border-[var(--accent-border)] bg-[var(--panel-subtle)] p-4">
          <SectionLabel>Manual golden pair</SectionLabel>
          <div>
            <Label htmlFor="manual-q">Question</Label>
            <Textarea
              id="manual-q"
              rows={2}
              value={manualQ}
              onChange={(e) => setManualQ(e.target.value)}
              placeholder="Enter the test question or prompt…"
            />
          </div>
          <div>
            <Label htmlFor="manual-a">Preferred / Reference answer</Label>
            <Textarea
              id="manual-a"
              rows={4}
              value={manualA}
              onChange={(e) => setManualA(e.target.value)}
              placeholder="Enter the ideal expected response…"
            />
          </div>
          <div className="flex items-center gap-2">
            <Button
              size="sm"
              disabled={manualBusy || !manualQ.trim() || !manualA.trim()}
              onClick={async () => {
                setManualBusy(true);
                setErr(null);
                try {
                  await post(`/api/compare-chats/${sessionId}/golden/manual`, {
                    question: manualQ,
                    referenceAnswer: manualA,
                  });
                  setManualQ("");
                  setManualA("");
                  setAddingManual(false);
                  toast.success("Manual Q&A added to golden set");
                  g.reload();
                  onChanged();
                } catch (e) {
                  setErr(e);
                } finally {
                  setManualBusy(false);
                }
              }}
            >
              {manualBusy ? "Adding…" : "Add to golden set"}
            </Button>
            <Button size="sm" variant="outline" onClick={() => setAddingManual(false)}>
              Cancel
            </Button>
          </div>
        </div>
      )}

      <ErrorBox error={g.error || err} />
      {g.loading && <Spinner />}
      {!g.loading && items.length === 0 && (
        <Empty>
          No golden answers yet. Mark a model reply as golden, write your own answer in &ldquo;My Answer&rdquo;, or add a
          manual golden Q&amp;A above.
        </Empty>
      )}

      {items.length > 0 && (
        <div className="space-y-4">
          <div className="flex flex-wrap items-center gap-2 rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] p-3">
            <Button
              size="sm"
              variant="outline"
              onClick={() =>
                download(
                  `golden-set-${scope === "session" ? sessionId : "all"}.jsonl`,
                  jsonl(),
                  "application/x-ndjson"
                )
              }
            >
              <Download className="h-3.5 w-3.5" />
              Download JSONL ({items.length})
            </Button>

            {has("ADMIN", "PROMPT_CREATOR", "PROMPT_WRITER") && (
              <div className="flex flex-1 flex-wrap items-center justify-end gap-2">
                <Input
                  className="h-8 max-w-xs"
                  placeholder="Eval suite name (optional)"
                  value={name}
                  onChange={(e) => setName(e.target.value)}
                />
                <Button
                  size="sm"
                  disabled={busy}
                  onClick={async () => {
                    setBusy(true);
                    setErr(null);
                    try {
                      const s = await post<EvalSuiteDetail>("/api/compare-chats/golden/eval-suite", {
                        name: name || undefined,
                        sessionId: scope === "session" ? sessionId : undefined,
                        allTeam,
                      });
                      toast.success("Exported to LLM Evals");
                      nav(`/evals/${s.suite.id}`);
                    } catch (e) {
                      setErr(e);
                    } finally {
                      setBusy(false);
                    }
                  }}
                >
                  <FlaskConical className="h-3.5 w-3.5" />
                  {busy ? "Exporting…" : "Export to LLM Evals"}
                </Button>
              </div>
            )}
          </div>

          <p className="text-[12px] text-[var(--text-muted)]">
            Export creates an eval suite on &ldquo;Compare chat golden set&rdquo; (variable{" "}
            <code className="rounded bg-[var(--panel-subtle)] px-1 font-mono text-[11px] text-[var(--accent)]">
              {"{{question}}"}
            </code>
            ), up to the 50 newest entries. Exports include only your own compare sessions.
          </p>

          <Table>
            <TableHeader>
              <TableRow className="hover:bg-transparent">
                <TableHead className="w-1/4">Question</TableHead>
                <TableHead>Preferred / Reference answer</TableHead>
                <TableHead className="w-48">Source</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {items.map((x) => {
                const isEditing = editTurnId === x.turnId;
                return (
                  <TableRow key={x.turnId}>
                    <TableCell className="align-top text-[13px] text-[var(--text)]">
                      {x.earlierQuestions.length > 0 && (
                        <div className="mb-1 text-[11px] text-[var(--text-muted)]">
                          after {x.earlierQuestions.length} earlier question(s)
                        </div>
                      )}
                      {x.question}
                    </TableCell>
                    <TableCell className="align-top">
                      {isEditing ? (
                        <div className="space-y-2">
                          <Textarea rows={4} value={editDraft} onChange={(e) => setEditDraft(e.target.value)} />
                          <div className="flex items-center gap-2">
                            <Button
                              size="sm"
                              disabled={editBusy || !editDraft.trim()}
                              onClick={async () => {
                                setEditBusy(true);
                                setErr(null);
                                try {
                                  await put(`/api/compare-chats/turns/${x.turnId}/golden`, {
                                    goldenAnswer: editDraft,
                                    bestModelId: x.bestModelId,
                                  });
                                  setEditTurnId(null);
                                  toast.success("Golden reference saved");
                                  g.reload();
                                  onChanged();
                                } catch (e) {
                                  setErr(e);
                                } finally {
                                  setEditBusy(false);
                                }
                              }}
                            >
                              {editBusy ? "Saving…" : "Save"}
                            </Button>
                            <Button size="sm" variant="outline" onClick={() => setEditTurnId(null)}>
                              Cancel
                            </Button>
                          </div>
                        </div>
                      ) : (
                        <div className="space-y-2">
                          <div className="text-[13px] leading-relaxed text-[var(--text)]">
                            <Markdown text={x.referenceAnswer} />
                          </div>
                          <div className="flex items-center gap-2">
                            <Button
                              size="sm"
                              variant="outline"
                              onClick={() => {
                                setEditTurnId(x.turnId);
                                setEditDraft(x.referenceAnswer);
                              }}
                            >
                              <Pencil className="h-3 w-3" />
                              Edit
                            </Button>
                            <Button
                              size="sm"
                              variant="destructive"
                              onClick={async () => {
                                setErr(null);
                                try {
                                  await put(`/api/compare-chats/turns/${x.turnId}/best`, { modelId: null });
                                  toast.success("Removed from golden set");
                                  g.reload();
                                  onChanged();
                                } catch (e) {
                                  setErr(e);
                                }
                              }}
                            >
                              <Trash2 className="h-3 w-3" />
                              Remove
                            </Button>
                          </div>
                        </div>
                      )}
                    </TableCell>
                    <TableCell className="align-top text-[12px]">
                      <div className="mb-1">
                        <Badge
                          value={x.goldenSource}
                          tone={x.goldenSource === "MANUAL" ? "demo" : x.goldenSource === "EDITED" ? "warn" : "ok"}
                        />
                      </div>
                      <div className="font-medium text-[var(--text)]">{x.bestModelName}</div>
                      {x.judgeScore !== null && (
                        <div className="font-mono text-[11px] text-[var(--text-muted)]">judge {x.judgeScore}/5</div>
                      )}
                      <div className="text-[var(--text-muted)]">{x.sessionTitle}</div>
                      <div className="text-[11px] text-[var(--text-muted)]">{fmtDate(x.createdAt)}</div>
                    </TableCell>
                  </TableRow>
                );
              })}
            </TableBody>
          </Table>
        </div>
      )}
    </div>
  );
}

// ------------------------------------------------------------------ Session Settings

function SessionSettings({
  detail,
  allModels,
  onSaved,
}: {
  detail: CompareSessionDetail;
  allModels: Model[];
  onSaved: () => void;
}) {
  const toast = useToast();
  const s = detail.session;
  const promptsLoad = useLoad(() => get<Page<Prompt>>("/api/prompts", { size: 100 }), []);
  const executablePrompts = (promptsLoad.data?.items ?? []).filter((p) => p.canExecute);
  const [title, setTitle] = useState(s.title);
  const [promptId, setPromptId] = useState<number | "">(s.promptId ?? "");
  const [system, setSystem] = useState(s.systemPrompt);
  const [picked, setPicked] = useState<number[]>(s.modelIds);
  const [judge, setJudge] = useState<number | "">(s.judgeModelId ?? "");
  const [err, setErr] = useState<unknown>(null);
  const [saved, setSaved] = useState(false);
  const usable = allModels.filter((m) => m.usable);

  const save = async (extra: Record<string, unknown> = {}) => {
    setErr(null);
    setSaved(false);
    try {
      await patch(`/api/compare-chats/${s.id}`, {
        title,
        systemPrompt: system,
        modelIds: picked,
        judgeModelId: judge === "" ? undefined : judge,
        clearJudge: judge === "",
        promptId: promptId === "" ? undefined : promptId,
        clearPrompt: promptId === "",
        ...extra,
      });
      setSaved(true);
      toast.success(
        "archived" in extra
          ? extra.archived
            ? "Comparison archived"
            : "Comparison restored"
          : "Comparison settings saved"
      );
      onSaved();
    } catch (e) {
      setErr(e);
    }
  };

  return (
    <div className="space-y-4">
      <div>
        <SectionLabel>Configuration</SectionLabel>
        <h3 className="mt-0.5 font-serif text-[18px] font-semibold tracking-tight text-[var(--text)]">
          Session settings
        </h3>
      </div>

      <div>
        <Label htmlFor="cmp-set-title">Title</Label>
        <Input id="cmp-set-title" value={title} onChange={(e) => setTitle(e.target.value)} disabled={s.archived} />
      </div>

      <div className="space-y-1.5">
        <SectionLabel>Models (2 to 6)</SectionLabel>
        <p className="text-[12px] text-[var(--text-muted)]">
          A model added later has no answers to earlier questions, so it only sees those prompts going forward.
        </p>
        <ModelPicker models={allModels} selected={picked} onChange={setPicked} max={6} />
      </div>

      <div>
        <Label htmlFor="cmp-set-judge">Judge model</Label>
        <NativeSelect
          id="cmp-set-judge"
          disabled={s.archived}
          value={judge}
          onChange={(e) => setJudge(e.target.value ? Number(e.target.value) : "")}
        >
          <option value="">No judge</option>
          {usable.map((m) => (
            <option key={m.id} value={m.id}>
              {m.displayName} ({m.providerCode})
            </option>
          ))}
        </NativeSelect>
      </div>

      <div>
        <Label htmlFor="cmp-set-prompt">Linked prompt (optional)</Label>
        <NativeSelect
          id="cmp-set-prompt"
          disabled={s.archived}
          value={promptId}
          onChange={(e) => {
            const pid = e.target.value ? Number(e.target.value) : "";
            setPromptId(pid);
            if (pid !== "") {
              const chosen = executablePrompts.find((p) => p.id === pid);
              if (chosen?.currentVersion && !system.trim()) {
                setSystem(chosen.currentVersion.systemInstructions);
              }
            }
          }}
        >
          <option value="">— No linked prompt —</option>
          {executablePrompts.map((p) => (
            <option key={p.id} value={p.id}>
              {p.name} (v{p.currentVersion?.versionNumber}, {p.status.toLowerCase()})
            </option>
          ))}
        </NativeSelect>
      </div>

      <div>
        <Label htmlFor="cmp-set-system">System prompt</Label>
        <Textarea
          id="cmp-set-system"
          rows={3}
          disabled={s.archived}
          value={system}
          onChange={(e) => setSystem(e.target.value)}
        />
      </div>

      <ErrorBox error={err} />
      {saved && <Alert tone="success">Settings saved.</Alert>}

      <div className="flex flex-wrap items-center gap-2">
        <Button disabled={picked.length < 2 || s.archived} onClick={() => save()}>
          Save changes
        </Button>
        <Button variant="outline" onClick={() => save({ archived: !s.archived })}>
          {s.archived ? (
            <>
              <ArchiveRestore className="h-3.5 w-3.5" />
              Restore comparison
            </>
          ) : (
            <>
              <Archive className="h-3.5 w-3.5" />
              Archive comparison
            </>
          )}
        </Button>
      </div>
    </div>
  );
}
