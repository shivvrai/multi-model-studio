import { useEffect, useState } from "react";
import { post } from "../api";
import type { CostEstimate as Estimate } from "../types";
import { errorText, fmtUsd } from "../ui";
import { Alert } from "./ui/alert";

/**
 * Estimated tokens and cost per selected model before a run. Asks the backend (same validation as the run, nothing
 * is saved or sent to a provider), debounced while the prompt is being typed.
 */
export default function CostEstimate({ body, disabled }: { body: Record<string, unknown> | null; disabled?: boolean }) {
  const [data, setData] = useState<Estimate | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const key = body ? JSON.stringify(body) : "";

  useEffect(() => {
    if (!body || disabled) {
      setData(null);
      setProblem(null);
      return;
    }
    let live = true;
    const t = setTimeout(async () => {
      setLoading(true);
      try {
        const res = await post<Estimate>("/api/experiments/estimate", body);
        if (live) { setData(res); setProblem(null); }
      } catch (e) {
        if (live) { setData(null); setProblem(errorText(e).message); }
      } finally {
        if (live) setLoading(false);
      }
    }, 450);
    return () => { live = false; clearTimeout(t); };
  }, [key, disabled]); // eslint-disable-line react-hooks/exhaustive-deps

  if (!body || disabled) return null;
  if (problem) {
    return <div className="text-[12px] text-[var(--text-muted)]">Cost estimate unavailable: {problem}</div>;
  }
  if (!data) {
    return loading ? <div className="text-[12px] text-[var(--text-muted)]">Estimating cost…</div> : null;
  }

  return (
    <div className="space-y-2" aria-live="polite">
      <div className="rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] px-3 py-2.5">
        <div className="flex flex-wrap items-baseline justify-between gap-2">
          <span className="text-[12.5px] font-semibold">Estimated cost{data.demo ? " (if run live)" : ""}</span>
          <span className="font-mono text-[13px] font-semibold tabular-nums">
            ~{fmtUsd(data.expectedTotal)}
            <span className="ml-1.5 text-[11.5px] font-normal text-[var(--text-muted)]">up to {fmtUsd(data.maxTotal)}</span>
          </span>
        </div>
        <table className="mt-2 w-full font-mono text-[11.5px] tabular-nums">
          <thead>
            <tr className="text-left text-[var(--text-muted)]">
              <th className="py-0.5 pr-2 font-normal">Model</th>
              <th className="py-0.5 pr-2 text-right font-normal">Input tokens</th>
              <th className="py-0.5 pr-2 text-right font-normal">Output tokens</th>
              <th className="py-0.5 text-right font-normal">Est. cost</th>
            </tr>
          </thead>
          <tbody>
            {data.models.map((m) => (
              <tr key={m.modelId} className="border-t border-[var(--border)]">
                <td className="max-w-[9rem] truncate py-1 pr-2 font-sans text-[12px]" title={m.contextWindowError ?? m.displayName}>
                  {m.contextWindowError ? "⚠ " : ""}{m.displayName}
                </td>
                <td className="py-1 pr-2 text-right">
                  ~{m.inputTokens.toLocaleString()}
                  {m.basis && (
                    <span className="ml-1 font-sans text-[10.5px] text-[var(--text-muted)]">
                      {m.basis}
                    </span>
                  )}
                </td>
                <td
                  className="py-1 pr-2 text-right"
                  title={m.outputBasis === "HISTORY" ? "Average answer length of this model's recent runs in this detail mode" : `No recent runs in this mode: assumes ${m.expectedOutputTokens} tokens (max ${m.maxOutputTokens.toLocaleString()})`}
                >
                  ~{m.expectedOutputTokens.toLocaleString()}{m.outputBasis === "DEFAULT" ? "*" : ""}
                </td>
                <td className="py-1 text-right" title={m.priced ? `Up to ${fmtUsd(m.maxCost)} with this mode's ${m.maxOutputTokens.toLocaleString()}-token output cap` : undefined}>
                  {m.priced ? fmtUsd(m.expectedCost) : <span className="text-[var(--text-muted)]">price not set</span>}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        <div className="mt-1.5 text-[11px] leading-snug text-[var(--text-muted)]">
          {data.note}
          {data.models.some((m) => m.outputBasis === "DEFAULT") && " * No recent runs for this model: a typical answer length is assumed."}
          {!data.allPriced && " Models without a price are left out of the total."}
        </div>
      </div>
      {data.budgetWarnings.map((w) => (
        <Alert key={w.budgetId} tone={w.projectedState === "EXCEEDED" ? "error" : "warn"}>
          {w.message}
        </Alert>
      ))}
    </div>
  );
}
