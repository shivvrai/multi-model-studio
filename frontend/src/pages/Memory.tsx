import { useMemo, useState } from "react";
import {
  AlertTriangle,
  Brain,
  Check,
  Download,
  Edit3,
  History,
  Plus,
  ShieldAlert,
  ShieldCheck,
  Trash2,
  Undo2,
  X,
} from "lucide-react";
import { del, get, post, put } from "../api";
import { Alert } from "../components/ui/alert";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "../components/ui/card";
import { Input, Label } from "../components/ui/input";
import { NativeSelect } from "../components/ui/select";
import { useToast } from "../components/ui/toast";
import { cn } from "../lib/utils";
import type {
  FinancePeriod,
  MemoryItem,
  MemoryKey,
  MemorySettings,
  MemoryType,
  MemoryValue,
} from "../types";
import { Badge } from "../components/ui/badge";
import { Empty, ErrorBox, Spinner, download, useLoad } from "../ui";

const MEMORY_GROUPS: { key: MemoryType; title: string; subtitle: string }[] = [
  { key: "PROFILE", title: "Profile", subtitle: "Name, city, languages, time zone, pronouns" },
  { key: "PREFERENCE", title: "Preferences", subtitle: "Answer length, learning style, diet" },
  { key: "WORK", title: "Work", subtitle: "Role, company, project, skills" },
  { key: "EDUCATION", title: "Education", subtitle: "Studies, degree, target exams" },
  { key: "PERSONAL", title: "Personal", subtitle: "Hobbies, household, personal notes" },
  { key: "GOAL", title: "Goals", subtitle: "Short-term and long-term plans" },
  { key: "HEALTH", title: "Health", subtitle: "Sensitive health & wellness details (saved only with your consent)" },
  { key: "FINANCE", title: "Finance", subtitle: "Income, deductions, taxes, loans" },
  { key: "OTHER", title: "Other", subtitle: "Custom memories stored for your assistants" },
];

export function formatMemoryDisplay(item: Pick<MemoryItem, "type" | "text" | "value">): string {
  const v: MemoryValue | undefined = item.value;
  if (item.type === "FINANCE" && v && v.amount !== null && v.amount !== undefined) {
    const numStr = Number(v.amount).toLocaleString("en-IN", { maximumFractionDigits: 2 });
    const prefix = v.currency === "INR" || v.currency === null ? "₹" : `${v.currency} `;
    const suffix = v.period === "MONTHLY" ? "/month" : v.period === "ANNUAL" ? "/year" : "";
    return `${prefix}${numStr}${suffix}`;
  }
  return v?.text?.trim() || item.text || "—";
}

function shortDate(iso: string | null | undefined): string {
  if (!iso) return "";
  try {
    return new Date(iso).toLocaleDateString("en-GB", { day: "numeric", month: "short" });
  } catch {
    return iso;
  }
}

function sourceLabel(src: string): string {
  if (src === "FORM") return "from form";
  if (src === "CHAT") return "from chat";
  if (src === "MIGRATED") return "migrated";
  return "manual";
}

export default function Memory() {
  const { success, error: toastError } = useToast();
  const keys = useLoad(() => get<MemoryKey[]>("/api/memory/keys"), []);
  const memories = useLoad(() => get<MemoryItem[]>("/api/memory"), []);
  const settings = useLoad(() => get<MemorySettings>("/api/memory/settings"), []);

  const [adding, setAdding] = useState(false);
  const [newType, setNewType] = useState<MemoryType>("PROFILE");
  const [newKey, setNewKey] = useState("city");
  const [customKey, setCustomKey] = useState("");
  const [newText, setNewText] = useState("");
  const [newPeriod, setNewPeriod] = useState<"" | FinancePeriod>("");
  const [savingAdd, setSavingAdd] = useState(false);

  const [editingId, setEditingId] = useState<number | null>(null);
  const [editVal, setEditVal] = useState("");
  const [editPeriod, setEditPeriod] = useState<FinancePeriod>("NONE");
  const [expandedHistory, setExpandedHistory] = useState<Record<number, boolean>>({});
  const [confirmAction, setConfirmAction] = useState<"NONE" | "CHATS" | "ALL">("NONE");
  const [busyBulk, setBusyBulk] = useState(false);
  const [exporting, setExporting] = useState(false);

  const keysForType = useMemo(
    () => (keys.data ?? []).filter((k) => k.memoryType === newType),
    [keys.data, newType],
  );

  const vagueMemories = useMemo(
    () => (memories.data ?? []).filter((m) => m.clarity === "VAGUE"),
    [memories.data],
  );

  const grouped = useMemo(() => {
    const map: Record<MemoryType, MemoryItem[]> = {
      PROFILE: [],
      PREFERENCE: [],
      WORK: [],
      EDUCATION: [],
      PERSONAL: [],
      GOAL: [],
      HEALTH: [],
      FINANCE: [],
      OTHER: [],
    };
    for (const m of memories.data ?? []) {
      if (m.clarity === "VAGUE") continue;
      map[m.type ?? "OTHER"].push(m);
    }
    return map;
  }, [memories.data]);

  async function toggleMemory() {
    if (!settings.data) return;
    try {
      const next = await put<MemorySettings>("/api/memory/settings", {
        memoryEnabled: !settings.data.memoryEnabled,
      });
      settings.setData(next);
      success(next.memoryEnabled ? "Memory turned ON" : "Memory turned OFF");
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function addMemory() {
    const key = newKey === "__custom__" ? `custom.${customKey.trim().toLowerCase().replace(/\s+/g, "_")}` : newKey;
    if (!key || !newText.trim()) {
      toastError("Enter a key and memory value");
      return;
    }
    setSavingAdd(true);
    try {
      await post("/api/memory", {
        type: newType,
        key,
        text: newText.trim(),
        period: newType === "FINANCE" ? (newPeriod || undefined) : "NONE",
      });
      setNewText("");
      setCustomKey("");
      setAdding(false);
      await memories.reload();
      success("Saved to your memory");
    } catch (e) {
      toastError((e as Error).message);
    } finally {
      setSavingAdd(false);
    }
  }

  async function saveEdit(item: MemoryItem) {
    if (!editVal.trim()) {
      toastError("Value cannot be empty");
      return;
    }
    try {
      await put(`/api/memory/${item.id}`, {
        text: editVal.trim(),
        period: item.type === "FINANCE" ? editPeriod : "NONE",
      });
      setEditingId(null);
      await memories.reload();
      success("Memory updated (previous version kept in history)");
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function confirmVague(id: number) {
    try {
      await post(`/api/memory/${id}/confirm`, {});
      await memories.reload();
      success("Confirmed as active memory");
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function undoMemory(id: number) {
    try {
      await post(`/api/memory/${id}/undo`, {});
      await memories.reload();
      success("Undone and restored previous memory");
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function deleteMemory(id: number) {
    try {
      await del(`/api/memory/${id}`);
      await memories.reload();
      success("Memory removed");
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function runBulkDelete(kind: "CHATS" | "ALL") {
    setBusyBulk(true);
    try {
      if (kind === "CHATS") {
        await del("/api/memory/chats");
        success("All Ask chats deleted (memories kept)");
      } else {
        await del("/api/memory/all");
        await memories.reload();
        await settings.reload();
        success("Forgot all memories and deleted all chats");
      }
      setConfirmAction("NONE");
    } catch (e) {
      toastError((e as Error).message);
    } finally {
      setBusyBulk(false);
    }
  }

  async function handleExport() {
    setExporting(true);
    try {
      const payload = await get<unknown>("/api/memory/export");
      download("my-promptlab-memory-export.json", JSON.stringify(payload, null, 2), "application/json");
      success("Downloaded JSON export");
    } catch (e) {
      toastError((e as Error).message);
    } finally {
      setExporting(false);
    }
  }

  if (keys.loading || memories.loading || settings.loading) {
    return <Spinner />;
  }

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <h1 className="m-0 flex items-center gap-2 text-[24px] font-semibold">
            <Brain className="h-6 w-6 text-[var(--accent)]" />
            Your memory
          </h1>
          <p className="mt-1 text-[13px] text-[var(--text-muted)]">
            Long-term details your assistants remember about you across Ask conversations. Passwords, OTPs, CVVs, cards, and bank accounts are never stored.
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <Button variant="outline" size="sm" onClick={handleExport} disabled={exporting}>
            <Download className="h-3.5 w-3.5" /> Export my data
          </Button>
          <Button
            size="sm"
            onClick={() => {
              setAdding((v) => !v);
            }}
          >
            <Plus className="h-3.5 w-3.5" /> Add memory
          </Button>
        </div>
      </div>

      <ErrorBox error={memories.error || keys.error || settings.error} />

      {/* Memory ON/OFF & Bulk Privacy Controls */}
      <Card>
        <CardContent className="flex flex-wrap items-center justify-between gap-4 py-4">
          <div className="flex items-start gap-3">
            <ShieldCheck
              className={cn("h-5 w-5 shrink-0 mt-0.5", settings.data?.memoryEnabled ? "text-[var(--success)]" : "text-[var(--text-muted)]")}
            />
            <div>
              <div className="font-medium text-[var(--text)]">Remember helpful facts I share</div>
              <div className="text-[12.5px] text-[var(--text-muted)]">
                Each assistant sees only the memory categories allowed for it. Sensitive health/personal topics require your confirmation before saving.
              </div>
            </div>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <Button
              size="sm"
              variant={settings.data?.memoryEnabled ? "default" : "outline"}
              onClick={toggleMemory}
            >
              {settings.data?.memoryEnabled ? "Memory ON" : "Memory OFF"}
            </Button>

            {confirmAction === "NONE" ? (
              <>
                <Button size="sm" variant="outline" onClick={() => setConfirmAction("CHATS")}>
                  Delete all chats
                </Button>
                <Button size="sm" variant="outline" className="text-[var(--error)]" onClick={() => setConfirmAction("ALL")}>
                  <Trash2 className="h-3.5 w-3.5" /> Forget everything
                </Button>
              </>
            ) : (
              <div className="flex items-center gap-1.5 rounded-[6px] border border-[var(--error)]/40 bg-[var(--error)]/10 px-2.5 py-1 text-[12px]">
                <span className="font-medium text-[var(--error)]">
                  {confirmAction === "ALL" ? "Wipe ALL memories & chats?" : "Delete ALL chats?"}
                </span>
                <Button size="sm" variant="destructive" disabled={busyBulk} onClick={() => runBulkDelete(confirmAction)}>
                  Confirm
                </Button>
                <Button size="sm" variant="ghost" onClick={() => setConfirmAction("NONE")}>
                  Cancel
                </Button>
              </div>
            )}
          </div>
        </CardContent>
      </Card>

      {/* Add Memory Form */}
      {adding && (
        <Card>
          <CardHeader className="border-b border-[var(--border)] pb-3">
            <CardTitle>Add memory</CardTitle>
          </CardHeader>
          <CardContent className="grid grid-cols-1 gap-3 pt-4 md:grid-cols-[150px_190px_1fr_130px_auto] items-end">
            <div>
              <Label htmlFor="mem-type">Category</Label>
              <NativeSelect
                id="mem-type"
                value={newType}
                onChange={(e) => {
                  const nextType = e.target.value as MemoryType;
                  setNewType(nextType);
                  const matching = (keys.data ?? []).filter((k) => k.memoryType === nextType);
                  setNewKey(matching[0]?.key ?? "__custom__");
                }}
              >
                {MEMORY_GROUPS.map((g) => (
                  <option key={g.key} value={g.key}>{g.title}</option>
                ))}
              </NativeSelect>
            </div>
            <div>
              <Label htmlFor="mem-key">Field</Label>
              <NativeSelect id="mem-key" value={newKey} onChange={(e) => setNewKey(e.target.value)}>
                {keysForType.map((k) => (
                  <option key={k.key} value={k.key}>{k.label}</option>
                ))}
                <option value="__custom__">Custom detail…</option>
              </NativeSelect>
            </div>
            <div className="space-y-2">
              {newKey === "__custom__" && (
                <Input
                  placeholder="Custom name (e.g. learning_style, home_loan)"
                  value={customKey}
                  onChange={(e) => setCustomKey(e.target.value)}
                />
              )}
              <div>
                <Label htmlFor="mem-val">Memory</Label>
                <Input
                  id="mem-val"
                  placeholder={newType === "FINANCE" ? "e.g. 70000 or 2.5 lakh" : "e.g. Lives in Pune, prefers brief bullet points"}
                  value={newText}
                  onChange={(e) => setNewText(e.target.value)}
                />
              </div>
            </div>
            {newType === "FINANCE" ? (
              <div>
                <Label htmlFor="mem-per">Period</Label>
                <NativeSelect id="mem-per" value={newPeriod} onChange={(e) => setNewPeriod(e.target.value as "" | FinancePeriod)}>
                  <option value="">Auto</option>
                  <option value="MONTHLY">Monthly</option>
                  <option value="ANNUAL">Annual</option>
                  <option value="NONE">One-time / Text</option>
                </NativeSelect>
              </div>
            ) : (
              <div />
            )}
            <div className="flex items-center gap-1.5">
              <Button size="sm" onClick={addMemory} disabled={savingAdd}>Save</Button>
              <Button size="sm" variant="ghost" onClick={() => setAdding(false)}>Cancel</Button>
            </div>
          </CardContent>
        </Card>
      )}

      {/* Unconfirmed / Vague Memories */}
      {vagueMemories.length > 0 && (
        <Card className="border-amber-500/40 bg-amber-500/5">
          <CardHeader className="border-b border-amber-500/20 pb-3">
            <CardTitle className="flex items-center gap-2 text-amber-800 dark:text-amber-300">
              <AlertTriangle className="h-4 w-4" />
              Needs confirmation ({vagueMemories.length})
            </CardTitle>
          </CardHeader>
          <CardContent className="divide-y divide-[var(--border)] p-0">
            {vagueMemories.map((m) => (
              <div key={m.id} className="flex flex-wrap items-center justify-between gap-3 px-4 py-3 text-[13px]">
                <div className="space-y-0.5 min-w-0">
                  <div className="flex items-center gap-2 flex-wrap">
                    <Badge tone="accent">{m.type}</Badge>
                    <span className="font-medium text-[var(--text)]">{m.label}:</span>
                    <span className="font-semibold text-[var(--text)]">{formatMemoryDisplay(m)}</span>
                    <Badge tone="warning">Unconfirmed</Badge>
                  </div>
                  {m.quote && <div className="text-[11.5px] text-[var(--text-muted)] italic">&ldquo;{m.quote}&rdquo;</div>}
                </div>
                <div className="flex items-center gap-1.5">
                  <Button size="sm" onClick={() => confirmVague(m.id)}>
                    <Check className="h-3.5 w-3.5" /> Confirm
                  </Button>
                  <Button size="sm" variant="ghost" onClick={() => deleteMemory(m.id)}>
                    <Trash2 className="h-3.5 w-3.5 text-[var(--error)]" />
                  </Button>
                </div>
              </div>
            ))}
          </CardContent>
        </Card>
      )}

      {/* Confirmed Memories Grouped by Type */}
      {(memories.data ?? []).length === 0 ? (
        <Card>
          <CardContent className="py-10">
            <Empty>No saved memories yet. Chat in Ask or add a memory above to get personalized answers across tasks.</Empty>
          </CardContent>
        </Card>
      ) : (
        <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
          {MEMORY_GROUPS.filter((g) => grouped[g.key].length > 0).map((g) => (
            <Card key={g.key}>
              <CardHeader className="border-b border-[var(--border)] pb-3">
                <div className="flex items-center justify-between gap-2">
                  <div>
                    <CardTitle>{g.title}</CardTitle>
                    <div className="text-[11.5px] text-[var(--text-muted)]">{g.subtitle}</div>
                  </div>
                  <Badge tone="neutral">{grouped[g.key].length}</Badge>
                </div>
              </CardHeader>
              <CardContent className="divide-y divide-[var(--border)] p-0">
                {grouped[g.key].map((m) => {
                  const isEditing = editingId === m.id;
                  const histOpen = !!expandedHistory[m.id];
                  return (
                    <div key={m.id} className="px-4 py-3 text-[13px] space-y-2">
                      <div className="flex items-start justify-between gap-2">
                        <div className="space-y-1 min-w-0">
                          <div className="flex flex-wrap items-center gap-2">
                            <span className="font-mono text-[11px] text-[var(--text-muted)]">[M{m.id}]</span>
                            <span className="font-medium text-[var(--text)]">{m.label}:</span>
                            {!isEditing && (
                              <span className="font-semibold text-[var(--text)]">{formatMemoryDisplay(m)}</span>
                            )}
                            {m.sensitive && (
                              <Badge tone="warning">
                                <ShieldAlert className="h-3 w-3 mr-0.5 inline" /> Sensitive
                              </Badge>
                            )}
                          </div>
                          <div className="flex flex-wrap items-center gap-2 text-[11.5px] text-[var(--text-muted)]">
                            <span>{sourceLabel(m.source)}</span>
                            {m.sourceAssistantName && <span>· via {m.sourceAssistantName}</span>}
                            <span>· {shortDate(m.updatedAt || m.createdAt)}</span>
                            <span>· {Math.round((m.confidence ?? 1) * 100)}% conf.</span>
                          </div>
                          {m.quote && m.quote !== m.value?.text && (
                            <div className="text-[11.5px] text-[var(--text-muted)] italic truncate" title={m.quote}>
                              &ldquo;{m.quote}&rdquo;
                            </div>
                          )}
                        </div>

                        {!isEditing && (
                          <div className="flex items-center gap-1 shrink-0">
                            {m.supersedesId && (
                              <Button size="icon" variant="ghost" title="Undo to previous value" onClick={() => undoMemory(m.id)}>
                                <Undo2 className="h-3.5 w-3.5" />
                              </Button>
                            )}
                            {m.history && m.history.length > 0 && (
                              <Button
                                size="icon"
                                variant="ghost"
                                title="View history"
                                onClick={() => setExpandedHistory((p) => ({ ...p, [m.id]: !p[m.id] }))}
                              >
                                <History className="h-3.5 w-3.5" />
                              </Button>
                            )}
                            <Button
                              size="icon"
                              variant="ghost"
                              title="Edit"
                              onClick={() => {
                                setEditingId(m.id);
                                setEditVal(m.type === "FINANCE" && m.value?.amount != null ? String(m.value.amount) : m.value?.text || m.text);
                                setEditPeriod(m.value?.period ?? "NONE");
                              }}
                            >
                              <Edit3 className="h-3.5 w-3.5" />
                            </Button>
                            <Button size="icon" variant="ghost" title="Delete" onClick={() => deleteMemory(m.id)}>
                              <Trash2 className="h-3.5 w-3.5 text-[var(--error)]" />
                            </Button>
                          </div>
                        )}
                      </div>

                      {isEditing && (
                        <div className="flex flex-wrap items-center gap-2 pt-1">
                          <Input
                            className="h-8 flex-1 min-w-[180px]"
                            value={editVal}
                            onChange={(e) => setEditVal(e.target.value)}
                          />
                          {m.type === "FINANCE" && (
                            <NativeSelect
                              className="h-8 w-28"
                              value={editPeriod}
                              onChange={(e) => setEditPeriod(e.target.value as FinancePeriod)}
                            >
                              <option value="MONTHLY">Monthly</option>
                              <option value="ANNUAL">Annual</option>
                              <option value="NONE">One-time</option>
                            </NativeSelect>
                          )}
                          <Button size="sm" onClick={() => saveEdit(m)}>Save</Button>
                          <Button size="sm" variant="ghost" onClick={() => setEditingId(null)}>
                            <X className="h-3.5 w-3.5" />
                          </Button>
                        </div>
                      )}

                      {histOpen && m.history && m.history.length > 0 && (
                        <Alert tone="info" className="text-[11.5px] py-2">
                          <div className="font-semibold mb-1">History ({m.history.length})</div>
                          <ul className="m-0 pl-4 space-y-0.5">
                            {m.history.map((h) => (
                              <li key={h.id}>
                                {h.text || h.value?.text || formatMemoryDisplay({ type: m.type, text: h.text, value: h.value })} ·{" "}
                                {sourceLabel(h.source)} · {shortDate(h.createdAt)} ({h.status})
                              </li>
                            ))}
                          </ul>
                        </Alert>
                      )}
                    </div>
                  );
                })}
              </CardContent>
            </Card>
          ))}
        </div>
      )}
    </div>
  );
}
