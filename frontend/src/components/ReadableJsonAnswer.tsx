import { useState } from "react";
import { ChevronDown, ChevronRight } from "lucide-react";
import { extractConfidenceScore, humanizeFieldName, tryParseJsonOutput } from "../lib/ask";
import type { Run } from "../types";
import AnswerView from "./AnswerView";
import { Badge } from "../ui";
import { Alert } from "./ui/alert";
import { CodeViewer } from "./ui/code-viewer";
import { Skeleton } from "./ui/skeleton";
import { cn } from "../lib/utils";

function isConfidenceKey(key: string): boolean {
  const lk = key.toLowerCase();
  return lk === "confidence" || lk === "confidence_score" || lk === "confidencescore";
}

function ReadableValue({ value }: { value: unknown }) {
  if (value === null || value === undefined || value === "") {
    return <span className="text-[var(--text-muted)] italic">Not specified</span>;
  }
  if (typeof value === "boolean") {
    return (
      <span
        className={cn(
          "inline-flex items-center rounded-full px-2 py-0.5 text-[11.5px] font-medium",
          value
            ? "bg-[var(--success-soft)] text-[var(--success)] border border-[var(--success-border)]"
            : "bg-[var(--panel-subtle)] text-[var(--text-muted)] border border-[var(--border)]",
        )}
      >
        {value ? "Yes" : "No"}
      </span>
    );
  }
  if (typeof value === "number") {
    return <span className="font-medium tabular-nums text-[var(--text)]">{value.toLocaleString()}</span>;
  }
  if (Array.isArray(value)) {
    if (value.length === 0) return <span className="text-[var(--text-muted)]">None</span>;
    return (
      <ul className="m-0 list-disc space-y-1 pl-5 text-[13.5px] leading-relaxed text-[var(--text)]">
        {value.map((item, i) => (
          <li key={i}>
            {item !== null && typeof item === "object" ? (
              <ReadableObject obj={item as Record<string, unknown>} nested />
            ) : (
              <ReadableValue value={item} />
            )}
          </li>
        ))}
      </ul>
    );
  }
  if (typeof value === "object") {
    return <ReadableObject obj={value as Record<string, unknown>} nested />;
  }
  return <span className="whitespace-pre-wrap break-words text-[13.5px] leading-relaxed text-[var(--text)]">{String(value)}</span>;
}

function ReadableObject({ obj, nested = false }: { obj: Record<string, unknown>; nested?: boolean }) {
  const entries = Object.entries(obj).filter(([k]) => !(!nested && isConfidenceKey(k)));
  if (entries.length === 0) return null;
  return (
    <dl className={cn("m-0 space-y-2.5", nested && "rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)]/50 p-2.5")}>
      {entries.map(([k, v]) => (
        <div key={k} className="space-y-0.5">
          <dt className="text-[11.5px] font-medium text-[var(--text-muted)]">{humanizeFieldName(k)}</dt>
          <dd className="m-0 text-[13.5px] text-[var(--text)]">
            <ReadableValue value={v} />
          </dd>
        </div>
      ))}
    </dl>
  );
}

export default function ReadableJsonAnswer({
  run,
  format,
}: {
  run: Run;
  format: "TEXT" | "JSON";
}) {
  const [showDetails, setShowDetails] = useState(false);

  const parsed = !run.streaming && format === "JSON" ? tryParseJsonOutput(run.responseText) : null;
  const confidence = !run.streaming ? extractConfidenceScore(run.responseText, run.confidence) : null;
  const pct = confidence !== null ? Math.round(confidence * 100) : null;

  return (
    <div className="space-y-3">
      {!run.streaming && run.providerMetadata?.truncated === true && (
        <Alert tone="warn">Answer cut short: try Detailed</Alert>
      )}
      {pct !== null && (
        <div className="flex items-center gap-3 rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)]/60 px-3 py-2">
          <span
            className={cn(
              "text-[12.5px] font-semibold tabular-nums whitespace-nowrap",
              pct >= 80
                ? "text-[var(--success)]"
                : pct >= 55
                  ? "text-[var(--warning)]"
                  : "text-[var(--text-muted)]",
            )}
          >
            {pct}% confident
          </span>
          <div className="h-2 flex-1 overflow-hidden rounded-full bg-[var(--border)]" aria-label={`Confidence ${pct}%`}>
            <div
              className={cn(
                "h-full rounded-full transition-all",
                pct >= 80 ? "bg-[var(--success)]" : pct >= 55 ? "bg-[var(--warning)]" : "bg-[var(--text-muted)]",
              )}
              style={{ width: `${Math.max(4, Math.min(100, pct))}%` }}
            />
          </div>
        </div>
      )}

      {run.streaming ? (
        format === "JSON" ? (
          <div className="space-y-2 py-1" aria-label="Generating structured answer">
            <div className="text-[12.5px] text-[var(--text-muted)]">Preparing structured answer…</div>
            <Skeleton className="h-4 w-3/4" />
            <Skeleton className="h-4 w-1/2" />
          </div>
        ) : (
          <div className="whitespace-pre-wrap break-words text-[13.5px] leading-relaxed text-[var(--text)]">
            {run.responseText || "Answering…"}
          </div>
        )
      ) : format === "TEXT" || parsed === null ? (
        <AnswerView text={run.responseText ?? ""} defaultMode="text" storageKey={`ask-run-${run.id}`} />
      ) : Array.isArray(parsed) ? (
        <ReadableValue value={parsed} />
      ) : (
        <ReadableObject obj={parsed as Record<string, unknown>} />
      )}

      {!run.streaming && (format === "JSON" || run.responseText) && (
        <div className="pt-1">
          <button
            type="button"
            onClick={() => setShowDetails((v) => !v)}
            className="inline-flex items-center gap-1 rounded-[6px] border border-transparent px-1.5 py-1 text-[11.5px] font-medium text-[var(--text-muted)] hover:bg-[var(--panel-subtle)] hover:text-[var(--text)] cursor-pointer bg-transparent"
          >
            {showDetails ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
            <span>{showDetails ? "Hide details" : "Show details"}</span>
          </button>

          {showDetails && (
            <div className="mt-2 space-y-2 rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)]/40 p-2.5 text-[12px]">
              <div className="flex flex-wrap items-center gap-2">
                {format === "JSON" && (
                  <>
                    <span className="text-[var(--text-muted)]">JSON:</span>
                    <Badge value={run.jsonParseStatus} />
                  </>
                )}
                {run.schemaValidationStatus !== "NOT_APPLICABLE" && (
                  <>
                    <span className="text-[var(--text-muted)]">Schema:</span>
                    <Badge value={run.schemaValidationStatus} />
                  </>
                )}
              </div>
              {run.jsonParseError && (
                <div className="text-[11.5px] text-[var(--error)]">JSON note: {run.jsonParseError}</div>
              )}
              {run.schemaErrors && run.schemaErrors.length > 0 && (
                <ul className="m-0 list-disc pl-4 text-[11.5px] text-[var(--error)] space-y-0.5">
                  {run.schemaErrors.map((e, i) => (
                    <li key={i}>{e}</li>
                  ))}
                </ul>
              )}
              {run.responseText && (
                <CodeViewer
                  code={run.responseText}
                  language={format === "JSON" ? "json" : "markdown"}
                  title="Raw answer"
                />
              )}
            </div>
          )}
        </div>
      )}
    </div>
  );
}
