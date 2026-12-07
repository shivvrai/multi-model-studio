import * as React from "react";
import { cn } from "../../lib/utils";

export const Input = React.forwardRef<HTMLInputElement, React.InputHTMLAttributes<HTMLInputElement> & { mono?: boolean }>(
  ({ className, mono, ...props }, ref) => (
    <input
      ref={ref}
      className={cn(
        "flex h-8 w-full rounded-[8px] border border-[var(--border)] bg-[var(--panel)] px-2.5 py-1.5 text-[13px] text-[var(--text)] placeholder:text-[var(--text-muted)]/70 transition-colors focus:border-[var(--accent)] focus:outline-none disabled:cursor-not-allowed disabled:bg-[var(--panel-subtle)] disabled:text-[var(--text-muted)]",
        mono && "font-mono text-[12.5px] tabular-nums",
        className,
      )}
      {...props}
    />
  ),
);
Input.displayName = "Input";

export const Textarea = React.forwardRef<
  HTMLTextAreaElement,
  React.TextareaHTMLAttributes<HTMLTextAreaElement> & { mono?: boolean }
>(({ className, mono, ...props }, ref) => (
  <textarea
    ref={ref}
    className={cn(
      "flex w-full rounded-[8px] border border-[var(--border)] bg-[var(--panel)] px-2.5 py-2 text-[13px] text-[var(--text)] placeholder:text-[var(--text-muted)]/70 transition-colors focus:border-[var(--accent)] focus:outline-none disabled:cursor-not-allowed disabled:bg-[var(--panel-subtle)] disabled:text-[var(--text-muted)] resize-y",
      mono && "font-mono text-[12.5px]",
      className,
    )}
    {...props}
  />
));
Textarea.displayName = "Textarea";

export const Label = React.forwardRef<HTMLLabelElement, React.LabelHTMLAttributes<HTMLLabelElement>>(
  ({ className, ...props }, ref) => (
    <label
      ref={ref}
      className={cn("block text-[12px] font-medium text-[var(--text-muted)] mb-1", className)}
      {...props}
    />
  ),
);
Label.displayName = "Label";
