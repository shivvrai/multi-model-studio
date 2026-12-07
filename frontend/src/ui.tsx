import { useEffect, useState, type ReactNode } from "react";
import { Link } from "react-router-dom";
import { Check, ChevronLeft, ChevronRight, Copy, Loader2, X } from "lucide-react";
import { ApiError } from "./api";
import { useAuth } from "./auth";
import { Alert } from "./components/ui/alert";
import { Badge as UiBadge, type BadgeTone } from "./components/ui/badge";
import { Button } from "./components/ui/button";
import { roleLabel } from "./lib/utils";

export function fmtNum(n: number | null | undefined) {
  return n === null || n === undefined ? "–" : Number(n).toLocaleString();
}

/** Small amounts need more decimals; never rounds a non-zero spend to $0.00. */
export function fmtUsd(n: number | string | null | undefined) {
  if (n === null || n === undefined) return "–";
  const v = Number(n);
  if (v === 0) return "$0.00";
  if (v < 0.01) return "$" + v.toFixed(6);
  return "$" + v.toFixed(4);
}

export function fmtDate(s: string | null | undefined) {
  return s ? new Date(s).toLocaleString() : "–";
}

export function errorText(e: unknown): { message: string; details: string[] } {
  if (e instanceof ApiError) return { message: e.message, details: e.details };
  return { message: (e as Error)?.message ?? String(e), details: [] };
}

export function ErrorBox({ error, onClose }: { error: unknown; onClose?: () => void }) {
  const { me } = useAuth();
  if (!error) return null;
  const { message, details } = errorText(error);
  const isForbidden = error instanceof ApiError && (error.status === 403 || error.code === "FORBIDDEN");
  const hasAdminHint = /admin|team\s*&\s*roles/i.test(message);
  return (
    <Alert tone={isForbidden ? "warn" : "error"} role="alert" className="my-2">
      <div className="flex items-start justify-between gap-3">
        <div className="min-w-0 space-y-1">
          {isForbidden ? (
            <>
              <div className="flex flex-wrap items-center gap-2">
                <span className="font-semibold text-[var(--text)]">Permission required</span>
                {me && me.roles.length > 0 && (
                  <UiBadge tone="warning">
                    Your role{me.roles.length === 1 ? "" : "s"}: {me.roles.map(roleLabel).join(", ")}
                  </UiBadge>
                )}
              </div>
              <div className="text-[12.5px] leading-relaxed text-[var(--text)]">
                {message}
                {!hasAdminHint && " Ask an admin to grant permission in Team & Roles."}
              </div>
            </>
          ) : (
            <div className="font-medium">{message}</div>
          )}
          {details.length > 0 && (
            <ul className="mt-1.5 list-disc pl-4 text-[12px] space-y-0.5">
              {details.map((d, i) => <li key={i}>{d}</li>)}
            </ul>
          )}
        </div>
        {onClose && (
          <button
            type="button"
            onClick={onClose}
            aria-label="Dismiss error"
            className="inline-flex h-5 w-5 shrink-0 items-center justify-center rounded text-current hover:opacity-75 cursor-pointer bg-transparent border-0 p-0"
          >
            <X className="h-3.5 w-3.5" />
          </button>
        )}
      </div>
    </Alert>
  );
}

export function Spinner({ label }: { label?: string }) {
  return (
    <span className="inline-flex items-center gap-2 text-[13px] text-[var(--text-muted)]" aria-live="polite">
      <Loader2 className="h-3.5 w-3.5 animate-spin text-[var(--accent)]" />
      <span>{label ?? "Loading…"}</span>
    </span>
  );
}

export function Empty({ children }: { children: ReactNode }) {
  return (
    <div className="rounded-[8px] border border-dashed border-[var(--border)] bg-[var(--panel-subtle)]/50 px-6 py-8 text-center text-[13px] text-[var(--text-muted)]">
      {children}
    </div>
  );
}

const TONES: Record<string, BadgeTone> = {
  SUCCEEDED: "success", VALID: "success", APPROVED: "success", COMPLETE: "success", PROVIDER: "success", PROVIDER_USAGE: "success", LIVE: "success",
  FAILED: "error", TIMEOUT: "error", INVALID: "error", ARCHIVED: "muted",
  PENDING: "warning", RUNNING: "warning", DRAFT: "warning", ESTIMATED: "warning", ESTIMATED_USAGE: "warning", SKIPPED: "muted",
  DEMO: "accent", NOT_APPLICABLE: "muted",
  ok: "success", bad: "error", warn: "warning", muted: "muted", demo: "accent", neutral: "neutral",
};

export function Badge({ value, title, tone }: { value: string; title?: string; tone?: string }) {
  const mapped: BadgeTone = (tone ? TONES[tone] : undefined) ?? TONES[value] ?? "neutral";
  return <UiBadge tone={mapped} title={title}>{value.replace(/_/g, " ")}</UiBadge>;
}

export function CopyButton({ text, label = "Copy" }: { text: string; label?: string }) {
  const [done, setDone] = useState(false);
  return (
    <Button
      size="sm"
      variant="outline"
      onClick={async () => {
        await navigator.clipboard.writeText(text);
        setDone(true);
        setTimeout(() => setDone(false), 1200);
      }}
    >
      {done ? <Check className="h-3 w-3 text-[var(--success)]" /> : <Copy className="h-3 w-3" />}
      <span>{done ? "Copied" : label}</span>
    </Button>
  );
}

export function download(filename: string, text: string, type = "application/json") {
  const url = URL.createObjectURL(new Blob([text], { type }));
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  a.click();
  URL.revokeObjectURL(url);
}

export function Pager({ page, totalPages, onPage }: { page: number; totalPages: number; onPage: (p: number) => void }) {
  if (totalPages <= 1) return null;
  return (
    <div className="mt-3 flex items-center justify-center gap-2 text-[12.5px] text-[var(--text-muted)]">
      <Button size="sm" variant="outline" disabled={page === 0} onClick={() => onPage(page - 1)}>
        <ChevronLeft className="h-3.5 w-3.5" /> Prev
      </Button>
      <span className="font-mono tabular-nums px-2">Page {page + 1} of {totalPages}</span>
      <Button size="sm" variant="outline" disabled={page + 1 >= totalPages} onClick={() => onPage(page + 1)}>
        Next <ChevronRight className="h-3.5 w-3.5" />
      </Button>
    </div>
  );
}

/** Generic loader hook: runs fn when deps change, exposes data/error/loading and a reload(). */
export function useLoad<T>(fn: () => Promise<T>, deps: unknown[]) {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [loading, setLoading] = useState(true);
  const [tick, setTick] = useState(0);
  useEffect(() => {
    let live = true;
    setLoading(true);
    fn().then((d) => { if (live) { setData(d); setError(null); } })
      .catch((e) => { if (live) setError(e); })
      .finally(() => { if (live) setLoading(false); });
    return () => { live = false; };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [...deps, tick]);
  return { data, error, loading, reload: () => setTick((t) => t + 1), setData };
}

export function ModeBanner({ mode }: { mode: string | undefined }) {
  if (mode !== "DEMO") return null;
  return (
    <Alert tone="info" className="mb-4 text-[12px]">
      <span>
        <strong className="font-semibold">DEMO MODE</strong> · Responses are simulated and deterministic · No provider is called · Usage and spend are simulated.
      </span>
    </Alert>
  );
}

/** Shown wherever a model must be picked but the API keys offer none yet. */
export function NoModels({ admin }: { admin?: boolean }) {
  return (
    <Alert tone="warn" className="my-2">
      <div>
        <strong className="font-semibold">No models configured.</strong> Models come from configured API keys (e.g.{" "}
        <code>OPENAI_API_KEY</code> or <code>ANTHROPIC_API_KEY</code> in <code>.env</code>).{" "}
        {admin ? (
          <>Open <Link to="/models" className="underline text-[var(--accent)]">Model Registry</Link> and refresh from API keys.</>
        ) : (
          <>Ask an admin to configure provider credentials.</>
        )}
      </div>
    </Alert>
  );
}
