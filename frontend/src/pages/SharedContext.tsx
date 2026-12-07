import { useEffect, useRef, useState } from "react";
import { useNavigate, useParams } from "react-router-dom";
import {
  BookmarkPlus,
  Eye,
  MessageSquare,
  Pencil,
  Pin,
  Plus,
  Search,
  Send,
  Trash2,
  X,
} from "lucide-react";
import { ApiError, del, get, patch, post, put } from "../api";
import { useAuth } from "../auth";
import Markdown from "../components/Markdown";
import { Alert } from "../components/ui/alert";
import { Badge as UiBadge, ProviderBadge } from "../components/ui/badge";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardHeader, CardTitle, SectionLabel } from "../components/ui/card";
import { CodeViewer } from "../components/ui/code-viewer";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "../components/ui/dialog";
import { Input, Textarea } from "../components/ui/input";
import { NativeSelect } from "../components/ui/select";
import { Skeleton } from "../components/ui/skeleton";
import { useToast } from "../components/ui/toast";
import { cn, providerLabel } from "../lib/utils";
import type { Category, ContextSummary, Memory, Message, Model, Page, Project, Scope, Thread } from "../types";
import { CATEGORIES, SCOPES } from "../types";
import { Badge, CopyButton, Empty, ErrorBox, NoModels, Spinner, fmtDate, fmtNum, fmtUsd, useLoad } from "../ui";

export default function SharedContext() {
  const { threadId } = useParams();
  const nav = useNavigate();
  const tid = threadId ? Number(threadId) : null;
  const threads = useLoad(() => get<Page<Thread>>("/api/threads", { size: 50 }), []);
  const projects = useLoad(() => get<Project[]>("/api/projects"), []);
  const [memTick, setMemTick] = useState(0);

  return (
    <div className="space-y-5">
      <div className="space-y-1">
        <h2 className="font-serif text-[22px] font-semibold tracking-tight text-[var(--text)]">
          Shared Context
        </h2>
        <p className="max-w-3xl text-[13px] leading-relaxed text-[var(--text-muted)]">
          One conversation history and memory store persisted in PostgreSQL and shared across models and MCP clients.
          Each turn sends a bounded context package (summary, recent and relevant messages, matching memories). Storing
          context locally is free, though every token sent to a provider is still billed as input.
        </p>
      </div>

      <div className="grid gap-4 xl:grid-cols-[260px_minmax(0,1fr)_316px] xl:items-start">
        <ThreadList
          threads={threads.data?.items ?? []}
          loading={threads.loading}
          error={threads.error}
          projects={projects.data ?? []}
          selected={tid}
          onCreated={(t) => {
            threads.reload();
            nav(`/context/${t.id}`);
          }}
          onSelect={(id) => nav(`/context/${id}`)}
        />

        {tid ? (
          <Conversation
            key={tid}
            threadId={tid}
            projects={projects.data ?? []}
            onChanged={threads.reload}
            onMemory={() => setMemTick((x) => x + 1)}
          />
        ) : (
          <Card>
            <CardContent className="py-12">
              <Empty>Select or create a conversation. Every turn can use a different model.</Empty>
            </CardContent>
          </Card>
        )}

        <MemoryLibrary threadId={tid} projects={projects.data ?? []} tick={memTick} />
      </div>
    </div>
  );
}

function ThreadList({
  threads,
  loading,
  error,
  projects,
  selected,
  onCreated,
  onSelect,
}: {
  threads: Thread[];
  loading: boolean;
  error: unknown;
  projects: Project[];
  selected: number | null;
  onCreated: (t: Thread) => void;
  onSelect: (id: number) => void;
}) {
  const toast = useToast();
  const [title, setTitle] = useState("");
  const [projectId, setProjectId] = useState<number | "">("");
  const [err, setErr] = useState<unknown>(null);

  useEffect(() => {
    if (projects.length && projectId === "") setProjectId(projects[0].id);
  }, [projects]); // eslint-disable-line react-hooks/exhaustive-deps

  return (
    <Card>
      <CardHeader className="pb-3">
        <SectionLabel>Threads</SectionLabel>
        <CardTitle>Conversations</CardTitle>
      </CardHeader>
      <CardContent className="space-y-3">
        <form
          className="space-y-2 border-b border-[var(--border)] pb-3"
          onSubmit={async (e) => {
            e.preventDefault();
            setErr(null);
            try {
              const t = await post<Thread>("/api/threads", {
                title: title || "New conversation",
                projectId: projectId || undefined,
              });
              setTitle("");
              toast.success("Conversation created");
              onCreated(t);
            } catch (x) {
              setErr(x);
            }
          }}
        >
          <Input
            placeholder="New conversation title"
            value={title}
            onChange={(e) => setTitle(e.target.value)}
          />
          <NativeSelect
            value={projectId}
            onChange={(e) => setProjectId(e.target.value ? Number(e.target.value) : "")}
          >
            <option value="">No project</option>
            {projects.map((p) => (
              <option key={p.id} value={p.id}>
                {p.name}
              </option>
            ))}
          </NativeSelect>
          <Button size="sm" className="w-full" type="submit">
            <Plus className="h-3.5 w-3.5" />
            Create
          </Button>
        </form>

        <ErrorBox error={err || error} />

        {loading ? (
          <div className="space-y-2">
            <Skeleton className="h-12 w-full" />
            <Skeleton className="h-12 w-full" />
            <Skeleton className="h-12 w-full" />
          </div>
        ) : threads.length === 0 ? (
          <Empty>No conversations yet.</Empty>
        ) : (
          <ul className="max-h-[460px] space-y-1.5 overflow-y-auto pr-0.5">
            {threads.map((t) => {
              const active = t.id === selected;
              return (
                <li key={t.id}>
                  <button
                    type="button"
                    onClick={() => onSelect(t.id)}
                    className={cn(
                      "w-full rounded-[6px] border px-3 py-2 text-left transition-colors",
                      active
                        ? "border-[var(--accent-border)] bg-[var(--accent-soft)] text-[var(--text)]"
                        : "border-transparent bg-transparent hover:border-[var(--border)] hover:bg-[var(--panel-subtle)]"
                    )}
                  >
                    <div
                      className={cn(
                        "flex items-center gap-1.5 text-[13px] font-medium",
                        active ? "text-[var(--accent)]" : "text-[var(--text)]"
                      )}
                    >
                      <MessageSquare className="h-3.5 w-3.5 shrink-0 opacity-70" />
                      <span className="truncate">{t.title}</span>
                    </div>
                    <div className="mt-0.5 font-mono text-[11px] text-[var(--text-muted)]">
                      {t.messageCount} msgs{t.lastModel ? ` · ${t.lastModel}` : ""}
                      {t.projectName ? ` · ${t.projectName}` : ""}
                    </div>
                  </button>
                </li>
              );
            })}
          </ul>
        )}
      </CardContent>
    </Card>
  );
}

function ContextChip({ s }: { s: ContextSummary | null }) {
  if (!s) return null;
  return (
    <div
      title={s.notes.join("\n")}
      className="mt-2 rounded-[6px] border border-[var(--border)] bg-[var(--panel)] px-2.5 py-1.5 font-mono text-[11px] text-[var(--text-muted)]"
    >
      context: {s.historyMessages} recent · {s.relevantMessages} relevant · {s.memories} memories ·
      {s.threadSummaryUsed ? " summary" : " no summary"} · ~{fmtNum(s.approxChars)} chars (~
      {fmtNum(s.approxTokens)} tok est.)
      {s.trimmed ? " · trimmed" : ""}
      {s.duplicatesRemoved ? ` · ${s.duplicatesRemoved} dedup` : ""}
    </div>
  );
}

function Conversation({
  threadId,
  projects,
  onChanged,
  onMemory,
}: {
  threadId: number;
  projects: Project[];
  onChanged: () => void;
  onMemory: () => void;
}) {
  const data = useLoad(() => get<{ thread: Thread; messages: Message[] }>(`/api/threads/${threadId}`), [threadId]);
  const models = useLoad(() => get<Model[]>("/api/models"), []);
  const { has } = useAuth();
  const [modelId, setModelId] = useState<number | "">("");
  const [text, setText] = useState("");
  const [sending, setSending] = useState<string | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [preview, setPreview] = useState<any>(null);
  const [notice, setNotice] = useState<string>("");
  const bottom = useRef<HTMLDivElement>(null);
  const input = useRef<HTMLTextAreaElement>(null);
  const usable = (models.data ?? []).filter((m) => m.usable);

  // No model is preselected. Only a model this conversation already used is offered again, if the key still offers it.
  useEffect(() => {
    if (modelId !== "" || !models.data || !data.data) return;
    const last = [...data.data.messages].reverse().find((m) => m.role === "ASSISTANT" && m.modelId);
    if (last && usable.some((m) => m.id === last.modelId)) setModelId(last.modelId!);
  }, [models.data, data.data]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    bottom.current?.scrollIntoView({ behavior: "smooth", block: "end" });
  }, [data.data?.messages.length, sending]);

  if (data.loading && !data.data) {
    return (
      <Card>
        <CardContent className="py-10">
          <Spinner />
        </CardContent>
      </Card>
    );
  }
  if (data.error) {
    return (
      <Card>
        <CardContent className="pt-5">
          <ErrorBox error={data.error} />
        </CardContent>
      </Card>
    );
  }

  const { thread, messages } = data.data!;
  const chosen = usable.find((m) => m.id === modelId);

  async function send() {
    const content = text.trim();
    if (!content || !modelId || sending) return;
    setSending(content);
    setText(""); // clear at once while optimistic message displays
    setError(null);
    setPreview(null);
    setNotice("");
    try {
      const r = await post(`/api/threads/${threadId}/messages`, { content, modelId });
      if (r.command?.memory) {
        setNotice(`Saved as ${r.command.memory.scope} ${r.command.memory.category.toLowerCase()} memory.`);
        onMemory();
      }
      if (r.command?.error) {
        setNotice(`"${r.command.command}" command not saved: ${r.command.error}`);
      }
      data.reload();
      onChanged();
    } catch (e) {
      setError(e);
      if (e instanceof ApiError && e.status < 500) setText(content);
      data.reload();
    } finally {
      setSending(null);
      input.current?.focus();
    }
  }

  return (
    <Card className="flex flex-col overflow-hidden">
      <ThreadHeader
        thread={thread}
        projects={projects}
        onSaved={() => {
          data.reload();
          onChanged();
        }}
      />

      {/* Message stream */}
      <div className="flex max-h-[540px] min-h-[300px] flex-col gap-3 overflow-y-auto bg-[var(--panel-subtle)]/40 p-4">
        {messages.length === 0 && !sending && (
          <Empty>No messages yet. Choose a model below and say hello; you can switch models on every turn.</Empty>
        )}
        {messages.map((m) => (
          <MessageView key={m.id} m={m} onMemory={onMemory} />
        ))}
        {sending && (
          <div className="ml-auto max-w-[85%] rounded-[8px] border border-[var(--accent-border)] bg-[var(--accent-soft)]/50 px-3.5 py-2.5">
            <div className="mb-1 text-[11px] font-semibold uppercase tracking-[0.06em] text-[var(--accent)]">
              You
            </div>
            <div className="whitespace-pre-wrap text-[13px] text-[var(--text)]">{sending}</div>
          </div>
        )}
        {sending && (
          <div className="mr-auto max-w-[85%] rounded-[8px] border border-[var(--border)] bg-[var(--panel)] px-3.5 py-2.5">
            <div className="mb-1 text-[12px] font-semibold text-[var(--text)]">
              {chosen?.displayName ?? "Assistant"}
            </div>
            <Spinner label="Writing reply…" />
          </div>
        )}
        <div ref={bottom} />
      </div>

      {/* Notices, errors & preview */}
      <div className="space-y-3 border-t border-[var(--border)] p-4">
        {notice && <Alert tone="info">{notice}</Alert>}
        <ErrorBox error={error} onClose={() => setError(null)} />
        {preview && <ContextPreview p={preview} onClose={() => setPreview(null)} />}

        {models.data && usable.length === 0 ? (
          <NoModels admin={has("ADMIN")} />
        ) : (
          <div className="space-y-3">
            <div className="max-w-sm">
              <NativeSelect
                aria-label="Model for this turn"
                value={modelId}
                onChange={(e) => setModelId(e.target.value ? Number(e.target.value) : "")}
                className={cn(modelId === "" && "text-[var(--text-muted)]")}
              >
                <option value="">Choose a model…</option>
                {[...new Set(usable.map((m) => m.providerCode))].map((prov) => (
                  <optgroup key={prov} label={providerLabel(prov)}>
                    {usable
                      .filter((m) => m.providerCode === prov)
                      .map((m) => (
                        <option key={m.id} value={m.id}>
                          {m.displayName}
                          {m.displayName !== m.modelIdentifier ? ` (${m.modelIdentifier})` : ""}
                        </option>
                      ))}
                  </optgroup>
                ))}
              </NativeSelect>
            </div>

            <Textarea
              ref={input}
              rows={3}
              value={text}
              onChange={(e) => setText(e.target.value)}
              placeholder='Message… (Enter to send, Shift+Enter for a new line). Prefixes like "Decision: …", "Remember: …", "Constraint: …" or "Project memory: …" save a durable memory.'
              onKeyDown={(e) => {
                if (e.key === "Enter" && !e.shiftKey && !e.nativeEvent.isComposing) {
                  e.preventDefault();
                  void send();
                }
              }}
            />

            <div className="flex flex-wrap items-center justify-between gap-2">
              <Button
                variant="outline"
                disabled={!text.trim()}
                onClick={async () => {
                  setError(null);
                  try {
                    setPreview(await post(`/api/threads/${threadId}/context-preview`, { message: text }));
                  } catch (e) {
                    setError(e);
                  }
                }}
              >
                <Eye className="h-3.5 w-3.5" />
                Preview context
              </Button>

              <div className="flex items-center gap-2">
                {!modelId && text.trim() && (
                  <span className="text-[12px] text-[var(--text-muted)]">Choose a model to send</span>
                )}
                <Button
                  disabled={!!sending || !text.trim() || !modelId}
                  onClick={() => void send()}
                  title={!modelId ? "Choose a model first" : undefined}
                >
                  <Send className="h-3.5 w-3.5" />
                  {sending ? "Sending…" : "Send"}
                </Button>
              </div>
            </div>
          </div>
        )}
      </div>
    </Card>
  );
}

function ThreadHeader({
  thread,
  projects,
  onSaved,
}: {
  thread: Thread;
  projects: Project[];
  onSaved: () => void;
}) {
  const toast = useToast();
  const [title, setTitle] = useState(thread.title);
  const [summary, setSummary] = useState(thread.summary);
  const [open, setOpen] = useState(false);
  const [error, setError] = useState<unknown>(null);

  useEffect(() => {
    setTitle(thread.title);
    setSummary(thread.summary);
  }, [thread.id, thread.title, thread.summary]);

  return (
    <div className="space-y-2 border-b border-[var(--border)] bg-[var(--panel)] p-4">
      <div className="flex flex-wrap items-center gap-2">
        <Input
          className="h-8 flex-1 min-w-[180px] font-medium"
          value={title}
          onChange={(e) => setTitle(e.target.value)}
          aria-label="Thread title"
        />
        {title !== thread.title && (
          <Button
            size="sm"
            onClick={async () => {
              try {
                await patch(`/api/threads/${thread.id}`, { title });
                toast.success("Thread renamed");
                onSaved();
              } catch (e) {
                setError(e);
              }
            }}
          >
            Rename
          </Button>
        )}
        <div className="w-44">
          <NativeSelect
            className="h-8"
            value={thread.projectId ?? ""}
            onChange={async (e) => {
              try {
                await patch(
                  `/api/threads/${thread.id}`,
                  e.target.value ? { projectId: Number(e.target.value) } : { clearProject: true }
                );
                toast.success("Project updated");
                onSaved();
              } catch (x) {
                setError(x);
              }
            }}
            aria-label="Project"
          >
            <option value="">No project</option>
            {projects.map((p) => (
              <option key={p.id} value={p.id}>
                {p.name}
              </option>
            ))}
          </NativeSelect>
        </div>
        <Button size="sm" variant="outline" onClick={() => setOpen(!open)}>
          <Pencil className="h-3 w-3" />
          {open ? "Hide summary" : "Summary"}
        </Button>
      </div>

      {!open && thread.summary && (
        <div className="rounded-[6px] border border-[var(--border)] bg-[var(--panel-subtle)] px-2.5 py-1.5 text-[12px] text-[var(--text-muted)]">
          <span className="font-medium text-[var(--text)]">Summary:</span> {thread.summary}
        </div>
      )}

      {open && (
        <div className="space-y-2 pt-1">
          <Textarea
            rows={3}
            value={summary}
            onChange={(e) => setSummary(e.target.value)}
            placeholder="A short, user-written summary sent to every model with each turn. No AI call is made to write it."
          />
          <Button
            size="sm"
            onClick={async () => {
              try {
                await put(`/api/threads/${thread.id}/summary`, { summary });
                toast.success("Summary saved");
                onSaved();
              } catch (e) {
                setError(e);
              }
            }}
          >
            Save summary
          </Button>
        </div>
      )}

      <ErrorBox error={error} />
    </div>
  );
}

function MessageView({ m, onMemory }: { m: Message; onMemory: () => void }) {
  const toast = useToast();
  const [saving, setSaving] = useState(false);
  const failed = m.status === "FAILED";
  const isUser = m.role === "USER";

  return (
    <div
      className={cn(
        "rounded-[8px] border px-3.5 py-3",
        isUser
          ? "ml-6 border-[var(--accent-border)] bg-[var(--accent-soft)]/45"
          : failed
            ? "mr-6 border-[var(--error)]/40 bg-[var(--error-soft)]/40"
            : "mr-6 border-[var(--border)] bg-[var(--panel)]"
      )}
    >
      <div className="mb-2 flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap items-center gap-1.5">
          {isUser ? (
            <span className="text-[12px] font-semibold text-[var(--accent)]">You</span>
          ) : (
            <>
              {m.providerCode && <ProviderBadge providerCode={m.providerCode} />}
              <span className="text-[12.5px] font-semibold text-[var(--text)]">
                {m.modelIdentifier ?? "assistant"}
              </span>
            </>
          )}
          {m.demo && <Badge value="DEMO" title="Simulated reply" />}
          {m.source === "MCP" && <Badge value={`via ${m.externalClient ?? "MCP"}`} tone="neutral" />}
          {failed && <Badge value="FAILED" />}
        </div>

        <div className="flex flex-wrap items-center gap-2 text-[11px] text-[var(--text-muted)]">
          <span className="font-mono tabular-nums">
            {fmtDate(m.createdAt)}
            {m.latencyMs ? ` · ${fmtNum(m.latencyMs)} ms` : ""}
          </span>
          {!failed && !isUser && m.content && <CopyButton text={m.content} />}
          {!failed && (
            <Button
              size="sm"
              variant="ghost"
              className="h-6 px-2 text-[11px]"
              onClick={() => setSaving(!saving)}
            >
              <BookmarkPlus className="h-3 w-3" />
              Save memory
            </Button>
          )}
        </div>
      </div>

      {failed ? (
        <Alert tone="error">
          <div>{m.errorMessage}</div>
          <div className="mt-1 text-[11.5px] opacity-80">
            Not used as context for later turns. The thread history remains intact.
          </div>
        </Alert>
      ) : !isUser ? (
        <div className="text-[13px] leading-relaxed text-[var(--text)]">
          <Markdown text={m.content} />
        </div>
      ) : (
        <div className="whitespace-pre-wrap text-[13px] leading-relaxed text-[var(--text)]">{m.content}</div>
      )}

      {m.usage && (
        <div className="mt-2 font-mono text-[11px] tabular-nums text-[var(--text-muted)]">
          {fmtNum(m.usage.inputTokens)} in / {fmtNum(m.usage.outputTokens)} out tokens (
          {m.usage.source.toLowerCase()}) ·{" "}
          {m.usage.totalCost === null || m.usage.totalCost === undefined
            ? "price not set"
            : `est. ${fmtUsd(m.usage.totalCost)}`}
        </div>
      )}

      {!isUser && <ContextChip s={m.contextSummary} />}

      {saving && (
        <SaveAsMemory
          m={m}
          onDone={() => {
            setSaving(false);
            toast.success("Memory saved");
            onMemory();
          }}
          onCancel={() => setSaving(false)}
        />
      )}
    </div>
  );
}

function SaveAsMemory({ m, onDone, onCancel }: { m: Message; onDone: () => void; onCancel: () => void }) {
  const { has } = useAuth();
  const allowedScopes = has("ADMIN") ? SCOPES : SCOPES.filter((s) => s !== "WORKSPACE");
  const [scope, setScope] = useState<Scope>("PROJECT");
  const [category, setCategory] = useState<Category>("DECISION");
  const [content, setContent] = useState(m.content.slice(0, 4000));
  const [error, setError] = useState<unknown>(null);

  return (
    <div className="mt-3 space-y-2 rounded-[6px] border border-[var(--accent-border)] bg-[var(--panel-subtle)] p-3">
      <SectionLabel>Promote to memory</SectionLabel>
      <Textarea rows={3} value={content} onChange={(e) => setContent(e.target.value)} />
      <div className="flex flex-wrap items-center gap-2">
        <div className="w-32">
          <NativeSelect className="h-8" value={scope} onChange={(e) => setScope(e.target.value as Scope)}>
            {allowedScopes.map((s) => (
              <option key={s}>{s}</option>
            ))}
          </NativeSelect>
        </div>
        <div className="w-36">
          <NativeSelect className="h-8" value={category} onChange={(e) => setCategory(e.target.value as Category)}>
            {CATEGORIES.map((c) => (
              <option key={c}>{c}</option>
            ))}
          </NativeSelect>
        </div>
        <Button
          size="sm"
          onClick={async () => {
            try {
              await post(`/api/messages/${m.id}/memories`, { scope, category, content });
              onDone();
            } catch (e) {
              setError(e);
            }
          }}
        >
          Save memory
        </Button>
        <Button size="sm" variant="outline" onClick={onCancel}>
          Cancel
        </Button>
      </div>
      <ErrorBox error={error} />
    </div>
  );
}

function ContextPreview({ p, onClose }: { p: any; onClose: () => void }) {
  const messagesText = (p.messages ?? []).map((m: any) => `${m.role}: ${m.content}`).join("\n\n");
  return (
    <div className="space-y-3 rounded-[8px] border border-[var(--accent-border)] bg-[var(--panel-subtle)] p-3.5">
      <div className="flex items-center justify-between gap-2">
        <div>
          <SectionLabel>Context inspection</SectionLabel>
          <div className="text-[13px] font-semibold text-[var(--text)]">Context package that will be sent</div>
        </div>
        <Button size="icon" variant="ghost" className="h-7 w-7" onClick={onClose} aria-label="Close preview">
          <X className="h-3.5 w-3.5" />
        </Button>
      </div>

      <ContextChip s={p.summary} />

      <CodeViewer
        title={`System block (${p.system.length.toLocaleString()} chars)`}
        code={p.system || "(empty)"}
        language="text"
        defaultOpen
        maxHeightClass="max-h-48"
      />

      <CodeViewer
        title={`Messages (${p.messages.length})`}
        code={messagesText || "(no prior messages)"}
        language="text"
        maxHeightClass="max-h-56"
      />

      {p.memories.length > 0 && (
        <div className="space-y-1.5 rounded-[6px] border border-[var(--border)] bg-[var(--panel)] p-2.5">
          <SectionLabel>Memories ({p.memories.length})</SectionLabel>
          <ul className="space-y-1 text-[12px] text-[var(--text)]">
            {p.memories.map((m: any) => (
              <li key={m.id} className="flex items-start gap-1.5">
                {m.pinned && <Pin className="mt-0.5 h-3 w-3 shrink-0 text-[var(--accent)]" />}
                <span>
                  <span className="font-mono text-[11px] text-[var(--text-muted)]">
                    [{m.scope}/{m.category}]
                  </span>{" "}
                  {m.content}
                </span>
              </li>
            ))}
          </ul>
        </div>
      )}

      {p.relevant.length > 0 && (
        <div className="space-y-1.5 rounded-[6px] border border-[var(--border)] bg-[var(--panel)] p-2.5">
          <SectionLabel>Older relevant messages ({p.relevant.length})</SectionLabel>
          <ul className="space-y-1 text-[12px] text-[var(--text)]">
            {p.relevant.map((m: any) => (
              <li key={m.messageId}>
                <span className="font-mono text-[11px] text-[var(--text-muted)]">
                  ({m.role.toLowerCase()})
                </span>{" "}
                {m.content}
              </li>
            ))}
          </ul>
        </div>
      )}

      <div className="text-[11.5px] text-[var(--text-muted)]">
        Approximate size only; the provider reports the exact input token count after execution.
      </div>
    </div>
  );
}

function MemoryLibrary({ threadId, projects, tick }: { threadId: number | null; projects: Project[]; tick: number }) {
  const toast = useToast();
  const [q, setQ] = useState("");
  const [scope, setScope] = useState("");
  const [category, setCategory] = useState("");
  const [inactive, setInactive] = useState(false);
  const list = useLoad(
    () => get<Page<Memory>>("/api/memories", { q, scope, category, includeInactive: inactive, size: 30 }),
    [q, scope, category, inactive, tick]
  );
  const [creating, setCreating] = useState(false);

  return (
    <Card>
      <CardHeader className="flex-row items-center justify-between space-y-0 pb-3">
        <div>
          <SectionLabel>Store</SectionLabel>
          <CardTitle>Memory library</CardTitle>
        </div>
        <Button size="sm" variant="outline" onClick={() => setCreating(!creating)}>
          {creating ? <X className="h-3.5 w-3.5" /> : <Plus className="h-3.5 w-3.5" />}
          {creating ? "Cancel" : "New"}
        </Button>
      </CardHeader>
      <CardContent className="space-y-3">
        {creating && (
          <NewMemory
            threadId={threadId}
            projects={projects}
            onDone={() => {
              setCreating(false);
              toast.success("Memory created");
              list.reload();
            }}
          />
        )}

        <div className="relative">
          <Search className="pointer-events-none absolute top-2.5 left-2.5 h-3.5 w-3.5 text-[var(--text-muted)]" />
          <Input
            className="pl-8"
            placeholder="Search memories…"
            value={q}
            onChange={(e) => setQ(e.target.value)}
          />
        </div>

        <div className="grid grid-cols-2 gap-2">
          <NativeSelect value={scope} onChange={(e) => setScope(e.target.value)}>
            <option value="">All scopes</option>
            {SCOPES.map((s) => (
              <option key={s}>{s}</option>
            ))}
          </NativeSelect>
          <NativeSelect value={category} onChange={(e) => setCategory(e.target.value)}>
            <option value="">All categories</option>
            {CATEGORIES.map((c) => (
              <option key={c}>{c}</option>
            ))}
          </NativeSelect>
        </div>

        <label className="flex cursor-pointer items-center gap-2 text-[12px] text-[var(--text-muted)] select-none">
          <input
            type="checkbox"
            className="h-3.5 w-3.5 rounded border-[var(--border-strong)] accent-[var(--accent)]"
            checked={inactive}
            onChange={(e) => setInactive(e.target.checked)}
          />
          <span>Include deactivated</span>
        </label>

        {list.loading && <Spinner />}
        <ErrorBox error={list.error} />
        {!list.loading && list.data?.items.length === 0 && (
          <Empty>No memories yet. Use chat commands, &ldquo;Save memory&rdquo;, or &ldquo;New&rdquo;.</Empty>
        )}

        <div className="max-h-[460px] space-y-2.5 overflow-y-auto pr-0.5">
          {list.data?.items.map((m) => (
            <MemoryItem key={m.id} m={m} onChanged={list.reload} />
          ))}
        </div>
      </CardContent>
    </Card>
  );
}

function MemoryItem({ m, onChanged }: { m: Memory; onChanged: () => void }) {
  const toast = useToast();
  const [edit, setEdit] = useState(false);
  const [content, setContent] = useState(m.content);
  const [error, setError] = useState<unknown>(null);
  const [confirmDelete, setConfirmDelete] = useState(false);

  const act = async (fn: () => Promise<unknown>, toastMsg?: string) => {
    setError(null);
    try {
      await fn();
      if (toastMsg) toast.success(toastMsg);
      onChanged();
    } catch (e) {
      setError(e);
    }
  };

  return (
    <div
      className={cn(
        "space-y-2 rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] p-3",
        !m.active && "opacity-60"
      )}
    >
      <div className="flex flex-wrap items-center gap-1.5">
        <Badge value={m.scope} tone="neutral" />
        <Badge value={m.category} tone="neutral" />
        {m.pinned && (
          <UiBadge tone="accent">
            <Pin className="h-2.5 w-2.5" />
            PINNED
          </UiBadge>
        )}
        {!m.active && <Badge value="INACTIVE" tone="muted" />}
        {m.projectName && <span className="text-[11px] text-[var(--text-muted)]">{m.projectName}</span>}
      </div>

      {edit ? (
        <Textarea rows={3} value={content} onChange={(e) => setContent(e.target.value)} />
      ) : (
        <div className="text-[12.5px] leading-relaxed text-[var(--text)]">{m.content}</div>
      )}

      <div className="font-mono text-[10.5px] text-[var(--text-muted)]">
        {m.ownerName} · {m.source.toLowerCase()} · {fmtDate(m.updatedAt)}
      </div>

      {m.canEdit && (
        <div className="flex flex-wrap items-center gap-1.5">
          {edit ? (
            <>
              <Button
                size="sm"
                onClick={() =>
                  act(async () => {
                    await patch(`/api/memories/${m.id}`, { content });
                    setEdit(false);
                  }, "Memory updated")
                }
              >
                Save
              </Button>
              <Button size="sm" variant="outline" onClick={() => setEdit(false)}>
                Cancel
              </Button>
            </>
          ) : (
            <Button size="sm" variant="outline" onClick={() => setEdit(true)}>
              Edit
            </Button>
          )}
          <Button
            size="sm"
            variant="ghost"
            onClick={() => act(() => patch(`/api/memories/${m.id}`, { pinned: !m.pinned }))}
          >
            {m.pinned ? "Unpin" : "Pin"}
          </Button>
          <Button
            size="sm"
            variant="ghost"
            onClick={() => act(() => patch(`/api/memories/${m.id}`, { active: !m.active }))}
          >
            {m.active ? "Deactivate" : "Reactivate"}
          </Button>
          <Button size="sm" variant="ghost" className="text-[var(--error)]" onClick={() => setConfirmDelete(true)}>
            <Trash2 className="h-3 w-3" />
          </Button>
        </div>
      )}

      <ErrorBox error={error} />

      <Dialog open={confirmDelete} onOpenChange={setConfirmDelete}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>Delete memory</DialogTitle>
            <DialogDescription>
              Permanently delete this {m.scope.toLowerCase()} memory? This cannot be undone.
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button variant="outline" onClick={() => setConfirmDelete(false)}>
              Cancel
            </Button>
            <Button
              variant="destructive"
              onClick={() => {
                setConfirmDelete(false);
                void act(() => del(`/api/memories/${m.id}`), "Memory deleted");
              }}
            >
              Delete
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  );
}

function NewMemory({ threadId, projects, onDone }: { threadId: number | null; projects: Project[]; onDone: () => void }) {
  const { has } = useAuth();
  const allowedScopes = has("ADMIN") ? SCOPES : SCOPES.filter((s) => s !== "WORKSPACE");
  const [scope, setScope] = useState<Scope>("USER");
  const [category, setCategory] = useState<Category>("NOTE");
  const [content, setContent] = useState("");
  const [projectId, setProjectId] = useState<number | "">(projects[0]?.id ?? "");
  const [pinned, setPinned] = useState(false);
  const [error, setError] = useState<unknown>(null);

  return (
    <div className="space-y-2.5 rounded-[8px] border border-[var(--accent-border)] bg-[var(--panel-subtle)] p-3">
      <SectionLabel>New memory</SectionLabel>
      <Textarea
        rows={3}
        value={content}
        onChange={(e) => setContent(e.target.value)}
        placeholder="Durable fact, decision, or preference"
      />
      <div className="grid grid-cols-2 gap-2">
        <NativeSelect value={scope} onChange={(e) => setScope(e.target.value as Scope)}>
          {allowedScopes.map((s) => (
            <option key={s}>{s}</option>
          ))}
        </NativeSelect>
        <NativeSelect value={category} onChange={(e) => setCategory(e.target.value as Category)}>
          {CATEGORIES.map((c) => (
            <option key={c}>{c}</option>
          ))}
        </NativeSelect>
      </div>

      {scope === "PROJECT" && (
        <NativeSelect value={projectId} onChange={(e) => setProjectId(Number(e.target.value))}>
          {projects.map((p) => (
            <option key={p.id} value={p.id}>
              {p.name}
            </option>
          ))}
        </NativeSelect>
      )}

      <label className="flex cursor-pointer items-center gap-2 text-[12px] text-[var(--text-muted)] select-none">
        <input
          type="checkbox"
          className="h-3.5 w-3.5 rounded border-[var(--border-strong)] accent-[var(--accent)]"
          checked={pinned}
          onChange={(e) => setPinned(e.target.checked)}
        />
        <span>Pin memory</span>
      </label>

      {scope === "THREAD" && !threadId && (
        <Alert tone="warn">Open a conversation first to create a THREAD memory.</Alert>
      )}

      <Button
        size="sm"
        className="w-full"
        disabled={!content.trim()}
        onClick={async () => {
          try {
            await post("/api/memories", {
              scope,
              category,
              content,
              pinned,
              projectId: scope === "PROJECT" ? projectId : undefined,
              threadId: scope === "THREAD" ? threadId : undefined,
            });
            onDone();
          } catch (e) {
            setError(e);
          }
        }}
      >
        Save memory
      </Button>
      <ErrorBox error={error} />
    </div>
  );
}
