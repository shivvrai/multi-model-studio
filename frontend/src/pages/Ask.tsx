import { useEffect, useMemo, useRef, useState } from "react";
import { Link } from "react-router-dom";
import {
  AlertCircle,
  AlertTriangle,
  ArrowDown,
  Award,
  BarChart3,
  Brain,
  Check,
  CheckCircle2,
  ChevronDown,
  ChevronUp,
  Compass,
  EyeOff,
  FlaskConical,
  MessageSquarePlus,
  PanelLeft,
  Pencil,
  Pin,
  PinOff,
  Plus,
  RefreshCw,
  Scale,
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
import { del, get, patch, post, put, streamSse } from "../api";
import { useAuth } from "../auth";
import AnswerView from "../components/AnswerView";
import Markdown from "../components/Markdown";
import { Alert } from "../components/ui/alert";
import { Badge, ProviderBadge } from "../components/ui/badge";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardHeader } from "../components/ui/card";
import { Input, Label, Textarea } from "../components/ui/input";
import { NativeSelect } from "../components/ui/select";
import { useToast } from "../components/ui/toast";
import { variableHelp, variableLabel, variableType } from "../lib/ask";
import { cn, providerLabel } from "../lib/utils";
import type {
  AskConversation,
  AskEstimate,
  AskMessage,
  AskSpend,
  ConsumerPrompt,
  PersonalAssistant,
  MemoryEvent,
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

function starterPromptsFor(assistant?: ConsumerPrompt | null): string[] {
  const cat = (assistant?.category ?? "").toLowerCase();
  if (cat === "science") {
    return [
      "Explain osmosis in simple terms",
      "Why does ice float on liquid water?",
      "Give me 2 active-recall study tips",
    ];
  }
  if (cat === "personal" || cat === "personal life") {
    return [
      "Help me plan a focused 2-hour evening routine",
      "How do I balance study and work without burning out?",
      "Suggest 3 small habits I can start this week",
    ];
  }
  if (cat === "finance") {
    return [
      "What is my monthly net pay and annual income?",
      "How do PF and TDS affect take-home pay?",
      "What savings rate should I target each month?",
    ];
  }
  return [
    "Summarize key priorities for my week cleanly",
    "Draft a concise update message for my team",
    "Help me brainstorm practical next steps",
  ];
}

interface JudgeTurnVerdict {
  bestModelId: number | null;
  summary: string;
  demo: boolean;
  judgeModelName?: string | null;
  ratings: { key: number; label: string; score: number; reason: string }[];
}

type ThreadBlock =
  | { kind: "USER"; message: AskMessage }
  | { kind: "ASSISTANT_GROUP"; userMessageId: number | null; messages: AskMessage[] };

function groupMessages(messages: AskMessage[]): ThreadBlock[] {
  const out: ThreadBlock[] = [];
  let lastUserId: number | null = null;
  for (const m of messages) {
    if (m.role === "USER") {
      lastUserId = m.id;
      out.push({ kind: "USER", message: m });
    } else {
      const last = out[out.length - 1];
      if (last && last.kind === "ASSISTANT_GROUP") {
        last.messages.push(m);
      } else {
        out.push({ kind: "ASSISTANT_GROUP", userMessageId: lastUserId, messages: [m] });
      }
    }
  }
  return out;
}

export default function Ask() {
  const { has } = useAuth();
  const { success, error: toastError } = useToast();

  const assistants = useLoad(() => get<ConsumerPrompt[]>("/api/ask/assistants"), []);
  const models = useLoad(() => get<Model[]>("/api/models"), []);
  const memSettings = useLoad(() => get<MemorySettings>("/api/memory/settings"), []);
  const conversations = useLoad(() => get<AskConversation[]>("/api/ask/conversations"), []);
  const spend = useLoad(() => get<AskSpend>("/api/ask/spend"), []);

  const [selectedPromptId, setSelectedPromptId] = useState<number | null>(null);
  const [values, setValues] = useState<Record<string, string>>({});
  const [prefilledKeys, setPrefilledKeys] = useState<Record<string, boolean>>({});
  const [showOptionalFields, setShowOptionalFields] = useState(false);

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
  const [messageInput, setMessageInput] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);

  const [estimate, setEstimate] = useState<AskEstimate | null>(null);
  const [verdictsByUserMsg, setVerdictsByUserMsg] = useState<Record<number, JudgeTurnVerdict>>({});
  const [judgingUserMsgId, setJudgingUserMsgId] = useState<number | null>(null);
  const [rubricPromptOpenFor, setRubricPromptOpenFor] = useState<number | null>(null);
  const [customRubric, setCustomRubric] = useState("");
  const [expandedMemTurns, setExpandedMemTurns] = useState<Record<number, boolean>>({});
  const [expandedCitations, setExpandedCitations] = useState<Record<number, boolean>>({});
  const [historyOpen, setHistoryOpen] = useState(false);
  const [msgViewMode, setMsgViewMode] = useState<Record<number, "TEXT" | "JSON">>({});
  const [assistantModalMode, setAssistantModalMode] = useState<"create" | "edit" | null>(null);
  const [editingAssistantId, setEditingAssistantId] = useState<number | null>(null);
  const [paName, setPaName] = useState("");
  const [paDesc, setPaDesc] = useState("");
  const [paSystemPrompt, setPaSystemPrompt] = useState("");
  const [paMemoryWrite, setPaMemoryWrite] = useState(true);
  const [paBusy, setPaBusy] = useState(false);
  const [renamingConvId, setRenamingConvId] = useState<number | null>(null);
  const [renameDraft, setRenameDraft] = useState("");
  const [selectedJudgeModelId, setSelectedJudgeModelId] = useState<string>("");

  const abortRef = useRef<AbortController | null>(null);
  const threadEndRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => () => abortRef.current?.abort(), []);

  const usableModels = useMemo(() => (models.data ?? []).filter((m) => m.usable), [models.data]);

  useEffect(() => {
    if (!selectedPromptId && assistants.data && assistants.data.length > 0) {
      setSelectedPromptId(assistants.data[0].id);
    }
  }, [assistants.data, selectedPromptId]);

  useEffect(() => {
    if (usableModels.length > 0 && selectedModelIds.length === 0) {
      setSelectedModelIds([usableModels[0].id]);
    }
  }, [usableModels, selectedModelIds.length]);

  const selectedPrompt = useMemo(
    () => (assistants.data ?? []).find((p) => p.id === (activeConv?.promptId ?? selectedPromptId)) ?? null,
    [assistants.data, activeConv?.promptId, selectedPromptId],
  );

  useEffect(() => {
    if (selectedPrompt && !activeConv) {
      setOutputFormat(selectedPrompt.outputFormat === "JSON" ? "JSON" : "TEXT");
      setShowOptionalFields(false);
    }
  }, [selectedPrompt?.id, activeConv]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    if (!selectedPrompt || activeConv) return;
    if (temporaryMode) {
      setPrefilledKeys({});
      setValues(initialValuesFor(selectedPrompt.variables, {}));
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
    const t = setTimeout(() => {
      post<AskEstimate>("/api/ask/estimate", {
        conversationId: activeConv?.id ?? null,
        promptId: selectedPrompt.id,
        modelIds: selectedModelIds,
        values: activeConv ? {} : values,
        content: messageInput,
        responseDetail: detail,
        outputFormat,
        temporary: activeConv ? activeConv.temporary : temporaryMode,
      })
        .then(setEstimate)
        .catch(() => {});
    }, 260);
    return () => clearTimeout(t);
  }, [selectedPrompt?.id, activeConv?.id, selectedModelIds, detail, outputFormat, messageInput, values, temporaryMode]); // eslint-disable-line react-hooks/exhaustive-deps

  const assistantsByCategory = useMemo(() => {
    const groups = new Map<string, ConsumerPrompt[]>();
    for (const a of assistants.data ?? []) {
      const cat = a.personal ? "My assistants" : a.category?.trim() || "Other";
      const arr = groups.get(cat) ?? [];
      arr.push(a);
      groups.set(cat, arr);
    }
    return [...groups.entries()];
  }, [assistants.data]);

  const nonQuestionVars = useMemo(
    () => (selectedPrompt?.variables ?? []).filter((v) => v.name !== "question"),
    [selectedPrompt],
  );

  function openCreatePersonalAssistant() {
    setAssistantModalMode("create");
    setEditingAssistantId(null);
    setPaName("");
    setPaDesc("");
    setPaSystemPrompt("");
    setPaMemoryWrite(true);
  }

  async function openEditPersonalAssistant(id: number) {
    try {
      const list = await get<PersonalAssistant[]>("/api/ask/personal-assistants");
      const found = list.find((item) => item.id === id);
      if (!found) {
        toastError("Personal assistant not found");
        return;
      }
      setAssistantModalMode("edit");
      setEditingAssistantId(found.id);
      setPaName(found.name);
      setPaDesc(found.description ?? "");
      setPaSystemPrompt(found.systemInstructions);
      setPaMemoryWrite(found.memoryWrite);
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function savePersonalAssistant() {
    if (!paName.trim() || !paSystemPrompt.trim()) {
      toastError("Name and system prompt are required");
      return;
    }
    setPaBusy(true);
    try {
      let saved: PersonalAssistant;
      if (assistantModalMode === "edit" && editingAssistantId != null) {
        saved = await put<PersonalAssistant>(`/api/ask/personal-assistants/${editingAssistantId}`, {
          name: paName.trim(),
          description: paDesc.trim(),
          systemInstructions: paSystemPrompt.trim(),
          memoryWrite: paMemoryWrite,
        });
        success("Updated your personal assistant");
      } else {
        saved = await post<PersonalAssistant>("/api/ask/personal-assistants", {
          name: paName.trim(),
          description: paDesc.trim(),
          systemInstructions: paSystemPrompt.trim(),
          memoryWrite: paMemoryWrite,
        });
        success("Created your personal assistant");
      }
      await assistants.reload();
      await switchAssistant(saved.id);
      setAssistantModalMode(null);
    } catch (e) {
      toastError((e as Error).message);
    } finally {
      setPaBusy(false);
    }
  }

  async function removePersonalAssistant() {
    if (editingAssistantId == null) return;
    setPaBusy(true);
    try {
      await del(`/api/ask/personal-assistants/${editingAssistantId}`);
      success("Deleted personal assistant");
      setAssistantModalMode(null);
      const remaining = (assistants.data ?? []).filter((a) => a.id !== editingAssistantId);
      await assistants.reload();
      if (selectedPromptId === editingAssistantId && remaining.length > 0) {
        await switchAssistant(remaining[0].id);
      }
    } catch (e) {
      toastError((e as Error).message);
    } finally {
      setPaBusy(false);
    }
  }

  function toggleModel(id: number) {
    setSelectedModelIds((prev) => {
      if (prev.includes(id)) {
        if (prev.length === 1) return prev;
        return prev.filter((x) => x !== id);
      }
      if (prev.length >= 4) {
        toastError("Select at most 4 models");
        return prev;
      }
      return [...prev, id];
    });
  }

  async function switchAssistant(pid: number) {
    setSelectedPromptId(pid);
    if (activeConv) {
      try {
        const updated = await put<AskConversation>(`/api/ask/conversations/${activeConv.id}/assistant`, {
          promptId: pid,
        });
        setActiveConv(updated);
      } catch (e) {
        toastError((e as Error).message);
      }
    } else {
      startNewChat(pid);
    }
  }

  function startNewChat(nextPromptId?: number, asTemporary?: boolean) {
    abortRef.current?.abort();
    setBusy(false);
    setStreamingByModel({});
    setPendingUserText(null);
    setActiveConv(null);
    setError(null);
    setMessageInput("");
    setVerdictsByUserMsg({});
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

  async function submitMessage(overrideText?: string) {
    const text = (overrideText ?? messageInput).trim();
    if (!text || busy) return;
    setMessageInput("");
    if (!activeConv) {
      if (!selectedPrompt || selectedModelIds.length === 0) return;
      setBusy(true);
      setError(null);
      try {
        const res = await post<{ conversation: AskConversation }>("/api/ask/conversations", {
          promptId: selectedPrompt.id,
          modelIds: selectedModelIds,
          values: { ...values, question: text },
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
      await conversations.reload();
      await spend.reload();
      success("Retried model answer");
    } catch (e) {
      toastError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  async function saveRenameConversation(convId: number) {
    const title = renameDraft.trim();
    if (!title) return;
    try {
      const updated = await patch<AskConversation>(`/api/ask/conversations/${convId}`, { title });
      if (activeConv?.id === convId) setActiveConv(updated);
      setRenamingConvId(null);
      await conversations.reload();
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function togglePinConversation(c: AskConversation) {
    try {
      const updated = await patch<AskConversation>(`/api/ask/conversations/${c.id}`, { pinned: !c.pinned });
      if (activeConv?.id === c.id) setActiveConv(updated);
      await conversations.reload();
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function runJudgeTurn(userMsgId: number, rubric?: string) {
    if (!activeConv) return;
    setJudgingUserMsgId(userMsgId);
    try {
      const verdict = await post<JudgeTurnVerdict>(
        `/api/ask/conversations/${activeConv.id}/turns/${userMsgId}/judge`,
        {
          judgeModelId: selectedJudgeModelId ? Number(selectedJudgeModelId) : null,
          rubric: rubric?.trim() || null,
        },
      );
      setVerdictsByUserMsg((prev) => ({ ...prev, [userMsgId]: verdict }));
      setRubricPromptOpenFor(null);
      await conversations.reload();
      await spend.reload();
    } catch (e) {
      toastError((e as Error).message);
    } finally {
      setJudgingUserMsgId(null);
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

  const threadBlocks = useMemo(() => groupMessages(activeConv?.messages ?? []), [activeConv?.messages]);
  const selectedModelsList = useMemo(
    () => selectedModelIds.map((id) => usableModels.find((m) => m.id === id)).filter((m): m is Model => !!m),
    [selectedModelIds, usableModels],
  );
  const canSeeProLinks = has("ADMIN", "PROMPT_CREATOR", "ANALYST");

  if (assistants.loading || models.loading) return <Spinner />;

  const AssistantIcon = categoryIcon(selectedPrompt?.category);
  const starters = starterPromptsFor(selectedPrompt);

  return (
    <div className="flex flex-col md:flex-row gap-4 items-start w-full">
      {/* Collapsible Left History Drawer (hidden by default for full-width chat) */}
      {historyOpen && (
        <aside className="w-full md:w-[230px] shrink-0 rounded-[10px] border border-[var(--border)] bg-[var(--panel)] p-3 space-y-3 md:sticky md:top-16">
          <div className="flex items-center justify-between gap-1.5">
            <Button size="sm" className="flex-1 justify-start" onClick={() => startNewChat(undefined, false)}>
              <MessageSquarePlus className="h-4 w-4" /> New chat
            </Button>
            <button
              type="button"
              onClick={() => setHistoryOpen(false)}
              className="rounded p-1 text-[var(--text-muted)] hover:text-[var(--text)] bg-transparent border-0 cursor-pointer"
              title="Hide history"
            >
              <X className="h-4 w-4" />
            </button>
          </div>

          <div className="space-y-1">
            <div className="text-[11px] font-medium uppercase tracking-wider text-[var(--text-muted)] px-1">
              Recent chats
            </div>
            {conversations.loading ? (
              <div className="py-4 text-center text-[12px] text-[var(--text-muted)]">Loading…</div>
            ) : (conversations.data ?? []).length === 0 ? (
              <div className="rounded-[6px] border border-dashed border-[var(--border)] p-3 text-[12px] text-[var(--text-muted)]">
                No chats yet. Start typing below.
              </div>
            ) : (
              <div className="max-h-[480px] overflow-y-auto space-y-1">
                {(conversations.data ?? []).map((c) => {
                  const active = activeConv?.id === c.id;
                  const totTok = (c.totalInputTokens ?? 0) + (c.totalOutputTokens ?? 0);
                  const isRenaming = renamingConvId === c.id;
                  return (
                    <div
                      key={c.id}
                      className={cn(
                        "group flex items-center justify-between gap-1.5 rounded-[6px] px-2 py-1.5 text-[12.5px] transition-colors",
                        active ? "bg-[var(--accent-soft)] text-[var(--text)] font-medium" : "hover:bg-[var(--panel-subtle)]",
                      )}
                    >
                      {isRenaming ? (
                        <div className="flex items-center gap-1 flex-1 min-w-0">
                          <Input
                            className="h-7 text-[12px] px-2 flex-1 min-w-0"
                            value={renameDraft}
                            autoFocus
                            onChange={(e) => setRenameDraft(e.target.value)}
                            onKeyDown={(e) => {
                              if (e.key === "Enter") saveRenameConversation(c.id);
                              if (e.key === "Escape") setRenamingConvId(null);
                            }}
                          />
                          <button
                            type="button"
                            title="Save title"
                            onClick={() => saveRenameConversation(c.id)}
                            className="text-[var(--success)] bg-transparent border-0 p-1 cursor-pointer"
                          >
                            <Check className="h-3.5 w-3.5" />
                          </button>
                          <button
                            type="button"
                            title="Cancel"
                            onClick={() => setRenamingConvId(null)}
                            className="text-[var(--text-muted)] bg-transparent border-0 p-1 cursor-pointer"
                          >
                            <X className="h-3.5 w-3.5" />
                          </button>
                        </div>
                      ) : (
                        <>
                          <button
                            type="button"
                            onClick={() => openConversation(c.id)}
                            className="min-w-0 flex-1 text-left bg-transparent border-0 p-0 cursor-pointer"
                          >
                            <div className="truncate flex items-center gap-1">
                              {c.pinned && <Pin className="h-3 w-3 shrink-0 text-[var(--accent)]" />}
                              {c.temporary && <EyeOff className="h-3 w-3 shrink-0 text-[var(--text-muted)]" />}
                              <span className="truncate">{c.title}</span>
                            </div>
                            <div className="truncate text-[11px] text-[var(--text-muted)]">
                              {fmtNum(totTok)} tok · {fmtUsd(c.totalCost ?? 0)}
                            </div>
                          </button>
                          <div className="flex items-center shrink-0 opacity-70 group-hover:opacity-100">
                            <button
                              type="button"
                              title={c.pinned ? "Unpin chat" : "Pin chat"}
                              onClick={() => togglePinConversation(c)}
                              className={cn(
                                "bg-transparent border-0 p-1 cursor-pointer",
                                c.pinned ? "text-[var(--accent)]" : "text-[var(--text-muted)] hover:text-[var(--text)]",
                              )}
                            >
                              {c.pinned ? <PinOff className="h-3.5 w-3.5" /> : <Pin className="h-3.5 w-3.5" />}
                            </button>
                            <button
                              type="button"
                              title="Rename chat"
                              onClick={() => {
                                setRenamingConvId(c.id);
                                setRenameDraft(c.title);
                              }}
                              className="text-[var(--text-muted)] hover:text-[var(--text)] bg-transparent border-0 p-1 cursor-pointer"
                            >
                              <Pencil className="h-3.5 w-3.5" />
                            </button>
                            <button
                              type="button"
                              title="Delete chat"
                              onClick={() => deleteConv(c.id)}
                              className="text-[var(--text-muted)] hover:text-[var(--error)] bg-transparent border-0 p-1 cursor-pointer"
                            >
                              <Trash2 className="h-3.5 w-3.5" />
                            </button>
                          </div>
                        </>
                      )}
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        </aside>
      )}

      {/* Main Chat Workspace */}
      <div className="flex flex-1 flex-col gap-3 min-w-0 w-full">
        {/* Minimal ChatGPT-style Top Bar */}
        <div className="flex flex-wrap items-center justify-between gap-2 px-1">
          <div className="flex items-center gap-2">
            <Button
              type="button"
              size="sm"
              variant={historyOpen ? "default" : "outline"}
              className="h-8 text-[12px]"
              onClick={() => setHistoryOpen((o) => !o)}
            >
              <PanelLeft className="h-3.5 w-3.5" /> History
            </Button>
            <Button
              type="button"
              size="sm"
              variant="outline"
              className="h-8 text-[12px]"
              onClick={() => startNewChat(undefined, false)}
            >
              <MessageSquarePlus className="h-3.5 w-3.5" /> New chat
            </Button>
          </div>
          <div className="flex items-center gap-2">
            {canSeeProLinks && (
              <>
                <Link
                  to="/evals"
                  className="inline-flex items-center gap-1 rounded-[6px] border border-[var(--border)] px-2 py-1 text-[11.5px] text-[var(--text-muted)] hover:text-[var(--text)] hover:bg-[var(--panel-subtle)] no-underline"
                >
                  <CheckCircle2 className="h-3.5 w-3.5" /> Evals
                </Link>
                <Link
                  to="/usage"
                  className="inline-flex items-center gap-1 rounded-[6px] border border-[var(--border)] px-2 py-1 text-[11.5px] text-[var(--text-muted)] hover:text-[var(--text)] hover:bg-[var(--panel-subtle)] no-underline"
                >
                  <BarChart3 className="h-3.5 w-3.5" /> Analytics
                </Link>
              </>
            )}
            <Link
              to="/memory"
              className="inline-flex items-center gap-1 rounded-[6px] border border-[var(--border)] px-2.5 py-1 text-[11.5px] text-[var(--text)] hover:bg-[var(--panel-subtle)] no-underline"
            >
              <Brain className="h-3.5 w-3.5 text-[var(--accent)]" /> Memory
            </Link>
          </div>
        </div>

        {/* Minimal Status Notices */}
        {memSettings.data && !memSettings.data.memoryEnabled && (
          <Alert tone="warn" className="text-[12.5px]">
            Memory is paused.{" "}
            <Link to="/memory" className="underline font-medium">Turn ON in Manage memory</Link>.
          </Alert>
        )}
        {(activeConv ? activeConv.temporary : temporaryMode) && (
          <Alert tone="info" className="text-[12.5px]">
            <strong>Temporary chat</strong> — memory off, automatically deleted after 24 hours.
          </Alert>
        )}
        {!consentDismissed && memSettings.data?.memoryEnabled && !(activeConv?.temporary || temporaryMode) && (
          <Alert tone="info" className="flex items-center justify-between gap-3 text-[12.5px]">
            <span>
              I&apos;ll remember helpful things you tell me to personalize future chats. Manage or delete them anytime in{" "}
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

        {/* Calm ChatGPT-style Empty State (NO 9-card grid, NO second form) */}
        {!activeConv && threadBlocks.length === 0 && !pendingUserText && (
          <div className="flex flex-col items-center justify-center rounded-[12px] border border-dashed border-[var(--border)] bg-[var(--panel)]/60 px-6 py-10 text-center space-y-3">
            <div className="inline-flex h-11 w-11 items-center justify-center rounded-full bg-[var(--accent-soft)] text-[var(--accent)]">
              <AssistantIcon className="h-5 w-5" />
            </div>
            <div className="space-y-1 max-w-md">
              <h2 className="m-0 text-[20px] font-semibold text-[var(--text)]">
                {selectedPrompt?.name ?? "How can I help today?"}
              </h2>
              {selectedPrompt?.description && (
                <p className="m-0 text-[13px] text-[var(--text-muted)]">{selectedPrompt.description}</p>
              )}
            </div>
            <div className="flex flex-wrap justify-center gap-2 pt-1 max-w-xl">
              {starters.map((s) => (
                <button
                  key={s}
                  type="button"
                  onClick={() => setMessageInput(s)}
                  className="rounded-full border border-[var(--border)] bg-[var(--panel)] px-3 py-1.5 text-[12.5px] text-[var(--text)] hover:border-[var(--accent)] hover:bg-[var(--accent-soft)] transition-colors cursor-pointer"
                >
                  {s}
                </button>
              ))}
            </div>
          </div>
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
                    {um.memoryEvents && um.memoryEvents.length > 0 && (() => {
                      const actionEvents = um.memoryEvents.filter(
                        (ev) => ev.type === "SUGGESTED" || ev.type === "VAGUE" || ev.type === "SAFETY_SKIP",
                      );
                      const notedEvents = um.memoryEvents.filter(
                        (ev) => ev.type !== "SUGGESTED" && ev.type !== "VAGUE" && ev.type !== "SAFETY_SKIP",
                      );
                      const isExpanded = !!expandedMemTurns[um.id];
                      const visibleEvents = isExpanded ? um.memoryEvents : actionEvents;
                      return (
                        <div className="flex flex-col items-end gap-1 max-w-[90%]">
                          {notedEvents.length > 0 && (
                            <button
                              type="button"
                              onClick={() => setExpandedMemTurns((prev) => ({ ...prev, [um.id]: !prev[um.id] }))}
                              className="inline-flex items-center gap-1 rounded-full border border-[var(--border)] bg-[var(--panel-subtle)]/70 px-2.5 py-0.5 text-[11px] text-[var(--text-muted)] hover:text-[var(--text)] cursor-pointer"
                              title="View what was saved to your memory from this message"
                            >
                              <Brain className="h-3 w-3" />
                              <span>Noted ({notedEvents.length})</span>
                              {isExpanded ? <ChevronUp className="h-3 w-3" /> : <ChevronDown className="h-3 w-3" />}
                            </button>
                          )}
                          {visibleEvents.length > 0 && (
                            <div className="flex flex-wrap justify-end gap-1.5">
                              {visibleEvents.map((ev, j) => {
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
                    })()}
                  </div>
                );
              }

              const cols = block.messages.length;
              const userTurnId = block.userMessageId;
              const verdict = userTurnId ? verdictsByUserMsg[userTurnId] : undefined;
              const canJudge = cols >= 2 && userTurnId && block.messages.filter((x) => x.status === "SUCCEEDED").length >= 2;

              return (
                <div key={`grp-${idx}`} className="space-y-2">
                  <div
                    className={cn(
                      "grid gap-3",
                      cols === 1 ? "grid-cols-1" : cols === 2 ? "grid-cols-1 md:grid-cols-2" : "grid-cols-1 md:grid-cols-2 xl:grid-cols-3",
                    )}
                  >
                    {block.messages.map((m) => {
                      const failed = m.status === "FAILED" || m.status === "TIMEOUT";
                      const judgeRating = verdict?.ratings.find((r) => r.key === m.modelId);
                      const isBest = !!verdict && verdict.bestModelId != null && verdict.bestModelId === m.modelId;
                      return (
                        <Card key={m.id} className={cn("min-w-0", failed && "border-[var(--error)]/40", isBest && "border-[var(--success)]")}>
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
                              {isBest && (
                                <Badge tone="success">
                                  <Award className="h-3 w-3 mr-0.5 inline" /> Best ({judgeRating?.score}/5)
                                </Badge>
                              )}
                              {!isBest && judgeRating && (
                                <Badge tone="neutral">{judgeRating.score}/5</Badge>
                              )}
                            </div>
                            <div className="flex items-center gap-1.5">
                              {!failed && (
                                <div
                                  role="group"
                                  aria-label="Response view"
                                  className="inline-flex h-6 rounded-[5px] border border-[var(--border)] bg-[var(--panel-subtle)] p-0.5 text-[10.5px]"
                                >
                                  {(["TEXT", "JSON"] as const).map((mode) => {
                                    const activeMode = msgViewMode[m.id] ?? (m.outputFormat === "JSON" || m.rawJson ? "JSON" : "TEXT");
                                    return (
                                      <button
                                        key={mode}
                                        type="button"
                                        onClick={() => setMsgViewMode((prev) => ({ ...prev, [m.id]: mode }))}
                                        className={cn(
                                          "rounded-[3px] px-1.5 font-medium border-0 cursor-pointer",
                                          activeMode === mode
                                            ? "bg-[var(--panel)] text-[var(--text)] shadow-sm"
                                            : "bg-transparent text-[var(--text-muted)]",
                                        )}
                                      >
                                        {mode === "TEXT" ? "Text" : "JSON"}
                                      </button>
                                    );
                                  })}
                                </div>
                              )}
                              {cols > 1 && m.modelId && (
                                <Button
                                  size="sm"
                                  variant="ghost"
                                  className="h-7 text-[11.5px]"
                                  onClick={() => continueWithModel(m.modelId!)}
                                >
                                  Continue
                                </Button>
                              )}
                            </div>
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
                            ) : (msgViewMode[m.id] ?? (m.outputFormat === "JSON" || m.rawJson ? "JSON" : "TEXT")) === "JSON" ? (
                              <div className="space-y-2">
                                {m.schemaErrors && m.schemaErrors.length > 0 && (
                                  <Alert tone="warn" className="text-[12px]">
                                    Schema errors: {m.schemaErrors.join("; ")}
                                  </Alert>
                                )}
                                <AnswerView
                                  text={JSON.stringify(
                                    {
                                      id: m.id,
                                      model: m.modelDisplayName,
                                      provider: m.providerCode,
                                      modelIdentifier: m.modelIdentifier,
                                      status: m.status,
                                      demo: m.demo,
                                      outputFormat: m.outputFormat,
                                      content: m.content,
                                      rawJson: m.rawJson,
                                      usage: {
                                        inputTokens: m.inputTokens,
                                        outputTokens: m.outputTokens,
                                        cost: m.cost,
                                        latencyMs: m.latencyMs,
                                        ttftMs: m.ttftMs,
                                      },
                                      citations: m.citations,
                                      verification: m.verification,
                                    },
                                    null,
                                    2,
                                  )}
                                  defaultMode="json"
                                  downloadFilename={`ask-reply-${m.id}`}
                                  storageKey={`ask-${m.id}`}
                                />
                              </div>
                            ) : (
                              <Markdown text={m.content} />
                            )}

                            {judgeRating && (
                              <div className="rounded-[6px] border border-[var(--border)] bg-[var(--panel-subtle)]/50 px-2.5 py-1.5 text-[11.5px] text-[var(--text-muted)]">
                                <strong>Judge rubric ({judgeRating.score}/5):</strong> {judgeRating.reason}
                              </div>
                            )}

                            {!failed && selectedPrompt?.category?.toLowerCase() === "finance" && m.verification && !m.verification.allVerified && (
                              <div className="flex flex-wrap items-center gap-1.5 pt-1">
                                <Badge tone="warning">
                                  <AlertTriangle className="h-3 w-3 mr-0.5 inline" /> Unverified: {m.verification.unverifiedNumbers.join(", ")}
                                </Badge>
                              </div>
                            )}

                            {!failed && !!expandedCitations[m.id] && (m.citations.length > 0 || (selectedPrompt?.category?.toLowerCase() === "finance" && m.verification)) && (
                              <div className="flex flex-wrap items-center gap-1.5 pt-1">
                                {m.citations.map((c) => (
                                  <Badge key={c.refId} tone={c.kind === "CALCULATED" ? "accent" : "neutral"} title={c.detail}>
                                    [{c.refId}] {c.label}
                                  </Badge>
                                ))}
                                {selectedPrompt?.category?.toLowerCase() === "finance" && m.verification && m.verification.allVerified && (
                                  <Badge tone="success">
                                    <ShieldCheck className="h-3 w-3 mr-0.5 inline" /> Verified figures
                                  </Badge>
                                )}
                              </div>
                            )}

                            {/* Explicit Input/Output Token & Estimated Cost Footer */}
                            <div className="flex flex-wrap items-center justify-between gap-2 border-t border-[var(--border)] pt-2 text-[11px] font-mono text-[var(--text-muted)]">
                              <span className="break-words">
                                In: {fmtNum(m.inputTokens ?? 0)} · Out: {fmtNum(m.outputTokens ?? 0)} tok ·{" "}
                                Cost: {fmtUsd(m.cost ?? 0)} · {formatDuration(m.latencyMs)}
                                {m.ttftMs != null && ` · TTFT ${m.ttftMs}ms`}
                              </span>
                              {!failed && (
                                <div className="flex items-center gap-1">
                                  {(m.citations.length > 0 || (selectedPrompt?.category?.toLowerCase() === "finance" && m.verification)) && (
                                    <button
                                      type="button"
                                      onClick={() => setExpandedCitations((prev) => ({ ...prev, [m.id]: !prev[m.id] }))}
                                      className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 font-sans text-[11px] text-[var(--text-muted)] hover:text-[var(--text)] hover:bg-[var(--panel-subtle)] border border-[var(--border)] bg-transparent cursor-pointer mr-1"
                                      title="Show which memories or calculations were referenced"
                                    >
                                      <Brain className="h-3 w-3" />
                                      {m.citations.length > 0 ? `Memory used (${m.citations.length})` : "Verified"}
                                    </button>
                                  )}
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

                  {/* Multi-model LLM-as-Judge Bar */}
                  {canJudge && (
                    <div className="flex flex-wrap items-center justify-between gap-2 px-1">
                      <div className="text-[12px] text-[var(--text-muted)]">
                        {verdict && (
                          <span>
                            {verdict.summary}
                            {verdict.judgeModelName && ` · Judged by ${verdict.judgeModelName}`}
                          </span>
                        )}
                      </div>
                      <div className="flex flex-wrap items-center gap-1.5">
                        {has("ADMIN") && usableModels.length > 0 && (
                          <NativeSelect
                            aria-label="Judge model"
                            className="h-7 text-[11.5px] max-w-[165px]"
                            value={selectedJudgeModelId}
                            onChange={(e) => setSelectedJudgeModelId(e.target.value)}
                            title="Select which model acts as Judge"
                          >
                            <option value="">Judge: Default</option>
                            {usableModels.map((jm) => (
                              <option key={jm.id} value={String(jm.id)}>
                                Judge: {jm.displayName}
                              </option>
                            ))}
                          </NativeSelect>
                        )}
                        {rubricPromptOpenFor === userTurnId && (
                          <Input
                            className="h-7 w-64 text-[12px]"
                            placeholder="Optional rubric (e.g. concise & accurate)"
                            value={customRubric}
                            onChange={(e) => setCustomRubric(e.target.value)}
                          />
                        )}
                        <Button
                          size="sm"
                          variant="outline"
                          className="h-7 text-[11.5px]"
                          onClick={() =>
                            setRubricPromptOpenFor(rubricPromptOpenFor === userTurnId ? null : userTurnId)
                          }
                        >
                          Rubric
                        </Button>
                        <Button
                          size="sm"
                          variant="outline"
                          className="h-7 text-[11.5px]"
                          disabled={judgingUserMsgId === userTurnId}
                          onClick={() => runJudgeTurn(userTurnId!, customRubric)}
                        >
                          <Scale className="h-3.5 w-3.5" />
                          {judgingUserMsgId === userTurnId ? "Judging…" : verdict ? "Re-judge" : "Judge best answer"}
                        </Button>
                      </div>
                    </div>
                  )}
                </div>
              );
            })}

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
                  Object.keys(streamingByModel).length === 1 ? "grid-cols-1" : "grid-cols-1 md:grid-cols-2",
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

        {threadBlocks.length > 0 && (
          <div className="flex justify-center">
            <button
              type="button"
              onClick={() => threadEndRef.current?.scrollIntoView({ behavior: "smooth" })}
              className="inline-flex items-center gap-1 rounded-full border border-[var(--border)] bg-[var(--panel)] px-3 py-1 text-[11.5px] text-[var(--text-muted)] hover:text-[var(--text)] shadow-sm cursor-pointer"
              title="Scroll to latest message"
            >
              <ArrowDown className="h-3.5 w-3.5" /> Scroll to bottom
            </button>
          </div>
        )}

        {/* ChatGPT-style Bottom Composer with Attached Controls */}
        <Card className="sticky bottom-2 z-20 shadow-md">
          <CardContent className="p-3 space-y-2">
            {!activeConv && nonQuestionVars.length > 0 && (
              <div className="space-y-2">
                <button
                  type="button"
                  onClick={() => setShowOptionalFields((v) => !v)}
                  className="inline-flex items-center gap-1 text-[12px] text-[var(--text-muted)] hover:text-[var(--text)] bg-transparent border-0 p-0 cursor-pointer"
                >
                  {showOptionalFields ? <ChevronUp className="h-3.5 w-3.5" /> : <ChevronDown className="h-3.5 w-3.5" />}
                  Optional details ({nonQuestionVars.length} fields)
                </button>
                {showOptionalFields && (
                  <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2 rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)]/40 p-3">
                    {nonQuestionVars.map((v) => {
                      const fieldType = variableType(v);
                      const isPrefilled = !!prefilledKeys[v.name];
                      return (
                        <div key={v.name}>
                          <div className="flex items-center justify-between gap-2 mb-1">
                            <Label htmlFor={`ask-v-${v.name}`}>{variableLabel(v)}</Label>
                            {isPrefilled && <Badge tone="accent">memory</Badge>}
                          </div>
                          {fieldType === "SELECT" ? (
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
                        </div>
                      );
                    })}
                  </div>
                )}
              </div>
            )}

            <div className="flex items-end gap-2">
              <Textarea
                rows={2}
                value={messageInput}
                onChange={(e) => setMessageInput(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === "Enter" && !e.shiftKey) {
                    e.preventDefault();
                    submitMessage();
                  }
                }}
                placeholder={selectedPrompt ? `Message ${selectedPrompt.name}…` : "Message assistant…"}
              />
              {busy ? (
                <Button type="button" variant="outline" onClick={() => abortRef.current?.abort()}>
                  <Square className="h-4 w-4" /> Stop
                </Button>
              ) : (
                <Button
                  type="button"
                  onClick={() => submitMessage()}
                  disabled={!messageInput.trim() || selectedModelIds.length === 0 || !selectedPrompt}
                >
                  <Send className="h-4 w-4" /> Send
                </Button>
              )}
            </div>

            <div className="flex flex-wrap items-center justify-between gap-2 pt-1 border-t border-[var(--border)]">
              <div className="flex flex-wrap items-center gap-1.5">
                {/* Assistant dropdown (always switchable mid-chat!) + personal prompt actions */}
                <div className="flex items-center gap-1">
                  <NativeSelect
                    aria-label="Assistant"
                    className="h-7 text-[11.5px] max-w-[180px]"
                    value={selectedPrompt?.id ?? ""}
                    onChange={(e) => {
                      const pid = Number(e.target.value);
                      if (pid) switchAssistant(pid);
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
                  <button
                    type="button"
                    onClick={openCreatePersonalAssistant}
                    className="inline-flex h-7 w-7 items-center justify-center rounded-[6px] border border-[var(--border)] bg-transparent text-[var(--text-muted)] hover:text-[var(--text)] hover:bg-[var(--panel-subtle)] cursor-pointer"
                    title="Create your own personal assistant (private to you)"
                  >
                    <Plus className="h-3.5 w-3.5" />
                  </button>
                  {selectedPrompt?.personal && (
                    <button
                      type="button"
                      onClick={() => openEditPersonalAssistant(selectedPrompt.id)}
                      className="inline-flex h-7 w-7 items-center justify-center rounded-[6px] border border-[var(--border)] bg-transparent text-[var(--text-muted)] hover:text-[var(--text)] hover:bg-[var(--panel-subtle)] cursor-pointer"
                      title="Edit your personal assistant"
                    >
                      <Pencil className="h-3.5 w-3.5" />
                    </button>
                  )}
                </div>

                {/* Multi-model picker (1-4 models, opens upward) */}
                <div className="relative">
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    className="h-7 text-[11.5px]"
                    onClick={() => setModelPickerOpen((o) => !o)}
                  >
                    {selectedModelsList.length === 1
                      ? selectedModelsList[0].displayName
                      : `${selectedModelsList.length} models`}
                    <ChevronDown className="h-3 w-3" />
                  </Button>
                  {modelPickerOpen && (
                    <div className="absolute left-0 bottom-8 z-30 w-72 rounded-[8px] border border-[var(--border)] bg-[var(--panel)] p-2 shadow-lg space-y-1">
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
                                "flex items-center justify-between gap-2 rounded-[6px] px-2 py-1.5 text-[12px] cursor-pointer",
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
                              <span className="text-[10.5px] font-mono text-[var(--text-muted)] shrink-0">
                                {providerLabel(m.providerCode)}
                              </span>
                            </label>
                          );
                        })}
                      </div>
                    </div>
                  )}
                </div>

                {/* Compact Detail dropdown */}
                <NativeSelect
                  aria-label="Answer detail"
                  className="h-7 text-[11.5px] w-[104px]"
                  value={detail}
                  onChange={(e) => setDetail(e.target.value as ResponseDetail)}
                >
                  <option value="LOW">Brief</option>
                  <option value="MEDIUM">Balanced</option>
                  <option value="HIGH">Detailed</option>
                </NativeSelect>

                {/* Text | JSON output format switch */}
                <div
                  role="group"
                  aria-label="Output format"
                  className="inline-flex h-7 rounded-[6px] border border-[var(--border)] bg-[var(--panel-subtle)] p-0.5 text-[11px]"
                >
                  {(["TEXT", "JSON"] as const).map((fmt) => (
                    <button
                      key={fmt}
                      type="button"
                      onClick={() => setOutputFormat(fmt)}
                      className={cn(
                        "rounded-[4px] px-2 font-medium transition-colors border-0 cursor-pointer",
                        outputFormat === fmt
                          ? "bg-[var(--panel)] text-[var(--text)] shadow-sm"
                          : "bg-transparent text-[var(--text-muted)]",
                      )}
                    >
                      {fmt === "TEXT" ? "Text" : "JSON"}
                    </button>
                  ))}
                </div>
              </div>

              {estimate && (
                <div className="flex items-center gap-2 text-[11px] font-mono text-[var(--text-muted)]">
                  <span>
                    ~{fmtNum(estimate.inputTokens)} in · ~{fmtNum(estimate.models[0]?.expectedOutputTokens ?? 0)} out · Est. {fmtUsd(estimate.expectedTotal)}
                  </span>
                  {estimate.models.some((em) => em.contextWindowError) && (
                    <span className="text-[var(--error)]">Context limit!</span>
                  )}
                </div>
              )}
            </div>
          </CardContent>
        </Card>
      </div>

      {/* Create / Edit Private Personal Assistant Modal */}
      {assistantModalMode && (
        <div
          className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4"
          onClick={() => !paBusy && setAssistantModalMode(null)}
        >
          <div
            className="w-full max-w-lg rounded-[12px] border border-[var(--border)] bg-[var(--panel)] p-5 shadow-2xl space-y-4"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="flex items-center justify-between border-b border-[var(--border)] pb-2.5">
              <div>
                <h3 className="m-0 text-[16px] font-semibold">
                  {assistantModalMode === "edit" ? "Edit personal assistant" : "Create personal assistant"}
                </h3>
                <p className="m-0 mt-0.5 text-[12px] text-[var(--text-muted)]">
                  Stored privately for your account only — no other user or admin can see or use it.
                </p>
              </div>
              <button
                type="button"
                onClick={() => !paBusy && setAssistantModalMode(null)}
                className="rounded p-1 text-[var(--text-muted)] hover:text-[var(--text)] bg-transparent border-0 cursor-pointer"
              >
                <X className="h-4 w-4" />
              </button>
            </div>

            <div className="space-y-3">
              <div>
                <Label htmlFor="pa-name">Name</Label>
                <Input
                  id="pa-name"
                  placeholder="e.g. My Python Mentor"
                  value={paName}
                  onChange={(e) => setPaName(e.target.value)}
                />
              </div>
              <div>
                <Label htmlFor="pa-desc">Short description (optional)</Label>
                <Input
                  id="pa-desc"
                  placeholder="e.g. Concise coding reviews with practical examples"
                  value={paDesc}
                  onChange={(e) => setPaDesc(e.target.value)}
                />
              </div>
              <div>
                <Label htmlFor="pa-sys">System prompt</Label>
                <Textarea
                  id="pa-sys"
                  rows={5}
                  placeholder="Describe the assistant's role, tone, constraints, and style..."
                  value={paSystemPrompt}
                  onChange={(e) => setPaSystemPrompt(e.target.value)}
                />
              </div>
              <label className="flex items-center gap-2 text-[12.5px] cursor-pointer">
                <input
                  type="checkbox"
                  checked={paMemoryWrite}
                  onChange={(e) => setPaMemoryWrite(e.target.checked)}
                  className="accent-[var(--accent)]"
                />
                <span>Allow this assistant to save helpful memories from our chats</span>
              </label>
            </div>

            <div className="flex items-center justify-between gap-2 pt-2 border-t border-[var(--border)]">
              {assistantModalMode === "edit" ? (
                <Button type="button" variant="destructive" size="sm" disabled={paBusy} onClick={removePersonalAssistant}>
                  <Trash2 className="h-3.5 w-3.5" /> Delete
                </Button>
              ) : (
                <span />
              )}
              <div className="flex items-center gap-2">
                <Button type="button" variant="outline" size="sm" disabled={paBusy} onClick={() => setAssistantModalMode(null)}>
                  Cancel
                </Button>
                <Button
                  type="button"
                  size="sm"
                  disabled={paBusy || !paName.trim() || !paSystemPrompt.trim()}
                  onClick={savePersonalAssistant}
                >
                  {paBusy ? "Saving…" : assistantModalMode === "edit" ? "Save changes" : "Create assistant"}
                </Button>
              </div>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
