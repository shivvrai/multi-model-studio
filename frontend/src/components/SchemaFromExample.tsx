import { useState } from "react";
import { ChevronDown, ChevronRight } from "lucide-react";
import { Button } from "./ui/button";
import { Textarea } from "./ui/input";

type Schema = Record<string, unknown>;

export function schemaFromExample(value: unknown): Schema {
  if (value === null) return { type: "null" };
  if (Array.isArray(value)) return value.length ? { type: "array", items: schemaFromExample(value[0]) } : { type: "array" };
  switch (typeof value) {
    case "string": return { type: "string" };
    case "boolean": return { type: "boolean" };
    case "number": return { type: Number.isInteger(value) ? "integer" : "number" };
    case "object": {
      const entries = Object.entries(value as Record<string, unknown>);
      return {
        type: "object",
        required: entries.map(([k]) => k),
        properties: Object.fromEntries(entries.map(([k, v]) => [k, schemaFromExample(v)])),
        additionalProperties: false,
      };
    }
    default: return {};
  }
}

const BRIEF_EXAMPLE = `{
  "customer_name": "Rahul",
  "category": "High Value",
  "confidence": 0.95
}`;

/** "Define the expected JSON structure" by pasting an example object instead of writing a schema. */
export default function SchemaFromExample({ onSchema }: { onSchema: (schemaText: string) => void }) {
  const [open, setOpen] = useState(false);
  const [example, setExample] = useState(BRIEF_EXAMPLE);
  const [error, setError] = useState<string | null>(null);

  return (
    <div className="rounded-[8px] border border-dashed border-[var(--border)] bg-[var(--panel-subtle)]/50 px-3 py-2">
      <button
        type="button"
        onClick={() => setOpen((v) => !v)}
        className="flex w-full items-center gap-1.5 text-left text-[12.5px] font-medium text-[var(--accent)] cursor-pointer bg-transparent border-0 p-0"
      >
        {open ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
        <span>Infer schema from an example JSON object</span>
      </button>
      {open && (
        <div className="mt-2.5 space-y-2">
          <Textarea
            mono
            rows={5}
            value={example}
            onChange={(e) => { setExample(e.target.value); setError(null); }}
            aria-label="Example JSON output"
          />
          <div className="flex flex-wrap items-center gap-2">
            <Button
              size="sm"
              variant="secondary"
              onClick={() => {
                try {
                  onSchema(JSON.stringify(schemaFromExample(JSON.parse(example)), null, 2));
                  setError(null);
                } catch (e) {
                  setError("The example is not valid JSON: " + (e as Error).message);
                }
              }}
            >
              Generate schema
            </Button>
            <span className="text-[11.5px] text-[var(--text-muted)]">
              Every key becomes required; adjust limits or enums afterward.
            </span>
          </div>
          {error && <div className="text-[12px] text-[var(--error)]">{error}</div>}
        </div>
      )}
    </div>
  );
}
