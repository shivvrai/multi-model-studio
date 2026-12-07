import { lazy, Suspense, useState } from "react";
import { Check, ChevronDown, ChevronRight, Copy } from "lucide-react";
import { cn } from "../../lib/utils";
import { Skeleton } from "./skeleton";

const LazyPrismCode = lazy(() => import("./PrismCode"));

export function CodeViewer({
  code,
  language = "json",
  title,
  collapsible = false,
  defaultOpen = true,
  maxHeightClass = "max-h-80",
  className,
}: {
  code: string;
  language?: string;
  title?: string;
  collapsible?: boolean;
  defaultOpen?: boolean;
  maxHeightClass?: string;
  className?: string;
}) {
  const [open, setOpen] = useState(defaultOpen);
  const [copied, setCopied] = useState(false);

  const formatted = (() => {
    if (language === "json") {
      try {
        return JSON.stringify(JSON.parse(code), null, 2);
      } catch {
        return code;
      }
    }
    return code;
  })();

  const copy = async () => {
    await navigator.clipboard.writeText(formatted);
    setCopied(true);
    setTimeout(() => setCopied(false), 1200);
  };

  return (
    <div className={cn("overflow-hidden rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)]", className)}>
      {(title || collapsible || code.length > 0) && (
        <div className="flex items-center justify-between gap-2 border-b border-[var(--border)] bg-[var(--panel)] px-3 py-1.5">
          {collapsible ? (
            <button
              type="button"
              onClick={() => setOpen((v) => !v)}
              className="flex items-center gap-1.5 text-[12px] font-medium text-[var(--text)] hover:text-[var(--accent)] cursor-pointer bg-transparent border-0 p-0"
            >
              {open ? <ChevronDown className="h-3.5 w-3.5 text-[var(--text-muted)]" /> : <ChevronRight className="h-3.5 w-3.5 text-[var(--text-muted)]" />}
              <span>{title ?? language.toUpperCase()}</span>
            </button>
          ) : (
            <span className="text-[11px] font-semibold uppercase tracking-[0.05em] text-[var(--text-muted)]">
              {title ?? language}
            </span>
          )}
          <div className="flex items-center gap-2">
            <span className="font-mono text-[10.5px] uppercase text-[var(--text-muted)]">{language}</span>
            <button
              type="button"
              onClick={() => void copy()}
              title="Copy code"
              className="inline-flex items-center gap-1 rounded-[6px] border border-[var(--border)] bg-[var(--panel)] px-1.5 py-0.5 text-[11px] text-[var(--text-muted)] hover:text-[var(--text)] cursor-pointer"
            >
              {copied ? <Check className="h-3 w-3 text-[var(--success)]" /> : <Copy className="h-3 w-3" />}
              <span>{copied ? "Copied" : "Copy"}</span>
            </button>
          </div>
        </div>
      )}
      {open && (
        <div className={cn("overflow-y-auto", maxHeightClass)}>
          <Suspense
            fallback={
              <div className="p-3 space-y-1.5">
                <Skeleton className="h-3 w-3/4" />
                <Skeleton className="h-3 w-1/2" />
              </div>
            }
          >
            <LazyPrismCode code={formatted} language={language} />
          </Suspense>
        </div>
      )}
    </div>
  );
}
