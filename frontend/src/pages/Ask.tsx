import { useEffect, useMemo, useRef, useState } from "react";
import { Link } from "react-router-dom";
import {
  AlertCircle,
  AlertTriangle,
  Check,
  Columns3,
  MessageSquarePlus,
  Plus,
  Send,
  ShieldAlert,
  ShieldCheck,
  Sparkles,
  Square,
  Trash2,
  Undo2,
  Wallet,
  X,
} from "lucide-react";
import { del, get, post, put, streamSse } from "../api";
import AnswerView from "../components/AnswerView";
import DetailModePicker from "../components/DetailModePicker";
import Markdown from "../components/Markdown";
import { Alert } from "../components/ui/alert";
import { Badge, ProviderBadge } from "../components/ui/badge";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "../components/ui/card";
import { Input, Label, Textarea } from "../components/ui/input";
import { NativeSelect } from "../components/ui/select";
import { Skeleton } from "../components/ui/skeleton";
import { useToast } from "../components/ui/toast";
import {
  tryParseJsonOutput,
  validateAskInputs,
  variableHelp,
  variableLabel,
  variableType,
} from "../lib/ask";
import { cn, providerLabel } from "../lib/utils";
import type {
  AskConversation,
  AskMessage,
  AskSpend,
  ConsumerPrompt,
  FinanceConsent,
  FinanceField,
  MemoryEvent,
  Model,
  PromptVariable,
  ResponseDetail,
} from "../types";
import { Empty, ErrorBox, Spinner, fmtDate, fmtNum, fmtUsd, useLoad } from "../ui";

/** Consumer Ask never pre-populates Playground dummy fixtures (e.g. "Priya Nair", "Rahul Verma"); only saved profile facts & user identity pre-fill. */
function initialValuesFor(vars: PromptVariable[], prefill: Record<string, string>): Record<string, string> {
  const out: Record<string, string> = {};
  for (const v of vars) {
    out[v.name] = prefill[v.name] ?? "";
  }
  return out;
}

function formatDuration(ms: number | null | undefined): string {
  if (ms === null || ms === undefined) return "—";
  return ms >= 1000 ? `${(ms / 1000).toFixed(2)}s` : `${ms}ms`;
}

/** Groups consecutive ASSISTANT replies after a USER turn together so 2-3 compare replies render side by side. */
type ThreadBlock =
  | { kind: "USER"; message: AskMessage }
  | { kind: "ASSISTANT_GROUP"; messages: AskMessage[] };

function groupMessages(messages: AskMessage[]): ThreadBlock[] {
  const out: ThreadBlock[] = [];
  for (const m of messages) {
    if (m.role === "USER") {
      out.push({ kind: "USER", message: m });
    } else {
      const last = out[out.length - 1];
      if (last && last.kind === "ASSISTANT_GROUP") {
        last.messages.push(m);
      } else {
        out.push({ kind: "ASSISTANT_GROUP", messages: [m] });
      }
    }
  }
  return out;
}

function detectMissingCatalogueFields(text: string, catalogue: FinanceField[]): FinanceField[] {
  if (!text) return [];
  const lower = text.toLowerCase();
  if (!lower.includes("missing") && !lower.includes("add your") && !lower.includes("not saved") && !lower.includes("don't have")) {
    return [];
  }
  const matches: FinanceField[] = [];
  for (const f of catalogue) {
    if (lower.includes(f.label.toLowerCase()) || lower.includes(f.key.replace(/_/g, " "))) {
      matches.push(f);
    }
  }
  return matches.slice(0, 3);
}

export default function Ask() {
  const { success, error: toastError, info } = useToast();

  const prompts = useLoad(() => get<ConsumerPrompt[]>("/api/ask/prompts"), []);
  const models = useLoad(() => get<Model[]>("/api/models"), []);
  const fields = useLoad(() => get<FinanceField[]>("/api/finance/fields"), []);
  const consent = useLoad(() => get<FinanceConsent>("/api/finance/consent"), []);
  const conversations = useLoad(() => get<AskConversation[]>("/api/finance/conversations"), []);
  const spend = useLoad(() => get<AskSpend>("/api/ask/spend"), []);

  const [selectedPromptId, setSelectedPromptId] = useState<number | null>(null);
  const [values, setValues] = useState<Record<string, string>>({});
  const [prefilledKeys, setPrefilledKeys] = useState<Record<string, boolean>>({});
  const [touched, setTouched] = useState(false);

  const [selectedModelId, setSelectedModelId] = useState<number | null>(null);
  const [compareMode, setCompareMode] = useState(false);
  const [compareModelIds, setCompareModelIds] = useState<number[]>([]);
  const [detail, setDetail] = useState<ResponseDetail>("MEDIUM");

  const [activeConv, setActiveConv] = useState<AskConversation | null>(null);
  const [streamingMsgs, setStreamingMsgs] = useState<Record<string, AskMessage>>({});
  const [followUp, setFollowUp] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);

  const abortRef = useRef<AbortController | null>(null);
  const threadEndRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => () => abortRef.current?.abort(), []);

  const usableModels = useMemo(() => (models.data ?? []).filter((m) => m.usable), [models.data]);
  const providers = useMemo(() => [...new Set(usableModels.map((m) => m.providerCode))], [usableModels]);

  // Select Finance prompt (if present) or first approved task on mount
  useEffect(() => {
    if (!selectedPromptId && prompts.data && prompts.data.length > 0) {
      const preferred =
        prompts.data.find((p) => p.category?.toLowerCase() === "finance") ?? prompts.data[0];
      setSelectedPromptId(preferred.id);
    }
  }, [prompts.data, selectedPromptId]);

  // Select 1 default model on mount; initialise compare selection to up to 2 usable models
  useEffect(() => {
    if (usableModels.length > 0) {
      if (!selectedModelId || !usableModels.some((m) => m.id === selectedModelId)) {
        setSelectedModelId(usableModels[0].id);
      }
      if (compareModelIds.length === 0) {
        setCompareModelIds(usableModels.slice(0, Math.min(2, usableModels.length)).map((m) => m.id));
      }
    }
  }, [usableModels]); // eslint-disable-line react-hooks/exhaustive-deps

  const selectedPrompt = useMemo(
    () => (prompts.data ?? []).find((p) => p.id === selectedPromptId) ?? null,
    [prompts.data, selectedPromptId],
  );

  // Load prefill whenever composing a new chat for selectedPrompt
  useEffect(() => {
    if (!selectedPrompt || activeConv) return;
    let cancelled = false;
    get<Record<string, string>>("/api/finance/form-prefill", { promptId: selectedPrompt.id })
      .then((prefill) => {
        if (cancelled) return;
        const mark: Record<string, boolean> = {};
        for (const k of Object.keys(prefill)) {
          if (prefill[k]) mark[k] = true;
        }
        setPrefilledKeys(mark);
        setValues(initialValuesFor(selectedPrompt.variables, prefill));
        setTouched(false);
      })
      .catch(() => {
        if (cancelled) return;
        setPrefilledKeys({});
        setValues(initialValuesFor(selectedPrompt.variables, {}));
      });
    return () => {
      cancelled = true;
    };
  }, [selectedPrompt?.id, activeConv]); // eslint-disable-line react-hooks/exhaustive-deps

  const clientErrors = useMemo(
    () => (selectedPrompt ? validateAskInputs(selectedPrompt.variables, values) : {}),
    [selectedPrompt, values],
  );

  function startNewChat(nextPromptId?: number) {
    abortRef.current?.abort();
    setBusy(false);
    setStreamingMsgs({});
    setActiveConv(null);
    setError(null);
    setTouched(false);
    if (nextPromptId !== undefined) setSelectedPromptId(nextPromptId);
  }

  async function openConversation(convId: number) {
    abortRef.current?.abort();
    setBusy(false);
    setStreamingMsgs({});
    setError(null);
    try {
      const conv = await get<AskConversation>(`/api/finance/conversations/${convId}`);
      setActiveConv(conv);
      if (conv.promptId) setSelectedPromptId(conv.promptId);
      if (conv.modelId) setSelectedModelId(conv.modelId);
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function removeConversation(convId: number) {
    try {
      await del(`/api/finance/conversations/${convId}`);
      if (activeConv?.id === convId) startNewChat();
      await conversations.reload();
      success("Conversation deleted");
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function toggleConsent() {
    if (!consent.data) return;
    try {
      const next = await put<FinanceConsent>("/api/finance/consent", {
        rememberFacts: !consent.data.rememberFacts,
      });
      consent.setData(next);
      success(next.rememberFacts ? "Will remember finance details you share" : "Paused remembering details");
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function pollAsyncMemory(convId: number, messageId: number) {
    for (let i = 0; i < 10; i++) {
      await new Promise((r) => setTimeout(r, 250));
      try {
        const res = await get<{ message: AskMessage; extractionPending: boolean }>(
          `/api/finance/conversations/${convId}/messages/${messageId}`,
        );
        if (!res.extractionPending || res.message.memoryEvents.length > 0) {
          setActiveConv((prev) =>
            prev && prev.id === convId
              ? {
                  ...prev,
                  messages: prev.messages.map((m) => (m.id === messageId ? res.message : m)),
                }
              : prev,
          );
          if (!res.extractionPending) break;
        }
      } catch {
        break;
      }
    }
  }

  async function streamSingleOrCompare(convId: number, payload: { content?: string; replyToLast?: boolean }) {
    const chosenIds = compareMode
      ? compareModelIds
      : selectedModelId
        ? [selectedModelId]
        : [];
    if (chosenIds.length === 0) {
      toastError("Select at least one model");
      return;
    }

    abortRef.current?.abort();
    const ac = new AbortController();
    abortRef.current = ac;
    setBusy(true);
    setError(null);

    // Prepare temporary streaming bubbles keyed by modelId
    const nowIso = new Date().toISOString();
    const initialMap: Record<string, AskMessage> = {};
    for (const mid of chosenIds) {
      const m = usableModels.find((x) => x.id === mid);
      initialMap[String(mid)] = {
        id: -mid,
        conversationId: convId,
        role: "ASSISTANT",
        modelId: mid,
        modelDisplayName: m?.displayName ?? "Model",
        providerCode: m?.providerCode ?? null,
        modelIdentifier: m?.modelIdentifier ?? null,
        content: "",
        responseDetail: detail,
        citations: [],
        verification: null,
        memoryEvents: [],
        inputTokens: null,
        outputTokens: null,
        cost: null,
        latencyMs: null,
        demo: false,
        rawJson: null,
        createdAt: nowIso,
      };
    }
    setStreamingMsgs(initialMap);

    let pollTarget = null as { convId: number; msgId: number } | null;
    try {
      if (compareMode && chosenIds.length > 1) {
        await streamSse<any>(
          `/api/finance/conversations/${convId}/compare/stream`,
          { modelIds: chosenIds, ...payload, responseDetail: detail },
          {
            signal: ac.signal,
            onEvent: (ev) => {
              if (ev.type === "delta" && ev.modelId) {
                const key = String(ev.modelId);
                setStreamingMsgs((prev) =>
                  prev[key] ? { ...prev, [key]: { ...prev[key], content: prev[key].content + (ev.delta ?? "") } } : prev,
                );
              } else if (ev.type === "model_done" && ev.message) {
                const msg = ev.message as AskMessage;
                setStreamingMsgs((prev) => {
                  const copy = { ...prev };
                  delete copy[String(ev.modelId)];
                  return copy;
                });
                setActiveConv((prev) =>
                  prev && prev.id === convId ? { ...prev, messages: [...prev.messages, msg] } : prev,
                );
              } else if (ev.type === "model_error" && ev.modelId) {
                setStreamingMsgs((prev) => {
                  const copy = { ...prev };
                  delete copy[String(ev.modelId)];
                  return copy;
                });
                toastError(ev.message ?? "Model error");
              } else if (ev.type === "all_done") {
                if (ev.extractionPending && ev.primaryMessageId) {
                  pollTarget = { convId, msgId: ev.primaryMessageId };
                }
                if (ev.spend) spend.setData(ev.spend);
              } else if (ev.type === "error") {
                setError(new Error(ev.message ?? "Streaming failed"));
              }
            },
          },
        );
      } else {
        const modelId = chosenIds[0];
        await streamSse<any>(
          `/api/finance/conversations/${convId}/messages/stream`,
          { modelId, ...payload, responseDetail: detail },
          {
            signal: ac.signal,
            onEvent: (ev) => {
              if (ev.type === "delta" && ev.modelId) {
                const key = String(ev.modelId);
                setStreamingMsgs((prev) =>
                  prev[key] ? { ...prev, [key]: { ...prev[key], content: prev[key].content + (ev.delta ?? "") } } : prev,
                );
              } else if (ev.type === "done" && ev.message) {
                const msg = ev.message as AskMessage;
                setStreamingMsgs({});
                setActiveConv((prev) =>
                  prev && prev.id === convId ? { ...prev, messages: [...prev.messages, msg] } : prev,
                );
                if (ev.extractionPending) {
                  pollTarget = { convId, msgId: msg.id };
                }
                if (ev.spend) spend.setData(ev.spend);
              } else if (ev.type === "error") {
                setError(new Error(ev.message ?? "Streaming failed"));
              }
            },
          },
        );
      }
      await conversations.reload();
      await spend.reload();
      if (pollTarget) {
        pollAsyncMemory(pollTarget.convId, pollTarget.msgId);
      }
    } catch (e) {
      if ((e as Error)?.name === "AbortError") {
        info("Stopped response");
      } else {
        setError(e);
        toastError((e as Error).message || "Could not get answer");
      }
    } finally {
      setStreamingMsgs({});
      setBusy(false);
      if (abortRef.current === ac) abortRef.current = null;
      setTimeout(() => threadEndRef.current?.scrollIntoView({ behavior: "smooth", block: "end" }), 80);
    }
  }

  async function handleStartSubmit() {
    if (!selectedPrompt) return;
    setTouched(true);
    const errs = validateAskInputs(selectedPrompt.variables, values);
    if (Object.keys(errs).length > 0) {
      toastError("Please fix the highlighted form fields");
      return;
    }
    const modelId = compareMode ? compareModelIds[0] ?? selectedModelId : selectedModelId;
    if (!modelId) {
      toastError("Select a model");
      return;
    }

    setBusy(true);
    setError(null);
    try {
      const startRes = await post<{ conversation: AskConversation; savedFormEvents: MemoryEvent[] }>(
        "/api/finance/conversations",
        {
          promptId: selectedPrompt.id,
          modelId,
          values,
          responseDetail: detail,
        },
      );
      if (startRes.savedFormEvents.length > 0) {
        success(`Saved ${startRes.savedFormEvents.length} detail${startRes.savedFormEvents.length > 1 ? "s" : ""} to profile`);
      }
      setActiveConv(startRes.conversation);
      await streamSingleOrCompare(startRes.conversation.id, { replyToLast: true });
    } catch (e) {
      setBusy(false);
      setError(e);
      toastError((e as Error).message || "Failed to start conversation");
    }
  }

  async function handleSendFollowUp(textOverride?: string) {
    if (!activeConv || busy) return;
    const text = (textOverride ?? followUp).trim();
    if (!text) return;
    if (!textOverride) setFollowUp("");

    const tempUser: AskMessage = {
      id: -Date.now(),
      conversationId: activeConv.id,
      role: "USER",
      modelId: null,
      modelDisplayName: null,
      providerCode: null,
      modelIdentifier: null,
      content: text,
      responseDetail: detail,
      citations: [],
      verification: null,
      memoryEvents: [],
      inputTokens: null,
      outputTokens: null,
      cost: null,
      latencyMs: null,
      demo: false,
      rawJson: null,
      createdAt: new Date().toISOString(),
    };
    setActiveConv((prev) => (prev ? { ...prev, messages: [...prev.messages, tempUser] } : prev));
    await streamSingleOrCompare(activeConv.id, { content: text });
  }

  async function handleUndoMemory(convId: number, factId: number) {
    try {
      await post(`/api/finance/facts/${factId}/undo`, {});
      const fresh = await get<AskConversation>(`/api/finance/conversations/${convId}`);
      setActiveConv(fresh);
      info("Reverted saved detail");
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function handleConfirmSuggestion(convId: number, messageId: number, ev: MemoryEvent) {
    if (!ev.fieldKey || !ev.rawValue) return;
    try {
      await post("/api/finance/facts/confirm-suggestion", {
        messageId,
        fieldKey: ev.fieldKey,
        rawValue: ev.rawValue,
        period: ev.period,
      });
      const fresh = await get<AskConversation>(`/api/finance/conversations/${convId}`);
      setActiveConv(fresh);
      success(`Saved ${ev.label}`);
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function handleConfirmVagueFact(convId: number, factId: number) {
    try {
      await post(`/api/finance/facts/${factId}/confirm`, {});
      const fresh = await get<AskConversation>(`/api/finance/conversations/${convId}`);
      setActiveConv(fresh);
      success("Confirmed and added to exact totals");
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function handleDismissSuggestion(convId: number, messageId: number, ev: MemoryEvent) {
    if (!ev.fieldKey) return;
    try {
      await post("/api/finance/facts/dismiss-suggestion", { messageId, fieldKey: ev.fieldKey });
      const fresh = await get<AskConversation>(`/api/finance/conversations/${convId}`);
      setActiveConv(fresh);
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  const toggleCompareModel = (id: number) => {
    setCompareModelIds((prev) => {
      if (prev.includes(id)) {
        return prev.length > 1 ? prev.filter((x) => x !== id) : prev;
      }
      if (prev.length >= 3) return prev;
      return [...prev, id];
    });
  };

  if (prompts.loading || models.loading) {
    return (
      <div className="space-y-4">
        <Skeleton className="h-20 w-full" />
        <Skeleton className="h-44 w-full" />
        <Skeleton className="h-64 w-full" />
      </div>
    );
  }

  const combinedMessages: AskMessage[] = [
    ...(activeConv?.messages ?? []),
    ...Object.values(streamingMsgs),
  ];
  const threadBlocks = groupMessages(combinedMessages);

  return (
    <div className="mx-auto max-w-6xl space-y-4">
      {/* Header + Consent */}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="flex items-center gap-2 text-[24px] font-semibold m-0">
            <Sparkles className="h-5 w-5 text-[var(--accent)]" />
            Ask
          </h1>
          <p className="mt-0.5 text-[13px] text-[var(--text-muted)]">
            Grounded answers built from your private finance profile across every task and chat.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-3">
          <label className="inline-flex items-center gap-2 rounded-[8px] border border-[var(--border)] bg-[var(--panel)] px-3 py-1.5 text-[12.5px] cursor-pointer select-none">
            <ShieldCheck className="h-3.5 w-3.5 text-[var(--accent)]" />
            <span>Remember finance details I share</span>
            <input
              type="checkbox"
              aria-label="Remember finance details I share"
              checked={consent.data?.rememberFacts ?? true}
              onChange={toggleConsent}
              className="h-3.5 w-3.5 accent-[var(--accent)]"
            />
          </label>
          <Link
            to="/profile"
            className="inline-flex items-center gap-1.5 rounded-[8px] border border-[var(--border)] bg-[var(--panel)] px-3 py-1.5 text-[12.5px] font-medium text-[var(--text)] hover:border-[var(--border-strong)] no-underline"
          >
            <Wallet className="h-3.5 w-3.5 text-[var(--accent)]" />
            My finance profile
          </Link>
        </div>
      </div>

      {/* Top Controls Bar: Task + Model / Compare + Detail Mode */}
      <Card>
        <CardContent className="py-3 space-y-3">
          <div className="grid grid-cols-1 gap-3 md:grid-cols-[1.2fr_1fr_auto] md:items-end">
            <div>
              <Label htmlFor="ask-task">Task</Label>
              <NativeSelect
                id="ask-task"
                aria-label="Task"
                disabled={busy}
                value={selectedPromptId ?? ""}
                onChange={(e) => {
                  const nextId = Number(e.target.value);
                  if (activeConv) startNewChat(nextId);
                  else setSelectedPromptId(nextId);
                }}
              >
                {(prompts.data ?? []).map((p) => (
                  <option key={p.id} value={p.id}>
                    {p.category ? `[${p.category}] ` : ""}{p.name}
                  </option>
                ))}
              </NativeSelect>
            </div>

            <div>
              <div className="flex items-center justify-between gap-2 mb-1">
                <Label htmlFor="ask-model" className="mb-0">Model</Label>
                <label className="inline-flex items-center gap-1.5 text-[11.5px] text-[var(--text-muted)] cursor-pointer select-none">
                  <input
                    type="checkbox"
                    checked={compareMode}
                    disabled={busy || usableModels.length < 2}
                    onChange={(e) => setCompareMode(e.target.checked)}
                    className="h-3.5 w-3.5 accent-[var(--accent)]"
                  />
                  <Columns3 className="h-3 w-3" />
                  <span>Compare 2–3 models</span>
                </label>
              </div>
              {!compareMode ? (
                <NativeSelect
                  id="ask-model"
                  aria-label="Model"
                  disabled={busy}
                  value={selectedModelId ?? ""}
                  onChange={(e) => setSelectedModelId(Number(e.target.value))}
                >
                  {providers.map((p) => (
                    <optgroup key={p} label={providerLabel(p)}>
                      {usableModels
                        .filter((m) => m.providerCode === p)
                        .map((m) => (
                          <option key={m.id} value={m.id}>
                            {m.displayName}
                          </option>
                        ))}
                    </optgroup>
                  ))}
                </NativeSelect>
              ) : (
                <div className="flex flex-wrap gap-1.5 rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)]/50 p-1.5">
                  {usableModels.map((m) => {
                    const checked = compareModelIds.includes(m.id);
                    const atMax = !checked && compareModelIds.length >= 3;
                    return (
                      <button
                        key={m.id}
                        type="button"
                        disabled={busy || atMax}
                        onClick={() => toggleCompareModel(m.id)}
                        className={cn(
                          "inline-flex items-center gap-1 rounded-[6px] border px-2 py-1 text-[11.5px] cursor-pointer transition-colors",
                          checked
                            ? "border-[var(--accent)] bg-[var(--accent-soft)] text-[var(--text)] font-medium"
                            : "border-[var(--border)] bg-[var(--panel)] text-[var(--text-muted)]",
                          atMax && "opacity-45 cursor-not-allowed",
                        )}
                      >
                        {checked && <Check className="h-3 w-3 text-[var(--accent)]" />}
                        <span>{m.displayName}</span>
                      </button>
                    );
                  })}
                </div>
              )}
            </div>

            <div className="min-w-[230px]">
              <DetailModePicker
                value={detail}
                onChange={setDetail}
                format={selectedPrompt?.outputFormat ?? "TEXT"}
                disabled={busy}
              />
            </div>
          </div>

          {spend.data && (
            <div className="flex flex-wrap items-center justify-between gap-2 border-t border-[var(--border)] pt-2 text-[12px] text-[var(--text-muted)]">
              <div className="flex items-center gap-2">
                <Wallet className="h-3.5 w-3.5 text-[var(--accent)]" />
                <span>
                  This month: <strong className="font-mono text-[var(--text)]">{fmtUsd(spend.data.spentUsd)}</strong>
                  {spend.data.budgetLimitUsd !== null && (
                    <> of <strong className="font-mono text-[var(--text)]">{fmtUsd(spend.data.budgetLimitUsd)}</strong> budget</>
                  )}
                </span>
                {spend.data.state === "WARNING" && <Badge tone="warning">Near limit</Badge>}
                {spend.data.state === "EXCEEDED" && <Badge tone="error">Over limit</Badge>}
              </div>
              <span className="font-mono tabular-nums">
                {fmtNum(spend.data.totalTokens)} tok {spend.data.countsDemoSpend ? "· demo mode" : ""}
              </span>
            </div>
          )}
        </CardContent>
      </Card>

      <ErrorBox error={prompts.error || models.error || conversations.error || error} />

      <div className="grid grid-cols-1 gap-4 lg:grid-cols-[260px_1fr] items-start">
        {/* Past Chats Sidebar */}
        <Card className="overflow-hidden">
          <div className="border-b border-[var(--border)] p-3">
            <Button type="button" className="w-full" onClick={() => startNewChat()}>
              <MessageSquarePlus className="h-3.5 w-3.5" />
              New chat
            </Button>
          </div>
          <div className="max-h-[540px] overflow-y-auto p-2 space-y-1">
            {conversations.loading && !conversations.data && (
              <div className="p-4 flex justify-center"><Spinner /></div>
            )}
            {conversations.data && conversations.data.length === 0 && (
              <div className="px-3 py-5 text-center text-[12px] text-[var(--text-muted)]">
                No past chats yet. Start one on the right.
              </div>
            )}
            {conversations.data?.map((c) => {
              const isCurrent = activeConv?.id === c.id;
              return (
                <div
                  key={c.id}
                  className={cn(
                    "group flex items-center justify-between gap-1 rounded-[8px] border px-2.5 py-2 transition-colors",
                    isCurrent
                      ? "border-[var(--accent)] bg-[var(--accent-soft)]"
                      : "border-transparent hover:bg-[var(--panel-subtle)]",
                  )}
                >
                  <button
                    type="button"
                    onClick={() => openConversation(c.id)}
                    className="min-w-0 flex-1 text-left bg-transparent border-0 p-0 cursor-pointer"
                  >
                    <div className="truncate text-[12.5px] font-medium text-[var(--text)]">{c.title}</div>
                    <div className="mt-0.5 flex items-center gap-1.5 text-[11px] text-[var(--text-muted)] truncate">
                      {c.promptName && <span className="truncate">{c.promptName}</span>}
                      <span>·</span>
                      <span>{fmtDate(c.updatedAt)}</span>
                    </div>
                  </button>
                  <button
                    type="button"
                    aria-label={`Delete ${c.title}`}
                    onClick={() => removeConversation(c.id)}
                    className="opacity-0 group-hover:opacity-100 rounded p-1 text-[var(--text-muted)] hover:text-[var(--error)] bg-transparent border-0 cursor-pointer"
                  >
                    <Trash2 className="h-3 w-3" />
                  </button>
                </div>
              );
            })}
          </div>
        </Card>

        {/* Main Panel: Form Card first, then Chat Thread */}
        <div className="min-w-0 space-y-4">
          {!activeConv ? (
            !selectedPrompt ? (
              <Card>
                <CardContent className="py-10">
                  <Empty>No approved assistants are published yet.</Empty>
                </CardContent>
              </Card>
            ) : (
              <Card>
                <CardHeader className="border-b border-[var(--border)] pb-3">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div>
                      <CardTitle>{selectedPrompt.name}</CardTitle>
                      {selectedPrompt.description && (
                        <p className="mt-1 text-[12.5px] text-[var(--text-muted)] m-0">{selectedPrompt.description}</p>
                      )}
                    </div>
                    {selectedPrompt.category && <Badge tone="accent">{selectedPrompt.category}</Badge>}
                  </div>
                </CardHeader>
                <CardContent className="space-y-4 pt-4">
                  {selectedPrompt.variables.length === 0 ? (
                    <div className="text-[13px] text-[var(--text-muted)]">
                      No form details needed — start chatting right away.
                    </div>
                  ) : (
                    <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
                      {selectedPrompt.variables.map((v) => {
                        const fieldId = `ask-field-${selectedPrompt.id}-${v.name}`;
                        const label = variableLabel(v);
                        const help = variableHelp(v);
                        const type = variableType(v);
                        const val = values[v.name] ?? "";
                        const err = touched ? clientErrors[v.name] : undefined;
                        const spanFull = type === "LONG_TEXT" || selectedPrompt.variables.length === 1;

                        return (
                          <div key={v.name} className={cn("space-y-1.5", spanFull && "sm:col-span-2")}>
                            <Label htmlFor={fieldId} className="flex items-center justify-between gap-2">
                              <span>
                                {label}
                                {v.required ? (
                                  <span className="ml-1 text-[var(--error)]">*</span>
                                ) : (
                                  <span className="ml-1.5 text-[11px] font-normal text-[var(--text-muted)]">(optional)</span>
                                )}
                              </span>
                              {prefilledKeys[v.name] && (
                                <span className="rounded-full bg-[var(--accent-soft)] px-2 py-0.5 text-[10.5px] font-medium text-[var(--accent)]">
                                  from profile
                                </span>
                              )}
                            </Label>

                            {type === "LONG_TEXT" ? (
                              <Textarea
                                id={fieldId}
                                rows={3}
                                value={val}
                                onChange={(e) => setValues({ ...values, [v.name]: e.target.value })}
                                placeholder={`Enter ${label.toLowerCase()}…`}
                              />
                            ) : type === "NUMBER" ? (
                              <Input
                                id={fieldId}
                                type="number"
                                step="any"
                                value={val}
                                onChange={(e) => setValues({ ...values, [v.name]: e.target.value })}
                                placeholder="0"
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
                                  <option key={opt} value={opt}>{opt}</option>
                                ))}
                              </NativeSelect>
                            ) : type === "BOOLEAN" ? (
                              <div className="flex gap-2">
                                {(["Yes", "No"] as const).map((choice) => {
                                  const on = val.trim().toLowerCase() === choice.toLowerCase();
                                  return (
                                    <Button
                                      key={choice}
                                      type="button"
                                      size="sm"
                                      variant={on ? "default" : "outline"}
                                      onClick={() => setValues({ ...values, [v.name]: choice })}
                                    >
                                      {choice}
                                    </Button>
                                  );
                                })}
                              </div>
                            ) : (
                              <Input
                                id={fieldId}
                                type="text"
                                value={val}
                                onChange={(e) => setValues({ ...values, [v.name]: e.target.value })}
                                placeholder={`Enter ${label.toLowerCase()}…`}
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
                      })}
                    </div>
                  )}

                  <div className="flex justify-end pt-2">
                    <Button type="button" disabled={busy || usableModels.length === 0} onClick={handleStartSubmit}>
                      <Send className="h-3.5 w-3.5" />
                      <span>{busy ? "Starting…" : compareMode ? "Compare answers" : "Start chat"}</span>
                    </Button>
                  </div>
                </CardContent>
              </Card>
            )
          ) : (
            <Card className="flex flex-col">
              <CardHeader className="flex flex-row items-center justify-between gap-2 border-b border-[var(--border)] py-3">
                <div className="min-w-0">
                  <div className="flex items-center gap-2">
                    <CardTitle className="truncate">{activeConv.title}</CardTitle>
                    {activeConv.promptName && <Badge tone="neutral">{activeConv.promptName}</Badge>}
                  </div>
                </div>
                <Button size="sm" variant="outline" onClick={() => startNewChat(activeConv.promptId ?? undefined)}>
                  <MessageSquarePlus className="h-3.5 w-3.5" />
                  New chat
                </Button>
              </CardHeader>

              <CardContent className="space-y-4 py-4">
                {threadBlocks.length === 0 && (
                  <div className="py-8 text-center text-[13px] text-[var(--text-muted)]">
                    Ask a question below to begin.
                  </div>
                )}

                {threadBlocks.map((block, idx) =>
                  block.kind === "USER" ? (
                    <div key={`u-${block.message.id}-${idx}`} className="flex justify-end">
                      <div className="max-w-2xl rounded-[12px] border border-[var(--accent)]/30 bg-[var(--accent-soft)] px-4 py-2.5 text-[13.5px] whitespace-pre-wrap text-[var(--text)]">
                        {block.message.content}
                      </div>
                    </div>
                  ) : (
                    <div
                      key={`a-${block.messages.map((m) => m.id).join("-")}-${idx}`}
                      className={cn(
                        "grid gap-3",
                        block.messages.length > 1 ? "grid-cols-1 lg:grid-cols-2" : "grid-cols-1",
                      )}
                    >
                      {block.messages.map((msg) => (
                        <AssistantMessageBubble
                          key={msg.id}
                          msg={msg}
                          catalogue={fields.data ?? []}
                          streaming={msg.id < 0}
                          onUndo={(factId) => handleUndoMemory(activeConv.id, factId)}
                          onConfirmVague={(factId) => handleConfirmVagueFact(activeConv.id, factId)}
                          onConfirmSuggestion={(ev) => handleConfirmSuggestion(activeConv.id, msg.id, ev)}
                          onDismissSuggestion={(ev) => handleDismissSuggestion(activeConv.id, msg.id, ev)}
                          onFieldAdded={() => {
                            conversations.reload();
                            handleSendFollowUp("What is my updated value?");
                          }}
                        />
                      ))}
                    </div>
                  ),
                )}
                <div ref={threadEndRef} />

                {/* Chat Composer */}
                <form
                  className="flex flex-col sm:flex-row gap-2 border-t border-[var(--border)] pt-3"
                  onSubmit={(e) => {
                    e.preventDefault();
                    handleSendFollowUp();
                  }}
                >
                  <Textarea
                    rows={2}
                    aria-label="Follow-up message"
                    value={followUp}
                    disabled={busy}
                    onChange={(e) => setFollowUp(e.target.value)}
                    onKeyDown={(e) => {
                      if (e.key === "Enter" && !e.shiftKey) {
                        e.preventDefault();
                        handleSendFollowUp();
                      }
                    }}
                    placeholder="Ask about your salary, missing fields, yearly income, or share an update (e.g. 'I also earn 20k a month freelancing')…"
                    className="flex-1"
                  />
                  <div className="flex sm:flex-col gap-2 shrink-0 justify-end">
                    <Button type="submit" disabled={busy || !followUp.trim()}>
                      <Send className="h-3.5 w-3.5" />
                      <span>{busy ? "Answering…" : "Send"}</span>
                    </Button>
                    {busy && (
                      <Button type="button" variant="outline" onClick={() => abortRef.current?.abort()}>
                        <Square className="h-3.5 w-3.5" /> Stop
                      </Button>
                    )}
                  </div>
                </form>
              </CardContent>
            </Card>
          )}
        </div>
      </div>
    </div>
  );
}

function AssistantMessageBubble({
  msg,
  catalogue,
  streaming,
  onUndo,
  onConfirmVague,
  onConfirmSuggestion,
  onDismissSuggestion,
  onFieldAdded,
}: {
  msg: AskMessage;
  catalogue: FinanceField[];
  streaming: boolean;
  onUndo: (factId: number) => Promise<void>;
  onConfirmVague: (factId: number) => Promise<void>;
  onConfirmSuggestion: (ev: MemoryEvent) => Promise<void>;
  onDismissSuggestion: (ev: MemoryEvent) => Promise<void>;
  onFieldAdded: () => void;
}) {
  const { success, error: toastError } = useToast();
  const [addingField, setAddingField] = useState<FinanceField | null>(null);
  const [addValue, setAddValue] = useState("");
  const [savingAdd, setSavingAdd] = useState(false);

  const missingFields = useMemo(
    () => (streaming ? [] : detectMissingCatalogueFields(msg.content, catalogue)),
    [msg.content, catalogue, streaming],
  );
  const parsedJson = useMemo(
    () => (!streaming ? msg.rawJson ?? tryParseJsonOutput(msg.content) : null),
    [msg.rawJson, msg.content, streaming],
  );

  async function submitQuickField() {
    if (!addingField || !addValue.trim()) return;
    setSavingAdd(true);
    try {
      await post("/api/finance/facts", {
        fieldKey: addingField.key,
        rawValue: addValue.trim(),
        period: addingField.defaultPeriod,
      });
      success(`Saved ${addingField.label} to your profile`);
      setAddingField(null);
      setAddValue("");
      onFieldAdded();
    } catch (e) {
      toastError((e as Error).message);
    } finally {
      setSavingAdd(false);
    }
  }

  return (
    <div className="rounded-[12px] border border-[var(--border)] bg-[var(--panel)] p-3.5 space-y-2.5">
      {/* Model Header */}
      <div className="flex items-center justify-between gap-2">
        <div className="flex items-center gap-2 min-w-0">
          <span className="truncate font-semibold text-[13px] text-[var(--text)]">
            {msg.modelDisplayName ?? "Assistant"}
          </span>
          {msg.providerCode && (
            <ProviderBadge
              providerCode={msg.providerCode}
              modelIdentifier={msg.modelIdentifier ?? ""}
              displayName={msg.modelDisplayName ?? ""}
            />
          )}
        </div>
        {streaming && <Badge tone="accent">Answering…</Badge>}
      </div>

      {/* Main Answer Content */}
      {streaming ? (
        <div className="whitespace-pre-wrap break-words text-[13.5px] leading-relaxed text-[var(--text)]">
          {msg.content || "Thinking…"}
        </div>
      ) : parsedJson !== null ? (
        <AnswerView text={msg.content} defaultMode="text" storageKey={`finance-msg-${msg.id}`} />
      ) : (
        <Markdown text={msg.content} />
      )}

      {/* Unverified number warning */}
      {!streaming && msg.verification && !msg.verification.allVerified && msg.verification.unverifiedNumbers.length > 0 && (
        <Alert tone="warn" className="py-1.5 px-2.5 text-[12px]">
          <AlertTriangle className="h-3.5 w-3.5 inline mr-1" />
          Unverified figure(s) not matched to your saved facts:{" "}
          <strong className="font-mono">{msg.verification.unverifiedNumbers.join(", ")}</strong>
        </Alert>
      )}

      {/* Citation Chips */}
      {!streaming && msg.citations && msg.citations.length > 0 && (
        <div className="flex flex-wrap items-center gap-1.5">
          {msg.citations.map((c) => (
            <span
              key={c.refId}
              className="inline-flex items-center gap-1 rounded-full border border-[var(--border)] bg-[var(--panel-subtle)] px-2 py-0.5 text-[11px] text-[var(--text-muted)]"
              title={`${c.label} (${c.refId})`}
            >
              <strong className="font-mono text-[var(--text)]">{c.refId}</strong>
              <span>{c.label}</span>
              <span>· {c.detail}</span>
            </span>
          ))}
        </div>
      )}

      {/* Quick "+ Add <field>" button when assistant flags a missing field */}
      {!streaming && missingFields.length > 0 && (
        <div className="space-y-2">
          <div className="flex flex-wrap gap-1.5">
            {missingFields.map((mf) => (
              <Button
                key={mf.key}
                type="button"
                size="sm"
                variant="outline"
                onClick={() => {
                  setAddingField(mf);
                  setAddValue("");
                }}
              >
                <Plus className="h-3 w-3" /> Add {mf.label}
              </Button>
            ))}
          </div>
          {addingField && (
            <div className="flex flex-wrap items-center gap-2 rounded-[8px] border border-[var(--accent)]/40 bg-[var(--panel-subtle)] p-2">
              <span className="text-[12px] font-medium text-[var(--text)]">{addingField.label}:</span>
              <Input
                placeholder="e.g. 50000 or 1.2L"
                value={addValue}
                onChange={(e) => setAddValue(e.target.value)}
                className="w-44 h-8 text-[12.5px]"
              />
              <Button size="sm" disabled={savingAdd || !addValue.trim()} onClick={submitQuickField}>
                Save
              </Button>
              <Button size="sm" variant="ghost" onClick={() => setAddingField(null)}>
                <X className="h-3.5 w-3.5" />
              </Button>
            </div>
          )}
        </div>
      )}

      {/* Memory Events: Saved + Undo / Save or Ignore suggestion / Safety notice */}
      {!streaming && msg.memoryEvents && msg.memoryEvents.length > 0 && (
        <div className="flex flex-wrap gap-1.5">
          {msg.memoryEvents.map((ev, idx) => {
            if (ev.type === "SAVED") {
              return (
                <div
                  key={`${ev.fieldKey}-${idx}`}
                  className="inline-flex items-center gap-2 rounded-full border border-[var(--success-border)] bg-[var(--success-soft)] px-2.5 py-0.5 text-[11.5px] text-[var(--success)]"
                >
                  <Check className="h-3 w-3" />
                  <span>{ev.summary}</span>
                  {ev.factId && (
                    <button
                      type="button"
                      onClick={() => onUndo(ev.factId!)}
                      className="inline-flex items-center gap-0.5 font-semibold underline bg-transparent border-0 text-[var(--success)] cursor-pointer p-0"
                    >
                      <Undo2 className="h-3 w-3" /> Undo
                    </button>
                  )}
                </div>
              );
            }
            if (ev.type === "SUGGESTED") {
              return (
                <div
                  key={`${ev.fieldKey}-${idx}`}
                  className="inline-flex items-center gap-2 rounded-full border border-[var(--warning)]/40 bg-[var(--warning-soft)]/50 px-2.5 py-0.5 text-[11.5px] text-[var(--text)]"
                >
                  <span>{ev.summary}</span>
                  <button
                    type="button"
                    onClick={() => onConfirmSuggestion(ev)}
                    className="font-semibold text-[var(--accent)] underline bg-transparent border-0 cursor-pointer p-0"
                  >
                    Save
                  </button>
                  <button
                    type="button"
                    onClick={() => onDismissSuggestion(ev)}
                    className="text-[var(--text-muted)] underline bg-transparent border-0 cursor-pointer p-0"
                  >
                    Ignore
                  </button>
                </div>
              );
            }
            if (ev.type === "VAGUE") {
              return (
                <div
                  key={`vague-${ev.fieldKey}-${idx}`}
                  className="inline-flex items-center gap-2 rounded-full border border-[var(--warning)]/40 bg-[var(--warning-soft)]/50 px-2.5 py-0.5 text-[11.5px] text-[var(--text)]"
                >
                  <AlertTriangle className="h-3 w-3 text-[var(--warning)]" />
                  <span>{ev.summary}</span>
                  {ev.factId && (
                    <button
                      type="button"
                      onClick={() => onConfirmVague(ev.factId!)}
                      className="font-semibold text-[var(--accent)] underline bg-transparent border-0 cursor-pointer p-0"
                    >
                      Confirm
                    </button>
                  )}
                  {ev.factId && (
                    <button
                      type="button"
                      onClick={() => onUndo(ev.factId!)}
                      className="text-[var(--text-muted)] underline bg-transparent border-0 cursor-pointer p-0"
                    >
                      Remove
                    </button>
                  )}
                </div>
              );
            }
            if (ev.type === "SAFETY_SKIP") {
              return (
                <div
                  key={`sec-${idx}`}
                  className="inline-flex items-center gap-1.5 rounded-full border border-[var(--warning)]/50 bg-[var(--warning-soft)]/60 px-2.5 py-0.5 text-[11.5px] text-[var(--warning)]"
                >
                  <ShieldAlert className="h-3 w-3" />
                  <span>{ev.summary}</span>
                </div>
              );
            }
            return (
              <span
                key={`other-${idx}`}
                className="inline-flex items-center rounded-full border border-[var(--border)] px-2 py-0.5 text-[11px] text-[var(--text-muted)]"
              >
                {ev.summary}
              </span>
            );
          })}
        </div>
      )}

      {/* Muted Footer */}
      {!streaming && (
        <div className="flex flex-wrap items-center gap-2 border-t border-[var(--border)] pt-2 font-mono text-[11px] tabular-nums text-[var(--text-muted)]">
          <span>{fmtNum((msg.inputTokens ?? 0) + (msg.outputTokens ?? 0))} tok</span>
          <span>·</span>
          <span>{msg.cost !== null && msg.cost !== undefined ? fmtUsd(msg.cost) : "—"}</span>
          <span>·</span>
          <span>{formatDuration(msg.latencyMs)}</span>
          {msg.demo && (
            <>
              <span>·</span>
              <span>demo</span>
            </>
          )}
        </div>
      )}
    </div>
  );
}
