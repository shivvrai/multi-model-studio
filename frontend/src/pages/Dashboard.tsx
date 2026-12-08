import { Link } from "react-router-dom";
import { ArrowRight } from "lucide-react";
import { get } from "../api";
import { useAuth } from "../auth";
import { Badge } from "../components/ui/badge";
import { Card, CardContent, CardHeader, CardTitle, SectionLabel } from "../components/ui/card";
import { StatGridSkeleton, TableSkeleton } from "../components/ui/skeleton";
import type { AdminMemoryStats } from "../types";
import { ErrorBox, fmtDate, fmtNum, fmtUsd, useLoad } from "../ui";

export default function Dashboard() {
  const { me, has } = useAuth();
  const d = useLoad(() => get<any>("/api/dashboard"), []);
  const canSeeMemStats = has("ADMIN", "ANALYST");
  const memStats = useLoad(
    () => (canSeeMemStats ? get<AdminMemoryStats>("/api/memory/admin/stats") : Promise.resolve(null)),
    [canSeeMemStats],
  );

  if (d.loading && !d.data) {
    return (
      <div className="space-y-6">
        <div>
          <h1 className="text-[24px] font-semibold m-0">Welcome, {me?.displayName}</h1>
          <p className="mt-1 text-[13px] text-[var(--text-muted)]">Workspace activity overview and synthetic payroll walkthrough.</p>
        </div>
        <StatGridSkeleton count={5} />
        <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
          <Card><CardContent><TableSkeleton rows={4} cols={2} /></CardContent></Card>
          <Card><CardContent><TableSkeleton rows={4} cols={2} /></CardContent></Card>
        </div>
      </div>
    );
  }

  if (d.error) return <ErrorBox error={d.error} />;
  const x = d.data;

  const stats = [
    { label: "Approved prompts", value: fmtNum(x.prompts.approved), sub: `${fmtNum(x.prompts.drafts)} drafts` },
    { label: "My experiments", value: fmtNum(x.myExperiments), sub: "Playground runs" },
    { label: "My conversations", value: fmtNum(x.myThreads), sub: "Shared Context" },
    { label: "Usable memories", value: fmtNum(x.visibleMemories), sub: "Across visible scopes" },
    {
      label: "My model calls",
      value: fmtNum(x.myUsage.executions),
      sub: `${fmtNum(x.myUsage.total_tokens)} tok · est. ${fmtUsd(x.myUsage.estimated_spend)}`,
    },
  ];

  const steps = [
    <>Open <strong>Prompt Library</strong> → <em>Synthetic payslip extraction</em> (JSON Schema included).</>,
    <>Open <strong>Playground</strong> → run across models; compare JSON validity, tokens, latency, and cost.</>,
    <>Open <strong>Shared Context</strong> → start a thread in <em>Payroll Extraction</em> and type <code>Decision: …</code>.</>,
    <>Switch the model selector and ask about the decision; use <em>Preview context</em> to inspect assembled memory.</>,
    <>Connect an MCP client (see README) and call <code>search_memories</code> to read the same decision.</>,
  ];

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-[24px] font-semibold m-0 text-[var(--text)]">Welcome, {me?.displayName}</h1>
        <p className="mt-1 text-[13px] text-[var(--text-muted)]">
          Prompt library, multi-model evaluations, shared context threads, and spend telemetry.
        </p>
      </div>

      <div className="grid grid-cols-2 gap-3 lg:grid-cols-5">
        {stats.map((s) => (
          <Card key={s.label} className="p-4">
            <SectionLabel>{s.label}</SectionLabel>
            <div className="mt-1.5 font-mono text-[22px] font-semibold tabular-nums text-[var(--text)]">{s.value}</div>
            <div className="mt-1 font-mono text-[11.5px] tabular-nums text-[var(--text-muted)]">{s.sub}</div>
          </Card>
        ))}
      </div>

      <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
        <Card>
          <CardHeader className="flex-row items-center justify-between border-b border-[var(--border)] pb-3">
            <CardTitle>Recent experiments</CardTitle>
            <Link to="/history" className="inline-flex items-center gap-1 text-[12px] text-[var(--accent)] hover:underline">
              All history <ArrowRight className="h-3 w-3" />
            </Link>
          </CardHeader>
          <CardContent className="p-0">
            {x.recentExperiments.length === 0 ? (
              <div className="p-6 text-[13px] text-[var(--text-muted)]">
                None yet. <Link to="/playground" className="text-[var(--accent)] underline">Open Playground</Link>.
              </div>
            ) : (
              <ul className="divide-y divide-[var(--border)] m-0 p-0 list-none">
                {x.recentExperiments.map((e: any) => (
                  <li key={e.id} className="flex items-center justify-between gap-3 px-4 py-2.5 text-[13px]">
                    <Link to={`/history/${e.id}`} className="font-medium text-[var(--text)] hover:text-[var(--accent)] truncate">
                      {e.title}
                    </Link>
                    <div className="flex items-center gap-2 shrink-0">
                      <Badge tone={e.execution_mode === "DEMO" ? "accent" : "success"} mono>{e.execution_mode}</Badge>
                      <span className="font-mono text-[11px] tabular-nums text-[var(--text-muted)]">{fmtDate(e.created_at)}</span>
                    </div>
                  </li>
                ))}
              </ul>
            )}
          </CardContent>
        </Card>

        <Card>
          <CardHeader className="flex-row items-center justify-between border-b border-[var(--border)] pb-3">
            <CardTitle>Recent conversations</CardTitle>
            <Link to="/context" className="inline-flex items-center gap-1 text-[12px] text-[var(--accent)] hover:underline">
              Shared Context <ArrowRight className="h-3 w-3" />
            </Link>
          </CardHeader>
          <CardContent className="p-0">
            {x.recentThreads.length === 0 ? (
              <div className="p-6 text-[13px] text-[var(--text-muted)]">
                None yet. <Link to="/context" className="text-[var(--accent)] underline">Start a thread</Link>.
              </div>
            ) : (
              <ul className="divide-y divide-[var(--border)] m-0 p-0 list-none">
                {x.recentThreads.map((t: any) => (
                  <li key={t.id} className="flex items-center justify-between gap-3 px-4 py-2.5 text-[13px]">
                    <Link to={`/context/${t.id}`} className="font-medium text-[var(--text)] hover:text-[var(--accent)] truncate">
                      {t.title}
                    </Link>
                    <span className="font-mono text-[11px] tabular-nums text-[var(--text-muted)] shrink-0">{fmtDate(t.updated_at)}</span>
                  </li>
                ))}
              </ul>
            )}
          </CardContent>
        </Card>
      </div>

      <Card>
        <CardHeader className="border-b border-[var(--border)] pb-3">
          <CardTitle>Quick walkthrough (synthetic payroll data)</CardTitle>
        </CardHeader>
        <CardContent className="space-y-3">
          <ol className="space-y-2 m-0 pl-0 list-none text-[13px] text-[var(--text)]">
            {steps.map((content, idx) => (
              <li key={idx} className="flex items-start gap-2.5">
                <span className="mt-0.5 inline-flex h-5 w-5 shrink-0 items-center justify-center rounded-full border border-[var(--border)] bg-[var(--panel-subtle)] font-mono text-[11px] font-semibold text-[var(--text-muted)]">
                  {idx + 1}
                </span>
                <span>{content}</span>
              </li>
            ))}
          </ol>
          {has("ADMIN", "ANALYST") && (
            <div className="pt-1 text-[12.5px] text-[var(--text-muted)]">
              Inspect every database-recorded execution and cost ledger row in{" "}
              <Link to="/usage" className="text-[var(--accent)] underline">Usage &amp; Spend</Link>.
            </div>
          )}
        </CardContent>
      </Card>

      {canSeeMemStats && memStats.data && (
        <Card>
          <CardHeader className="border-b border-[var(--border)] pb-3">
            <CardTitle>Ask memory overview (aggregate counts only)</CardTitle>
          </CardHeader>
          <CardContent className="space-y-3">
            <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
              <div className="rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] p-3">
                <div className="text-[11px] uppercase tracking-wider text-[var(--text-muted)]">Users with memory ON</div>
                <div className="mt-1 font-mono text-[20px] font-semibold tabular-nums">{fmtNum(memStats.data.usersWithMemoryOn)}</div>
              </div>
              <div className="rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] p-3">
                <div className="text-[11px] uppercase tracking-wider text-[var(--text-muted)]">Needs confirmation (VAGUE)</div>
                <div className="mt-1 font-mono text-[20px] font-semibold tabular-nums">{fmtNum(memStats.data.vagueCount)}</div>
              </div>
              <div className="rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] p-3">
                <div className="text-[11px] uppercase tracking-wider text-[var(--text-muted)]">Skipped third-party</div>
                <div className="mt-1 font-mono text-[20px] font-semibold tabular-nums">{fmtNum(memStats.data.skippedOtherCount)}</div>
              </div>
              <div className="rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] p-3">
                <div className="text-[11px] uppercase tracking-wider text-[var(--text-muted)]">Skipped hypothetical</div>
                <div className="mt-1 font-mono text-[20px] font-semibold tabular-nums">{fmtNum(memStats.data.skippedHypotheticalCount)}</div>
              </div>
            </div>
            <div className="flex flex-wrap gap-1.5">
              {Object.entries(memStats.data.memoriesByType).map(([type, count]) => (
                <Badge key={type} tone={count > 0 ? "accent" : "neutral"} mono>
                  {type}: {count}
                </Badge>
              ))}
            </div>
          </CardContent>
        </Card>
      )}
    </div>
  );
}
