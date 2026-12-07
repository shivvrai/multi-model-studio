import { Plus, Trash2 } from "lucide-react";
import type { CheckType, EvalCheck } from "../types";
import { Button } from "./ui/button";
import { Input, Label, Textarea } from "./ui/input";
import { NativeSelect } from "./ui/select";

export const CHECK_TYPES: { type: CheckType; label: string; help: string }[] = [
  { type: "schema_valid", label: "Matches JSON Schema", help: "The output validates against the prompt's JSON Schema." },
  { type: "json_valid", label: "Valid JSON", help: "The output parses as JSON." },
  { type: "field_equals", label: "Field equals", help: "A JSON field equals a value (text is compared trimmed, ignoring case)." },
  { type: "field_in_range", label: "Number in range", help: "A numeric JSON field is within min/max." },
  { type: "contains", label: "Contains text", help: "The output (or a field) contains some text." },
  { type: "not_contains", label: "Does not contain", help: "The output (or a field) does not contain some text." },
  { type: "regex", label: "Matches regex", help: "The output (or a field) matches a regular expression." },
  { type: "max_latency_ms", label: "Latency budget", help: "The model answered within this many milliseconds." },
  { type: "max_cost_usd", label: "Cost budget", help: "The call cost at most this much (USD, estimated)." },
  { type: "llm_judge", label: "LLM judge", help: "A judge model scores the answer 1-5 against your criteria. Needs a judge model when you run." },
];

const num = (s: string) => (s.trim() === "" ? undefined : Number(s));

function parseValue(s: string): unknown {
  if (s === "true" || s === "false") return s === "true";
  if (s.trim() !== "" && !Number.isNaN(Number(s)) && /^-?\d+(\.\d+)?$/.test(s.trim())) return Number(s);
  return s;
}

export function CheckEditor({ checks, onChange }: { checks: EvalCheck[]; onChange: (c: EvalCheck[]) => void }) {
  const set = (i: number, patch: Partial<EvalCheck>) => onChange(checks.map((c, j) => (j === i ? { ...c, ...patch } : c)));
  const remove = (i: number) => onChange(checks.filter((_, j) => j !== i));

  return (
    <div className="space-y-2.5">
      {checks.length === 0 && (
        <div className="text-[12.5px] text-[var(--text-muted)]">
          No checks yet: add at least one so the case can pass or fail.
        </div>
      )}
      {checks.map((c, i) => {
        const meta = CHECK_TYPES.find((t) => t.type === c.type);
        return (
          <div key={i} className="rounded-[8px] border border-[var(--border)] bg-[var(--panel)] p-3 space-y-2.5">
            <div className="flex flex-wrap items-center gap-2">
              <div className="w-52">
                <NativeSelect
                  value={c.type}
                  onChange={(e) => onChange(checks.map((x, j) => (j === i ? { type: e.target.value as CheckType } : x)))}
                >
                  {CHECK_TYPES.map((t) => <option key={t.type} value={t.type}>{t.label}</option>)}
                </NativeSelect>
              </div>
              <span className="flex-1 text-[12px] text-[var(--text-muted)]">{meta?.help}</span>
              <Button size="icon" variant="ghost" onClick={() => remove(i)} aria-label="Remove check" title="Remove check">
                <Trash2 className="h-3.5 w-3.5 text-[var(--error)]" />
              </Button>
            </div>
            <div className="flex flex-wrap items-end gap-3">
              {["field_equals", "field_in_range"].includes(c.type) && (
                <div className="min-w-[180px] flex-1">
                  <Label>Field path</Label>
                  <Input mono value={c.path ?? ""} placeholder="category or items.0.name" onChange={(e) => set(i, { path: e.target.value })} />
                </div>
              )}
              {["contains", "not_contains", "regex"].includes(c.type) && (
                <div className="min-w-[180px] flex-1">
                  <Label>Field path <span className="font-normal">(empty = whole output)</span></Label>
                  <Input mono value={c.path ?? ""} placeholder="optional" onChange={(e) => set(i, { path: e.target.value || undefined })} />
                </div>
              )}
              {c.type === "field_equals" && (
                <div className="min-w-[180px] flex-1">
                  <Label>Expected value</Label>
                  <Input value={c.value === undefined ? "" : String(c.value)} onChange={(e) => set(i, { value: parseValue(e.target.value) })} />
                </div>
              )}
              {c.type === "field_in_range" && (
                <>
                  <div className="w-28">
                    <Label>Min</Label>
                    <Input mono type="number" step="any" value={c.min ?? ""} onChange={(e) => set(i, { min: num(e.target.value) })} />
                  </div>
                  <div className="w-28">
                    <Label>Max</Label>
                    <Input mono type="number" step="any" value={c.max ?? ""} onChange={(e) => set(i, { max: num(e.target.value) })} />
                  </div>
                </>
              )}
              {(c.type === "contains" || c.type === "not_contains") && (
                <>
                  <div className="min-w-[180px] flex-1">
                    <Label>Text</Label>
                    <Input value={(c.value as string) ?? ""} onChange={(e) => set(i, { value: e.target.value })} />
                  </div>
                  <label className="inline-flex h-8 items-center gap-1.5 text-[12.5px] text-[var(--text)] cursor-pointer">
                    <input
                      type="checkbox"
                      checked={!!c.caseSensitive}
                      onChange={(e) => set(i, { caseSensitive: e.target.checked })}
                      className="h-3.5 w-3.5 accent-[var(--accent)]"
                    />
                    case sensitive
                  </label>
                </>
              )}
              {c.type === "regex" && (
                <div className="min-w-[180px] flex-1">
                  <Label>Pattern</Label>
                  <Input mono value={c.pattern ?? ""} placeholder="^(high|urgent)$" onChange={(e) => set(i, { pattern: e.target.value })} />
                </div>
              )}
              {(c.type === "max_latency_ms" || c.type === "max_cost_usd") && (
                <div className="w-32">
                  <Label>{c.type === "max_latency_ms" ? "Max ms" : "Max USD"}</Label>
                  <Input mono type="number" step="any" min="0" value={(c.value as number) ?? ""} onChange={(e) => set(i, { value: num(e.target.value) })} />
                </div>
              )}
              {c.type === "llm_judge" && (
                <>
                  <div className="min-w-[240px] flex-1">
                    <Label>Criteria (what a good answer must do)</Label>
                    <Textarea
                      rows={2}
                      value={c.criteria ?? ""}
                      onChange={(e) => set(i, { criteria: e.target.value })}
                      placeholder="The reasons are grounded in the profile and support the chosen category."
                    />
                  </div>
                  <div className="w-28">
                    <Label>Pass at</Label>
                    <NativeSelect value={c.minScore ?? 4} onChange={(e) => set(i, { minScore: Number(e.target.value) })}>
                      {[1, 2, 3, 4, 5].map((n) => <option key={n} value={n}>≥ {n}/5</option>)}
                    </NativeSelect>
                  </div>
                </>
              )}
            </div>
          </div>
        );
      })}
      <Button size="sm" variant="outline" onClick={() => onChange([...checks, { type: "field_equals", path: "", value: "" }])}>
        <Plus className="h-3.5 w-3.5" /> Add check
      </Button>
    </div>
  );
}

export function suggestChecks(expected: string, hasSchema: boolean): EvalCheck[] | null {
  let parsed: unknown;
  try { parsed = JSON.parse(expected); } catch { return null; }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return null;
  const out: EvalCheck[] = [{ type: hasSchema ? "schema_valid" : "json_valid" }];
  for (const [k, v] of Object.entries(parsed as Record<string, unknown>)) {
    if (typeof v === "string" && v.length <= 60) out.push({ type: "field_equals", path: k, value: v });
    else if (typeof v === "boolean") out.push({ type: "field_equals", path: k, value: v });
  }
  return out;
}
