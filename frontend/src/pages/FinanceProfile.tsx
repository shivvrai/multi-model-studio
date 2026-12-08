import { useMemo, useState } from "react";
import { AlertTriangle, Check, Edit3, History, Plus, ShieldCheck, Trash2, Undo2, X } from "lucide-react";
import { del, get, post, put } from "../api";
import { Alert } from "../components/ui/alert";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardHeader, CardTitle, SectionLabel } from "../components/ui/card";
import { Input, Label } from "../components/ui/input";
import { NativeSelect } from "../components/ui/select";
import { useToast } from "../components/ui/toast";
import { cn } from "../lib/utils";
import type { FactValue, FinanceConsent, FinanceFact, FinanceField, FinanceGroup, FinancePeriod } from "../types";
import { Badge, Empty, ErrorBox, Spinner, useLoad } from "../ui";

const GROUPS: { key: FinanceGroup; title: string; subtitle: string }[] = [
  { key: "INCOME", title: "Income", subtitle: "Salary components, freelance work, and other earnings" },
  { key: "DEDUCTION", title: "Deductions", subtitle: "PF, rent paid, and Section 80C/80D investments" },
  { key: "TAX", title: "Taxes", subtitle: "TDS and tax regime preferences" },
  { key: "LOAN", title: "Loans", subtitle: "Home loan EMIs and obligations" },
  { key: "OTHER", title: "Other details", subtitle: "Employer, pay month, custom profile notes" },
];

export function formatFactValue(v: FactValue | null | undefined): string {
  if (!v) return "—";
  if (v.amount !== null && v.amount !== undefined) {
    const numStr = Number(v.amount).toLocaleString("en-IN", { maximumFractionDigits: 2 });
    const prefix = v.currency === "INR" || v.currency === null ? "₹" : `${v.currency} `;
    const suffix = v.period === "MONTHLY" ? "/month" : v.period === "ANNUAL" ? "/year" : "";
    return `${prefix}${numStr}${suffix}`;
  }
  return v.text || "—";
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
  return "manual";
}

export default function FinanceProfile() {
  const { success, error: toastError } = useToast();
  const fields = useLoad(() => get<FinanceField[]>("/api/finance/fields"), []);
  const facts = useLoad(() => get<FinanceFact[]>("/api/finance/facts"), []);
  const consent = useLoad(() => get<FinanceConsent>("/api/finance/consent"), []);

  const [adding, setAdding] = useState(false);
  const [newKey, setNewKey] = useState("bonus");
  const [customKey, setCustomKey] = useState("");
  const [newRawVal, setNewRawVal] = useState("");
  const [newPeriod, setNewPeriod] = useState<"" | FinancePeriod>("");
  const [savingAdd, setSavingAdd] = useState(false);

  const [editingId, setEditingId] = useState<number | null>(null);
  const [editVal, setEditVal] = useState("");
  const [editPeriod, setEditPeriod] = useState<FinancePeriod>("MONTHLY");
  const [expandedHistory, setExpandedHistory] = useState<Record<number, boolean>>({});
  const [confirmDeleteAll, setConfirmDeleteAll] = useState(false);
  const [busyAll, setBusyAll] = useState(false);

  const vagueFacts = useMemo(
    () => (facts.data ?? []).filter((f) => f.clarity === "VAGUE"),
    [facts.data],
  );

  const grouped = useMemo(() => {
    const map: Record<FinanceGroup, FinanceFact[]> = {
      INCOME: [],
      DEDUCTION: [],
      TAX: [],
      LOAN: [],
      OTHER: [],
    };
    for (const f of facts.data ?? []) {
      if (f.clarity === "VAGUE") continue;
      const g = map[f.group] ? f.group : "OTHER";
      map[g].push(f);
    }
    return map;
  }, [facts.data]);

  async function toggleConsent() {
    if (!consent.data) return;
    try {
      const next = await put<FinanceConsent>("/api/finance/consent", {
        rememberFacts: !consent.data.rememberFacts,
      });
      consent.setData(next);
      success(next.rememberFacts ? "Profile memory enabled" : "Profile memory paused");
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function handleAddFact() {
    const key = newKey === "__custom__" ? `custom.${customKey.trim().toLowerCase().replace(/\s+/g, "_")}` : newKey;
    if (!newRawVal.trim()) return;
    setSavingAdd(true);
    try {
      await post("/api/finance/facts", {
        fieldKey: key,
        rawValue: newRawVal.trim(),
        period: newPeriod || undefined,
      });
      setNewRawVal("");
      setCustomKey("");
      setAdding(false);
      await facts.reload();
      success("Profile fact saved");
    } catch (e) {
      toastError((e as Error).message);
    } finally {
      setSavingAdd(false);
    }
  }

  async function handleSaveEdit(factId: number) {
    if (!editVal.trim()) return;
    try {
      await put(`/api/finance/facts/${factId}`, {
        rawValue: editVal.trim(),
        period: editPeriod,
      });
      setEditingId(null);
      await facts.reload();
      success("Updated profile fact");
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function handleConfirm(factId: number) {
    try {
      await post(`/api/finance/facts/${factId}/confirm`, {});
      await facts.reload();
      success("Fact confirmed and added to calculations");
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function handleUndo(factId: number) {
    try {
      await post(`/api/finance/facts/${factId}/undo`, {});
      await facts.reload();
      success("Reverted change and restored previous value");
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function handleDelete(factId: number) {
    try {
      await del(`/api/finance/facts/${factId}`);
      await facts.reload();
      success("Fact removed from active profile");
    } catch (e) {
      toastError((e as Error).message);
    }
  }

  async function handleDeleteAll() {
    setBusyAll(true);
    try {
      await del("/api/finance/all");
      setConfirmDeleteAll(false);
      await Promise.all([facts.reload(), consent.reload()]);
      success("All finance facts and Ask chats deleted");
    } catch (e) {
      toastError((e as Error).message);
    } finally {
      setBusyAll(false);
    }
  }

  return (
    <div className="mx-auto max-w-5xl space-y-6">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h1 className="m-0 text-[24px] font-semibold">My finance profile</h1>
          <p className="mt-1 text-[13px] text-[var(--text-muted)]">
            Your private financial details remembered across every Ask chat and task. Only visible to you.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <Button variant="outline" size="sm" onClick={() => setAdding((v) => !v)}>
            <Plus className="h-3.5 w-3.5" />
            Add fact
          </Button>
          {!confirmDeleteAll ? (
            <Button
              variant="outline"
              size="sm"
              className="border-[var(--error)]/40 text-[var(--error)] hover:bg-[var(--error-soft)]"
              onClick={() => setConfirmDeleteAll(true)}
            >
              <Trash2 className="h-3.5 w-3.5" />
              Delete all
            </Button>
          ) : (
            <div className="inline-flex items-center gap-2 rounded-[8px] border border-[var(--error)] bg-[var(--error-soft)]/30 px-2.5 py-1">
              <span className="text-[12px] text-[var(--error)] font-medium">Wipe facts &amp; Ask chats?</span>
              <Button size="sm" variant="destructive" disabled={busyAll} onClick={handleDeleteAll}>
                {busyAll ? "Deleting…" : "Confirm"}
              </Button>
              <Button size="sm" variant="ghost" onClick={() => setConfirmDeleteAll(false)}>
                Cancel
              </Button>
            </div>
          )}
        </div>
      </div>

      {/* Privacy & Consent Banner */}
      <Card>
        <CardContent className="flex flex-wrap items-center justify-between gap-3 py-3.5">
          <div className="flex items-start gap-2.5">
            <ShieldCheck className="mt-0.5 h-4 w-4 shrink-0 text-[var(--accent)]" />
            <div className="text-[13px]">
              <div className="font-medium text-[var(--text)]">Remember finance details I share</div>
              <div className="text-[12px] text-[var(--text-muted)]">
                Automatically save salary, deductions, and finance facts from forms and chats. Passwords, OTPs, CVVs, and card numbers are never stored.
              </div>
            </div>
          </div>
          <label className="inline-flex items-center gap-2 text-[13px] font-medium cursor-pointer select-none">
            <input
              type="checkbox"
              checked={consent.data?.rememberFacts ?? true}
              onChange={toggleConsent}
              className="h-4 w-4 accent-[var(--accent)]"
            />
            <span>{consent.data?.rememberFacts === false ? "Paused" : "Enabled"}</span>
          </label>
        </CardContent>
      </Card>

      {adding && (
        <Card className="border-[var(--accent)]/40">
          <CardHeader className="border-b border-[var(--border)] pb-2.5">
            <CardTitle>Add profile fact</CardTitle>
          </CardHeader>
          <CardContent className="space-y-3 pt-4">
            <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
              <div>
                <Label htmlFor="fp-field">Field</Label>
                <NativeSelect id="fp-field" value={newKey} onChange={(e) => setNewKey(e.target.value)}>
                  {(fields.data ?? []).map((f) => (
                    <option key={f.key} value={f.key}>
                      {f.label} ({f.group.toLowerCase()})
                    </option>
                  ))}
                  <option value="__custom__">Custom field…</option>
                </NativeSelect>
              </div>
              {newKey === "__custom__" && (
                <div>
                  <Label htmlFor="fp-custom-key">Custom key</Label>
                  <Input
                    id="fp-custom-key"
                    placeholder="e.g. dependents"
                    value={customKey}
                    onChange={(e) => setCustomKey(e.target.value)}
                  />
                </div>
              )}
              <div>
                <Label htmlFor="fp-val">Value (e.g. 50k, 1.5 lakh, Acme Corp)</Label>
                <Input
                  id="fp-val"
                  placeholder="Enter amount or text…"
                  value={newRawVal}
                  onChange={(e) => setNewRawVal(e.target.value)}
                />
              </div>
              <div>
                <Label htmlFor="fp-period">Period</Label>
                <NativeSelect
                  id="fp-period"
                  value={newPeriod}
                  onChange={(e) => setNewPeriod(e.target.value as "" | FinancePeriod)}
                >
                  <option value="">Default from field</option>
                  <option value="MONTHLY">Monthly</option>
                  <option value="ANNUAL">Annual</option>
                  <option value="NONE">One-off / Text</option>
                </NativeSelect>
              </div>
            </div>
            <div className="flex items-center gap-2">
              <Button size="sm" disabled={savingAdd || !newRawVal.trim()} onClick={handleAddFact}>
                {savingAdd ? "Saving…" : "Save to profile"}
              </Button>
              <Button size="sm" variant="ghost" onClick={() => setAdding(false)}>
                Cancel
              </Button>
            </div>
          </CardContent>
        </Card>
      )}

      <ErrorBox error={facts.error || fields.error || consent.error} />

      {facts.loading && !facts.data ? (
        <div className="py-10 flex justify-center"><Spinner /></div>
      ) : (facts.data ?? []).length === 0 ? (
        <Card>
          <CardContent className="py-10 text-center space-y-2">
            <Empty>No active finance facts stored yet.</Empty>
            <p className="text-[12.5px] text-[var(--text-muted)]">
              Submit a form or share details in Ask chat, or click <strong>Add fact</strong> above.
            </p>
          </CardContent>
        </Card>
      ) : (
        <div className="space-y-4">
          {vagueFacts.length > 0 && (
            <Card className="border-[var(--warning)]/50 bg-[var(--warning-soft)]/15">
              <CardHeader className="border-b border-[var(--warning)]/30 pb-2.5">
                <div className="flex items-center justify-between gap-2">
                  <CardTitle className="flex items-center gap-2">
                    <AlertTriangle className="h-4 w-4 text-[var(--warning)]" />
                    Needs confirmation ({vagueFacts.length})
                  </CardTitle>
                  <SectionLabel>Approximate or conflicting chat details — excluded from exact totals until confirmed</SectionLabel>
                </div>
              </CardHeader>
              <CardContent className="divide-y divide-[var(--border)] p-0">
                {vagueFacts.map((fact) => {
                  const isEditing = editingId === fact.id;
                  return (
                    <div key={fact.id} className="px-4 py-3 flex flex-wrap items-start justify-between gap-3">
                      <div className="min-w-0 flex-1 space-y-1">
                        <div className="flex flex-wrap items-center gap-2">
                          <span className="font-medium text-[13.5px] text-[var(--text)]">{fact.label}</span>
                          <Badge value="approximate" tone="warning" />
                          <span className="text-[11.5px] text-[var(--text-muted)]">{shortDate(fact.createdAt)}</span>
                        </div>
                        {isEditing ? (
                          <div className="flex flex-wrap items-center gap-2 pt-1">
                            <Input
                              aria-label={`Edit ${fact.label}`}
                              value={editVal}
                              onChange={(e) => setEditVal(e.target.value)}
                              className="w-52"
                            />
                            <NativeSelect
                              aria-label="Edit period"
                              value={editPeriod}
                              onChange={(e) => setEditPeriod(e.target.value as FinancePeriod)}
                              className="w-36"
                            >
                              <option value="MONTHLY">Monthly</option>
                              <option value="ANNUAL">Annual</option>
                              <option value="NONE">One-off / Text</option>
                            </NativeSelect>
                            <Button size="sm" onClick={() => handleSaveEdit(fact.id)}>
                              <Check className="h-3.5 w-3.5" /> Save &amp; Confirm
                            </Button>
                            <Button size="sm" variant="ghost" onClick={() => setEditingId(null)}>
                              <X className="h-3.5 w-3.5" /> Cancel
                            </Button>
                          </div>
                        ) : (
                          <div className="font-mono text-[15px] font-semibold tabular-nums text-[var(--text)]">
                            ~{formatFactValue(fact.value)}
                          </div>
                        )}
                        {fact.quote && !isEditing && (
                          <div className="text-[11.5px] italic text-[var(--text-muted)]">“{fact.quote}”</div>
                        )}
                      </div>
                      {!isEditing && (
                        <div className="flex items-center gap-1.5 shrink-0">
                          <Button size="sm" onClick={() => handleConfirm(fact.id)}>
                            <Check className="h-3.5 w-3.5" /> Confirm
                          </Button>
                          <Button
                            size="sm"
                            variant="ghost"
                            onClick={() => {
                              setEditingId(fact.id);
                              setEditVal(
                                fact.value.amount !== null && fact.value.amount !== undefined
                                  ? String(fact.value.amount)
                                  : fact.value.text ?? "",
                              );
                              setEditPeriod(fact.value.period ?? "NONE");
                            }}
                          >
                            <Edit3 className="h-3.5 w-3.5" /> Edit
                          </Button>
                          <Button
                            size="sm"
                            variant="ghost"
                            className="text-[var(--error)]"
                            onClick={() => handleDelete(fact.id)}
                          >
                            <Trash2 className="h-3.5 w-3.5" />
                          </Button>
                        </div>
                      )}
                    </div>
                  );
                })}
              </CardContent>
            </Card>
          )}

          {GROUPS.map((grp) => {
            const list = grouped[grp.key];
            if (!list || list.length === 0) return null;
            return (
              <Card key={grp.key}>
                <CardHeader className="border-b border-[var(--border)] pb-2.5">
                  <div className="flex items-center justify-between gap-2">
                    <CardTitle>{grp.title}</CardTitle>
                    <SectionLabel>{grp.subtitle}</SectionLabel>
                  </div>
                </CardHeader>
                <CardContent className="divide-y divide-[var(--border)] p-0">
                  {list.map((fact) => {
                    const isEditing = editingId === fact.id;
                    const histOpen = !!expandedHistory[fact.id];
                    const latestPrev = fact.history?.[0];
                    return (
                      <div key={fact.id} className="px-4 py-3 space-y-2">
                        <div className="flex flex-wrap items-start justify-between gap-3">
                          <div className="min-w-0 flex-1 space-y-1">
                            <div className="flex flex-wrap items-center gap-2">
                              <span className="font-medium text-[13.5px] text-[var(--text)]">{fact.label}</span>
                              <span className="rounded bg-[var(--panel-subtle)] px-1.5 py-0.5 font-mono text-[10.5px] text-[var(--text-muted)]">
                                {fact.fieldKey}
                              </span>
                              <Badge value={sourceLabel(fact.source)} tone="neutral" />
                              <span className="text-[11.5px] text-[var(--text-muted)]">{shortDate(fact.createdAt)}</span>
                            </div>

                            {isEditing ? (
                              <div className="flex flex-wrap items-center gap-2 pt-1">
                                <Input
                                  aria-label={`Edit ${fact.label}`}
                                  value={editVal}
                                  onChange={(e) => setEditVal(e.target.value)}
                                  className="w-52"
                                />
                                <NativeSelect
                                  aria-label="Edit period"
                                  value={editPeriod}
                                  onChange={(e) => setEditPeriod(e.target.value as FinancePeriod)}
                                  className="w-36"
                                >
                                  <option value="MONTHLY">Monthly</option>
                                  <option value="ANNUAL">Annual</option>
                                  <option value="NONE">One-off / Text</option>
                                </NativeSelect>
                                <Button size="sm" onClick={() => handleSaveEdit(fact.id)}>
                                  <Check className="h-3.5 w-3.5" /> Save
                                </Button>
                                <Button size="sm" variant="ghost" onClick={() => setEditingId(null)}>
                                  <X className="h-3.5 w-3.5" /> Cancel
                                </Button>
                              </div>
                            ) : (
                              <div className="font-mono text-[15px] font-semibold tabular-nums text-[var(--text)]">
                                {formatFactValue(fact.value)}
                              </div>
                            )}

                            {fact.quote && !isEditing && (
                              <div className="text-[11.5px] italic text-[var(--text-muted)]">
                                “{fact.quote}”
                              </div>
                            )}

                            {latestPrev && (
                              <div className="flex flex-wrap items-center gap-2 text-[11.5px] text-[var(--text-muted)]">
                                <button
                                  type="button"
                                  onClick={() => setExpandedHistory((p) => ({ ...p, [fact.id]: !p[fact.id] }))}
                                  className="inline-flex items-center gap-1 rounded px-1 py-0.5 hover:bg-[var(--panel-subtle)] bg-transparent border-0 text-[var(--text-muted)] cursor-pointer"
                                >
                                  <History className="h-3 w-3" />
                                  <span>
                                    was {formatFactValue(latestPrev.value)} until {shortDate(fact.createdAt)}
                                    {fact.history.length > 1 ? ` (${fact.history.length} changes)` : ""}
                                  </span>
                                </button>
                              </div>
                            )}
                          </div>

                          {!isEditing && (
                            <div className="flex items-center gap-1.5 shrink-0">
                              {fact.supersedesId !== null && (
                                <Button
                                  size="sm"
                                  variant="outline"
                                  title="Undo latest change and restore previous value"
                                  onClick={() => handleUndo(fact.id)}
                                >
                                  <Undo2 className="h-3 w-3" /> Undo
                                </Button>
                              )}
                              <Button
                                size="sm"
                                variant="ghost"
                                aria-label={`Edit ${fact.label}`}
                                onClick={() => {
                                  setEditingId(fact.id);
                                  setEditVal(
                                    fact.value.amount !== null && fact.value.amount !== undefined
                                      ? String(fact.value.amount)
                                      : fact.value.text ?? "",
                                  );
                                  setEditPeriod(fact.value.period ?? "NONE");
                                }}
                              >
                                <Edit3 className="h-3.5 w-3.5" /> Edit
                              </Button>
                              <Button
                                size="sm"
                                variant="ghost"
                                aria-label={`Delete ${fact.label}`}
                                className="text-[var(--error)]"
                                onClick={() => handleDelete(fact.id)}
                              >
                                <Trash2 className="h-3.5 w-3.5" />
                              </Button>
                            </div>
                          )}
                        </div>

                        {histOpen && fact.history.length > 0 && (
                          <div className="ml-2 border-l-2 border-[var(--border)] pl-3 space-y-1 text-[11.5px] text-[var(--text-muted)]">
                            {fact.history.map((h) => (
                              <div key={h.id} className="flex flex-wrap items-center gap-2">
                                <span className={cn(h.status === "DELETED" && "line-through")}>
                                  {formatFactValue(h.value)}
                                </span>
                                <span>· {sourceLabel(h.source)}</span>
                                <span>· {shortDate(h.createdAt)}</span>
                                <span className="uppercase text-[10px]">({h.status.toLowerCase()})</span>
                              </div>
                            ))}
                          </div>
                        )}
                      </div>
                    );
                  })}
                </CardContent>
              </Card>
            );
          })}
        </div>
      )}

      {consent.data?.rememberFacts === false && (
        <Alert tone="warn" className="text-[12.5px]">
          <AlertTriangle className="h-4 w-4 inline mr-1.5" />
          Profile memory is currently paused — new forms and chat messages won&apos;t save facts until you re-enable it above.
        </Alert>
      )}
    </div>
  );
}
