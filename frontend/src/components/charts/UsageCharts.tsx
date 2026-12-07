import {
  Bar,
  BarChart,
  CartesianGrid,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from "recharts";
import { useTheme } from "../../lib/theme";
import { fmtNum, fmtUsd } from "../../ui";

function ChartTooltip({
  active,
  payload,
  label,
  mode,
}: {
  active?: boolean;
  payload?: ReadonlyArray<{ value?: number; payload?: any }>;
  label?: string;
  mode: "spend" | "tokens";
}) {
  if (!active || !payload || payload.length === 0) return null;
  const row = payload[0]?.payload ?? {};
  return (
    <div className="rounded-[8px] border border-[var(--border)] bg-[var(--panel)] px-3 py-2 text-[12px] text-[var(--text)]">
      <div className="font-medium">{label}</div>
      <div className="mt-1 font-mono tabular-nums text-[var(--text-muted)] space-y-0.5">
        {mode === "spend" ? (
          <>
            <div>Spend: <span className="text-[var(--text)]">{fmtUsd(row.estimated_spend)}</span></div>
            <div>Tokens: <span className="text-[var(--text)]">{fmtNum(row.total_tokens)}</span></div>
            <div>Calls: <span className="text-[var(--text)]">{fmtNum(row.executions)}</span></div>
          </>
        ) : (
          <>
            <div>Tokens: <span className="text-[var(--text)]">{fmtNum(row.total_tokens)}</span></div>
            <div>Spend: <span className="text-[var(--text)]">{fmtUsd(row.estimated_spend)}</span></div>
            <div>Calls: <span className="text-[var(--text)]">{fmtNum(row.executions)}</span></div>
          </>
        )}
      </div>
    </div>
  );
}

export function SpendOverTimeChart({ data }: { data: any[] }) {
  const { theme } = useTheme();
  const accent = theme === "dark" ? "#3A9C83" : "#1F6F5C";
  const grid = theme === "dark" ? "#2E2C29" : "#E7E5E0";
  const axis = theme === "dark" ? "#A8A29E" : "#78716C";

  const chartData = data.map((d) => ({
    ...d,
    estimated_spend: Number(d.estimated_spend) || 0,
    total_tokens: Number(d.total_tokens) || 0,
    executions: Number(d.executions) || 0,
  }));

  if (chartData.length === 0) {
    return <div className="py-10 text-center text-[13px] text-[var(--text-muted)]">No spend data in this range.</div>;
  }

  return (
    <div className="h-56 w-full">
      <ResponsiveContainer width="100%" height="100%">
        <BarChart data={chartData} margin={{ top: 8, right: 12, left: 4, bottom: 4 }}>
          <CartesianGrid stroke={grid} strokeDasharray="3 3" vertical={false} />
          <XAxis dataKey="day" tick={{ fill: axis, fontSize: 11, fontFamily: "JetBrains Mono" }} tickLine={false} axisLine={{ stroke: grid }} />
          <YAxis
            tick={{ fill: axis, fontSize: 11, fontFamily: "JetBrains Mono" }}
            tickLine={false}
            axisLine={false}
            tickFormatter={(v) => `$${Number(v).toFixed(v < 0.1 && v > 0 ? 3 : 2)}`}
            width={60}
          />
          <Tooltip cursor={{ fill: grid, fillOpacity: 0.35 }} content={(props: any) => <ChartTooltip {...props} mode="spend" />} />
          <Bar dataKey="estimated_spend" fill={accent} radius={[4, 4, 0, 0]} maxBarSize={36} />
        </BarChart>
      </ResponsiveContainer>
    </div>
  );
}

export function TokensByModelChart({ data }: { data: any[] }) {
  const { theme } = useTheme();
  const barColor = theme === "dark" ? "#78716C" : "#57534E";
  const grid = theme === "dark" ? "#2E2C29" : "#E7E5E0";
  const axis = theme === "dark" ? "#A8A29E" : "#78716C";

  const chartData = data.map((d) => ({
    ...d,
    total_tokens: Number(d.total_tokens) || 0,
    estimated_spend: Number(d.estimated_spend) || 0,
    executions: Number(d.executions) || 0,
  }));

  if (chartData.length === 0) {
    return <div className="py-10 text-center text-[13px] text-[var(--text-muted)]">No model usage in this range.</div>;
  }

  return (
    <div className="h-56 w-full">
      <ResponsiveContainer width="100%" height="100%">
        <BarChart data={chartData} layout="vertical" margin={{ top: 4, right: 16, left: 8, bottom: 4 }}>
          <CartesianGrid stroke={grid} strokeDasharray="3 3" horizontal={false} />
          <XAxis
            type="number"
            tick={{ fill: axis, fontSize: 11, fontFamily: "JetBrains Mono" }}
            tickLine={false}
            axisLine={{ stroke: grid }}
            tickFormatter={(v) => Number(v).toLocaleString()}
          />
          <YAxis
            type="category"
            dataKey="model_identifier"
            tick={{ fill: axis, fontSize: 11, fontFamily: "JetBrains Mono" }}
            tickLine={false}
            axisLine={false}
            width={180}
            tickFormatter={(v) => {
              const s = String(v).replace(/^models\//, "");
              return s.length > 24 ? `${s.slice(0, 22)}..` : s;
            }}
          />
          <Tooltip cursor={{ fill: grid, fillOpacity: 0.35 }} content={(props: any) => <ChartTooltip {...props} mode="tokens" />} />
          <Bar dataKey="total_tokens" fill={barColor} radius={[0, 4, 4, 0]} maxBarSize={24} />
        </BarChart>
      </ResponsiveContainer>
    </div>
  );
}
