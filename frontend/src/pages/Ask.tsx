import { useEffect, useMemo, useRef, useState } from "react";
import { Link } from "react-router-dom";
import {
  AlertCircle,
  AlertTriangle,
  Brain,
  Check,
  ChevronDown,
  Compass,
  EyeOff,
  FlaskConical,
  MessageSquarePlus,
  Plus,
  RefreshCw,
  Send,
  ShieldAlert,
  ShieldCheck,
  Sparkles,
  Square,
  ThumbsDown,
  ThumbsUp,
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
import { Card, CardContent, CardHeader } from "../components/ui/card";
import { Input, Label, Textarea } from "../components/ui/input";
import { NativeSelect } from "../components/ui/select";
import { useToast } from "../components/ui/toast";
import { validateAskInputs, variableHelp, variableLabel, variableType } from "../lib/ask";
import { cn, providerLabel } from "../lib/utils";
import type {
  AskConversation,
  AskEstimate,
  AskMessage,
  AskSpend,
  ConsumerPrompt,
  MemoryEvent,
  MemoryKey,
  MemorySettings,
  Model,
  PromptVariable,
  ResponseDetail,
} from "../types";
import { ErrorBox, Spinner, fmtNum, fmtUsd, useLoad } from "../ui";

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

function categoryIcon(cat?: string | null) {
  const c = (cat ?? "").toLowerCase();
  if (c === "science") return FlaskConical;
  if (c === "personal" || c === "personal life") return Compass;
  if (c === "finance") return Wallet;
  return Sparkles;
}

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

function detectMissingFinanceKeys(text: string, catalogue: MemoryKey[]): MemoryKey[] {
  if (!text) return [];
  const lower = text.toLowerCase();
  if (!lower.includes("missing") && !lower.includes("add your") && !lower.includes("not saved")) return [];
  const matches: MemoryKey[] = [];
  for (const k of catalogue) {
    if (k.memoryType !== "FINANCE") continue;
    if (lower.includes(k.label.toLowerCase()) || lower.includes(k.key.replace(/_/g, " "))) {
      matches.push(k);
    }
  }
  return matches.slice(0, 3);
}

export default function Ask() {
  const { success, error: toastError } = useToast();

  const assistants = useLoad(() => get<ConsumerPrompt[]>("/api/ask/assistants"), []);
  const models = useLoad(() => get<Model[]>("/api/models"), []);
  const memKeys = useLoad(() => get<MemoryKey[]>("/api/memory/keys"), []);
  const memSettings = useLoad(() => get<MemorySettings>("/api/memory/settings"), []);
  const conversations = useLoad(() => get<AskConversation[]>("/api/ask/conversations"), []);
  const spend = useLoad(() => get<AskSpend>("/api/ask/spend"), []);

  const [selectedPromptId, setSelectedPromptId] = useState<number | null>(null);
  const [values, setValues] = useState<Record<string, string>>({});
  const [prefilledKeys, setPrefilledKeys] = useState<Record<string, boolean>>({});
  const [touched, setTouched] = useState(false);

  const [selectedModelIds, setSelectedModelIds] = useState<number[]>([]);
  const [modelPickerOpen, setModelPickerOpen] = useState(false);
  const [detail, setDetail] = useState<ResponseDetail>("MEDIUM");
  const [outputFormat, setOutputFormat] = useState<"TEXT" | "JSON">("TEXT");
  const [temporaryMode, setTemporaryMode] = useState(false);
  const [consentDismissed, setConsentDismissed] = useState(() => {
    try {
      return localStorage.getItem("promptlab.memoryConsentSeen") === "1";
    } catch {
      return false;
    }
  });

  const [activeConv, setActiveConv] = useState<AskConversation | null>(null);
  const [streamingByModel, setStreamingByModel] = useState<Record<number, { content: string; ttftMs: number | null; status: string }>>({});
  const [pendingUserText, setPendingUserText] = useState<string | null>(null);
  const [followUp, setFollowUp] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);

  const [estimate, setEstimate] = useState<AskEstimate | null>(null);
  const [quickAddKey, setQuickAddKey] = useState<MemoryKey | null>(null);
  const [quickAddVal, setQuickAddVal] = useState("");
  const [quickAddSaving, setQuickAddSaving] = useState(false);

  const abortRef = useRef<AbortController | null>(null);
  const threadEndRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => () => abortRef.current?.abort(), []);

  const usableModels = useMemo(() => (models.data ?? []).filter((m) => m.usable), [models.data]);

  // Pick first available assistant on mount
  useEffect(() => {
    if (!selectedPromptId && assistants.data && assistants.data.length > 0) {
      setSelectedPromptId(assistants.data[0].id);
    }
  }, [assistants.data, selectedPromptId]);

  // Pick 1 default usable model on mount
  useEffect(() => {
    if (usableModels.length > 0 && selectedModelIds.length === 0) {
      setSelectedModelIds([usableModels[0].id]);
    }
  }, [usableModels, selectedModelIds.length]);

  const selectedPrompt = useMemo(
    () => (assistants.data ?? []).find((p) => p.id === (activeConv?.promptId ?? selectedPromptId)) ?? null,
    [assistants.data, activeConv?.promptId, selectedPromptId],
  );

  // Sync outputFormat default from selected assistant when starting fresh
  useEffect(() => {
    if (selectedPrompt && !activeConv) {
      setOutputFormat(selectedPrompt.outputFormat === "JSON" ? "JSON" : "TEXT");
    }
  }, [selectedPrompt?.id, activeConv]); // eslint-disable-line react-hooks/exhaustive-deps

  // Load prefill for opening form (skipped in temporary mode)
  useEffect(() => {
    if (!selectedPrompt || activeConv) return;
    if (temporaryMode) {
      setPrefilledKeys({});
      setValues(initialValuesFor(selectedPrompt.variables, {}));
      setTouched(false);
      return;
    }
    let cancelled = false;
    get<Record<string, string>>("/api/ask/form-prefill", { promptId: selectedPrompt.id })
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
  }, [selectedPrompt?.id, activeConv, temporaryMode]); // eslint-disable-line react-hooks/exhaustive-deps

  // Debounced pre-send token & cost estimate
  useEffect(() => {
    if (!selectedPrompt || selectedModelIds.length === 0) {
      setEstimate(null);
      return;
    }
    const contentText = activeConv ? followUp : (values.question ?? Object.values(values).find((v) => v.trim()) ?? "");
    const t = setTimeout(() => {
      post<AskEstimate>("/api/ask/estimate", {
        conversationId: activeConv?.id ?? null,
        promptId: selectedPrompt.id,
        modelIds: selectedModelIds,
        values: activeConv ? {} : values,
        content: contentText,
        responseDetail: detail,
        outputFormat,
        temporary: activeConv ? activeConv.temporary : temporaryMode,
      })
        .then(setEstimate)
        .catch(() => {});
    }, 280);
    return () => clearTimeout(t);
  }, [selectedPrompt?.id, activeConv?.id, selectedModelIds, detail, outputFormat, followUp, values, temporaryMode]); // eslint-disable-line react-hooks/exhaustive-deps

  const assistantsByCategory = useMemo(() => {
    const groups = new Map<string, ConsumerPrompt[]>();
    for (const a of assistants.data ?? []) {
      const cat = a.category?.trim() || "Other";
      const arr = groups.get(cat) ?? [];
      arr.push(a);
      groups.set(cat, arr);
    }
    return [...groups.entries()];
  }, [assistants.data]);

  const clientErrors = useMemo(
    () => (selectedPrompt ? validateAskInputs(selectedPrompt.variables, values) : {}),
    [selectedPrompt, values],
  );

  function toggleModel(id: number) {
    setSelectedModelIds((prev) => {
      if (prev.includes(id)) {
        if (prev.length === 1) return prev; // Keep at least 1 model selected
        return prev.filter((x) => x !== id);
      }
      if (prev.length >= 4) {
        toastError("Select at most 4 models");
        return prev;
      }
      return [...prev, id];
    });
  }

  function startNewChat(nextPromptId?: number, asTemporary?: boolean) {
    abortRef.current?.abort();
    setBusy(false);
    setStreamingByModel({});
    setPendingUserText(null);
    setActiveConv(null);
    setError(null);
    setFollowUp("");
    if (nextPromptId !== undefined) setSelectedPromptId(nextPromptId);
    if (asTemporary !== undefined) setTemporaryMode(asTemporary);
  }

  async function openConversation(id: number) {
    abortRef.current?.abort();
    setBusy(false);
    setStreamingByModel({});
    setPendingUserText(null);
    setError(null);
    try {
      const conv = await get<AskConversation>(`/api/ask/conversations/${id}`);
      setActiveConv(conv);
      if (conv.promptId) setSelectedPromptId(conv.promptId);
      setTemporaryMode(conv.temporary);
      if (conv.modelId && !selectedModelIds.includes(conv.modelId)) {
        setSelectedModelIds([conv.modelId]);
      }
    } catch (e) {
      setError(e);
    }
  }

  async function deleteConv(id: number) {
    try {
      await del(`/api/ask/conversations/${id}`);
      if (activeConv?.id === id) startNewChat();
      await conversations.reload();
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function pollExtraction(convId: number, messageId: number) {
    for (let i = 0; i < 20; i++) {
      await new Promise((r) => setTimeout(r, 150));
      try {
        const res = await get<{ message: AskMessage; extractionPending: boolean }>(
          `/api/ask/conversations/${convId}/messages/${messageId}`,
        );
        if (!res.extractionPending) {
          const fresh = await get<AskConversation>(`/api/ask/conversations/${convId}`);
          setActiveConv(fresh);
          return;
        }
      } catch {
        return;
      }
    }
  }

  async function runStream(convId: number, payload: { content?: string; replyToLast?: boolean }) {
    setBusy(true);
    setError(null);
    if (payload.content) setPendingUserText(payload.content);

    const initStream: Record<number, { content: string; ttftMs: number | null; status: string }> = {};
    for (const mid of selectedModelIds) initStream[mid] = { content: "", ttftMs: null, status: "RUNNING" };
    setStreamingByModel(initStream);

    const ctrl = new AbortController();
    abortRef.current = ctrl;
    let userMsgId: number | null = null;
    let pendingExtraction = false;

    try {
      await streamSse(
        `/api/ask/conversations/${convId}/messages/stream`,
        {
          content: payload.content ?? null,
          modelIds: selectedModelIds,
          responseDetail: detail,
          outputFormat,
          replyToLast: payload.replyToLast ?? false,
        },
        {
          signal: ctrl.signal,
          onEvent: (ev: any) => {
            if (ev.type === "start") {
              userMsgId = ev.userMessageId ?? null;
            } else if (ev.type === "ttft" && ev.modelId) {
              setStreamingByModel((prev) => ({
                ...prev,
                [ev.modelId]: { ...(prev[ev.modelId] ?? { content: "", status: "RUNNING" }), ttftMs: ev.ttftMs },
              }));
            } else if (ev.type === "delta" && ev.modelId) {
              setStreamingByModel((prev) => ({
                ...prev,
                [ev.modelId]: {
                  ...(prev[ev.modelId] ?? { content: "", ttftMs: null, status: "RUNNING" }),
                  content: (prev[ev.modelId]?.content ?? "") + (ev.delta ?? ""),
                },
              }));
            } else if (ev.type === "model_done" && ev.modelId) {
              setStreamingByModel((prev) => ({
                ...prev,
                [ev.modelId]: { ...(prev[ev.modelId] ?? { ttftMs: null }), content: ev.message?.content ?? "", status: "SUCCEEDED" },
              }));
            } else if (ev.type === "model_error" && ev.modelId) {
              setStreamingByModel((prev) => ({
                ...prev,
                [ev.modelId]: { content: ev.error ?? "Failed", ttftMs: null, status: ev.status ?? "FAILED" },
              }));
            } else if (ev.type === "done") {
              userMsgId = ev.userMessageId ?? userMsgId;
              pendingExtraction = !!ev.extractionPending;
            } else if (ev.type === "error") {
              setError(new Error(ev.error ?? "Stream failed"));
            }
          },
        },
      );
      const fresh = await get<AskConversation>(`/api/ask/conversations/${convId}`);
      setActiveConv(fresh);
      setStreamingByModel({});
      setPendingUserText(null);
      await conversations.reload();
      await spend.reload();
      threadEndRef.current?.scrollIntoView({ behavior: "smooth" });
      if (pendingExtraction && userMsgId) {
        pollExtraction(convId, userMsgId);
      }
    } catch (e) {
      if ((e as Error)?.name !== "AbortError") {
        setError(e);
      }
    } finally {
      setBusy(false);
    }
  }

  async function submitStartForm() {
    if (!selectedPrompt || selectedModelIds.length === 0) return;
    setTouched(true);
    if (Object.keys(clientErrors).length > 0) return;
    setBusy(true);
    setError(null);
    try {
      const res = await post<{ conversation: AskConversation; savedFormEvents: MemoryEvent[] }>("/api/ask/conversations", {
        promptId: selectedPrompt.id,
        modelIds: selectedModelIds,
        values,
        responseDetail: detail,
        outputFormat,
        temporary: temporaryMode,
      });
      setActiveConv(res.conversation);
      await conversations.reload();
      if (res.conversation.messages.length > 0) {
        await runStream(res.conversation.id, { replyToLast: true });
      } else {
        setBusy(false);
      }
    } catch (e) {
      setError(e);
      setBusy(false);
    }
  }

  async function submitComposer() {
    const text = followUp.trim();
    if (!text || busy) return;
    setFollowUp("");
    if (!activeConv) {
      if (!selectedPrompt || selectedModelIds.length === 0) return;
      setBusy(true);
      setError(null);
      try {
        const vals = { ...values, question: text };
        const res = await post<{ conversation: AskConversation }>("/api/ask/conversations", {
          promptId: selectedPrompt.id,
          modelIds: selectedModelIds,
          values: vals,
          responseDetail: detail,
          outputFormat,
          temporary: temporaryMode,
        });
        setActiveConv(res.conversation);
        await conversations.reload();
        await runStream(res.conversation.id, { replyToLast: true });
      } catch (e) {
        setError(e);
        setBusy(false);
      }
      return;
    }
    await runStream(activeConv.id, { content: text });
  }

  async function retryFailedMessage(msg: AskMessage) {
    if (!activeConv || busy) return;
    setBusy(true);
    const ctrl = new AbortController();
    abortRef.current = ctrl;
    try {
      await streamSse(
        `/api/ask/conversations/${activeConv.id}/messages/${msg.id}/retry/stream`,
        { responseDetail: detail, outputFormat },
        { signal: ctrl.signal, onEvent: () => {} },
      );
      const fresh = await get<AskConversation>(`/api/ask/conversations/${activeConv.id}`);
      setActiveConv(fresh);
      await spend.reload();
      success("Retried model answer");
    } catch (e) {
      toastError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  async function continueWithModel(modelId: number) {
    if (!activeConv) return;
    try {
      const updated = await put<AskConversation>(`/api/ask/conversations/${activeConv.id}/primary-model`, { modelId });
      setActiveConv(updated);
      setSelectedModelIds([modelId]);
      success("Focused conversation on 1 model");
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function rateMessage(msg: AskMessage, vote: 1 | -1) {
    if (!activeConv) return;
    const nextVote = msg.rating === (vote === 1) ? null : vote;
    try {
      await put(`/api/ask/messages/${msg.id}/rating`, { vote: nextVote });
      const fresh = await get<AskConversation>(`/api/ask/conversations/${activeConv.id}`);
      setActiveConv(fresh);
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function handleUndoChip(memoryId: number) {
    if (!activeConv) return;
    try {
      await post(`/api/memory/${memoryId}/undo`, {});
      const fresh = await get<AskConversation>(`/api/ask/conversations/${activeConv.id}`);
      setActiveConv(fresh);
      success("Undone and restored previous memory");
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function handleConfirmVagueChip(memoryId: number) {
    if (!activeConv) return;
    try {
      await post(`/api/memory/${memoryId}/confirm`, {});
      const fresh = await get<AskConversation>(`/api/ask/conversations/${activeConv.id}`);
      setActiveConv(fresh);
      success("Confirmed and saved to your memory");
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function handleSuggestionChip(msgId: number, ev: MemoryEvent, accept: boolean) {
    if (!activeConv) return;
    try {
      if (accept) {
        await post("/api/memory/confirm-suggestion", {
          messageId: msgId,
          type: ev.memoryType,
          key: ev.key ?? ev.fieldKey,
          rawValue: ev.rawValue,
          period: ev.period,
          sensitive: ev.sensitive,
        });
        success("Saved to your memory");
      } else {
        await post("/api/memory/dismiss-suggestion", { messageId: msgId, key: ev.key ?? ev.fieldKey });
      }
      const fresh = await get<AskConversation>(`/api/ask/conversations/${activeConv.id}`);
      setActiveConv(fresh);
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function submitQuickAddFinance() {
    if (!quickAddKey || !quickAddVal.trim()) return;
    setQuickAddSaving(true);
    try {
      await post("/api/memory", { type: "FINANCE", key: quickAddKey.key, text: quickAddVal.trim() });
      setQuickAddKey(null);
      setQuickAddVal("");
      success(`Added ${quickAddKey.label} to your memory`);
    } catch (e) {
      toastError((e as Error).message);
    } finally {
      setQuickAddSaving(false);
    }
  }

  const threadBlocks = useMemo(() => groupMessages(activeConv?.messages ?? []), [activeConv?.messages]);
  const selectedModelsList = useMemo(
    () => selectedModelIds.map((id) => usableModels.find((m) => m.id === id)).filter((m): m is Model => !!m),
    [selectedModelIds, usableModels],
  );
  const nonQuestionVars = useMemo(
    () => (selectedPrompt?.variables ?? []).filter((v) => v.name !== "question"),
    [selectedPrompt],
  );

  if (assistants.loading || models.loading) return <Spinner />;

  return (
    <div className="grid grid-cols-1 gap-4 md:grid-cols-[230px_1fr] items-start">
      {/* Left Sidebar: New Chat, Temporary Chat & Past History */}
      <aside className="rounded-[10px] border border-[var(--border)] bg-[var(--panel)] p-3 space-y-3 md:sticky md:top-16">
        <div className="flex gap-1.5">
          <Button size="sm" className="flex-1 justify-start" onClick={() => startNewChat(undefined, false)}>
            <MessageSquarePlus className="h-4 w-4" /> New chat
          </Button>
          <Button
            size="sm"
            variant={temporaryMode && !activeConv ? "default" : "outline"}
            title="Start a temporary chat (reads and saves NO memories, auto-deletes in 24h)"
            onClick={() => startNewChat(undefined, !temporaryMode)}
          >
            <EyeOff className="h-4 w-4" />
          </Button>
        </div>

        <div className="space-y-1">
          <div className="text-[11px] font-medium uppercase tracking-wider text-[var(--text-muted)] px-1">
            Recent chats
          </div>
          {conversations.loading ? (
            <div className="py-4 text-center text-[12px] text-[var(--text-muted)]">Loading…</div>
          ) : (conversations.data ?? []).length === 0 ? (
            <div className="rounded-[6px] border border-dashed border-[var(--border)] p-3 text-[12px] text-[var(--text-muted)]">
              No saved chats yet. Pick an assistant to begin.
            </div>
          ) : (
            <div className="max-h-[460px] overflow-y-auto space-y-1">
              {(conversations.data ?? []).map((c) => {
                const active = activeConv?.id === c.id;
                const totTok = (c.totalInputTokens ?? 0) + (c.totalOutputTokens ?? 0);
                return (
                  <div
                    key={c.id}
                    className={cn(
                      "group flex items-center justify-between gap-1.5 rounded-[6px] px-2 py-1.5 text-[12.5px] transition-colors",
                      active ? "bg-[var(--accent-soft)] text-[var(--text)] font-medium" : "hover:bg-[var(--panel-subtle)]",
                    )}
                  >
                    <button
                      type="button"
                      onClick={() => openConversation(c.id)}
                      className="min-w-0 flex-1 text-left bg-transparent border-0 p-0 cursor-pointer"
                    >
                      <div className="truncate flex items-center gap-1">
                        {c.temporary && <EyeOff className="h-3 w-3 shrink-0 text-[var(--text-muted)]" />}
                        <span className="truncate">{c.title}</span>
                      </div>
                      <div className="truncate text-[11px] text-[var(--text-muted)]">
                        {c.promptCategory || "Other"} · {fmtNum(totTok)} tok · {fmtUsd(c.totalCost ?? 0)}
                      </div>
                    </button>
                    <button
                      type="button"
                      title="Delete conversation"
                      onClick={() => deleteConv(c.id)}
                      className="opacity-0 group-hover:opacity-100 text-[var(--text-muted)] hover:text-[var(--error)] bg-transparent border-0 p-1 cursor-pointer"
                    >
                      <Trash2 className="h-3.5 w-3.5" />
                    </button>
                  </div>
                );
              })}
            </div>
          )}
        </div>
      </aside>

      {/* Main Workspace */}
      <div className="space-y-4 min-w-0">
        {/* Top Bar: Assistant Picker, Multi-Model Select, Detail, Output Text/JSON, Temporary, Memory & Totals */}
        <Card>
          <CardContent className="p-3 space-y-3">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex flex-wrap items-center gap-2">
                {/* Assistant dropdown grouped by category */}
                <NativeSelect
                  aria-label="Assistant"
                  className="h-8 text-[12.5px] max-w-[230px]"
                  disabled={!!activeConv}
                  value={selectedPrompt?.id ?? ""}
                  onChange={(e) => {
                    const pid = Number(e.target.value);
                    if (pid) startNewChat(pid);
                  }}
                >
                  {assistantsByCategory.map(([cat, list]) => (
                    <optgroup key={cat} label={cat}>
                      {list.map((a) => (
                        <option key={a.id} value={a.id}>
                          {a.name}
                        </option>
                      ))}
                    </optgroup>
                  ))}
                </NativeSelect>

                {/* Model Multi-Select (1-4 models) */}
                <div className="relative">
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    className="h-8 text-[12.5px]"
                    onClick={() => setModelPickerOpen((o) => !o)}
                  >
                    {selectedModelsList.length === 1
                      ? selectedModelsList[0].displayName
                      : `${selectedModelsList.length} models compared`}
                    <ChevronDown className="h-3.5 w-3.5" />
                  </Button>
                  {modelPickerOpen && (
                    <div className="absolute left-0 top-9 z-30 w-72 rounded-[8px] border border-[var(--border)] bg-[var(--panel)] p-2 shadow-lg space-y-1">
                      <div className="flex items-center justify-between px-1 pb-1 border-b border-[var(--border)]">
                        <span className="text-[11px] font-medium uppercase tracking-wider text-[var(--text-muted)]">
                          Compare 1–4 models ({selectedModelIds.length}/4)
                        </span>
                        <button
                          type="button"
                          onClick={() => setModelPickerOpen(false)}
                          className="text-[var(--text-muted)] bg-transparent border-0 p-0.5 cursor-pointer"
                        >
                          <X className="h-3.5 w-3.5" />
                        </button>
                      </div>
                      <div className="max-h-60 overflow-y-auto space-y-0.5">
                        {usableModels.map((m) => {
                          const checked = selectedModelIds.includes(m.id);
                          return (
                            <label
                              key={m.id}
                              className={cn(
                                "flex items-center justify-between gap-2 rounded-[6px] px-2 py-1.5 text-[12.5px] cursor-pointer",
                                checked ? "bg-[var(--accent-soft)]" : "hover:bg-[var(--panel-subtle)]",
                              )}
                            >
                              <span className="flex items-center gap-2 min-w-0">
                                <input
                                  type="checkbox"
                                  checked={checked}
                                  onChange={() => toggleModel(m.id)}
                                  className="accent-[var(--accent)]"
                                />
                                <span className="truncate font-medium">{m.displayName}</span>
                              </span>
                              <span className="text-[11px] font-mono text-[var(--text-muted)] shrink-0">
                                {providerLabel(m.providerCode)}
                              </span>
                            </label>
                          );
                        })}
                      </div>
                    </div>
                  )}
                </div>

                <DetailModePicker value={detail} onChange={setDetail} format={outputFormat} />

                {/* Text | JSON Switch */}
                <div
                  role="group"
                  aria-label="Output format"
                  className="inline-flex h-8 rounded-[6px] border border-[var(--border)] bg-[var(--panel-subtle)] p-0.5 text-[12px]"
                >
                  {(["TEXT", "JSON"] as const).map((fmt) => (
                    <button
                      key={fmt}
                      type="button"
                      onClick={() => setOutputFormat(fmt)}
                      className={cn(
                        "rounded-[4px] px-2.5 font-medium transition-colors border-0 cursor-pointer",
                        outputFormat === fmt
                          ? "bg-[var(--panel)] text-[var(--text)] shadow-sm"
                          : "bg-transparent text-[var(--text-muted)]",
                      )}
                    >
                      {fmt === "TEXT" ? "Text" : "JSON"}
                    </button>
                  ))}
                </div>

                {/* Temporary Chat Pill */}
                <button
                  type="button"
                  disabled={!!activeConv}
                  onClick={() => setTemporaryMode((v) => !v)}
                  className={cn(
                    "inline-flex h-8 items-center gap-1.5 rounded-[6px] border px-2.5 text-[12px] cursor-pointer",
                    (activeConv ? activeConv.temporary : temporaryMode)
                      ? "border-[var(--accent)] bg-[var(--accent-soft)] text-[var(--text)] font-medium"
                      : "border-[var(--border)] bg-transparent text-[var(--text-muted)]",
                  )}
                  title="Temporary chat reads and saves NO memories, and is auto-deleted after 24 hours"
                >
                  <EyeOff className="h-3.5 w-3.5" /> Temporary
                </button>
              </div>

              <div className="flex flex-wrap items-center gap-3 text-[12px]">
                {activeConv && (
                  <span className="font-mono text-[var(--text-muted)] tabular-nums">
                    Chat: {fmtNum(activeConv.totalInputTokens)} in · {fmtNum(activeConv.totalOutputTokens)} out · {fmtUsd(activeConv.totalCost)}
                  </span>
                )}
                {spend.data && (
                  <span className="font-mono text-[var(--text-muted)] tabular-nums">
                    Month: {fmtUsd(spend.data.spentUsd)}
                    {spend.data.budgetLimitUsd != null && ` / ${fmtUsd(spend.data.budgetLimitUsd)}`}
                  </span>
                )}
                <Link
                  to="/memory"
                  className="inline-flex items-center gap-1 rounded-[6px] border border-[var(--border)] px-2.5 py-1 text-[12px] font-medium text-[var(--text)] hover:bg-[var(--panel-subtle)] no-underline"
                >
                  <Brain className="h-3.5 w-3.5 text-[var(--accent)]" /> Manage memory
                </Link>
              </div>
            </div>

            {/* Selected Assistant Identity + Allowed Memory Types (zero system instructions leaked!) */}
            {selectedPrompt && (
              <div className="flex flex-wrap items-center justify-between gap-2 border-t border-[var(--border)] pt-2 text-[12px] text-[var(--text-muted)]">
                <div className="flex items-center gap-2 flex-wrap">
                  {(() => {
                    const Icon = categoryIcon(selectedPrompt.category);
                    return <Icon className="h-4 w-4 text-[var(--accent)] shrink-0" />;
                  })()}
                  <span className="font-semibold text-[var(--text)]">{selectedPrompt.name}</span>
                  <Badge tone="neutral">{selectedPrompt.category || "Other"}</Badge>
                  {selectedPrompt.description && <span>{selectedPrompt.description}</span>}
                </div>
                {!(activeConv ? activeConv.temporary : temporaryMode) && (
                  <div className="flex items-center gap-1 flex-wrap">
                    <span>Reads memory:</span>
                    {(selectedPrompt.memoryTypes ?? ["PROFILE", "PREFERENCE"]).map((mt) => (
                      <Badge key={mt} tone="accent" mono>{mt}</Badge>
                    ))}
                  </div>
                )}
              </div>
            )}
          </CardContent>
        </Card>

        {/* Consent / Paused / Temporary Notices */}
        {memSettings.data && !memSettings.data.memoryEnabled && (
          <Alert tone="warn" className="text-[12.5px]">
            Memory is turned OFF. Assistants won&apos;t read or save memories.{" "}
            <Link to="/memory" className="underline font-medium">Turn ON in Manage memory</Link>.
          </Alert>
        )}
        {(activeConv ? activeConv.temporary : temporaryMode) && (
          <Alert tone="info" className="text-[12.5px]">
            <strong>Temporary chat</strong> — does not read or save memories, and is automatically deleted after 24 hours.
          </Alert>
        )}
        {!consentDismissed && memSettings.data?.memoryEnabled && !(activeConv?.temporary || temporaryMode) && (
          <Alert tone="info" className="flex items-center justify-between gap-3 text-[12.5px]">
            <span>
              I&apos;ll remember useful things you tell me, like your job or preferences, to help in future chats. You can see or delete them anytime in{" "}
              <Link to="/memory" className="underline font-medium">Your memory</Link>.
            </span>
            <Button
              size="sm"
              variant="ghost"
              onClick={() => {
                setConsentDismissed(true);
                try { localStorage.setItem("promptlab.memoryConsentSeen", "1"); } catch {}
              }}
            >
              Got it
            </Button>
          </Alert>
        )}

        <ErrorBox error={error} />

        {/* Empty State / Optional Assistant Form Card before Starting Conversation */}
        {!activeConv && (
          <Card>
            <CardContent className="p-5 space-y-4">
              {assistantsByCategory.length > 1 && (
                <div className="grid grid-cols-1 gap-2 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4">
                  {(assistants.data ?? []).slice(0, 12).map((a) => {
                    const Icon = categoryIcon(a.category);
                    const picked = selectedPrompt?.id === a.id;
                    return (
                      <button
                        key={a.id}
                        type="button"
                        onClick={() => setSelectedPromptId(a.id)}
                        className={cn(
                          "rounded-[8px] border p-3 text-left transition-colors cursor-pointer min-w-0",
                          picked
                            ? "border-[var(--accent)] bg-[var(--accent-soft)]"
                            : "border-[var(--border)] bg-[var(--panel-subtle)]/40 hover:bg-[var(--panel-subtle)]",
                        )}
                      >
                        <div className="flex flex-wrap items-center justify-between gap-1.5 min-w-0">
                          <span className="inline-flex items-center gap-1.5 font-medium text-[13px] text-[var(--text)] min-w-0 truncate">
                            <Icon className="h-4 w-4 text-[var(--accent)] shrink-0" />
                            <span className="truncate">{a.name}</span>
                          </span>
                          <Badge tone="neutral" className="shrink-0">{a.category || "Other"}</Badge>
                        </div>
                        {a.description && (
                          <div className="mt-1 text-[11.5px] text-[var(--text-muted)] line-clamp-2">{a.description}</div>
                        )}
                      </button>
                    );
                  })}
                </div>
              )}

              {selectedPrompt && selectedPrompt.variables.length > 0 && (
                <div className="space-y-3 border-t border-[var(--border)] pt-4">
                  <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                    {selectedPrompt.variables.map((v) => {
                      const errMsg = touched ? clientErrors[v.name] : undefined;
                      const fieldType = variableType(v);
                      const isPrefilled = !!prefilledKeys[v.name];
                      return (
                        <div key={v.name} className={fieldType === "LONG_TEXT" ? "sm:col-span-2" : ""}>
                          <div className="flex items-center justify-between gap-2 mb-1">
                            <Label htmlFor={`ask-v-${v.name}`}>
                              {variableLabel(v)}
                              {v.required && <span className="text-[var(--error)] ml-0.5">*</span>}
                            </Label>
                            {isPrefilled && <Badge tone="accent">from your memory</Badge>}
                          </div>
                          {fieldType === "LONG_TEXT" ? (
                            <Textarea
                              id={`ask-v-${v.name}`}
                              rows={2}
                              value={values[v.name] ?? ""}
                              placeholder={variableHelp(v) ?? "Type your question…"}
                              onChange={(e) => setValues((p) => ({ ...p, [v.name]: e.target.value }))}
                            />
                          ) : fieldType === "SELECT" ? (
                            <NativeSelect
                              id={`ask-v-${v.name}`}
                              value={values[v.name] ?? ""}
                              onChange={(e) => setValues((p) => ({ ...p, [v.name]: e.target.value }))}
                            >
                              <option value="">Choose…</option>
                              {(v.options ?? []).map((opt) => (
                                <option key={opt} value={opt}>{opt}</option>
                              ))}
                            </NativeSelect>
                          ) : (
                            <Input
                              id={`ask-v-${v.name}`}
                              type={fieldType === "DATE" ? "date" : "text"}
                              value={values[v.name] ?? ""}
                              placeholder={variableHelp(v) ?? ""}
                              onChange={(e) => setValues((p) => ({ ...p, [v.name]: e.target.value }))}
                            />
                          )}
                          {errMsg && <div className="mt-1 text-[11.5px] text-[var(--error)]">{errMsg}</div>}
                        </div>
                      );
                    })}
                  </div>
                  <div className="flex flex-wrap items-center justify-between gap-3">
                    {estimate && (
                      <div className="text-[11.5px] font-mono text-[var(--text-muted)]">
                        Est: ~{fmtNum(estimate.inputTokens)} in tok · total {fmtUsd(estimate.expectedTotal)} (max {fmtUsd(estimate.maxTotal)})
                      </div>
                    )}
                    <Button onClick={submitStartForm} disabled={busy || selectedModelIds.length === 0}>
                      <Send className="h-3.5 w-3.5" /> Start chat
                    </Button>
                  </div>
                </div>
              )}

              {selectedPrompt && nonQuestionVars.length === 0 && (
                <div className="text-[12.5px] text-[var(--text-muted)]">
                  Ask anything below — no setup form needed.
                </div>
              )}
            </CardContent>
          </Card>
        )}

        {/* Chat Thread */}
        {threadBlocks.length > 0 && (
          <div className="space-y-4">
            {threadBlocks.map((block, idx) => {
              if (block.kind === "USER") {
                const um = block.message;
                return (
                  <div key={um.id} className="space-y-1.5 flex flex-col items-end">
                    <div className="max-w-[82%] rounded-[12px] bg-[var(--accent)] px-4 py-2.5 text-[13.5px] text-white whitespace-pre-wrap shadow-sm">
                      {um.content}
                    </div>
                    {um.memoryEvents && um.memoryEvents.length > 0 && (
                      <div className="flex flex-wrap justify-end gap-1.5 max-w-[90%]">
                        {um.memoryEvents.map((ev, j) => {
                          const targetId = ev.memoryId ?? ev.factId;
                          return (
                            <span
                              key={j}
                              className={cn(
                                "inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-[11.5px]",
                                ev.type === "SAFETY_SKIP"
                                  ? "border-amber-500/40 bg-amber-500/10 text-amber-800 dark:text-amber-300"
                                  : ev.type === "VAGUE" || ev.type === "SUGGESTED"
                                    ? "border-amber-500/40 bg-amber-500/5 text-[var(--text)]"
                                    : "border-[var(--border)] bg-[var(--panel)] text-[var(--text)]",
                              )}
                            >
                              {ev.type === "SAFETY_SKIP" && <ShieldAlert className="h-3 w-3 text-amber-600" />}
                              <span>{ev.summary}</span>
                              {ev.type === "SAVED" && targetId && (
                                <button
                                  type="button"
                                  onClick={() => handleUndoChip(targetId)}
                                  className="inline-flex items-center gap-0.5 font-medium text-[var(--accent)] hover:underline bg-transparent border-0 p-0 cursor-pointer"
                                >
                                  <Undo2 className="h-3 w-3" /> Undo
                                </button>
                              )}
                              {ev.type === "VAGUE" && targetId && (
                                <button
                                  type="button"
                                  onClick={() => handleConfirmVagueChip(targetId)}
                                  className="inline-flex items-center gap-0.5 font-medium text-[var(--success)] hover:underline bg-transparent border-0 p-0 cursor-pointer"
                                >
                                  <Check className="h-3 w-3" /> Confirm
                                </button>
                              )}
                              {ev.type === "SUGGESTED" && (
                                <>
                                  <button
                                    type="button"
                                    onClick={() => handleSuggestionChip(um.id, ev, true)}
                                    className="font-medium text-[var(--success)] hover:underline bg-transparent border-0 p-0 cursor-pointer"
                                  >
                                    Yes
                                  </button>
                                  <button
                                    type="button"
                                    onClick={() => handleSuggestionChip(um.id, ev, false)}
                                    className="font-medium text-[var(--text-muted)] hover:underline bg-transparent border-0 p-0 cursor-pointer"
                                  >
                                    No
                                  </button>
                                </>
                              )}
                            </span>
                          );
                        })}
                      </div>
                    )}
                  </div>
                );
              }

              const cols = block.messages.length;
              return (
                <div
                  key={`grp-${idx}`}
                  className={cn(
                    "grid gap-3",
                    cols === 1 ? "grid-cols-1" : cols === 2 ? "grid-cols-1 md:grid-cols-2" : "grid-cols-1 md:grid-cols-2 xl:grid-cols-3",
                  )}
                >
                  {block.messages.map((m) => {
                    const failed = m.status === "FAILED" || m.status === "TIMEOUT";
                    const missingFin = selectedPrompt?.category?.toLowerCase() === "finance"
                      ? detectMissingFinanceKeys(m.content, memKeys.data ?? [])
                      : [];
                    return (
                      <Card key={m.id} className={cn("min-w-0", failed && "border-[var(--error)]/40")}>
                        <CardHeader className="flex-row items-center justify-between gap-2 border-b border-[var(--border)] px-4 py-2.5">
                          <div className="flex items-center gap-2 min-w-0 flex-wrap">
                            {m.providerCode && (
                              <ProviderBadge providerCode={m.providerCode} modelIdentifier={m.modelIdentifier ?? ""} />
                            )}
                            <span className="font-medium text-[13px] truncate">{m.modelDisplayName ?? "Assistant"}</span>
                            {m.demo && <Badge tone="accent" mono>DEMO</Badge>}
                            {m.outputFormat === "JSON" && (
                              <Badge tone={m.schemaValidationStatus === "INVALID" || m.jsonParseStatus === "INVALID" ? "warning" : "success"}>
                                {m.schemaValidationStatus === "VALID" ? "Valid JSON" : "Check JSON"}
                              </Badge>
                            )}
                          </div>
                          {cols > 1 && m.modelId && (
                            <Button
                              size="sm"
                              variant="ghost"
                              className="h-7 text-[11.5px]"
                              onClick={() => continueWithModel(m.modelId!)}
                            >
                              Continue with this model
                            </Button>
                          )}
                        </CardHeader>

                        <CardContent className="p-4 space-y-3">
                          {failed ? (
                            <Alert tone="error" className="flex items-center justify-between gap-2 text-[12.5px]">
                              <span className="flex items-center gap-1.5">
                                <AlertCircle className="h-4 w-4 shrink-0" />
                                {m.errorMessage || `Model ${m.status.toLowerCase()}`}
                              </span>
                              <Button size="sm" variant="outline" onClick={() => retryFailedMessage(m)}>
                                <RefreshCw className="h-3.5 w-3.5" /> Retry
                              </Button>
                            </Alert>
                          ) : m.outputFormat === "JSON" || m.rawJson ? (
                            <div className="space-y-2">
                              {m.schemaErrors && m.schemaErrors.length > 0 && (
                                <Alert tone="warn" className="text-[12px]">
                                  Schema errors: {m.schemaErrors.join("; ")}
                                </Alert>
                              )}
                              <AnswerView
                                text={m.content}
                                defaultMode="json"
                                downloadFilename={`ask-reply-${m.id}`}
                                storageKey={`ask-${m.id}`}
                              />
                            </div>
                          ) : (
                            <Markdown text={m.content} />
                          )}

                          {/* Grounded Citations & Finance Number Verification */}
                          {!failed && (m.citations.length > 0 || (selectedPrompt?.category?.toLowerCase() === "finance" && m.verification)) && (
                            <div className="flex flex-wrap items-center gap-1.5 pt-1">
                              {m.citations.map((c) => (
                                <Badge key={c.refId} tone={c.kind === "CALCULATED" ? "accent" : "neutral"} title={c.detail}>
                                  [{c.refId}] {c.label}
                                </Badge>
                              ))}
                              {selectedPrompt?.category?.toLowerCase() === "finance" && m.verification && (
                                <Badge tone={m.verification.allVerified ? "success" : "warning"}>
                                  {m.verification.allVerified ? (
                                    <><ShieldCheck className="h-3 w-3 mr-0.5 inline" /> Verified figures</>
                                  ) : (
                                    <><AlertTriangle className="h-3 w-3 mr-0.5 inline" /> Unverified: {m.verification.unverifiedNumbers.join(", ")}</>
                                  )}
                                </Badge>
                              )}
                            </div>
                          )}

                          {missingFin.length > 0 && (
                            <div className="flex flex-wrap items-center gap-1.5">
                              {missingFin.map((fk) => (
                                <Button
                                  key={fk.key}
                                  size="sm"
                                  variant="outline"
                                  className="h-6 text-[11px]"
                                  onClick={() => {
                                    setQuickAddKey(fk);
                                    setQuickAddVal("");
                                  }}
                                >
                                  <Plus className="h-3 w-3" /> Add {fk.label}
                                </Button>
                              ))}
                            </div>
                          )}

                          {/* Muted OpenRouter Footer + Rating */}
                          <div className="flex flex-wrap items-center justify-between gap-2 border-t border-[var(--border)] pt-2 text-[11px] font-mono text-[var(--text-muted)]">
                            <span className="break-words">
                              {m.modelIdentifier ?? "model"} · {fmtNum(m.inputTokens ?? 0)}/{fmtNum(m.outputTokens ?? 0)}/
                              {fmtNum((m.inputTokens ?? 0) + (m.outputTokens ?? 0))} tok · {fmtUsd(m.cost ?? 0)} ·{" "}
                              {formatDuration(m.latencyMs)}
                              {m.ttftMs != null && ` · TTFT ${m.ttftMs}ms`} · {m.status}
                            </span>
                            {!failed && (
                              <div className="flex items-center gap-1">
                                <button
                                  type="button"
                                  title="Good answer"
                                  onClick={() => rateMessage(m, 1)}
                                  className={cn(
                                    "rounded p-1 bg-transparent border-0 cursor-pointer",
                                    m.rating === true ? "text-[var(--success)]" : "text-[var(--text-muted)] hover:text-[var(--text)]",
                                  )}
                                >
                                  <ThumbsUp className="h-3.5 w-3.5" />
                                </button>
                                <button
                                  type="button"
                                  title="Poor answer"
                                  onClick={() => rateMessage(m, -1)}
                                  className={cn(
                                    "rounded p-1 bg-transparent border-0 cursor-pointer",
                                    m.rating === false ? "text-[var(--error)]" : "text-[var(--text-muted)] hover:text-[var(--text)]",
                                  )}
                                >
                                  <ThumbsDown className="h-3.5 w-3.5" />
                                </button>
                              </div>
                            )}
                          </div>
                        </CardContent>
                      </Card>
                    );
                  })}
                </div>
              );
            })}

            {/* Live Streaming Placeholders */}
            {pendingUserText && (
              <div className="flex flex-col items-end">
                <div className="max-w-[82%] rounded-[12px] bg-[var(--accent)] px-4 py-2.5 text-[13.5px] text-white">
                  {pendingUserText}
                </div>
              </div>
            )}
            {Object.keys(streamingByModel).length > 0 && (
              <div
                className={cn(
                  "grid gap-3",
                  Object.keys(streamingByModel).length === 1 ? "grid-cols-1" : "grid-cols-1 lg:grid-cols-2",
                )}
              >
                {Object.entries(streamingByModel).map(([idStr, st]) => {
                  const mod = usableModels.find((m) => m.id === Number(idStr));
                  return (
                    <Card key={idStr}>
                      <CardHeader className="flex-row items-center justify-between border-b border-[var(--border)] px-4 py-2">
                        <span className="font-medium text-[13px]">{mod?.displayName ?? "Streaming…"}</span>
                        <span className="font-mono text-[11px] text-[var(--text-muted)]">
                          {st.status} {st.ttftMs != null && `· TTFT ${st.ttftMs}ms`}
                        </span>
                      </CardHeader>
                      <CardContent className="p-4 text-[13px]">
                        {st.content ? <Markdown text={st.content} /> : <span className="text-[var(--text-muted)]">Thinking…</span>}
                      </CardContent>
                    </Card>
                  );
                })}
              </div>
            )}
            <div ref={threadEndRef} />
          </div>
        )}

        {/* Quick Inline Finance Add Dialog Bar */}
        {quickAddKey && (
          <Card className="border-[var(--accent)]/40">
            <CardContent className="flex flex-wrap items-center gap-2 p-3">
              <span className="text-[12.5px] font-medium">Add {quickAddKey.label}:</span>
              <Input
                className="h-8 w-56"
                placeholder="e.g. 50000"
                value={quickAddVal}
                onChange={(e) => setQuickAddVal(e.target.value)}
              />
              <Button size="sm" onClick={submitQuickAddFinance} disabled={quickAddSaving}>Save</Button>
              <Button size="sm" variant="ghost" onClick={() => setQuickAddKey(null)}>Cancel</Button>
            </CardContent>
          </Card>
        )}

        {/* Composer */}
        <Card>
          <CardContent className="p-3 space-y-2">
            <div className="flex items-end gap-2">
              <Textarea
                rows={2}
                value={followUp}
                onChange={(e) => setFollowUp(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === "Enter" && !e.shiftKey) {
                    e.preventDefault();
                    submitComposer();
                  }
                }}
                placeholder={activeConv ? "Ask a follow-up…" : "Type a message to chat immediately…"}
              />
              {busy ? (
                <Button type="button" variant="outline" onClick={() => abortRef.current?.abort()}>
                  <Square className="h-4 w-4" /> Stop
                </Button>
              ) : (
                <Button
                  type="button"
                  onClick={submitComposer}
                  disabled={!followUp.trim() || selectedModelIds.length === 0 || !selectedPrompt}
                >
                  <Send className="h-4 w-4" /> Send
                </Button>
              )}
            </div>

            {estimate && (
              <div className="flex flex-wrap items-center justify-between gap-2 text-[11px] font-mono text-[var(--text-muted)]">
                <div className="flex flex-wrap items-center gap-2">
                  <span>
                    Pre-send est: ~{fmtNum(estimate.inputTokens)} in + ~{fmtNum(estimate.models[0]?.expectedOutputTokens ?? 0)} out tok ·{" "}
                    {fmtUsd(estimate.expectedTotal)} (max {fmtUsd(estimate.maxTotal)})
                  </span>
                  {estimate.models.length > 1 && (
                    <span>
                      ({estimate.models.map((em) => `${em.displayName}: ${fmtUsd(em.expectedCost ?? 0)}`).join(" | ")})
                    </span>
                  )}
                </div>
                {estimate.models.some((em) => em.contextWindowError) && (
                  <span className="text-[var(--error)]">Context window warning!</span>
                )}
              </div>
            )}
          </CardContent>
        </Card>
      </div>
    </div>
  );
}
