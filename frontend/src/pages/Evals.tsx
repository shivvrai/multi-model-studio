import { useEffect, useMemo, useState } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router-dom";
import {
  AlertTriangle,
  ArrowLeft,
  Check,
  ChevronDown,
  ChevronRight,
  ExternalLink,
  Pencil,
  Play,
  Plus,
  Trash2,
  X,
} from "lucide-react";
import { del, get, patch, post, put } from "../api";
import { useAuth } from "../auth";
import { CheckEditor, suggestChecks } from "../components/CheckEditor";
import ModelPicker from "../components/ModelPicker";
import { Alert } from "../components/ui/alert";
import { Badge as UiBadge, ProviderBadge } from "../components/ui/badge";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle, SectionLabel } from "../components/ui/card";
import { CodeViewer } from "../components/ui/code-viewer";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "../components/ui/dialog";
import { Input, Label, Textarea } from "../components/ui/input";
import { NativeSelect } from "../components/ui/select";
import { TableSkeleton } from "../components/ui/skeleton";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";
import { useToast } from "../components/ui/toast";
import { cn } from "../lib/utils";
import type { EvalCase, EvalCell, EvalCheck, EvalRunDetail, EvalSuite, EvalSuiteDetail, Model, Page, Prompt } from "../types";
import { Badge, Empty, ErrorBox, NoModels, Spinner, fmtDate, fmtNum, fmtUsd, useLoad } from "../ui";

const pct = (n: number | null | undefined) => (n === null || n === undefined ? "—" : `${Math.round(n * 100)}%`);

function looksLikeJson(s: string | null | undefined): boolean {
  if (!s) return false;
  const t = s.trim();
  if (!(t.startsWith("{") || t.startsWith("["))) return false;
  try {
    JSON.parse(t);
    return true;
  } catch {
    return false;
  }
}

/** LLM evals: suites of test cases for a prompt, run across models, graded by rules and an optional LLM judge. */
export default function Evals() {
  const { suiteId, runId } = useParams();
  if (runId) return <RunView runId={Number(runId)} />;
  if (suiteId) return <SuiteView suiteId={Number(suiteId)} />;
  return <SuiteList />;
}

// ------------------------------------------------------------------ list

function SuiteList() {
  const { has } = useAuth();
  const toast = useToast();
  const [params] = useSearchParams();
  const promptFilter = params.get("prompt") ? Number(params.get("prompt")) : undefined;
  const nav = useNavigate();
  const canManage = has("ADMIN", "PROMPT_CREATOR", "PROMPT_WRITER");
  const suites = useLoad(() => get<EvalSuite[]>("/api/evals/suites", { promptId: promptFilter }), [promptFilter]);
  const prompts = useLoad(() => (canManage ? get<Page<Prompt>>("/api/prompts", { size: 100 }) : Promise.resolve(null)), []);
  const [form, setForm] = useState({ promptId: promptFilter ? String(promptFilter) : "", name: "", description: "" });
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  async function create() {
    setBusy(true);
    setError(null);
    try {
      const d = await post<EvalSuiteDetail>("/api/evals/suites", {
        promptId: Number(form.promptId),
        name: form.name,
        description: form.description,
      });
      toast.success("Eval suite created");
      nav(`/evals/${d.suite.id}`);
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="space-y-6">
      <div className="space-y-1">
        <div className="flex items-center justify-between gap-3">
          <h2 className="font-serif text-[22px] font-semibold tracking-tight text-[var(--text)]">
            LLM Evals
          </h2>
          {promptFilter && (
            <Button variant="outline" size="sm" onClick={() => nav("/evals")}>
              Show all suites
            </Button>
          )}
        </div>
        <p className="max-w-3xl text-[13px] leading-relaxed text-[var(--text-muted)]">
          Save test cases for a prompt (inputs, a reference answer, and automated checks), run them across multiple
          models at once, and measure pass rates with rule graders and an optional LLM judge.
        </p>
      </div>

      <ErrorBox error={suites.error} />

      {suites.loading ? (
        <Card>
          <CardContent className="pt-5">
            <TableSkeleton rows={4} cols={6} />
          </CardContent>
        </Card>
      ) : suites.data && suites.data.length === 0 ? (
        <Empty>
          No eval suites yet. Create a suite below to start testing prompts across models.
        </Empty>
      ) : suites.data ? (
        <Card>
          <CardHeader className="flex-row items-center justify-between space-y-0 pb-3">
            <div>
              <SectionLabel>Eval suites</SectionLabel>
              <CardTitle className="mt-1">{suites.data.length} suite{suites.data.length === 1 ? "" : "s"}</CardTitle>
            </div>
          </CardHeader>
          <CardContent className="p-0">
            <Table>
              <TableHeader>
                <TableRow className="hover:bg-transparent">
                  <TableHead>Suite</TableHead>
                  <TableHead>Prompt</TableHead>
                  <TableHead className="text-right">Cases</TableHead>
                  <TableHead className="text-right">Runs</TableHead>
                  <TableHead>Last run</TableHead>
                  <TableHead>Pass rate</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {suites.data.map((s) => (
                  <TableRow
                    key={s.id}
                    className="cursor-pointer"
                    onClick={() => nav(`/evals/${s.id}`)}
                  >
                    <TableCell>
                      <Link
                        to={`/evals/${s.id}`}
                        onClick={(e) => e.stopPropagation()}
                        className="font-medium text-[var(--text)] hover:text-[var(--accent)]"
                      >
                        {s.name}
                      </Link>
                      {s.description && (
                        <div className="mt-0.5 text-[12px] text-[var(--text-muted)]">{s.description}</div>
                      )}
                    </TableCell>
                    <TableCell>
                      <div className="flex flex-wrap items-center gap-1.5">
                        <span className="text-[13px] text-[var(--text)]">{s.promptName}</span>
                        <Badge value={s.promptStatus} />
                      </div>
                    </TableCell>
                    <TableCell className="text-right font-mono text-[12px] tabular-nums">{s.caseCount}</TableCell>
                    <TableCell className="text-right font-mono text-[12px] tabular-nums">{s.runCount}</TableCell>
                    <TableCell>
                      {s.lastRun ? (
                        <div className="flex flex-wrap items-center gap-1.5 text-[12px]">
                          <span className="text-[var(--text-muted)]">{fmtDate(s.lastRun.createdAt)}</span>
                          <Badge value={s.lastRun.executionMode} />
                        </div>
                      ) : (
                        <span className="text-[12px] text-[var(--text-muted)]">Never</span>
                      )}
                    </TableCell>
                    <TableCell>
                      {s.lastRun ? <PassRate value={s.lastRun.passRate} /> : <span className="text-[var(--text-muted)]">—</span>}
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </CardContent>
        </Card>
      ) : null}

      {canManage && prompts.data && (
        <Card>
          <CardHeader>
            <SectionLabel>Create</SectionLabel>
            <CardTitle>New eval suite</CardTitle>
            <CardDescription>Attach a reusable suite of test cases and checks to any active prompt.</CardDescription>
          </CardHeader>
          <CardContent className="space-y-4">
            <div className="grid gap-3 md:grid-cols-3">
              <div>
                <Label htmlFor="eval-suite-prompt">Prompt</Label>
                <NativeSelect
                  id="eval-suite-prompt"
                  value={form.promptId}
                  onChange={(e) => setForm({ ...form, promptId: e.target.value })}
                >
                  <option value="">Choose a prompt…</option>
                  {prompts.data.items
                    .filter((p) => p.status !== "ARCHIVED")
                    .map((p) => (
                      <option key={p.id} value={p.id}>
                        {p.name} (v{p.currentVersion?.versionNumber}, {p.status.toLowerCase()})
                      </option>
                    ))}
                </NativeSelect>
              </div>
              <div>
                <Label htmlFor="eval-suite-name">Name</Label>
                <Input
                  id="eval-suite-name"
                  value={form.name}
                  onChange={(e) => setForm({ ...form, name: e.target.value })}
                  placeholder="e.g. Edge cases"
                />
              </div>
              <div>
                <Label htmlFor="eval-suite-desc">Description</Label>
                <Input
                  id="eval-suite-desc"
                  value={form.description}
                  onChange={(e) => setForm({ ...form, description: e.target.value })}
                  placeholder="Optional summary"
                />
              </div>
            </div>
            <ErrorBox error={error} />
            <div className="flex justify-end">
              <Button disabled={busy || !form.promptId || !form.name.trim()} onClick={create}>
                <Plus className="h-3.5 w-3.5" />
                {busy ? "Creating…" : "Create suite"}
              </Button>
            </div>
          </CardContent>
        </Card>
      )}
    </div>
  );
}

function PassRate({ value }: { value: number | null | undefined }) {
  if (value === null || value === undefined) return <span className="text-[var(--text-muted)]">—</span>;
  const pctNum = Math.round(value * 100);
  const barColor =
    value >= 0.8 ? "bg-[var(--success)]" : value >= 0.5 ? "bg-[var(--warning)]" : "bg-[var(--error)]";
  const textColor =
    value >= 0.8 ? "text-[var(--success)]" : value >= 0.5 ? "text-[var(--warning)]" : "text-[var(--error)]";

  return (
    <span className="inline-flex items-center gap-2 font-mono text-[12px] tabular-nums">
      <span className="h-1.5 w-14 overflow-hidden rounded-full bg-[var(--border)]">
        <span className={cn("block h-full rounded-full", barColor)} style={{ width: `${pctNum}%` }} />
      </span>
      <span className={cn("font-medium", textColor)}>{pct(value)}</span>
    </span>
  );
}

// ------------------------------------------------------------------ suite

function SuiteView({ suiteId }: { suiteId: number }) {
  const nav = useNavigate();
  const { me } = useAuth();
  const toast = useToast();
  const d = useLoad(() => get<EvalSuiteDetail>(`/api/evals/suites/${suiteId}`), [suiteId]);
  const models = useLoad(() => get<Model[]>("/api/models"), []);
  const [editing, setEditing] = useState<EvalCase | "new" | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [meta, setMeta] = useState<{ name: string; description: string } | null>(null);
  const [confirmDeleteSuite, setConfirmDeleteSuite] = useState(false);

  if (d.loading && !d.data) {
    return (
      <div className="space-y-4">
        <Spinner />
      </div>
    );
  }
  if (!d.data) return <ErrorBox error={d.error} />;
  const { suite, cases, runs, canManage } = d.data;

  async function remove() {
    try {
      await del(`/api/evals/suites/${suiteId}`);
      toast.success("Eval suite deleted");
      nav("/evals");
    } catch (e) {
      setError(e);
      setConfirmDeleteSuite(false);
    }
  }

  async function saveMeta() {
    if (!meta) return;
    try {
      await patch(`/api/evals/suites/${suiteId}`, meta);
      setMeta(null);
      toast.success("Suite details updated");
      d.reload();
    } catch (e) {
      setError(e);
    }
  }

  return (
    <div className="space-y-6">
      <div>
        <Link
          to="/evals"
          className="inline-flex items-center gap-1.5 text-[12.5px] font-medium text-[var(--text-muted)] transition-colors hover:text-[var(--accent)]"
        >
          <ArrowLeft className="h-3.5 w-3.5" />
          All eval suites
        </Link>
      </div>

      {meta ? (
        <Card>
          <CardHeader>
            <SectionLabel>Edit suite</SectionLabel>
            <CardTitle>Suite details</CardTitle>
          </CardHeader>
          <CardContent className="space-y-3">
            <div>
              <Label>Name</Label>
              <Input value={meta.name} onChange={(e) => setMeta({ ...meta, name: e.target.value })} />
            </div>
            <div>
              <Label>Description</Label>
              <Input value={meta.description} onChange={(e) => setMeta({ ...meta, description: e.target.value })} />
            </div>
            <div className="flex items-center gap-2 pt-1">
              <Button onClick={saveMeta} disabled={!meta.name.trim()}>
                Save details
              </Button>
              <Button variant="outline" onClick={() => setMeta(null)}>
                Cancel
              </Button>
            </div>
          </CardContent>
        </Card>
      ) : (
        <div className="flex flex-wrap items-start justify-between gap-4 border-b border-[var(--border)] pb-4">
          <div className="space-y-1">
            <div className="flex flex-wrap items-center gap-2">
              <h2 className="font-serif text-[22px] font-semibold tracking-tight text-[var(--text)]">
                {suite.name}
              </h2>
              <Badge value={suite.promptStatus} />
            </div>
            <div className="flex flex-wrap items-center gap-1.5 text-[12.5px] text-[var(--text-muted)]">
              <span>
                Prompt{" "}
                <Link to={`/prompts/${suite.promptId}`} className="font-medium text-[var(--accent)] hover:underline">
                  {suite.promptName}
                </Link>{" "}
                <span className="font-mono">v{d.data.promptVersionNumber}</span>
              </span>
              <span>·</span>
              <span>
                {d.data.outputFormat}
                {d.data.hasSchema ? " with JSON Schema" : ""}
              </span>
              <span>·</span>
              <span>by {suite.createdByName}</span>
            </div>
            {suite.description && (
              <p className="pt-1 text-[13px] text-[var(--text)]">{suite.description}</p>
            )}
          </div>
          {canManage && (
            <div className="flex items-center gap-2">
              <Button
                variant="outline"
                size="sm"
                onClick={() => setMeta({ name: suite.name, description: suite.description ?? "" })}
              >
                <Pencil className="h-3.5 w-3.5" />
                Edit details
              </Button>
              {(me?.roles.includes("ADMIN") || suite.createdBy === me?.id) && (
                <Button variant="destructive" size="sm" onClick={() => setConfirmDeleteSuite(true)}>
                  <Trash2 className="h-3.5 w-3.5" />
                  Delete
                </Button>
              )}
            </div>
          )}
        </div>
      )}

      <ErrorBox error={error} onClose={() => setError(null)} />

      <div className="grid gap-5 lg:grid-cols-12">
        <div className="space-y-4 lg:col-span-6">
          <Card>
            <CardHeader className="flex-row items-center justify-between space-y-0">
              <div>
                <SectionLabel>Dataset</SectionLabel>
                <CardTitle className="mt-1">Test cases ({cases.length})</CardTitle>
              </div>
              {canManage && (
                <Button size="sm" variant="outline" onClick={() => setEditing("new")}>
                  <Plus className="h-3.5 w-3.5" />
                  Add test case
                </Button>
              )}
            </CardHeader>
            <CardContent className="space-y-3">
              {editing === "new" && (
                <CaseForm
                  detail={d.data}
                  onDone={(msg) => {
                    setEditing(null);
                    if (msg) toast.success(msg);
                    d.reload();
                  }}
                  onCancel={() => setEditing(null)}
                />
              )}
              {cases.length === 0 && editing !== "new" && (
                <Empty>
                  No test cases yet. Add one with variable inputs and the checks it must pass.
                </Empty>
              )}
              <div className="space-y-2.5">
                {cases.map((c) =>
                  editing !== "new" && typeof editing === "object" && editing?.id === c.id ? (
                    <CaseForm
                      key={c.id}
                      detail={d.data!}
                      existing={c}
                      onDone={(msg) => {
                        setEditing(null);
                        if (msg) toast.success(msg);
                        d.reload();
                      }}
                      onCancel={() => setEditing(null)}
                    />
                  ) : (
                    <CaseSummary key={c.id} c={c} canManage={canManage} onEdit={() => setEditing(c)} />
                  )
                )}
              </div>
            </CardContent>
          </Card>
        </div>

        <div className="space-y-4 lg:col-span-6">
          {d.data.canRun && models.data && <RunPanel detail={d.data} models={models.data} />}
          {!d.data.canRun && (
            <Alert tone="info">
              {canManage
                ? "You can't run this prompt (archived, or a draft you can't edit)."
                : "Your role can view eval results but not run suites."}
            </Alert>
          )}
          <Card>
            <CardHeader>
              <SectionLabel>Execution history</SectionLabel>
              <CardTitle>Runs ({runs.length})</CardTitle>
            </CardHeader>
            <CardContent className={runs.length === 0 ? "pt-0" : "p-0"}>
              {runs.length === 0 ? (
                <Empty>No runs yet.</Empty>
              ) : (
                <Table>
                  <TableHeader>
                    <TableRow className="hover:bg-transparent">
                      <TableHead>When</TableHead>
                      <TableHead>Status</TableHead>
                      <TableHead className="text-right">Models</TableHead>
                      <TableHead>Judge</TableHead>
                      <TableHead>Pass rate</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    {runs.map((r) => (
                      <TableRow key={r.id} className="cursor-pointer" onClick={() => nav(`/evals/runs/${r.id}`)}>
                        <TableCell>
                          <Link
                            to={`/evals/runs/${r.id}`}
                            onClick={(e) => e.stopPropagation()}
                            className="font-medium text-[var(--text)] hover:text-[var(--accent)]"
                          >
                            {fmtDate(r.createdAt)}
                          </Link>
                          <div className="text-[11.5px] text-[var(--text-muted)]">
                            <span className="font-mono">v{r.promptVersionNumber}</span> · {r.userName}
                          </div>
                        </TableCell>
                        <TableCell>
                          <div className="flex flex-wrap items-center gap-1">
                            <Badge value={r.status} />
                            <Badge value={r.executionMode} />
                          </div>
                        </TableCell>
                        <TableCell className="text-right font-mono text-[12px] tabular-nums">
                          {r.modelIds.length}
                        </TableCell>
                        <TableCell className="text-[12px] text-[var(--text-muted)]">
                          <span>{r.judgeModelName ?? "None"}</span>
                          {r.selfJudged && (
                            <UiBadge tone="warning" className="ml-1.5" title="Judge model is also an evaluated model">
                              <AlertTriangle className="h-3 w-3" />
                              Self-judged
                            </UiBadge>
                          )}
                        </TableCell>
                        <TableCell>
                          <PassRate value={r.passRate} />
                        </TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              )}
            </CardContent>
          </Card>
        </div>
      </div>

      <Dialog open={confirmDeleteSuite} onOpenChange={setConfirmDeleteSuite}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>Delete eval suite</DialogTitle>
            <DialogDescription>
              Delete <span className="font-medium text-[var(--text)]">{suite.name}</span>? Past runs and usage
              records remain preserved.
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button variant="outline" onClick={() => setConfirmDeleteSuite(false)}>
              Cancel
            </Button>
            <Button variant="destructive" onClick={remove}>
              Delete suite
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  );
}

function CaseSummary({ c, canManage, onEdit }: { c: EvalCase; canManage: boolean; onEdit: () => void }) {
  const [open, setOpen] = useState(false);
  return (
    <div className="rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] p-3">
      <div className="flex items-center justify-between gap-2">
        <button
          type="button"
          onClick={() => setOpen(!open)}
          className="flex min-w-0 flex-1 items-center gap-1.5 text-left text-[13px] font-medium text-[var(--text)] hover:text-[var(--accent)]"
        >
          {open ? (
            <ChevronDown className="h-3.5 w-3.5 shrink-0 text-[var(--text-muted)]" />
          ) : (
            <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--text-muted)]" />
          )}
          <span className="truncate">{c.name}</span>
        </button>
        <div className="flex shrink-0 items-center gap-2">
          <UiBadge tone="muted" mono>
            {c.checks.length} check{c.checks.length === 1 ? "" : "s"}
          </UiBadge>
          {canManage && (
            <Button variant="ghost" size="sm" onClick={onEdit}>
              <Pencil className="h-3 w-3" />
              Edit
            </Button>
          )}
        </div>
      </div>
      {open && (
        <div className="mt-3 space-y-3 border-t border-[var(--border)] pt-3">
          {Object.entries(c.variableValues).map(([k, v]) => (
            <div key={k} className="space-y-1">
              <code className="inline-block rounded border border-[var(--border)] bg-[var(--panel)] px-1.5 py-0.5 font-mono text-[11px] text-[var(--accent)]">
                {`{{${k}}}`}
              </code>
              <pre className="max-h-36 overflow-auto whitespace-pre-wrap rounded-[6px] border border-[var(--border)] bg-[var(--panel)] px-2.5 py-2 font-mono text-[12px] text-[var(--text)]">
                {v}
              </pre>
            </div>
          ))}
          {c.expectedOutput && (
            <CodeViewer
              title="Reference answer"
              code={c.expectedOutput}
              language={looksLikeJson(c.expectedOutput) ? "json" : "text"}
              collapsible={false}
              maxHeightClass="max-h-48"
            />
          )}
          {c.checks.length > 0 && (
            <div className="space-y-1">
              <SectionLabel>Checks</SectionLabel>
              <ul className="space-y-1 text-[12px] text-[var(--text)]">
                {c.checks.map((ch, i) => (
                  <li key={i} className="flex items-start gap-2">
                    <span className="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--accent)]" />
                    <span>{describeCheck(ch)}</span>
                  </li>
                ))}
              </ul>
            </div>
          )}
        </div>
      )}
    </div>
  );
}

function describeCheck(c: EvalCheck) {
  switch (c.type) {
    case "json_valid":
      return "Valid JSON";
    case "schema_valid":
      return "Matches the JSON Schema";
    case "field_equals":
      return `${c.path} = ${JSON.stringify(c.value)}`;
    case "field_in_range":
      return `${c.path} in [${c.min ?? "..."}, ${c.max ?? "..."}]`;
    case "contains":
      return `${c.path || "output"} contains "${c.value}"`;
    case "not_contains":
      return `${c.path || "output"} does not contain "${c.value}"`;
    case "regex":
      return `${c.path || "output"} matches /${c.pattern}/`;
    case "max_latency_ms":
      return `latency <= ${c.value} ms`;
    case "max_cost_usd":
      return `cost <= $${c.value}`;
    case "llm_judge":
      return `LLM judge >= ${c.minScore ?? 4}/5: ${c.criteria}`;
  }
}

function CaseForm({
  detail,
  existing,
  onDone,
  onCancel,
}: {
  detail: EvalSuiteDetail;
  existing?: EvalCase;
  onDone: (toastMsg?: string) => void;
  onCancel: () => void;
}) {
  const [name, setName] = useState(existing?.name ?? "");
  const [values, setValues] = useState<Record<string, string>>(() => {
    if (existing) return { ...existing.variableValues };
    const v: Record<string, string> = {};
    for (const pv of detail.variables) v[pv.name] = pv.defaultValue ?? "";
    return v;
  });
  const [expected, setExpected] = useState(existing?.expectedOutput ?? "");
  const [checks, setChecks] = useState<EvalCheck[]>(
    existing?.checks ?? (detail.hasSchema ? [{ type: "schema_valid" }] : [])
  );
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const [confirmDeleteCase, setConfirmDeleteCase] = useState(false);

  async function save() {
    setBusy(true);
    setError(null);
    const body = { name, variableValues: values, expectedOutput: expected, checks };
    try {
      if (existing) await put(`/api/evals/cases/${existing.id}`, body);
      else await post(`/api/evals/suites/${detail.suite.id}/cases`, body);
      onDone(existing ? "Test case updated" : "Test case added");
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }

  async function remove() {
    if (!existing) return;
    setBusy(true);
    try {
      await del(`/api/evals/cases/${existing.id}`);
      setConfirmDeleteCase(false);
      onDone("Test case deleted");
    } catch (e) {
      setError(e);
      setConfirmDeleteCase(false);
      setBusy(false);
    }
  }

  const suggestion = expected.trim() ? suggestChecks(expected, detail.hasSchema) : null;

  return (
    <div className="space-y-3 rounded-[8px] border border-[var(--accent-border)] bg-[var(--panel-subtle)] p-4">
      <SectionLabel>{existing ? "Edit test case" : "New test case"}</SectionLabel>
      <div>
        <Label htmlFor="case-name-input">Test case name</Label>
        <Input
          id="case-name-input"
          value={name}
          onChange={(e) => setName(e.target.value)}
          placeholder="e.g. Missing payment history"
        />
      </div>

      {detail.variables.map((v) => (
        <div key={v.name}>
          <div className="mb-1 flex items-center gap-1.5">
            <code className="rounded border border-[var(--border)] bg-[var(--panel)] px-1.5 py-0.5 font-mono text-[11px] text-[var(--accent)]">
              {`{{${v.name}}}`}
            </code>
            <span className="text-[11px] text-[var(--text-muted)]">
              {v.required ? "required" : "optional"}
            </span>
          </div>
          <Textarea
            rows={v.name.includes("text") || v.name.includes("doc") ? 5 : 2}
            value={values[v.name] ?? ""}
            onChange={(e) => setValues({ ...values, [v.name]: e.target.value })}
          />
        </div>
      ))}

      <div>
        <div className="mb-1 flex flex-wrap items-center justify-between gap-2">
          <Label className="mb-0">
            Reference answer{" "}
            <span className="font-normal text-[var(--text-muted)]">
              (optional; shown to LLM judge)
            </span>
          </Label>
          {suggestion && (
            <Button size="sm" variant="outline" type="button" onClick={() => setChecks(suggestion)}>
              Suggest checks from reference
            </Button>
          )}
        </div>
        <Textarea mono rows={4} value={expected} onChange={(e) => setExpected(e.target.value)} />
      </div>

      <div className="space-y-2 border-t border-[var(--border)] pt-3">
        <SectionLabel>Checks</SectionLabel>
        <CheckEditor checks={checks} onChange={setChecks} />
      </div>

      <ErrorBox error={error} />

      <div className="flex flex-wrap items-center gap-2 pt-1">
        <Button disabled={busy || !name.trim()} onClick={save}>
          {busy ? "Saving…" : existing ? "Save test case" : "Add test case"}
        </Button>
        <Button variant="outline" onClick={onCancel}>
          Cancel
        </Button>
        {existing && (
          <Button
            variant="destructive"
            size="sm"
            className="ml-auto"
            onClick={() => setConfirmDeleteCase(true)}
            disabled={busy}
          >
            <Trash2 className="h-3.5 w-3.5" />
            Delete
          </Button>
        )}
      </div>

      {existing && (
        <Dialog open={confirmDeleteCase} onOpenChange={setConfirmDeleteCase}>
          <DialogContent>
            <DialogHeader>
              <DialogTitle>Delete test case</DialogTitle>
              <DialogDescription>
                Remove <span className="font-medium text-[var(--text)]">{existing.name}</span> from this suite?
                Historical eval run results remain intact.
              </DialogDescription>
            </DialogHeader>
            <DialogFooter>
              <Button variant="outline" onClick={() => setConfirmDeleteCase(false)}>
                Cancel
              </Button>
              <Button variant="destructive" onClick={remove} disabled={busy}>
                Delete test case
              </Button>
            </DialogFooter>
          </DialogContent>
        </Dialog>
      )}
    </div>
  );
}

function RunPanel({ detail, models }: { detail: EvalSuiteDetail; models: Model[] }) {
  const nav = useNavigate();
  const { has } = useAuth();
  const usable = models.filter((m) => m.usable);
  // nothing is preselected: the user decides which models are tested and which one judges
  const [selected, setSelected] = useState<number[]>([]);
  const [judge, setJudge] = useState<string>("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const judgeChecks = detail.cases.reduce((n, c) => n + c.checks.filter((k) => k.type === "llm_judge").length, 0);
  const calls = detail.cases.length * selected.length;
  const judgeCalls = judge ? judgeChecks * selected.length : 0;

  async function run() {
    setBusy(true);
    setError(null);
    try {
      const r = await post<EvalRunDetail>(`/api/evals/suites/${detail.suite.id}/runs`, {
        modelIds: selected,
        judgeModelId: judge ? Number(judge) : null,
      });
      nav(`/evals/runs/${r.run.id}`);
    } catch (e) {
      setError(e);
      setBusy(false);
    }
  }

  return (
    <Card>
      <CardHeader>
        <SectionLabel>Execute</SectionLabel>
        <CardTitle>Run this suite</CardTitle>
      </CardHeader>
      <CardContent className="space-y-4">
        {usable.length === 0 ? (
          <NoModels admin={has("ADMIN")} />
        ) : (
          <>
            <div className="space-y-1.5">
              <SectionLabel>Models to test</SectionLabel>
              <ModelPicker models={models} selected={selected} onChange={setSelected} max={6} />
            </div>
            <div>
              <Label htmlFor="eval-judge-select">LLM judge (scores &ldquo;LLM judge&rdquo; checks)</Label>
              <NativeSelect id="eval-judge-select" value={judge} onChange={(e) => setJudge(e.target.value)}>
                <option value="">No judge: skip LLM judge checks</option>
                {usable.map((m) => (
                  <option key={m.id} value={m.id}>
                    {m.displayName}
                    {m.displayName !== m.modelIdentifier ? ` (${m.modelIdentifier})` : ""}
                  </option>
                ))}
              </NativeSelect>
            </div>
          </>
        )}

        <div className="rounded-[6px] border border-[var(--border)] bg-[var(--panel-subtle)] px-3 py-2 text-[12px] text-[var(--text-muted)]">
          <span className="font-mono text-[var(--text)]">
            {detail.cases.length} case{detail.cases.length === 1 ? "" : "s"} x {selected.length} model
            {selected.length === 1 ? "" : "s"} = {calls} call{calls === 1 ? "" : "s"}
          </span>
          {judgeCalls > 0 && (
            <span className="font-mono text-[var(--text)]">
              {" "}
              + up to {judgeCalls} judge call{judgeCalls === 1 ? "" : "s"}
            </span>
          )}
          . Every call is tracked in Usage &amp; Spend.
        </div>

        {judgeChecks > 0 && !judge && (
          <Alert tone="warn">
            {judgeChecks} LLM judge check{judgeChecks === 1 ? "" : "s"} will be skipped without a judge model.
          </Alert>
        )}

        <ErrorBox error={error} />

        <Button
          className="w-full"
          disabled={busy || selected.length === 0 || detail.cases.length === 0}
          onClick={run}
        >
          <Play className="h-3.5 w-3.5" />
          {busy
            ? "Starting…"
            : `Run ${detail.cases.length} case${detail.cases.length === 1 ? "" : "s"} on ${selected.length} model${
                selected.length === 1 ? "" : "s"
              }`}
        </Button>
      </CardContent>
    </Card>
  );
}

// ------------------------------------------------------------------ run results

function RunView({ runId }: { runId: number }) {
  const { me, has } = useAuth();
  const [data, setData] = useState<EvalRunDetail | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [pick, setPick] = useState<{ caseId: number; modelId: number } | null>(null);

  useEffect(() => {
    let live = true;
    let timer: ReturnType<typeof setTimeout>;
    const load = async () => {
      try {
        const d = await get<EvalRunDetail>(`/api/evals/runs/${runId}`);
        if (!live) return;
        setData(d);
        setError(null);
        if (d.run.status === "RUNNING") timer = setTimeout(load, 1500);
      } catch (e) {
        if (live) setError(e);
      }
    };
    load();
    return () => {
      live = false;
      clearTimeout(timer);
    };
  }, [runId]);

  const models = useMemo(() => {
    const byId = new Map((data?.leaderboard ?? []).map((m) => [m.modelId, m]));
    return (data?.run.modelIds ?? []).map((id) => byId.get(id)).filter(Boolean) as EvalRunDetail["leaderboard"];
  }, [data]);

  if (!data) return error ? <ErrorBox error={error} /> : <Spinner />;
  const { run } = data;
  const selected = pick ? data.cases.find((c) => c.caseId === pick.caseId) : undefined;
  const cell = selected?.results.find((r) => r.modelId === pick?.modelId);
  const pickedModel = models.find((m) => m.modelId === pick?.modelId);
  // experiments are visible to their owner, admins and analysts
  const canOpenRuns = has("ADMIN", "ANALYST") || run.userId === me?.id;

  return (
    <div className="space-y-6">
      <div>
        <Link
          to={`/evals/${data.suiteId}`}
          className="inline-flex items-center gap-1.5 text-[12.5px] font-medium text-[var(--text-muted)] transition-colors hover:text-[var(--accent)]"
        >
          <ArrowLeft className="h-3.5 w-3.5" />
          {data.suiteName}
        </Link>
      </div>

      <div className="space-y-2 border-b border-[var(--border)] pb-4">
        <div className="flex flex-wrap items-center gap-2.5">
          <h2 className="font-serif text-[22px] font-semibold tracking-tight text-[var(--text)]">
            Eval run <span className="font-mono text-[19px]">#{run.id}</span>
          </h2>
          <Badge value={run.status} />
          <Badge value={run.executionMode} />
          {run.selfJudged && (
            <UiBadge tone="warning" title="The judge model is also one of the evaluated models in this run">
              <AlertTriangle className="h-3 w-3" />
              Self-judged
            </UiBadge>
          )}
        </div>
        <div className="flex flex-wrap items-center gap-1.5 text-[12.5px] text-[var(--text-muted)]">
          <span>
            Prompt{" "}
            <Link to={`/prompts/${data.promptId}`} className="font-medium text-[var(--accent)] hover:underline">
              {data.promptName}
            </Link>{" "}
            <span className="font-mono">v{run.promptVersionNumber}</span>
          </span>
          <span>·</span>
          <span>judge: {run.judgeModelName ?? "none"}</span>
          <span>·</span>
          <span>by {run.userName}</span>
          <span>·</span>
          <span>{fmtDate(run.createdAt)}</span>
        </div>
      </div>

      {run.status === "RUNNING" && (
        <Alert tone="info">
          <Spinner label={`Graded ${run.resultsDone} of ${run.resultsExpected} case-model results…`} />
        </Alert>
      )}
      {run.errorMessage && <Alert tone="error">{run.errorMessage}</Alert>}
      {run.executionMode === "DEMO" && (
        <Alert tone="info">
          DEMO mode: model outputs and judge scores are simulated, showing how grading behaves without live provider charges. Switch to LIVE mode with API keys for real results.
        </Alert>
      )}

      <Card>
        <CardHeader className="flex-row items-center justify-between gap-2 space-y-0">
          <div>
            <SectionLabel>Summary</SectionLabel>
            <CardTitle>Leaderboard</CardTitle>
          </div>
          {run.selfJudged && (
            <UiBadge tone="warning" title="The judge model also evaluated its own answers in this run, which may bias judge scores.">
              <AlertTriangle className="h-3 w-3" />
              Self-judged
            </UiBadge>
          )}
        </CardHeader>
        <CardContent className="space-y-3 p-0 pb-4">
          <Table>
            <TableHeader>
              <TableRow className="hover:bg-transparent">
                <TableHead className="w-10">#</TableHead>
                <TableHead>Model</TableHead>
                <TableHead>Pass rate</TableHead>
                <TableHead className="text-right">Cases passed</TableHead>
                <TableHead className="text-right">Avg check</TableHead>
                <TableHead className="text-right">Avg judge</TableHead>
                <TableHead className="text-right">Avg latency</TableHead>
                <TableHead className="text-right">Tokens</TableHead>
                <TableHead className="text-right">Est. cost</TableHead>
                <TableHead className="text-right">Failed</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {data.leaderboard.map((m) => (
                <TableRow key={m.modelId}>
                  <TableCell className="font-mono text-[12px] text-[var(--text-muted)]">
                    {m.rank || "—"}
                  </TableCell>
                  <TableCell>
                    <div className="flex flex-wrap items-center gap-1.5">
                      <ProviderBadge providerCode={m.providerCode} />
                      <span className="font-medium text-[var(--text)]">{m.displayName}</span>
                      {m.selfJudged && (
                        <UiBadge tone="warning" title="This model also acted as the LLM judge for its own outputs">
                          <AlertTriangle className="h-3 w-3" />
                          Self-judged
                        </UiBadge>
                      )}
                    </div>
                    <div className="mt-0.5 font-mono text-[11px] text-[var(--text-muted)]">
                      {m.modelIdentifier}
                    </div>
                  </TableCell>
                  <TableCell>
                    <PassRate value={m.passRate} />
                  </TableCell>
                  <TableCell className="text-right font-mono text-[12px] tabular-nums">
                    {m.passed}/{m.cases}
                  </TableCell>
                  <TableCell className="text-right font-mono text-[12px] tabular-nums">{pct(m.avgScore)}</TableCell>
                  <TableCell className="text-right font-mono text-[12px] tabular-nums">
                    {m.avgJudgeScore === null ? "—" : `${m.avgJudgeScore.toFixed(1)}/5`}
                  </TableCell>
                  <TableCell className="text-right font-mono text-[12px] tabular-nums">
                    {m.avgLatencyMs === null ? "—" : `${fmtNum(Math.round(m.avgLatencyMs))} ms`}
                  </TableCell>
                  <TableCell className="text-right font-mono text-[12px] tabular-nums">
                    {fmtNum(m.totalTokens)}
                  </TableCell>
                  <TableCell className="text-right font-mono text-[12px] tabular-nums">
                    {fmtUsd(m.totalCost)}
                  </TableCell>
                  <TableCell
                    className={cn(
                      "text-right font-mono text-[12px] tabular-nums",
                      m.failedCalls > 0 ? "font-semibold text-[var(--error)]" : "text-[var(--text-muted)]"
                    )}
                  >
                    {m.failedCalls}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
          <div className="px-4 text-[12px] text-[var(--text-muted)]">
            A case passes when none of its checks fail. Check score = share of graded checks that passed (skipped checks do not count).
            {data.judgeUsage.calls > 0 && (
              <span className="font-mono text-[var(--text)]">
                {" "}
                Judge usage: {fmtNum(data.judgeUsage.calls)} calls · {fmtNum(data.judgeUsage.totalTokens)} tokens ·{" "}
                {fmtUsd(data.judgeUsage.totalCost)}.
              </span>
            )}
          </div>
        </CardContent>
      </Card>

      <Card>
        <CardHeader>
          <SectionLabel>Matrix</SectionLabel>
          <CardTitle>Results by test case</CardTitle>
          <CardDescription>Click any cell below to inspect individual rule checks, judge rationale, and raw output.</CardDescription>
        </CardHeader>
        <CardContent className="p-0">
          <div className="overflow-x-auto">
            <table className="w-full border-collapse text-[13px]">
              <thead>
                <tr className="border-b border-[var(--border)] bg-[var(--panel-subtle)]">
                  <th className="px-4 py-2.5 text-left text-[11px] font-semibold uppercase tracking-[0.06em] text-[var(--text-muted)]">
                    Test case
                  </th>
                  {models.map((m) => (
                    <th
                      key={m.modelId}
                      className="px-3 py-2.5 text-left text-[11px] font-semibold uppercase tracking-[0.06em] text-[var(--text-muted)]"
                    >
                      {m.displayName}
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {data.cases.map((c) => (
                  <tr key={c.caseId} className="border-b border-[var(--border)] last:border-b-0">
                    <td className="px-4 py-2.5 font-medium text-[var(--text)]">{c.name}</td>
                    {models.map((m) => {
                      const r = c.results.find((x) => x.modelId === m.modelId);
                      const active = pick?.caseId === c.caseId && pick?.modelId === m.modelId;
                      return (
                        <td key={m.modelId} className="px-2 py-2 align-middle">
                          {r ? (
                            <button
                              type="button"
                              onClick={() => setPick({ caseId: c.caseId, modelId: m.modelId })}
                              title="Show checks and output"
                              className={cn(
                                "w-full rounded-[6px] border px-2.5 py-2 text-left transition-colors",
                                r.passed
                                  ? "border-[var(--success)]/30 bg-[var(--success-soft)] text-[var(--success)] hover:border-[var(--success)]/60"
                                  : "border-[var(--error)]/30 bg-[var(--error-soft)] text-[var(--error)] hover:border-[var(--error)]/60",
                                active && "ring-2 ring-[var(--accent)] ring-offset-1 ring-offset-[var(--panel)]"
                              )}
                            >
                              <div className="flex items-center gap-1 text-[12px] font-semibold">
                                {r.passed ? <Check className="h-3.5 w-3.5" /> : <X className="h-3.5 w-3.5" />}
                                <span>{r.passed ? "Pass" : "Fail"}</span>
                              </div>
                              <div className="mt-0.5 font-mono text-[11px] opacity-85">
                                {pct(r.score)}
                                {r.judgeScore !== null && <> · judge {r.judgeScore}/5</>}
                              </div>
                            </button>
                          ) : (
                            <div className="rounded-[6px] border border-[var(--border)] bg-[var(--panel-subtle)] px-2.5 py-2 font-mono text-[11px] text-[var(--text-muted)]">
                              Pending…
                            </div>
                          )}
                        </td>
                      );
                    })}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </CardContent>
      </Card>

      {selected && cell && pickedModel && (
        <CellDetail
          caseName={selected.name}
          expected={selected.expectedOutput}
          model={pickedModel.displayName}
          cell={cell}
          canOpenRuns={canOpenRuns}
        />
      )}
    </div>
  );
}

function CellDetail({
  caseName,
  expected,
  model,
  cell,
  canOpenRuns,
}: {
  caseName: string;
  expected: string | null;
  model: string;
  cell: EvalCell;
  canOpenRuns: boolean;
}) {
  return (
    <Card>
      <CardHeader className="flex-row flex-wrap items-center justify-between gap-2 space-y-0">
        <div>
          <SectionLabel>Cell inspection</SectionLabel>
          <CardTitle className="mt-1 flex flex-wrap items-center gap-2">
            <span>
              {caseName} · {model}
            </span>
            <Badge value={cell.passed ? "PASS" : "FAIL"} tone={cell.passed ? "ok" : "bad"} />
          </CardTitle>
        </div>
        <div className="flex flex-wrap items-center gap-2 font-mono text-[12px] text-[var(--text-muted)]">
          {cell.runStatus && <Badge value={cell.runStatus} />}
          {cell.latencyMs !== null && <span>{fmtNum(cell.latencyMs)} ms</span>}
          {cell.cost !== null && <span>{fmtUsd(cell.cost)}</span>}
          {cell.experimentId && canOpenRuns && (
            <Link
              to={`/history/${cell.experimentId}`}
              className="inline-flex items-center gap-1 font-sans text-[12px] font-medium text-[var(--accent)] hover:underline"
            >
              Open full run
              <ExternalLink className="h-3 w-3" />
            </Link>
          )}
        </div>
      </CardHeader>
      <CardContent className="space-y-4">
        <Table>
          <TableHeader>
            <TableRow className="hover:bg-transparent">
              <TableHead>Check</TableHead>
              <TableHead>Result</TableHead>
              <TableHead>Detail</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {cell.checks.map((k, i) => (
              <TableRow key={i}>
                <TableCell className="font-medium text-[var(--text)]">{k.label}</TableCell>
                <TableCell>
                  <Badge
                    value={k.status}
                    tone={k.status === "PASS" ? "ok" : k.status === "FAIL" || k.status === "ERROR" ? "bad" : "muted"}
                  />
                </TableCell>
                <TableCell className="text-[12.5px] text-[var(--text-muted)]">{k.detail}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>

        <div className="grid gap-4 lg:grid-cols-2">
          <CodeViewer
            title="Model output"
            code={cell.output ?? "(no output)"}
            language={looksLikeJson(cell.output) ? "json" : "text"}
            collapsible={false}
            maxHeightClass="max-h-72"
          />
          <CodeViewer
            title="Reference answer"
            code={expected ?? "(none)"}
            language={looksLikeJson(expected) ? "json" : "text"}
            collapsible={false}
            maxHeightClass="max-h-72"
          />
        </div>
      </CardContent>
    </Card>
  );
}
