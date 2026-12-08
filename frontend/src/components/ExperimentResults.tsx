import { useEffect, useState } from "react";
import { ChevronDown, ChevronRight } from "lucide-react";
import { ApiError, get } from "../api";
import { useAuth } from "../auth";
import type { Experiment } from "../types";
import { Badge, ErrorBox, fmtDate } from "../ui";
import { Button } from "./ui/button";
import { Card, CardContent } from "./ui/card";
import { CodeViewer } from "./ui/code-viewer";
import RunCard from "./RunCard";

/** Shows one experiment side by side and polls until every run has finished. */
export default function ExperimentResults({ experimentId, initial }: { experimentId: number; initial?: Experiment }) {
  const { me } = useAuth();
  const [exp, setExp] = useState<Experiment | null>(initial ?? null);
  const [error, setError] = useState<unknown>(null);
  const [tick, setTick] = useState(0);
  const [showPrompt, setShowPrompt] = useState(false);

  useEffect(() => {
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
  }, [experimentId, tick]);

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
          {!exp.complete && <Badge value="RUNNING" />}
        </div>
      </div>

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

      <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
        {visible.map((r) => (
          <RunCard
            key={r.id}
            run={r}
            format={exp.outputFormat}
            canRetry={exp.userId === me?.id || !!me?.roles.includes("ADMIN")}
            onRetried={() => setTick((t) => t + 1)}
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
