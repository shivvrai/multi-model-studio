import { useState } from "react";
import { Download, RotateCcw } from "lucide-react";
import { post } from "../api";
import type { Run } from "../types";
import { Badge, CopyButton, ErrorBox, Spinner, download, fmtNum, fmtUsd } from "../ui";
import { Alert } from "./ui/alert";
import { ProviderBadge } from "./ui/badge";
import { Button } from "./ui/button";
import { Card, CardContent, CardFooter, CardHeader } from "./ui/card";
import { CodeViewer } from "./ui/code-viewer";
import { useToast } from "./ui/toast";

const SOURCE_LABEL: Record<string, string> = { PROVIDER: "provider-reported", ESTIMATED: "estimated", DEMO: "demo" };

function pretty(text: string | null) {
  if (!text) return "";
  try { return JSON.stringify(JSON.parse(text), null, 2); } catch { return text; }
}

export default function RunCard({
  run,
  format,
  canRetry,
  onRetried,
  onStreamRetry,
}: {
  run: Run;
  format: "TEXT" | "JSON";
  canRetry: boolean;
  onRetried: () => void;
  onStreamRetry?: (runId: number) => Promise<void>;
}) {
  const { error: toastError, info } = useToast();
  const [retrying, setRetrying] = useState(false);
  const [error, setError] = useState<unknown>(null);

  const busy = run.status === "PENDING" || run.status === "RUNNING";
  const failed = run.status === "FAILED" || run.status === "TIMEOUT";
  const ttft = run.ttftMs ?? (typeof run.providerMetadata?.ttftMs === "number" ? run.providerMetadata.ttftMs : null);
  const output = format === "JSON" && run.jsonParseStatus === "VALID" ? pretty(run.responseText) : run.responseText ?? "";

  return (
    <Card className={failed ? "border-[var(--error-border)]" : undefined}>
      <CardHeader className="flex-row items-start justify-between gap-2 border-b border-[var(--border)] pb-3">
        <div className="min-w-0 space-y-1">
          <div className="flex flex-wrap items-center gap-1.5">
            <ProviderBadge providerCode={run.providerCode} modelIdentifier={run.modelIdentifier} displayName={run.modelDisplayName} />
            <span className="font-semibold text-[13.5px] text-[var(--text)] truncate">{run.modelDisplayName}</span>
          </div>
          <code className="block truncate font-mono text-[11px] text-[var(--text-muted)]">{run.modelIdentifier}</code>
        </div>
        <div className="flex flex-wrap items-center gap-1.5 shrink-0">
          {run.demo && <Badge value="DEMO" title="Simulated output; no provider was called" />}
          <Badge value={run.status} />
          {run.attempt > 1 && <Badge value={`attempt ${run.attempt}`} tone="neutral" />}
        </div>
      </CardHeader>

      <CardContent className="space-y-3">
        {busy && !(run.streaming && run.responseText) && (
          <div className="space-y-2">
            {format === "JSON" && run.streaming && (
              <div className="flex items-center gap-2 text-[12px] text-[var(--text-muted)]">
                <Badge value="validating…" tone="neutral" />
              </div>
            )}
            <Spinner label={run.status === "PENDING" ? "Queued…" : "Waiting for the model…"} />
          </div>
        )}

        {busy && run.streaming && run.responseText && (
          <div className="space-y-2.5">
            {format === "JSON" && (
              <div className="flex flex-wrap items-center gap-2 text-[12px] text-[var(--text-muted)]">
                <Badge value="validating…" tone="neutral" />
                <span>Validating JSON schema once the stream ends</span>
              </div>
            )}
            <pre className="max-h-72 overflow-auto rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] p-3 font-mono text-[12px] leading-relaxed text-[var(--text)] whitespace-pre-wrap break-words">
              {run.responseText}
              <span className="streaming-cursor" aria-hidden="true" />
            </pre>
          </div>
        )}

        {failed && (
          <div className="space-y-2.5">
            <Alert tone="error">
              <div className="font-semibold">{run.errorType?.replace(/_/g, " ")}</div>
              <div className="mt-0.5 text-[12.5px]">{run.errorMessage}</div>
            </Alert>
            {canRetry && !run.superseded && (
              <Button
                size="sm"
                variant="outline"
                disabled={retrying}
                onClick={async () => {
                  setRetrying(true);
                  setError(null);
                  try {
                    if (onStreamRetry) {
                      await onStreamRetry(run.id);
                    } else {
                      await post(`/api/runs/${run.id}/retry`);
                      info("Retry started", run.modelDisplayName);
                      onRetried();
                    }
                  } catch (e) {
                    setError(e);
                    toastError("Retry failed");
                  } finally {
                    setRetrying(false);
                  }
                }}
              >
                <RotateCcw className="h-3.5 w-3.5" />
                <span>{retrying ? "Retrying…" : "Retry this model only"}</span>
              </Button>
            )}
            <ErrorBox error={error} />
          </div>
        )}

        {run.status === "SUCCEEDED" && (
          <div className="space-y-2.5">
            {format === "JSON" && (
              <div className="flex flex-wrap items-center gap-2 text-[12px]">
                <span className="inline-flex items-center gap-1 text-[var(--text-muted)]">
                  JSON syntax <Badge value={run.jsonParseStatus} />
                </span>
                <span className="inline-flex items-center gap-1 text-[var(--text-muted)]">
                  Schema <Badge value={run.schemaValidationStatus} />
                </span>
                {run.structuredOutputMode && (
                  <span className="font-mono text-[11px] text-[var(--text-muted)]">
                    mode: {run.structuredOutputMode.replace(/_/g, " ").toLowerCase()}
                  </span>
                )}
                {run.jsonExtractedFromCodeFence && (
                  <span className="text-[11px] text-[var(--text-muted)]">(unwrapped from fence)</span>
                )}
              </div>
            )}

            {run.jsonParseError && (
              <Alert tone="warn">JSON parse error: {run.jsonParseError}</Alert>
            )}
            {run.schemaErrors && run.schemaErrors.length > 0 && (
              <Alert tone="warn">
                <div className="font-medium">Schema validation errors</div>
                <ul className="mt-1 list-disc pl-4 space-y-0.5 font-mono text-[11.5px]">
                  {run.schemaErrors.map((e, i) => <li key={i}>{e}</li>)}
                </ul>
              </Alert>
            )}

            {output ? (
              format === "JSON" && run.jsonParseStatus === "VALID" ? (
                <CodeViewer code={output} language="json" title="Response JSON" maxHeightClass="max-h-72" />
              ) : (
                <pre className="max-h-72 overflow-auto rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] p-3 font-mono text-[12px] leading-relaxed text-[var(--text)] whitespace-pre-wrap break-words">
                  {output}
                </pre>
              )
            ) : (
              <div className="rounded-[8px] border border-dashed border-[var(--border)] p-3 text-[12px] text-[var(--text-muted)]">
                (empty response)
              </div>
            )}

            <div className="flex flex-wrap items-center gap-2">
              <CopyButton text={run.responseText ?? ""} />
              {format === "JSON" && run.jsonParseStatus === "VALID" && (
                <Button size="sm" variant="outline" onClick={() => download(`run-${run.id}.json`, output)}>
                  <Download className="h-3.5 w-3.5" />
                  <span>Download JSON</span>
                </Button>
              )}
            </div>
          </div>
        )}
      </CardContent>

      <CardFooter className="flex-col items-stretch gap-2.5 bg-[var(--panel-subtle)]/40">
        <dl className="grid grid-cols-3 gap-2 m-0">
          <div>
            <dt className="text-[10.5px] uppercase tracking-[0.05em] text-[var(--text-muted)]">Input</dt>
            <dd className="m-0 font-mono text-[12px] font-medium tabular-nums text-[var(--text)]">{fmtNum(run.usage?.inputTokens)}</dd>
          </div>
          <div>
            <dt className="text-[10.5px] uppercase tracking-[0.05em] text-[var(--text-muted)]">Output</dt>
            <dd className="m-0 font-mono text-[12px] font-medium tabular-nums text-[var(--text)]">{fmtNum(run.usage?.outputTokens)}</dd>
          </div>
          <div>
            <dt className="text-[10.5px] uppercase tracking-[0.05em] text-[var(--text-muted)]">Total</dt>
            <dd className="m-0 font-mono text-[12px] font-medium tabular-nums text-[var(--text)]">{fmtNum(run.usage?.totalTokens)}</dd>
          </div>
          <div>
            <dt className="text-[10.5px] uppercase tracking-[0.05em] text-[var(--text-muted)]">Latency</dt>
            <dd className="m-0 font-mono text-[12px] font-medium tabular-nums text-[var(--text)]">
              {run.latencyMs !== null ? `${fmtNum(run.latencyMs)} ms` : "–"}
              {ttft !== null && (
                <span className="ml-1.5 text-[11px] text-[var(--text-muted)]" title="Time to first token">
                  · TTFT {fmtNum(ttft)} ms
                </span>
              )}
            </dd>
          </div>
          <div>
            <dt className="text-[10.5px] uppercase tracking-[0.05em] text-[var(--text-muted)]">Est. cost</dt>
            <dd className="m-0 font-mono text-[12px] font-medium tabular-nums text-[var(--text)]">
              {run.cost ? fmtUsd(run.cost.totalCost) : run.usage ? <span className="text-[var(--text-muted)]" title="Add a price in Model Registry to see cost">price not set</span> : "–"}
            </dd>
          </div>
          <div>
            <dt className="text-[10.5px] uppercase tracking-[0.05em] text-[var(--text-muted)]">Usage</dt>
            <dd className="m-0 text-[12px] text-[var(--text)]">
              {run.usage ? SOURCE_LABEL[run.usage.source] ?? run.usage.source : "–"}
            </dd>
          </div>
        </dl>

        {run.cost && (
          <div className="font-mono text-[11px] tabular-nums text-[var(--text-muted)]">
            Pricing v{run.cost.pricingVersion}{run.cost.longContextApplied ? " · long-context rate" : ""}
            {run.usage?.source === "DEMO" ? " · demo estimate, not billed" : " · estimate from token counts"}
          </div>
        )}

        <CodeViewer
          collapsible
          defaultOpen={false}
          title="Inspect run metadata JSON"
          language="json"
          code={JSON.stringify({
            id: run.id,
            status: run.status,
            errorType: run.errorType,
            errorMessage: run.errorMessage,
            usage: run.usage,
            cost: run.cost,
            providerMetadata: run.providerMetadata,
          }, null, 2)}
        />
      </CardFooter>
    </Card>
  );
}
