import { useMemo, useState } from "react";
import { ArrowLeftRight, RotateCcw } from "lucide-react";
import { countChanges, diffLines, sideBySide, type DiffRow } from "../lib/diff";
import { cn } from "../lib/utils";
import type { PromptVersion } from "../types";
import { fmtDate } from "../ui";
import { Button } from "./ui/button";
import { Label } from "./ui/input";
import { NativeSelect } from "./ui/select";

/** Text of each part of a version, in the order the diff shows them. */
function sections(v: PromptVersion): { key: string; title: string; text: string }[] {
  const vars = (v.variables ?? [])
    .map((x) => `${x.name}${x.required ? " (required)" : ""}${x.defaultValue ? ` = ${x.defaultValue}` : ""}${x.description ? ` – ${x.description}` : ""}`)
    .join("\n");
  return [
    { key: "system", title: "System instructions", text: v.systemInstructions ?? "" },
    { key: "user", title: "User template", text: v.userTemplate ?? "" },
    { key: "vars", title: "Variables", text: vars },
    { key: "format", title: "Output format", text: v.outputFormat },
    { key: "schema", title: "Output schema", text: v.outputSchema ? JSON.stringify(v.outputSchema, null, 2) : "" },
  ];
}

const CELL: Record<string, string> = {
  del: "bg-[var(--error-soft)] text-[var(--error)]",
  add: "bg-[var(--success-soft)] text-[var(--success)]",
};

function Side({ text, no, tone }: { text: string | null; no: number | null; tone?: string }) {
  return (
    <div className={cn("flex min-w-0", text === null ? "bg-[var(--panel-subtle)]" : tone)}>
      <span className="w-9 shrink-0 select-none pr-2 text-right text-[var(--text-muted)] opacity-70">{no ?? ""}</span>
      <span className="min-w-0 flex-1 whitespace-pre-wrap break-words">{text ?? ""}</span>
    </div>
  );
}

function DiffTable({ rows }: { rows: DiffRow[] }) {
  return (
    <div className="overflow-hidden rounded-[8px] border border-[var(--border)] font-mono text-[12px] leading-[1.55]">
      {rows.map((r, i) =>
        r.kind === "skip" ? (
          <div key={i} className="bg-[var(--panel-subtle)] px-3 py-0.5 text-center text-[11px] text-[var(--text-muted)]">
            … {r.count} unchanged line{r.count === 1 ? "" : "s"}
          </div>
        ) : (
          <div key={i} className="grid grid-cols-2 divide-x divide-[var(--border)]">
            <Side text={r.left} no={r.leftNo} tone={r.change === "del" || r.change === "mod" ? CELL.del : undefined} />
            <Side text={r.right} no={r.rightNo} tone={r.change === "add" || r.change === "mod" ? CELL.add : undefined} />
          </div>
        ),
      )}
    </div>
  );
}

/**
 * Side-by-side comparison of two versions of a prompt. Defaults to the previous version (left) against the current
 * one (right). The rollback button saves the left version's content as a new version; it never rewrites history.
 */
export default function VersionDiff({
  versions,
  currentNumber,
  initialLeft,
  canRollback,
  onRollback,
  busy,
}: {
  versions: PromptVersion[];
  currentNumber: number | undefined;
  initialLeft?: number;
  canRollback: boolean;
  onRollback: (versionNumber: number) => void;
  busy?: boolean;
}) {
  const sorted = useMemo(() => [...versions].sort((a, b) => a.versionNumber - b.versionNumber), [versions]);
  const newest = currentNumber ?? sorted[sorted.length - 1]?.versionNumber;
  const [left, setLeft] = useState<number>(initialLeft ?? Math.max(1, (newest ?? 1) - 1));
  const [right, setRight] = useState<number>(newest ?? 1);
  const [confirming, setConfirming] = useState(false);
  const L = sorted.find((v) => v.versionNumber === left);
  const R = sorted.find((v) => v.versionNumber === right);

  const parts = useMemo(() => {
    if (!L || !R) return [];
    const b = sections(R);
    return sections(L).map((s, i) => {
      const ops = diffLines(s.text, b[i].text);
      return { ...s, ops, rows: sideBySide(ops), ...countChanges(ops) };
    });
  }, [L, R]);
  const changed = parts.filter((p) => p.added + p.removed > 0);

  if (sorted.length < 2) return <p className="text-[13px] text-[var(--text-muted)]">Only one version so far: nothing to compare.</p>;

  const option = (v: PromptVersion) => (
    <option key={v.id} value={v.versionNumber}>
      v{v.versionNumber}{v.versionNumber === currentNumber ? " (current)" : ""} · {fmtDate(v.createdAt)}
    </option>
  );

  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-end gap-2">
        <div className="w-56">
          <Label htmlFor="diff-left">Older (left)</Label>
          <NativeSelect id="diff-left" value={left} onChange={(e) => { setLeft(Number(e.target.value)); setConfirming(false); }}>
            {sorted.map(option)}
          </NativeSelect>
        </div>
        <Button size="sm" variant="ghost" aria-label="Swap sides" title="Swap sides" onClick={() => { setLeft(right); setRight(left); setConfirming(false); }}>
          <ArrowLeftRight size={14} />
        </Button>
        <div className="w-56">
          <Label htmlFor="diff-right">Newer (right)</Label>
          <NativeSelect id="diff-right" value={right} onChange={(e) => { setRight(Number(e.target.value)); setConfirming(false); }}>
            {sorted.map(option)}
          </NativeSelect>
        </div>
        {canRollback && L && left !== currentNumber && (
          <div className="ml-auto flex items-center gap-2">
            {confirming ? (
              <>
                <span className="text-[12.5px] text-[var(--text-muted)]">Save v{left}&apos;s content as a new version?</span>
                <Button size="sm" variant="default" disabled={busy} onClick={() => { onRollback(left); setConfirming(false); }}>
                  Confirm rollback
                </Button>
                <Button size="sm" variant="ghost" onClick={() => setConfirming(false)}>Cancel</Button>
              </>
            ) : (
              <Button size="sm" variant="outline" disabled={busy} onClick={() => setConfirming(true)}>
                <RotateCcw size={13} /> Roll back to v{left}
              </Button>
            )}
          </div>
        )}
      </div>

      {L && R && (
        <div className="flex flex-wrap gap-x-4 gap-y-1 text-[12px] text-[var(--text-muted)]">
          <span>v{L.versionNumber}: {L.changeNote || "no note"}</span>
          <span>v{R.versionNumber}: {R.changeNote || "no note"}</span>
        </div>
      )}

      {left === right ? (
        <p className="text-[13px] text-[var(--text-muted)]">Pick two different versions.</p>
      ) : changed.length === 0 ? (
        <p className="text-[13px] text-[var(--text-muted)]">v{left} and v{right} have identical content.</p>
      ) : (
        changed.map((p) => (
          <div key={p.key} className="space-y-1.5">
            <div className="flex items-baseline gap-2">
              <span className="text-[12.5px] font-semibold">{p.title}</span>
              <span className="font-mono text-[11.5px] text-[var(--success)]">+{p.added}</span>
              <span className="font-mono text-[11.5px] text-[var(--error)]">−{p.removed}</span>
            </div>
            <DiffTable rows={p.rows} />
          </div>
        ))
      )}
      {changed.length > 0 && parts.length > changed.length && (
        <p className="text-[12px] text-[var(--text-muted)]">
          Unchanged: {parts.filter((p) => p.added + p.removed === 0).map((p) => p.title).join(", ")}.
        </p>
      )}
    </div>
  );
}
