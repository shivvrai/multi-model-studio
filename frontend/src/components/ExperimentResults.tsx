import { useEffect, useRef, useState } from "react";
import { ChevronDown, ChevronRight, Square } from "lucide-react";
import { ApiError, get, streamSse } from "../api";
import { useAuth } from "../auth";
import type { Experiment, Run } from "../types";
import { Badge, ErrorBox, fmtDate } from "../ui";
import { Button } from "./ui/button";
import { Card, CardContent } from "./ui/card";
import { CodeViewer } from "./ui/code-viewer";
import { useToast } from "./ui/toast";
import RunCard from "./RunCard";

/** Shows one experiment side by side; uses SSE updates while streaming and polls otherwise until complete. */
export default function ExperimentResults({
  experimentId,
  initial,
  streaming = false,
  onCancelStream,
}: {
  experimentId: number;
  initial?: Experiment;
  streaming?: boolean;
  onCancelStream?: () => void;
}) {
  const { me } = useAuth();
  const { info } = useToast();
  const [exp, setExp] = useState<Experiment | null>(initial ?? null);
  const [error, setError] = useState<unknown>(null);
  const [tick, setTick] = useState(0);
  const [showPrompt, setShowPrompt] = useState(false);
  const [retryingRunIds, setRetryingRunIds] = useState<number[]>([]);
  const retryAbortRef = useRef<AbortController | null>(null);

  useEffect(() => {
    if (initial) setExp(initial);
  }, [initial]);

  useEffect(() => () => retryAbortRef.current?.abort(), [experimentId]);

  useEffect(() => {
    if (streaming || retryingRunIds.length > 0) return;
    let live = true;
    let timer: ReturnType<typeof setTimeout>;
    let retryDelay = 1000;
    const load = async () => {
      try {
        const e = await get<Experiment>(`/api/experiments/${experimentId}`);
        if (!live) return;
        setExp(e);
        setError(null);
        retryDelay = 1000;
        if (!e.complete) timer = setTimeout(load, 1000);
      } catch (err) {
        if (!live) return;
        setError(err);
        // a network blip or server error should not freeze the cards: keep trying with backoff (not for 4xx answers)
        const transient = !(err instanceof ApiError) || err.status >= 500;
        if (transient) {
          timer = setTimeout(load, retryDelay);
          retryDelay = Math.min(retryDelay * 2, 15000);
        }
      }
    };
    load();
    return () => { live = false; clearTimeout(timer); };
  }, [experimentId, tick, streaming, retryingRunIds.length]);

  async function retryStream(oldRunId: number) {
    const ac = new AbortController();
    retryAbortRef.current = ac;
    setRetryingRunIds((ids) => [...ids, oldRunId]);
    let spawnedRunId: number | null = null;
    try {
      await streamSse<any>(`/api/runs/${oldRunId}/retry/stream`, undefined, {
        signal: ac.signal,
        onEvent: (ev) => {
          if (ev.type === "init" && ev.run) {
            const newRun: Run = { ...ev.run, status: "RUNNING", streaming: true, responseText: "" };
            spawnedRunId = newRun.id;
            info("Retry started", newRun.modelDisplayName);
            setExp((prev) =>
              prev
                ? {
                    ...prev,
                    complete: false,
                    runs: prev.runs.map((r) => (r.id === oldRunId ? { ...r, superseded: true } : r)).concat(newRun),
                  }
                : prev
            );
          } else if (ev.type === "delta" && (spawnedRunId !== null || ev.runId)) {
            const targetId = spawnedRunId ?? ev.runId;
            setExp((prev) =>
              prev
                ? {
                    ...prev,
                    runs: prev.runs.map((r) =>
                      r.id === targetId
                        ? {
                            ...r,
                            status: "RUNNING",
                            streaming: true,
                            responseText: (r.responseText ?? "") + (ev.text ?? ""),
                            ttftMs: ev.ttftMs ?? r.ttftMs,
                          }
                        : r
                    ),
                  }
                : prev
            );
          } else if ((ev.type === "done" || ev.type === "error") && ev.run) {
            const doneRun: Run = { ...ev.run, streaming: false, ttftMs: ev.ttftMs ?? ev.run.ttftMs };
            setExp((prev) => {
              if (!prev) return prev;
              const nextRuns = prev.runs.map((r) => (r.id === doneRun.id ? doneRun : r));
              const complete = nextRuns.every((r) => r.status !== "PENDING" && r.status !== "RUNNING");
              return { ...prev, runs: nextRuns, complete };
            });
          }
        },
      });
    } catch (e) {
      if ((e as Error)?.name !== "AbortError") throw e;
    } finally {
      setRetryingRunIds((ids) => ids.filter((id) => id !== oldRunId));
      setTick((t) => t + 1);
    }
  }

  if (error && !exp) return <ErrorBox error={error} />;
  if (!exp) return null;
  const visible = exp.runs.filter((r) => !r.superseded);
  const history = exp.runs.filter((r) => r.superseded);

  return (
    <section className="mt-6 space-y-4">
      {error != null && <ErrorBox error={error} />}
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="space-y-1">
          <h3 className="text-[16px] font-semibold text-[var(--text)] m-0">{exp.title}</h3>
          <div className="font-mono text-[12px] tabular-nums text-[var(--text-muted)]">
            #{exp.id} · {fmtDate(exp.createdAt)} · {exp.userName}
            {exp.promptName && <> · prompt <strong className="text-[var(--text)] font-sans">{exp.promptName}</strong> v{exp.promptVersionNumber}</>}
          </div>
        </div>
        <div className="flex flex-wrap items-center gap-1.5">
          <Badge value={exp.executionMode} />
          <Badge value={exp.outputFormat} tone="neutral" />
          {!exp.complete && <Badge value={streaming ? "STREAMING" : "RUNNING"} />}
          {streaming && onCancelStream && (
            <Button size="sm" variant="outline" onClick={onCancelStream}>
              <Square className="h-3 w-3" />
              <span>Stop</span>
            </Button>
          )}
        </div>
      </div>

      {exp.resolvedPrompt != null && (
        <div>
          <Button size="sm" variant="ghost" onClick={() => setShowPrompt(!showPrompt)}>
            {showPrompt ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
            <span>{showPrompt ? "Hide exact prompt sent" : "Inspect exact prompt sent"}</span>
          </Button>

          {showPrompt && (
            <Card className="mt-2">
              <CardContent className="grid grid-cols-1 gap-3 md:grid-cols-2">
                <CodeViewer code={exp.systemSnapshot || "(none)"} language="markdown" title="System" />
                <CodeViewer code={exp.resolvedPrompt} language="markdown" title="User (resolved)" />
                {exp.outputFormat === "JSON" && exp.outputSchema && (
                  <CodeViewer code={JSON.stringify(exp.outputSchema, null, 2)} language="json" title="JSON Schema" />
                )}
                {Object.keys(exp.variableValues ?? {}).length > 0 && (
                  <CodeViewer code={JSON.stringify(exp.variableValues, null, 2)} language="json" title="Variables" />
                )}
              </CardContent>
            </Card>
          )}
        </div>
      )}

      <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
        {visible.map((r) => (
          <RunCard
            key={r.id}
            run={r}
            format={exp.outputFormat}
            canRetry={exp.userId === me?.id || !!me?.roles.includes("ADMIN")}
            onRetried={() => setTick((t) => t + 1)}
            onStreamRetry={retryStream}
          />
        ))}
      </div>

      {history.length > 0 && (
        <details className="rounded-[8px] border border-[var(--border)] bg-[var(--panel)] px-3 py-2 text-[12px] text-[var(--text-muted)]">
          <summary className="cursor-pointer font-medium text-[var(--text)]">
            {history.length} earlier failed attempt(s)
          </summary>
          <ul className="mt-2 list-disc pl-4 space-y-1 font-mono text-[11.5px]">
            {history.map((r) => (
              <li key={r.id}>
                #{r.id} {r.modelIdentifier} attempt {r.attempt}: {r.status} {r.errorType} – {r.errorMessage}
              </li>
            ))}
          </ul>
        </details>
      )}
    </section>
  );
}
