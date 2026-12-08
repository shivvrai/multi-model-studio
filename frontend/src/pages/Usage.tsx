import { lazy, Suspense, useState } from "react";
import { Link } from "react-router-dom";
import { get } from "../api";
import Budgets from "../components/Budgets";
import { Alert } from "../components/ui/alert";
import { ProviderBadge } from "../components/ui/badge";
import { Card, CardContent, CardHeader, CardTitle, SectionLabel } from "../components/ui/card";
import { Input, Label } from "../components/ui/input";
import { NativeSelect } from "../components/ui/select";
import { Skeleton, StatGridSkeleton, TableSkeleton } from "../components/ui/skeleton";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";
import { Badge, Empty, ErrorBox, fmtDate, fmtNum, fmtUsd, useLoad } from "../ui";

const LazySpendOverTimeChart = lazy(() =>
  import("../components/charts/UsageCharts").then((m) => ({ default: m.SpendOverTimeChart })),
);
const LazyTokensByModelChart = lazy(() =>
  import("../components/charts/UsageCharts").then((m) => ({ default: m.TokensByModelChart })),
);

function ProgressBars({ rows, value, label }: { rows: any[]; value: string; label: string }) {
  const max = Math.max(...rows.map((r) => Number(r[value]) || 0), 0);
  if (rows.length === 0) return <Empty>No data in this range.</Empty>;
  return (
    <div className="space-y-2 mb-4">
      {rows.map((r, i) => (
        <div key={i} className="grid grid-cols-[minmax(120px,180px)_1fr_90px] items-center gap-2.5 text-[12px]">
          <span className="truncate font-medium text-[var(--text)]" title={r[label]}>{r[label]}</span>
          <span className="block h-2.5 overflow-hidden rounded-[4px] bg-[var(--panel-subtle)]">
            <span
              className="block h-full rounded-[4px] bg-[var(--accent)]"
              style={{ width: max ? `${Math.max(2, (Number(r[value]) / max) * 100)}%` : "0%" }}
            />
          </span>
          <span className="text-right font-mono tabular-nums text-[var(--text)]">
            {value.includes("spend") ? fmtUsd(r[value]) : fmtNum(r[value])}
          </span>
        </div>
      ))}
    </div>
  );
}

export default function Usage() {
  const today = new Date().toISOString().slice(0, 10);
  const monthAgo = new Date(Date.now() - 30 * 864e5).toISOString().slice(0, 10);
  const [from, setFrom] = useState(monthAgo);
  const [to, setTo] = useState(today);
  const [basis, setBasis] = useState("ALL");
  const d = useLoad(() => get<any>("/api/analytics/usage", { from, to, basis }), [from, to, basis]);

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-[24px] font-semibold m-0">Usage &amp; Spend</h1>
        <p className="mt-1 text-[13px] text-[var(--text-muted)]">
          Auditable token usage and estimated spend snapshots by model, prompt, and date.
        </p>
      </div>

      <Card>
        <CardContent className="flex flex-wrap items-end gap-3">
          <div className="w-40">
            <Label htmlFor="usage-from">From</Label>
            <Input id="usage-from" type="date" value={from} onChange={(e) => setFrom(e.target.value)} />
          </div>
          <div className="w-40">
            <Label htmlFor="usage-to">To</Label>
            <Input id="usage-to" type="date" value={to} onChange={(e) => setTo(e.target.value)} />
          </div>
          <div className="w-64">
            <Label htmlFor="usage-basis">Cost / usage basis</Label>
            <NativeSelect id="usage-basis" value={basis} onChange={(e) => setBasis(e.target.value)}>
              <option value="ALL">All calls</option>
              <option value="LIVE">Live calls only (exclude demo)</option>
              <option value="PROVIDER_USAGE">Provider-reported usage</option>
              <option value="ESTIMATED_USAGE">Estimated usage</option>
              <option value="DEMO">Demo only</option>
            </NativeSelect>
          </div>
        </CardContent>
      </Card>

      <ErrorBox error={d.error} />

      <Budgets />

      {d.loading && !d.data && (
        <div className="space-y-4">
          <StatGridSkeleton count={5} />
          <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
            <Card><CardContent><Skeleton className="h-56 w-full" /></CardContent></Card>
            <Card><CardContent><Skeleton className="h-56 w-full" /></CardContent></Card>
          </div>
          <Card><CardContent><TableSkeleton rows={6} cols={8} /></CardContent></Card>
        </div>
      )}

      {d.data && (
        <>
          <Alert tone="info">{d.data.disclaimer}</Alert>

          <div className="grid grid-cols-2 gap-3 lg:grid-cols-5">
            <Card className="p-4">
              <SectionLabel>Model executions</SectionLabel>
              <div className="mt-1.5 font-mono text-[22px] font-semibold tabular-nums">{fmtNum(d.data.totals.executions)}</div>
              <div className="mt-1 font-mono text-[11px] tabular-nums text-[var(--text-muted)]">
                {fmtNum(d.data.totals.playground_runs)} play · {fmtNum(d.data.totals.chat_turns)} chat · {fmtNum(d.data.totals.finance_ask_calls ?? 0)} ask · {fmtNum(d.data.totals.memory_extraction_calls ?? 0)} mem · {fmtNum(d.data.totals.eval_runs)} eval · {fmtNum(d.data.failedRuns)} failed
              </div>
            </Card>
            <Card className="p-4">
              <SectionLabel>Input tokens</SectionLabel>
              <div className="mt-1.5 font-mono text-[22px] font-semibold tabular-nums">{fmtNum(d.data.totals.input_tokens)}</div>
            </Card>
            <Card className="p-4">
              <SectionLabel>Output tokens</SectionLabel>
              <div className="mt-1.5 font-mono text-[22px] font-semibold tabular-nums">{fmtNum(d.data.totals.output_tokens)}</div>
            </Card>
            <Card className="p-4">
              <SectionLabel>Total tokens</SectionLabel>
              <div className="mt-1.5 font-mono text-[22px] font-semibold tabular-nums">{fmtNum(d.data.totals.total_tokens)}</div>
            </Card>
            <Card className="p-4">
              {/* headline is real (live) spend only; simulated DEMO calls were never billed, so they are shown apart */}
              <SectionLabel>Estimated spend (live)</SectionLabel>
              <div className="mt-1.5 font-mono text-[22px] font-semibold tabular-nums">
                {fmtUsd(Number(d.data.totals.spend_from_provider_usage) + Number(d.data.totals.spend_from_estimated_usage))}
              </div>
              <div className="mt-1 font-mono text-[11px] tabular-nums text-[var(--text-muted)]">
                {fmtUsd(d.data.totals.spend_from_provider_usage)} provider · {fmtUsd(d.data.totals.spend_from_estimated_usage)} est
                {Number(d.data.totals.demo_spend) > 0 && <> · +{fmtUsd(d.data.totals.demo_spend)} demo (not billed)</>}
              </div>
            </Card>
          </div>

          <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
            <Card>
              <CardHeader className="border-b border-[var(--border)] pb-3">
                <CardTitle>Spend over time (UTC)</CardTitle>
              </CardHeader>
              <CardContent>
                <Suspense fallback={<Skeleton className="h-56 w-full" />}>
                  <LazySpendOverTimeChart data={d.data.daily} />
                </Suspense>
              </CardContent>
            </Card>

            <Card>
              <CardHeader className="border-b border-[var(--border)] pb-3">
                <CardTitle>Tokens by model</CardTitle>
              </CardHeader>
              <CardContent>
                <Suspense fallback={<Skeleton className="h-56 w-full" />}>
                  <LazyTokensByModelChart data={d.data.byModel} />
                </Suspense>
              </CardContent>
            </Card>
          </div>

          <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
            <Card>
              <CardHeader className="border-b border-[var(--border)] pb-3">
                <CardTitle>Spend by model</CardTitle>
              </CardHeader>
              <CardContent>
                <ProgressBars rows={d.data.byModel} value="estimated_spend" label="model_identifier" />
                {d.data.byModel.length > 0 && (
                  <Table>
                    <TableHeader>
                      <TableRow>
                        <TableHead>Model</TableHead>
                        <TableHead className="text-right">Calls</TableHead>
                        <TableHead className="text-right">In</TableHead>
                        <TableHead className="text-right">Out</TableHead>
                        <TableHead className="text-right">Spend</TableHead>
                      </TableRow>
                    </TableHeader>
                    <TableBody>
                      {d.data.byModel.map((r: any) => (
                        <TableRow key={r.model_id}>
                          <TableCell>
                            <div className="flex items-center gap-1.5">
                              <ProviderBadge providerCode={r.provider_code} modelIdentifier={r.model_identifier} />
                              <span className="font-mono text-[12px]">{r.model_identifier}</span>
                            </div>
                          </TableCell>
                          <TableCell className="text-right font-mono tabular-nums">{fmtNum(r.executions)}</TableCell>
                          <TableCell className="text-right font-mono tabular-nums">{fmtNum(r.input_tokens)}</TableCell>
                          <TableCell className="text-right font-mono tabular-nums">{fmtNum(r.output_tokens)}</TableCell>
                          <TableCell className="text-right font-mono tabular-nums">{fmtUsd(r.estimated_spend)}</TableCell>
                        </TableRow>
                      ))}
                    </TableBody>
                  </Table>
                )}
              </CardContent>
            </Card>

            <Card>
              <CardHeader className="border-b border-[var(--border)] pb-3">
                <CardTitle>Spend by prompt</CardTitle>
              </CardHeader>
              <CardContent>
                <ProgressBars rows={d.data.byPrompt} value="estimated_spend" label="prompt_name" />
                {d.data.byPrompt.length > 0 && (
                  <Table>
                    <TableHeader>
                      <TableRow>
                        <TableHead>Prompt</TableHead>
                        <TableHead className="text-right">Calls</TableHead>
                        <TableHead className="text-right">Tokens</TableHead>
                        <TableHead className="text-right">Spend</TableHead>
                      </TableRow>
                    </TableHeader>
                    <TableBody>
                      {d.data.byPrompt.map((r: any, i: number) => (
                        <TableRow key={i}>
                          <TableCell className="font-medium">{r.prompt_name}</TableCell>
                          <TableCell className="text-right font-mono tabular-nums">{fmtNum(r.executions)}</TableCell>
                          <TableCell className="text-right font-mono tabular-nums">{fmtNum(r.total_tokens)}</TableCell>
                          <TableCell className="text-right font-mono tabular-nums">{fmtUsd(r.estimated_spend)}</TableCell>
                        </TableRow>
                      ))}
                    </TableBody>
                  </Table>
                )}
              </CardContent>
            </Card>
          </div>

          <Card>
            <CardHeader className="border-b border-[var(--border)] pb-3">
              <CardTitle>Recent calls</CardTitle>
            </CardHeader>
            <CardContent className="p-0">
              {d.data.recent.length === 0 ? (
                <div className="p-6"><Empty>No recent calls in this range.</Empty></div>
              ) : (
                <Table>
                  <TableHeader>
                    <TableRow>
                      <TableHead>When</TableHead>
                      <TableHead>Kind</TableHead>
                      <TableHead>Model</TableHead>
                      <TableHead>Prompt</TableHead>
                      <TableHead>User</TableHead>
                      <TableHead className="text-right">In</TableHead>
                      <TableHead className="text-right">Out</TableHead>
                      <TableHead>Usage</TableHead>
                      <TableHead className="text-right">Est. cost</TableHead>
                      <TableHead>Pricing</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    {d.data.recent.map((r: any) => (
                      <TableRow key={r.usage_id}>
                        <TableCell className="font-mono text-[11.5px] tabular-nums text-[var(--text-muted)] whitespace-nowrap">
                          {fmtDate(r.created_at)}
                        </TableCell>
                        <TableCell className="text-[12.5px]">
                          {r.kind === "PLAYGROUND" ? (
                            <Link to={`/history/${r.experiment_id}`} className="text-[var(--accent)] hover:underline">playground</Link>
                          ) : r.kind === "EVAL" ? (
                            <Link to={`/evals/runs/${r.eval_run_id}`} className="text-[var(--accent)] hover:underline">eval</Link>
                          ) : r.kind === "JUDGE" ? (
                            r.eval_run_id ? (
                              <Link to={`/evals/runs/${r.eval_run_id}`} className="text-[var(--accent)] hover:underline">eval judge</Link>
                            ) : r.compare_session_id ? (
                              <Link to={`/compare/${r.compare_session_id}`} className="text-[var(--accent)] hover:underline">compare judge</Link>
                            ) : (
                              <span>judge</span>
                            )
                          ) : r.kind === "COMPARE_CHAT" ? (
                            r.compare_session_id ? (
                              <Link to={`/compare/${r.compare_session_id}`} className="text-[var(--accent)] hover:underline">compare</Link>
                            ) : (
                              <span>compare</span>
                            )
                          ) : r.kind === "MEMORY_EXTRACTION" ? (
                            <span>memory extraction</span>
                          ) : r.kind === "ASK_CHAT" ? (
                            <Link to="/ask" className="text-[var(--accent)] hover:underline">ask chat</Link>
                          ) : (
                            r.thread_id ? (
                              <Link to={`/context/${r.thread_id}`} className="text-[var(--accent)] hover:underline">chat</Link>
                            ) : (
                              <span>chat</span>
                            )
                          )}
                        </TableCell>
                        <TableCell className="font-mono text-[12px]">{r.model_identifier}</TableCell>
                        <TableCell className="text-[12.5px]">{r.prompt_name ?? "–"}</TableCell>
                        <TableCell className="text-[12.5px] text-[var(--text-muted)]">{r.user_name}</TableCell>
                        <TableCell className="text-right font-mono text-[12px] tabular-nums">{fmtNum(r.input_tokens)}</TableCell>
                        <TableCell className="text-right font-mono text-[12px] tabular-nums">{fmtNum(r.output_tokens)}</TableCell>
                        <TableCell><Badge value={r.usage_source} /></TableCell>
                        <TableCell className="text-right font-mono text-[12px] tabular-nums">{fmtUsd(r.total_cost)}</TableCell>
                        <TableCell className="font-mono text-[12px] tabular-nums text-[var(--text-muted)]">v{r.pricing_version}</TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              )}
            </CardContent>
          </Card>
        </>
      )}
    </div>
  );
}
