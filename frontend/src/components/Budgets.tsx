import { useState } from "react";
import { Pencil, Plus, Trash2 } from "lucide-react";
import { del, get, post, put } from "../api";
import { useAuth } from "../auth";
import type { Budget, BudgetOverview, BudgetState, Model } from "../types";
import { Empty, ErrorBox, fmtUsd, useLoad } from "../ui";
import { Alert } from "./ui/alert";
import { Button } from "./ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "./ui/card";
import { Input, Label } from "./ui/input";
import { NativeSelect } from "./ui/select";
import { TableSkeleton } from "./ui/skeleton";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "./ui/table";
import { useToast } from "./ui/toast";

const BAR: Record<BudgetState, string> = {
  OK: "bg-[var(--accent)]",
  WARNING: "bg-[var(--warning)]",
  EXCEEDED: "bg-[var(--error)]",
};
const PILL: Record<BudgetState, string> = {
  OK: "bg-[var(--success-soft)] text-[var(--success)] border-[var(--success-border)]",
  WARNING: "bg-[var(--warning-soft)] text-[var(--warning)] border-[var(--warning-border)]",
  EXCEEDED: "bg-[var(--error-soft)] text-[var(--error)] border-[var(--error-border)]",
};
/** Limits are usually whole amounts: $25.00, not $25.0000. Tiny test limits keep their decimals. */
const fmtLimit = (v: number) => (Number(v) >= 1 ? `$${Number(v).toFixed(2)}` : fmtUsd(v));

const STATE_LABEL: Record<BudgetState, string> = { OK: "On track", WARNING: "Near limit", EXCEEDED: "Over limit" };

interface Form { scope: "USER" | "MODEL"; targetId: string; limit: string; warn: string }
const EMPTY_FORM: Form = { scope: "USER", targetId: "", limit: "", warn: "80" };

/** Monthly spend limits per user or model, with this month's spend. Admins edit; analysts read. */
export default function Budgets() {
  const { has } = useAuth();
  const admin = has("ADMIN");
  const { success, error: toastError } = useToast();
  const b = useLoad(() => get<BudgetOverview>("/api/budgets"), []);
  const users = useLoad(
    () => (admin ? get<{ id: number; displayName: string; active: boolean }[]>("/api/users") : Promise.resolve([])),
    [admin],
  );
  const models = useLoad(() => (admin ? get<Model[]>("/api/models") : Promise.resolve([])), [admin]);
  const [form, setForm] = useState<Form | null>(null);
  const [editing, setEditing] = useState<Budget | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [saving, setSaving] = useState(false);

  const open = (x: Budget | null) => {
    setError(null);
    setEditing(x);
    setForm(x ? { scope: x.scope, targetId: String(x.userId ?? x.modelId), limit: String(x.monthlyLimitUsd), warn: String(x.warnPercent) } : EMPTY_FORM);
  };

  const save = async () => {
    if (!form) return;
    setError(null);
    setSaving(true);
    try {
      const limit = Number(form.limit);
      const warn = Number(form.warn);
      if (editing) {
        await put(`/api/budgets/${editing.id}`, { monthlyLimitUsd: limit, warnPercent: warn });
      } else {
        await post("/api/budgets", {
          scope: form.scope,
          userId: form.scope === "USER" ? Number(form.targetId) || null : null,
          modelId: form.scope === "MODEL" ? Number(form.targetId) || null : null,
          monthlyLimitUsd: limit,
          warnPercent: warn,
        });
      }
      success(editing ? "Budget updated" : "Budget added");
      setForm(null);
      setEditing(null);
      b.reload();
    } catch (e) {
      setError(e);
      toastError("Could not save the budget");
    } finally {
      setSaving(false);
    }
  };

  const remove = async (x: Budget) => {
    if (!window.confirm(`Delete the budget for ${x.userName ?? x.modelName}?`)) return;
    try {
      await del(`/api/budgets/${x.id}`);
      success("Budget deleted");
      b.reload();
    } catch (e) {
      setError(e);
    }
  };

  const data = b.data;
  const alerts = data?.budgets.filter((x) => x.state !== "OK") ?? [];
  const taken = new Set(data?.budgets.filter((x) => x.scope === (form?.scope ?? "USER")).map((x) => x.userId ?? x.modelId));

  return (
    <Card>
      <CardHeader className="flex flex-row items-center justify-between gap-2 border-b border-[var(--border)] pb-3">
        <div>
          <CardTitle>Monthly budgets</CardTitle>
          {data && (
            <p className="m-0 mt-0.5 text-[12px] text-[var(--text-muted)]">
              {data.month} (UTC), resets on {data.resetsOn}.{" "}
              {data.countsDemoSpend ? "Demo mode: simulated demo spend is counted so you can try budgets." : "Counts real (non-demo) spend only."}{" "}
              Budgets warn; they don&apos;t block runs.
            </p>
          )}
        </div>
        {admin && !form && (
          <Button size="sm" variant="outline" onClick={() => open(null)}>
            <Plus size={13} /> Add budget
          </Button>
        )}
      </CardHeader>
      <CardContent className="space-y-3">
        <ErrorBox error={b.error} />
        {alerts.map((x) => (
          <Alert key={x.id} tone={x.state === "EXCEEDED" ? "error" : "warn"}>
            {x.scope === "USER" ? x.userName : x.modelName}: {fmtUsd(x.spentUsd)} of {fmtLimit(x.monthlyLimitUsd)} spent this month ({x.percentUsed}%)
            {x.state === "EXCEEDED" ? ", over the limit." : `, past the ${x.warnPercent}% warning level.`}
          </Alert>
        ))}

        {form && (
          <div className="grid grid-cols-1 items-end gap-3 rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] p-3 sm:grid-cols-[120px_1fr_140px_110px_auto]">
            <div>
              <Label htmlFor="budget-scope">Applies to</Label>
              <NativeSelect id="budget-scope" value={form.scope} disabled={!!editing}
                onChange={(e) => setForm({ ...form, scope: e.target.value as Form["scope"], targetId: "" })}>
                <option value="USER">A user</option>
                <option value="MODEL">A model</option>
              </NativeSelect>
            </div>
            <div>
              <Label htmlFor="budget-target">{form.scope === "USER" ? "User" : "Model"}</Label>
              <NativeSelect id="budget-target" value={form.targetId} disabled={!!editing}
                onChange={(e) => setForm({ ...form, targetId: e.target.value })}>
                <option value="">Select…</option>
                {form.scope === "USER"
                  ? users.data?.filter((u) => u.active).map((u) => (
                      <option key={u.id} value={u.id} disabled={!editing && taken.has(u.id)}>
                        {u.displayName}{!editing && taken.has(u.id) ? " (has a budget)" : ""}
                      </option>
                    ))
                  : models.data?.map((m) => (
                      <option key={m.id} value={m.id} disabled={!editing && taken.has(m.id)}>
                        {m.displayName}{!editing && taken.has(m.id) ? " (has a budget)" : ""}
                      </option>
                    ))}
              </NativeSelect>
            </div>
            <div>
              <Label htmlFor="budget-limit">Monthly limit (USD)</Label>
              <Input id="budget-limit" type="number" min="0" step="0.01" value={form.limit}
                onChange={(e) => setForm({ ...form, limit: e.target.value })} placeholder="50" />
            </div>
            <div>
              <Label htmlFor="budget-warn">Warn at %</Label>
              <Input id="budget-warn" type="number" min="1" max="100" value={form.warn}
                onChange={(e) => setForm({ ...form, warn: e.target.value })} />
            </div>
            <div className="flex gap-2">
              <Button size="sm" variant="default" disabled={saving || !form.limit || (!editing && !form.targetId)} onClick={save}>
                {editing ? "Save" : "Add"}
              </Button>
              <Button size="sm" variant="ghost" onClick={() => { setForm(null); setEditing(null); setError(null); }}>Cancel</Button>
            </div>
          </div>
        )}
        <ErrorBox error={error} />

        {b.loading && !data ? (
          <TableSkeleton rows={3} cols={5} />
        ) : data && data.budgets.length === 0 ? (
          <Empty>{admin ? "No budgets yet. Add one to get warned before spend runs over." : "No budgets have been set."}</Empty>
        ) : (
          data && (
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>Budget</TableHead>
                  <TableHead className="w-[38%]">Spent this month</TableHead>
                  <TableHead className="text-right">Limit</TableHead>
                  <TableHead>Status</TableHead>
                  {admin && <TableHead />}
                </TableRow>
              </TableHeader>
              <TableBody>
                {data.budgets.map((x) => (
                  <TableRow key={x.id}>
                    <TableCell>
                      <div className="text-[13px] font-medium">{x.scope === "USER" ? x.userName : x.modelName}</div>
                      <div className="text-[11.5px] text-[var(--text-muted)]">{x.scope === "USER" ? "User" : "Model"} · warns at {x.warnPercent}%</div>
                    </TableCell>
                    <TableCell>
                      <div className="flex items-center gap-2">
                        <span className="relative block h-2.5 flex-1 overflow-hidden rounded-[4px] bg-[var(--panel-subtle)]">
                          <span className={`block h-full rounded-[4px] ${BAR[x.state]}`} style={{ width: `${Math.min(100, x.percentUsed)}%` }} />
                          <span className="absolute top-0 h-full w-px bg-[var(--text-muted)] opacity-60" style={{ left: `${x.warnPercent}%` }} title={`Warning at ${x.warnPercent}%`} />
                        </span>
                        <span className="w-40 shrink-0 whitespace-nowrap text-right font-mono text-[11.5px] tabular-nums">
                          {fmtUsd(x.spentUsd)} · {x.percentUsed}%
                        </span>
                      </div>
                    </TableCell>
                    <TableCell className="text-right font-mono text-[12px] tabular-nums">{fmtLimit(x.monthlyLimitUsd)}</TableCell>
                    <TableCell>
                      <span className={`inline-flex rounded-full border px-2 py-0.5 text-[11.5px] font-medium ${PILL[x.state]}`}>{STATE_LABEL[x.state]}</span>
                    </TableCell>
                    {admin && (
                      <TableCell className="text-right">
                        <div className="flex justify-end gap-1">
                          <Button size="icon" variant="ghost" aria-label="Edit budget" title="Edit" onClick={() => open(x)}><Pencil size={13} /></Button>
                          <Button size="icon" variant="ghost" aria-label="Delete budget" title="Delete" onClick={() => remove(x)}><Trash2 size={13} /></Button>
                        </div>
                      </TableCell>
                    )}
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          )
        )}
      </CardContent>
    </Card>
  );
}
