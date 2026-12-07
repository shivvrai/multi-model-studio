import {
  Bar,
  BarChart,
  CartesianGrid,
  Legend,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from "recharts";
import { Card, CardContent, CardHeader, CardTitle, SectionLabel } from "../ui/card";
import { useTheme } from "../../lib/theme";
import type { CompareModelStats } from "../../types";
import { fmtNum } from "../../ui";

function VotesTooltip({ active, payload, label }: { active?: boolean; payload?: any[]; label?: string }) {
  if (!active || !payload || payload.length === 0) return null;
  const row = payload[0]?.payload as CompareModelStats | undefined;
  if (!row) return null;
  return (
    <div className="rounded-[8px] border border-[var(--border)] bg-[var(--panel)] px-3 py-2 text-[12px] text-[var(--text)]">
      <div className="font-medium">{label}</div>
      <div className="mt-1 space-y-0.5 font-mono tabular-nums text-[var(--text-muted)]">
        <div>
          Best picks: <span className="text-[var(--text)]">{row.userBestPicks}</span>
        </div>
        <div>
          Judge wins: <span className="text-[var(--text)]">{row.judgeWins}</span>
        </div>
        <div>
          Thumbs up: <span className="text-[var(--text)]">{row.thumbsUp}</span>
        </div>
      </div>
    </div>
  );
}

function LatencyTooltip({ active, payload, label }: { active?: boolean; payload?: any[]; label?: string }) {
  if (!active || !payload || payload.length === 0) return null;
  const row = payload[0]?.payload as CompareModelStats | undefined;
  if (!row) return null;
  return (
    <div className="rounded-[8px] border border-[var(--border)] bg-[var(--panel)] px-3 py-2 text-[12px] text-[var(--text)]">
      <div className="font-medium">{label}</div>
      <div className="mt-1 space-y-0.5 font-mono tabular-nums text-[var(--text-muted)]">
        <div>
          Avg latency:{" "}
          <span className="text-[var(--text)]">
            {row.avgLatencyMs !== null ? `${fmtNum(Math.round(row.avgLatencyMs))} ms` : "—"}
          </span>
        </div>
        <div>
          Avg judge:{" "}
          <span className="text-[var(--text)]">
            {row.avgJudgeScore !== null ? `${row.avgJudgeScore.toFixed(2)} / 5` : "—"}
          </span>
        </div>
      </div>
    </div>
  );
}

export default function CompareCharts({ models }: { models: CompareModelStats[] }) {
  const { theme } = useTheme();
  const accent = theme === "dark" ? "#3A9C83" : "#1F6F5C";
  const steel = theme === "dark" ? "#6EA4D6" : "#2E5D88";
  const warn = theme === "dark" ? "#D69E2E" : "#B7791F";
  const slate = theme === "dark" ? "#94A3B8" : "#475569";
  const grid = theme === "dark" ? "#2E2C29" : "#E7E5E0";
  const axis = theme === "dark" ? "#A8A29E" : "#78716C";

  if (models.length === 0) return null;

  const data = models.map((m) => ({
    ...m,
    shortName: m.displayName.length > 18 ? `${m.displayName.slice(0, 16)}..` : m.displayName,
    avgLatencyRounded: m.avgLatencyMs !== null ? Math.round(m.avgLatencyMs) : 0,
  }));

  return (
    <div className="grid gap-4 lg:grid-cols-2">
      <Card>
        <CardHeader className="pb-2">
          <SectionLabel>Evaluation</SectionLabel>
          <CardTitle>Wins &amp; preferences</CardTitle>
        </CardHeader>
        <CardContent>
          <div className="h-56 w-full">
            <ResponsiveContainer width="100%" height="100%">
              <BarChart data={data} margin={{ top: 8, right: 10, left: 0, bottom: 4 }}>
                <CartesianGrid stroke={grid} strokeDasharray="3 3" vertical={false} />
                <XAxis
                  dataKey="shortName"
                  tick={{ fill: axis, fontSize: 11 }}
                  tickLine={false}
                  axisLine={{ stroke: grid }}
                />
                <YAxis
                  allowDecimals={false}
                  tick={{ fill: axis, fontSize: 11, fontFamily: "JetBrains Mono" }}
                  tickLine={false}
                  axisLine={false}
                  width={36}
                />
                <Tooltip
                  cursor={{ fill: grid, fillOpacity: 0.35 }}
                  content={(props: any) => <VotesTooltip {...props} />}
                />
                <Legend wrapperStyle={{ fontSize: 11, color: axis }} />
                <Bar dataKey="userBestPicks" name="Best picks" fill={accent} radius={[4, 4, 0, 0]} maxBarSize={24} />
                <Bar dataKey="judgeWins" name="Judge wins" fill={steel} radius={[4, 4, 0, 0]} maxBarSize={24} />
                <Bar dataKey="thumbsUp" name="Thumbs up" fill={warn} radius={[4, 4, 0, 0]} maxBarSize={24} />
              </BarChart>
            </ResponsiveContainer>
          </div>
        </CardContent>
      </Card>

      <Card>
        <CardHeader className="pb-2">
          <SectionLabel>Performance</SectionLabel>
          <CardTitle>Average latency (ms)</CardTitle>
        </CardHeader>
        <CardContent>
          <div className="h-56 w-full">
            <ResponsiveContainer width="100%" height="100%">
              <BarChart data={data} margin={{ top: 8, right: 10, left: 0, bottom: 4 }}>
                <CartesianGrid stroke={grid} strokeDasharray="3 3" vertical={false} />
                <XAxis
                  dataKey="shortName"
                  tick={{ fill: axis, fontSize: 11 }}
                  tickLine={false}
                  axisLine={{ stroke: grid }}
                />
                <YAxis
                  tick={{ fill: axis, fontSize: 11, fontFamily: "JetBrains Mono" }}
                  tickLine={false}
                  axisLine={false}
                  tickFormatter={(v) => `${fmtNum(Number(v))}`}
                  width={54}
                />
                <Tooltip
                  cursor={{ fill: grid, fillOpacity: 0.35 }}
                  content={(props: any) => <LatencyTooltip {...props} />}
                />
                <Bar
                  dataKey="avgLatencyRounded"
                  name="Avg latency (ms)"
                  fill={slate}
                  radius={[4, 4, 0, 0]}
                  maxBarSize={36}
                />
              </BarChart>
            </ResponsiveContainer>
          </div>
        </CardContent>
      </Card>
    </div>
  );
}
