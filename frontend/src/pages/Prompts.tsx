import { useState } from "react";
import { Link, Navigate, useNavigate, useParams, useSearchParams } from "react-router-dom";
import { Plus, Trash2, X } from "lucide-react";
import { get, post, put } from "../api";
import { useAuth } from "../auth";
import FeedbackImprovePanel from "../components/FeedbackImprovePanel";
import SchemaFromExample from "../components/SchemaFromExample";
import VersionDiff from "../components/VersionDiff";
import { Alert } from "../components/ui/alert";
import { Button, buttonVariants } from "../components/ui/button";
import { Card, CardContent, CardHeader, CardTitle, SectionLabel } from "../components/ui/card";
import { CodeViewer } from "../components/ui/code-viewer";
import { Input, Label, Textarea } from "../components/ui/input";
import { NativeSelect } from "../components/ui/select";
import { TableSkeleton } from "../components/ui/skeleton";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";
import { useToast } from "../components/ui/toast";
import { cn } from "../lib/utils";
import type { MemoryKey, MemoryType, Page, Prompt, PromptVariable, PromptVersion } from "../types";
import { Badge, Empty, ErrorBox, Pager, Spinner, fmtDate, useLoad } from "../ui";

const MEMORY_TYPE_OPTIONS: { value: MemoryType; label: string }[] = [
  { value: "PROFILE", label: "Profile" },
  { value: "PREFERENCE", label: "Preferences" },
  { value: "WORK", label: "Work" },
  { value: "EDUCATION", label: "Education" },
  { value: "PERSONAL", label: "Personal" },
  { value: "GOAL", label: "Goals" },
  { value: "HEALTH", label: "Health" },
  { value: "FINANCE", label: "Finance" },
  { value: "OTHER", label: "Other" },
];

function defaultMemoryTypesForCategory(cat: string): MemoryType[] {
  const c = cat.trim().toLowerCase();
  if (c === "science") return ["PROFILE", "PREFERENCE", "EDUCATION"];
  if (c === "personal" || c === "personal life") return ["PROFILE", "PREFERENCE", "PERSONAL", "GOAL", "WORK"];
  if (c === "finance") return ["PROFILE", "FINANCE", "WORK"];
  return ["PROFILE", "PREFERENCE"];
}

interface Draft {
  name: string;
  description: string;
  category: string;
  memoryTypes: MemoryType[];
  memoryWrite: boolean;
  systemInstructions: string;
  userTemplate: string;
  variables: PromptVariable[];
  outputFormat: "TEXT" | "JSON";
  schemaText: string;
  changeNote: string;
}

const EMPTY: Draft = {
  name: "",
  description: "",
  category: "",
  memoryTypes: ["PROFILE", "PREFERENCE"],
  memoryWrite: true,
  systemInstructions: "",
  userTemplate: "",
  variables: [],
  outputFormat: "TEXT",
  schemaText: "",
  changeNote: "",
};

function toDraft(p: Prompt): Draft {
  const v = p.currentVersion!;
  return {
    name: p.name,
    description: p.description ?? "",
    category: p.category ?? "",
    memoryTypes: p.memoryTypes ?? defaultMemoryTypesForCategory(p.category ?? ""),
    memoryWrite: p.memoryWrite ?? true,
    systemInstructions: v.systemInstructions,
    userTemplate: v.userTemplate,
    variables: v.variables,
    outputFormat: v.outputFormat,
    schemaText: v.outputSchema ? JSON.stringify(v.outputSchema, null, 2) : "",
    changeNote: "",
  };
}

export default function Prompts() {
  const { id } = useParams();
  const [searchParams, setSearchParams] = useSearchParams();
  const nav = useNavigate();
  const { me, has } = useAuth();
  const [q, setQ] = useState("");
  const [status, setStatus] = useState("");
  const [page, setPage] = useState(0);
  const [modalPromptId, setModalPromptId] = useState<number | null>(null);
  const consumerOnly = !!me?.roles.includes("CONSUMER") && !has("ADMIN", "PROMPT_CREATOR", "PROMPT_WRITER", "ANALYST");
  const list = useLoad(() => (consumerOnly ? Promise.resolve(null) : get<Page<Prompt>>("/api/prompts", { q, status, page, size: 15 })), [consumerOnly, q, status, page]);
  if (consumerOnly) return <Navigate to="/ask" replace />;
  const isNew = id === "new";
  const selectedId = id && !isNew && /^\d+$/.test(id) ? Number(id) : null;
  const improveMode = searchParams.get("improve") === "1";
  const feedbackIds = (searchParams.get("feedbackIds") ?? "")
    .split(",")
    .map((s) => Number(s.trim()))
    .filter((n) => Number.isFinite(n) && n > 0);
  const initialSystemPrompt = searchParams.get("systemPrompt") ?? "";
  const clearImproveParams = () => setSearchParams({}, { replace: true });

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-[24px] font-semibold m-0">Prompt Library</h1>
          <p className="mt-1 text-[13px] text-[var(--text-muted)]">
            Create, version, approve, and manage reusable prompts and JSON schemas.
          </p>
        </div>
        {has("ADMIN", "PROMPT_CREATOR") && (
          <Button variant="default" onClick={() => nav("/prompts/new")}>
            <Plus className="h-3.5 w-3.5" /> New prompt
          </Button>
        )}
      </div>

      <div className={cn("grid grid-cols-1 items-start gap-4", (isNew || selectedId) ? "lg:grid-cols-[320px_1fr]" : "")}>
        <Card className="overflow-hidden">
          <div className="space-y-2 border-b border-[var(--border)] p-3">
            <Input
              placeholder="Search name or description"
              value={q}
              onChange={(e) => { setQ(e.target.value); setPage(0); }}
            />
            <NativeSelect value={status} onChange={(e) => { setStatus(e.target.value); setPage(0); }}>
              <option value="">All statuses</option>
              <option>DRAFT</option>
              <option>APPROVED</option>
              <option>ARCHIVED</option>
            </NativeSelect>
          </div>

          <div className="max-h-[calc(100vh-240px)] overflow-y-auto p-2">
            {list.loading && !list.data && <div className="p-2"><TableSkeleton rows={5} cols={2} /></div>}
            <ErrorBox error={list.error} />
            {list.data && list.data.items.length === 0 && <Empty>No prompts match.</Empty>}
            <ul className="m-0 list-none space-y-1 p-0">
              {list.data?.items.map((p) => {
                const active = p.id === selectedId;
                return (
                  <li
                    key={p.id}
                    onClick={() => setModalPromptId(p.id)}
                    className={cn(
                      "rounded-[8px] border px-3 py-2.5 cursor-pointer transition-colors",
                      (active || modalPromptId === p.id)
                        ? "border-[var(--accent)] bg-[var(--accent-soft)]"
                        : "border-transparent hover:bg-[var(--panel-subtle)]",
                    )}
                  >
                    <div className="flex items-center justify-between gap-2">
                      <strong className="truncate text-[13px] text-[var(--text)]">{p.name}</strong>
                      <div className="flex items-center gap-1 shrink-0">
                        {p.category && <Badge value={p.category} tone="neutral" />}
                        <Badge value={p.status} />
                      </div>
                    </div>
                    <div className="mt-1 font-mono text-[11px] tabular-nums text-[var(--text-muted)]">
                      v{p.currentVersion?.versionNumber} · {p.ownerName} · {fmtDate(p.updatedAt)}
                    </div>
                  </li>
                );
              })}
            </ul>
            {list.data && <div className="pb-2"><Pager page={list.data.page} totalPages={list.data.totalPages} onPage={setPage} /></div>}
          </div>
        </Card>

        {(isNew || selectedId) && (
          <div className="min-w-0 space-y-4">
            {isNew && (
              <Editor
                key={`new-${feedbackIds.join(",")}`}
                improveMode={improveMode || feedbackIds.length > 0}
                feedbackIds={feedbackIds}
                initialSystemPrompt={initialSystemPrompt}
                onSaved={(p) => {
                  list.reload();
                  nav(`/prompts/${p.id}`, { replace: true });
                }}
              />
            )}
            {selectedId && (
              <PromptDetail
                key={selectedId}
                id={selectedId}
                improveMode={improveMode || feedbackIds.length > 0}
                feedbackIds={feedbackIds}
                onImproveSaved={clearImproveParams}
                onChanged={list.reload}
              />
            )}
          </div>
        )}
      </div>

      {/* Prompt Window Modal (opens on click: Edit or Run in Playground) */}
      {modalPromptId != null && (
        <div
          className="fixed inset-0 z-50 flex items-start justify-center bg-black/50 p-4 pt-12 overflow-y-auto"
          onClick={() => setModalPromptId(null)}
        >
          <div
            className="w-full max-w-4xl rounded-[12px] border border-[var(--border)] bg-[var(--bg)] p-4 shadow-2xl space-y-3 mb-10"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="flex items-center justify-between border-b border-[var(--border)] pb-2">
              <span className="text-[12px] font-medium text-[var(--text-muted)]">
                Prompt details — Edit or Run in Playground
              </span>
              <button
                type="button"
                onClick={() => setModalPromptId(null)}
                className="inline-flex items-center gap-1 rounded-[6px] border border-[var(--border)] bg-[var(--panel)] px-2 py-1 text-[12px] text-[var(--text)] hover:bg-[var(--panel-subtle)] cursor-pointer"
              >
                <X className="h-3.5 w-3.5" /> Close
              </button>
            </div>
            <PromptDetail
              key={`modal-${modalPromptId}`}
              id={modalPromptId}
              improveMode={false}
              feedbackIds={[]}
              onImproveSaved={clearImproveParams}
              onChanged={list.reload}
            />
          </div>
        </div>
      )}
    </div>
  );
}

function PromptDetail({
  id,
  improveMode,
  feedbackIds,
  onImproveSaved,
  onChanged,
}: {
  id: number;
  improveMode: boolean;
  feedbackIds: number[];
  onImproveSaved: () => void;
  onChanged: () => void;
}) {
  const { me, has } = useAuth();
  const { success, error: toastError } = useToast();
  const p = useLoad(() => get<Prompt>(`/api/prompts/${id}`), [id]);
  const versions = useLoad(() => get<PromptVersion[]>(`/api/prompts/${id}/versions`), [id]);
  const [view, setView] = useState<PromptVersion | null>(null);
  const [compareFrom, setCompareFrom] = useState<number | null>(null);
  const [rolling, setRolling] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [saveNotice, setSaveNotice] = useState("");

  if (p.loading && !p.data) return <Card><CardContent><Spinner /></CardContent></Card>;
  if (p.error) return <ErrorBox error={p.error} />;
  const prompt = p.data!;
  const canStatus = has("ADMIN") || (prompt.ownerId === me?.id && has("PROMPT_CREATOR"));

  const setStatus = async (s: string) => {
    setError(null);
    try {
      p.setData(await put(`/api/prompts/${id}/status`, { status: s }));
      onChanged();
      success("Prompt status updated", s);
    } catch (e) {
      setError(e);
      toastError("Could not update status");
    }
  };

  const canRollback = prompt.canEdit && prompt.status !== "ARCHIVED";
  const currentNo = prompt.currentVersion?.versionNumber;

  const rollback = async (n: number) => {
    setError(null);
    setRolling(true);
    try {
      const np = await post<Prompt>(`/api/prompts/${id}/versions/${n}/restore`, {});
      p.setData(np);
      versions.reload();
      onChanged();
      setCompareFrom(null);
      const note = `Rolled back: v${np.currentVersion?.versionNumber} now has v${n}'s content${np.status === "DRAFT" && prompt.status === "APPROVED" ? " and the prompt is back in DRAFT for approval" : ""}`;
      setSaveNotice(note);
      success("Rolled back", `v${n} restored as v${np.currentVersion?.versionNumber}`);
    } catch (e) {
      setError(e);
      toastError("Could not roll back");
    } finally {
      setRolling(false);
    }
  };

  return (
    <div className="space-y-4">
      <Card>
        <CardContent className="space-y-3">
          <div className="flex flex-wrap items-start justify-between gap-3">
            <div className="space-y-1">
              <div className="flex flex-wrap items-center gap-2">
                <h2 className="text-[20px] font-semibold m-0">{prompt.name}</h2>
                {prompt.category && <Badge value={prompt.category} tone="neutral" />}
                <Badge value={prompt.status} />
              </div>
              <div className="font-mono text-[12px] tabular-nums text-[var(--text-muted)]">
                Owner {prompt.ownerName} · current version v{prompt.currentVersion?.versionNumber}
              </div>
            </div>

            <div className="flex flex-wrap items-center gap-2">
              {prompt.canExecute && (
                <Link className={buttonVariants({ variant: "default", size: "sm" })} to={`/playground?prompt=${prompt.id}`}>
                  Run in Playground
                </Link>
              )}
              {has("ADMIN", "PROMPT_CREATOR", "PROMPT_WRITER", "ANALYST") && (
                <Link className={buttonVariants({ variant: "outline", size: "sm" })} to={`/evals?prompt=${prompt.id}`}>
                  Evals
                </Link>
              )}
              {canStatus && prompt.status !== "APPROVED" && (
                <Button size="sm" variant="outline" onClick={() => setStatus("APPROVED")}>Approve</Button>
              )}
              {canStatus && prompt.status !== "DRAFT" && (
                <Button size="sm" variant="outline" onClick={() => setStatus("DRAFT")}>Back to draft</Button>
              )}
              {canStatus && prompt.status !== "ARCHIVED" && (
                <Button size="sm" variant="destructive" onClick={() => setStatus("ARCHIVED")}>Archive</Button>
              )}
            </div>
          </div>
          {saveNotice && <Alert tone="success">{saveNotice}</Alert>}
          <ErrorBox error={error} />
        </CardContent>
      </Card>

      {prompt.canEdit && prompt.status !== "ARCHIVED" ? (
        <Editor
          key={`${prompt.currentVersion?.id}-${feedbackIds.join(",")}`}
          prompt={prompt}
          improveMode={improveMode}
          feedbackIds={feedbackIds}
          onSaved={(np, note) => {
            p.setData(np);
            versions.reload();
            onChanged();
            setSaveNotice(note);
            if (improveMode || feedbackIds.length > 0) onImproveSaved();
          }}
        />
      ) : (
        <Card>
          <CardContent className="space-y-3">
            <VersionView v={prompt.currentVersion!} />
            {!prompt.canEdit && (
              <Alert tone="warn">
                You don&apos;t have Prompt Writer or owning Prompt Creator access to edit this prompt. Ask an admin to grant permission in Team &amp; Roles.
              </Alert>
            )}
          </CardContent>
        </Card>
      )}

      <Card>
        <CardHeader className="flex flex-row items-center justify-between gap-2 border-b border-[var(--border)] pb-3">
          <CardTitle>Version history (immutable)</CardTitle>
          {(versions.data?.length ?? 0) > 1 && (
            <Button size="sm" variant="outline" onClick={() => setCompareFrom(compareFrom === null ? Math.max(1, (currentNo ?? 2) - 1) : null)}>
              {compareFrom === null ? "Compare versions" : "Close comparison"}
            </Button>
          )}
        </CardHeader>
        <CardContent className="space-y-4">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>Version</TableHead>
                <TableHead>Created</TableHead>
                <TableHead>Format</TableHead>
                <TableHead>Note</TableHead>
                <TableHead />
              </TableRow>
            </TableHeader>
            <TableBody>
              {versions.data?.map((v) => (
                <TableRow key={v.id}>
                  <TableCell className="font-mono text-[12px] font-medium">v{v.versionNumber}</TableCell>
                  <TableCell className="font-mono text-[11.5px] tabular-nums text-[var(--text-muted)]">{fmtDate(v.createdAt)}</TableCell>
                  <TableCell className="text-[12.5px]">{v.outputFormat}{v.outputSchema ? " + schema" : ""}</TableCell>
                  <TableCell className="text-[12.5px] text-[var(--text-muted)]">{v.changeNote || "–"}</TableCell>
                  <TableCell className="text-right">
                    <div className="flex justify-end gap-1.5">
                      {v.versionNumber !== currentNo && (
                        <Button size="sm" variant="ghost" onClick={() => { setView(null); setCompareFrom(v.versionNumber); }}>
                          Compare
                        </Button>
                      )}
                      <Button size="sm" variant="outline" onClick={() => setView(view?.id === v.id ? null : v)}>
                        {view?.id === v.id ? "Hide" : "View"}
                      </Button>
                    </div>
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
          {view && <VersionView v={view} />}
          {compareFrom !== null && versions.data && (
            <VersionDiff
              key={`${compareFrom}-${currentNo}`}
              versions={versions.data}
              currentNumber={currentNo}
              initialLeft={compareFrom}
              canRollback={canRollback}
              busy={rolling}
              onRollback={rollback}
            />
          )}
        </CardContent>
      </Card>
    </div>
  );
}

function VersionView({ v }: { v: PromptVersion }) {
  return (
    <div className="grid grid-cols-1 gap-3 md:grid-cols-2">
      <CodeViewer code={v.systemInstructions || "(none)"} language="markdown" title={`System (v${v.versionNumber})`} />
      <CodeViewer code={v.userTemplate} language="markdown" title="User template" />
      <CodeViewer code={JSON.stringify(v.variables, null, 2)} language="json" title="Variables" collapsible defaultOpen={false} />
      {v.outputSchema && (
        <CodeViewer code={JSON.stringify(v.outputSchema, null, 2)} language="json" title="Output schema" collapsible defaultOpen />
      )}
    </div>
  );
}

function Editor({
  prompt,
  improveMode = false,
  feedbackIds = [],
  initialSystemPrompt = "",
  onSaved,
}: {
  prompt?: Prompt;
  improveMode?: boolean;
  feedbackIds?: number[];
  initialSystemPrompt?: string;
  onSaved: (p: Prompt, notice: string) => void;
}) {
  const { has } = useAuth();
  const { success, error: toastError } = useToast();
  const memoryKeys = useLoad(() => get<MemoryKey[]>("/api/memory/keys"), []);
  const [d, setD] = useState<Draft>(() => {
    if (prompt) {
      const base = toDraft(prompt);
      return {
        ...base,
        changeNote: feedbackIds.length > 0 ? "Address Compare Chat feedback" : "",
      };
    }
    if (improveMode || feedbackIds.length > 0) {
      return {
        ...EMPTY,
        name: "Improved prompt from Compare feedback",
        systemInstructions: initialSystemPrompt,
        userTemplate: "{{question}}",
        variables: [{ name: "question", description: "User question", required: true }],
        changeNote: "Created from Compare Chat feedback",
      };
    }
    return {
      ...EMPTY,
      systemInstructions: "You extract payroll data from synthetic documents.",
      userTemplate: "Extract salary details for {{employee_name}} from:\n{{document_text}}",
    };
  });
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  const set = (k: keyof Draft, v: unknown) => setD({ ...d, [k]: v });
  const setVar = (i: number, patch: Partial<PromptVariable>) =>
    set("variables", d.variables.map((v, j) => (j === i ? { ...v, ...patch } : v)));

  async function save() {
    setBusy(true);
    setError(null);
    try {
      let schema: unknown = null;
      if (d.outputFormat === "JSON" && d.schemaText.trim()) {
        try {
          schema = JSON.parse(d.schemaText);
        } catch (e) {
          throw new Error("Output schema is not valid JSON: " + (e as Error).message);
        }
      }
      const cleanVariables = d.variables.map((v) => ({
        name: v.name,
        label: v.label?.trim() || null,
        type: v.type || null,
        options:
          v.type === "SELECT"
            ? (v.options ?? []).map((o) => o.trim()).filter(Boolean)
            : null,
        description: v.description?.trim() || null,
        defaultValue: v.defaultValue ?? null,
        required: v.required,
      }));
      const isImprove = improveMode || feedbackIds.length > 0;
      const body: Record<string, unknown> = {
        name: d.name,
        description: d.description,
        category: d.category,
        memoryTypes: d.memoryTypes,
        memoryWrite: d.memoryWrite,
        systemInstructions: d.systemInstructions,
        userTemplate: d.userTemplate,
        variables: cleanVariables,
        outputFormat: d.outputFormat,
        outputSchema: d.outputFormat === "JSON" ? schema : null,
        changeNote: d.changeNote || undefined,
      };
      if (isImprove) {
        body.forceDraft = true;
        if (feedbackIds.length > 0) body.addressedFeedbackIds = feedbackIds;
      }
      const before = prompt?.currentVersion?.versionNumber;
      const saved = prompt ? await put<Prompt>(`/api/prompts/${prompt.id}`, body) : await post<Prompt>("/api/prompts", body);
      const notice = prompt
        ? saved.currentVersion?.versionNumber !== before
          ? `Saved as ${saved.status === "DRAFT" ? "new DRAFT " : ""}version v${saved.currentVersion?.versionNumber}${feedbackIds.length > 0 ? "; feedback marked addressed" : ""}`
          : "Saved (content unchanged, no new version)"
        : `Created DRAFT prompt${feedbackIds.length > 0 ? "; feedback marked addressed" : ""}`;
      success(notice);
      onSaved(saved, notice);
    } catch (e) {
      setError(e);
      toastError("Failed to save prompt");
    } finally {
      setBusy(false);
    }
  }

  const showSidePanel = (improveMode || feedbackIds.length > 0) && has("ADMIN", "PROMPT_CREATOR");

  const editorCard = (
    <Card>
      <CardHeader className="border-b border-[var(--border)] pb-3">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <CardTitle>{prompt ? (showSidePanel ? "Improve prompt (saves as DRAFT)" : "Edit prompt") : "New prompt"}</CardTitle>
          {showSidePanel && <Badge value="DRAFT" title="Improvements saves always enter review as DRAFT" />}
        </div>
      </CardHeader>
      <CardContent className="space-y-4">
        {showSidePanel && (
          <Alert tone="info" className="text-[12.5px]">
            Saving from Improvements creates a <strong>new DRAFT version</strong> and marks the linked feedback as addressed. It must go through normal approval before reaching APPROVED.
          </Alert>
        )}
        <div className="grid grid-cols-1 gap-3 md:grid-cols-3">
          <div>
            <Label htmlFor="pr-name">Name</Label>
            <Input id="pr-name" value={d.name} onChange={(e) => set("name", e.target.value)} />
          </div>
          <div>
            <Label htmlFor="pr-cat">Assistant category (Ask picker)</Label>
            <Input
              id="pr-cat"
              list="pr-cat-presets"
              value={d.category}
              onChange={(e) => {
                const nextCat = e.target.value;
                setD((prev) => ({
                  ...prev,
                  category: nextCat,
                  memoryTypes: prompt ? prev.memoryTypes : defaultMemoryTypesForCategory(nextCat),
                }));
              }}
              placeholder="Science, Personal, Finance, or Other"
            />
            <datalist id="pr-cat-presets">
              <option value="Science" />
              <option value="Personal" />
              <option value="Finance" />
              <option value="Other" />
            </datalist>
          </div>
          <div>
            <Label htmlFor="pr-desc">Description</Label>
            <Input id="pr-desc" value={d.description} onChange={(e) => set("description", e.target.value)} />
          </div>
        </div>

        <div className="space-y-2 rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)]/40 p-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <SectionLabel>Memory permissions in Ask</SectionLabel>
            <label className="inline-flex items-center gap-1.5 text-[12px] font-medium cursor-pointer">
              <input
                type="checkbox"
                checked={d.memoryWrite}
                onChange={(e) => set("memoryWrite", e.target.checked)}
                className="accent-[var(--accent)]"
              />
              Allow writing new memories from this assistant
            </label>
          </div>
          <div className="text-[11.5px] text-[var(--text-muted)]">
            Which of the user&apos;s saved memory types this assistant is allowed to read:
          </div>
          <div className="flex flex-wrap gap-2">
            {MEMORY_TYPE_OPTIONS.map((opt) => {
              const checked = d.memoryTypes.includes(opt.value);
              return (
                <label
                  key={opt.value}
                  className={cn(
                    "inline-flex items-center gap-1.5 rounded-[6px] border px-2.5 py-1 text-[12px] cursor-pointer",
                    checked
                      ? "border-[var(--accent)] bg-[var(--accent-soft)] text-[var(--text)]"
                      : "border-[var(--border)] bg-[var(--panel)] text-[var(--text-muted)]",
                  )}
                >
                  <input
                    type="checkbox"
                    checked={checked}
                    onChange={(e) => {
                      const next = e.target.checked
                        ? [...d.memoryTypes, opt.value]
                        : d.memoryTypes.filter((t) => t !== opt.value);
                      set("memoryTypes", next);
                    }}
                    className="accent-[var(--accent)]"
                  />
                  {opt.label}
                </label>
              );
            })}
          </div>
        </div>

        <div>
          <Label htmlFor="pr-sys">System instructions</Label>
          <Textarea id="pr-sys" mono rows={3} value={d.systemInstructions} onChange={(e) => set("systemInstructions", e.target.value)} />
        </div>

        <div>
          <Label htmlFor="pr-tpl">User template</Label>
          <Textarea id="pr-tpl" mono rows={5} value={d.userTemplate} onChange={(e) => set("userTemplate", e.target.value)} />
        </div>

        <div className="space-y-3 rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)]/40 p-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <SectionLabel>Input fields</SectionLabel>
            <span className="text-[11px] text-[var(--text-muted)]">Shown as form fields in Consumer Ask; undeclared placeholders are added as required</span>
          </div>
          {d.variables.map((v, i) => (
            <InputFieldEditorRow
              key={i}
              variable={v}
              memoryKeys={memoryKeys.data ?? []}
              onChange={(patch) => setVar(i, patch)}
              onRemove={() => set("variables", d.variables.filter((_, j) => j !== i))}
            />
          ))}
          <Button size="sm" variant="outline" onClick={() => set("variables", [...d.variables, { name: "", type: "TEXT", required: true }])}>
            <Plus className="h-3.5 w-3.5" /> Add input field
          </Button>
        </div>

        <div className="flex items-center gap-4">
          <label className="inline-flex items-center gap-1.5 text-[13px] cursor-pointer">
            <input
              type="radio"
              checked={d.outputFormat === "TEXT"}
              onChange={() => setD({ ...d, outputFormat: "TEXT", schemaText: "" })}
              className="accent-[var(--accent)]"
            />
            Text output
          </label>
          <label className="inline-flex items-center gap-1.5 text-[13px] cursor-pointer">
            <input type="radio" checked={d.outputFormat === "JSON"} onChange={() => set("outputFormat", "JSON")} className="accent-[var(--accent)]" />
            JSON output
          </label>
        </div>

        {d.outputFormat === "JSON" && (
          <div className="space-y-3">
            <SchemaFromExample onSchema={(t) => set("schemaText", t)} />
            <div>
              <Label htmlFor="pr-schema">Output JSON Schema (optional)</Label>
              <Textarea id="pr-schema" mono rows={7} value={d.schemaText} onChange={(e) => set("schemaText", e.target.value)} />
            </div>
          </div>
        )}

        {prompt && (
          <div>
            <Label htmlFor="pr-note">Change note</Label>
            <Input
              id="pr-note"
              value={d.changeNote}
              onChange={(e) => set("changeNote", e.target.value)}
              placeholder="What changed in this version?"
            />
          </div>
        )}

        <ErrorBox error={error} />

        <div className="flex flex-wrap items-center gap-3">
          <Button variant="default" disabled={busy || !d.name.trim() || !d.userTemplate.trim()} onClick={save}>
            {busy ? "Saving…" : showSidePanel ? "Save as new draft version" : prompt ? "Save" : "Create prompt"}
          </Button>
          <span className="text-[12px] text-[var(--text-muted)]">
            Content edits create a new immutable version; experiments keep the exact version they ran.
          </span>
        </div>
      </CardContent>
    </Card>
  );

  if (!showSidePanel) return editorCard;

  return (
    <div className="grid grid-cols-1 items-start gap-4 xl:grid-cols-[minmax(0,1.25fr)_minmax(320px,0.9fr)]">
      {editorCard}
      <FeedbackImprovePanel
        promptId={prompt?.id}
        feedbackIds={feedbackIds}
        currentSystemInstructions={d.systemInstructions}
        currentUserTemplate={d.userTemplate}
        onAcceptFix={(sys, tpl) =>
          setD((prev) => ({
            ...prev,
            systemInstructions: sys,
            userTemplate: tpl,
          }))
        }
      />
    </div>
  );
}

function InputFieldEditorRow({
  variable: v,
  memoryKeys,
  onChange,
  onRemove,
}: {
  variable: PromptVariable;
  memoryKeys: MemoryKey[];
  onChange: (patch: Partial<PromptVariable>) => void;
  onRemove: () => void;
}) {
  const [optionsText, setOptionsText] = useState((v.options ?? []).join(", "));
  const currentType = v.type ?? "TEXT";

  return (
    <div className="space-y-2 rounded-[8px] border border-[var(--border)] bg-[var(--panel)] p-2.5">
      <div className="grid grid-cols-1 gap-2 sm:grid-cols-[1fr_1fr_150px_auto_auto] items-center">
        <Input
          mono
          placeholder="variable_key"
          aria-label="Variable key"
          value={v.name}
          onChange={(e) => onChange({ name: e.target.value })}
        />
        <Input
          placeholder="Field label (optional)"
          aria-label="Field label"
          value={v.label ?? ""}
          onChange={(e) => onChange({ label: e.target.value })}
        />
        <NativeSelect
          aria-label="Field type"
          value={currentType}
          onChange={(e) => {
            const nextType = e.target.value as PromptVariable["type"];
            onChange({
              type: nextType,
              options: nextType === "SELECT" ? (optionsText ? optionsText.split(",").map((s) => s.trim()).filter(Boolean) : []) : null,
            });
          }}
        >
          <option value="TEXT">Text</option>
          <option value="LONG_TEXT">Long text</option>
          <option value="NUMBER">Number</option>
          <option value="SELECT">Dropdown</option>
          <option value="DATE">Date</option>
          <option value="BOOLEAN">Yes / No</option>
        </NativeSelect>
        <label className="inline-flex items-center gap-1.5 text-[12px] text-[var(--text)] cursor-pointer whitespace-nowrap px-1">
          <input
            type="checkbox"
            checked={v.required}
            onChange={(e) => onChange({ required: e.target.checked })}
            className="accent-[var(--accent)]"
          />
          required
        </label>
        <Button size="icon" variant="ghost" aria-label="Remove input field" onClick={onRemove}>
          <Trash2 className="h-3.5 w-3.5 text-[var(--error)]" />
        </Button>
      </div>

      <div className="grid grid-cols-1 gap-2 sm:grid-cols-3">
        <Input
          placeholder="Help text shown under the field (optional)"
          aria-label="Help text"
          value={v.description ?? ""}
          onChange={(e) => onChange({ description: e.target.value })}
        />
        <Input
          placeholder="Default value (optional)"
          aria-label="Default value"
          value={v.defaultValue ?? ""}
          onChange={(e) => onChange({ defaultValue: e.target.value })}
        />
        <NativeSelect
          aria-label="Memory key link"
          value={v.factKey ?? ""}
          onChange={(e) => onChange({ factKey: e.target.value || null })}
        >
          <option value="">Memory link: None</option>
          {memoryKeys.map((mk) => (
            <option key={mk.key} value={mk.key}>
              {mk.memoryType}: {mk.label} ({mk.key})
            </option>
          ))}
        </NativeSelect>
      </div>

      {currentType === "SELECT" && (
        <div>
          <Input
            placeholder="Dropdown options, comma-separated (e.g. Billing, Account, Technical)"
            aria-label="Dropdown options"
            value={optionsText}
            onChange={(e) => {
              const raw = e.target.value;
              setOptionsText(raw);
              onChange({ options: raw.split(",").map((s) => s.trim()).filter(Boolean) });
            }}
          />
        </div>
      )}
    </div>
  );
}
