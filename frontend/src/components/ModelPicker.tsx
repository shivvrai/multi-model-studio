import { useState } from "react";
import type { Model } from "../types";
import { providerLabel, cn } from "../lib/utils";
import { Button } from "./ui/button";
import { Input } from "./ui/input";
import { ProviderBadge } from "./ui/badge";

/**
 * Checkbox list of the models the API keys offer, grouped by provider. Nothing is ticked until the user ticks it.
 * A filter box appears when a key lists many models.
 */
export default function ModelPicker({
  models,
  selected,
  onChange,
  max,
}: {
  models: Model[];
  selected: number[];
  onChange: (ids: number[]) => void;
  max?: number;
}) {
  const [q, setQ] = useState("");
  const usable = models.filter((m) => m.usable);
  const needle = q.trim().toLowerCase();
  const shown = usable.filter(
    (m) =>
      !needle ||
      m.displayName.toLowerCase().includes(needle) ||
      m.modelIdentifier.toLowerCase().includes(needle) ||
      selected.includes(m.id),
  );
  const providers = [...new Set(usable.map((m) => m.providerCode))];
  const toggle = (id: number, on: boolean) => onChange(on ? [...selected, id] : selected.filter((x) => x !== id));

  return (
    <div className="space-y-3">
      {usable.length > 6 && (
        <Input
          placeholder={`Filter ${usable.length} models…`}
          value={q}
          onChange={(e) => setQ(e.target.value)}
          aria-label="Filter models"
        />
      )}
      <div className="max-h-80 overflow-y-auto space-y-3 pr-1">
        {providers.map((p) => {
          const list = shown.filter((m) => m.providerCode === p);
          if (list.length === 0) return null;
          return (
            <div key={p} className="space-y-1.5">
              <div className="text-[11px] font-semibold uppercase tracking-[0.06em] text-[var(--text-muted)]">
                {providerLabel(p)}
              </div>
              {list.map((m) => {
                const isSelected = selected.includes(m.id);
                const disabled = !isSelected && max !== undefined && selected.length >= max;
                return (
                  <label
                    key={m.id}
                    className={cn(
                      "flex items-start gap-2.5 rounded-[8px] border px-3 py-2 text-[13px] transition-colors cursor-pointer",
                      isSelected
                        ? "border-[var(--accent)] bg-[var(--accent-soft)]"
                        : "border-[var(--border)] bg-[var(--panel)] hover:border-[var(--border-strong)]",
                      disabled && "opacity-50 cursor-not-allowed",
                    )}
                  >
                    <input
                      type="checkbox"
                      checked={isSelected}
                      disabled={disabled}
                      onChange={(e) => toggle(m.id, e.target.checked)}
                      className="mt-1 h-3.5 w-3.5 shrink-0 accent-[var(--accent)]"
                    />
                    <div className="min-w-0 flex-1 space-y-0.5">
                      <div className="flex flex-wrap items-center gap-1.5">
                        <span className="font-medium text-[var(--text)]">{m.displayName}</span>
                        <ProviderBadge
                          providerCode={m.providerCode}
                          modelIdentifier={m.modelIdentifier}
                          displayName={m.displayName}
                        />
                        {m.displayName !== m.modelIdentifier && (
                          <code className="rounded bg-[var(--code-bg)] px-1.5 py-0.5 font-mono text-[11px] text-[var(--text-muted)]">
                            {m.modelIdentifier}
                          </code>
                        )}
                      </div>
                      <div className="font-mono text-[11px] tabular-nums text-[var(--text-muted)]">
                        {m.activePricing
                          ? `$${m.activePricing.inputPricePerMtok} / $${m.activePricing.outputPricePerMtok} per MTok`
                          : "price not set (tokens still tracked)"}
                        {" · "}
                        {m.supportsNativeJsonSchema
                          ? "native JSON Schema"
                          : m.supportsJsonMode
                            ? "JSON mode"
                            : "JSON by instruction"}
                      </div>
                    </div>
                  </label>
                );
              })}
            </div>
          );
        })}
      </div>
      {selected.length > 0 && (
        <Button variant="link" size="sm" onClick={() => onChange([])}>
          Clear selection ({selected.length})
        </Button>
      )}
    </div>
  );
}
