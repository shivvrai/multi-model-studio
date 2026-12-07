import type { ReactNode } from "react";
import { AlertCircle, AlertTriangle, CheckCircle2, Info } from "lucide-react";
import { cn } from "../../lib/utils";

export type AlertTone = "info" | "warn" | "error" | "success";

const STYLES: Record<AlertTone, string> = {
  info: "bg-[var(--accent-soft)] text-[var(--accent)] border-[var(--accent-border)]",
  warn: "bg-[var(--warning-soft)] text-[var(--warning)] border-[var(--warning-border)]",
  error: "bg-[var(--error-soft)] text-[var(--error)] border-[var(--error-border)]",
  success: "bg-[var(--success-soft)] text-[var(--success)] border-[var(--success-border)]",
};

const ICONS: Record<AlertTone, typeof Info> = {
  info: Info,
  warn: AlertTriangle,
  error: AlertCircle,
  success: CheckCircle2,
};

export function Alert({
  tone = "info",
  children,
  className,
  role,
}: {
  tone?: AlertTone;
  children: ReactNode;
  className?: string;
  role?: string;
}) {
  const Icon = ICONS[tone];
  return (
    <div
      role={role}
      className={cn("flex items-start gap-2.5 rounded-[8px] border px-3 py-2.5 text-[13px]", STYLES[tone], className)}
    >
      <Icon className="mt-0.5 h-4 w-4 shrink-0" />
      <div className="min-w-0 flex-1">{children}</div>
    </div>
  );
}
