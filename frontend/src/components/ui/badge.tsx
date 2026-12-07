import * as React from "react";
import { cva, type VariantProps } from "class-variance-authority";
import { cn, providerKind, providerLabel } from "../../lib/utils";

const badgeVariants = cva(
  "inline-flex items-center gap-1 rounded-[6px] border px-2 py-0.5 text-[11px] font-medium leading-4 whitespace-nowrap",
  {
    variants: {
      tone: {
        neutral: "bg-[var(--panel-subtle)] text-[var(--text)] border-[var(--border)]",
        muted: "bg-[var(--panel-subtle)] text-[var(--text-muted)] border-[var(--border)]",
        accent: "bg-[var(--accent-soft)] text-[var(--accent)] border-[var(--accent-border)]",
        success: "bg-[var(--success-soft)] text-[var(--success)] border-[var(--success-border)]",
        warning: "bg-[var(--warning-soft)] text-[var(--warning)] border-[var(--warning-border)]",
        error: "bg-[var(--error-soft)] text-[var(--error)] border-[var(--error-border)]",
      },
    },
    defaultVariants: {
      tone: "neutral",
    },
  },
);

export type BadgeTone = NonNullable<VariantProps<typeof badgeVariants>["tone"]>;

export interface BadgeProps extends React.HTMLAttributes<HTMLSpanElement>, VariantProps<typeof badgeVariants> {
  mono?: boolean;
}

export function Badge({ className, tone, mono, ...props }: BadgeProps) {
  return <span className={cn(badgeVariants({ tone }), mono && "font-mono tabular-nums", className)} {...props} />;
}

export function ProviderBadge({
  providerCode,
  modelIdentifier,
  displayName,
  className,
}: {
  providerCode: string;
  modelIdentifier?: string;
  displayName?: string;
  className?: string;
}) {
  const kind = providerKind(providerCode, modelIdentifier, displayName);
  const styles: Record<typeof kind, React.CSSProperties> = {
    openai: { backgroundColor: "var(--prov-openai-bg)", color: "var(--prov-openai-text)", borderColor: "var(--prov-openai-border)" },
    anthropic: { backgroundColor: "var(--prov-anthropic-bg)", color: "var(--prov-anthropic-text)", borderColor: "var(--prov-anthropic-border)" },
    gemini: { backgroundColor: "var(--prov-gemini-bg)", color: "var(--prov-gemini-text)", borderColor: "var(--prov-gemini-border)" },
    other: { backgroundColor: "var(--panel-subtle)", color: "var(--text-muted)", borderColor: "var(--border)" },
  };
  return (
    <span
      style={styles[kind]}
      className={cn(
        "inline-flex items-center rounded-[6px] border px-1.5 py-0.5 text-[11px] font-medium leading-4 whitespace-nowrap",
        className,
      )}
    >
      {providerLabel(providerCode)}
    </span>
  );
}
