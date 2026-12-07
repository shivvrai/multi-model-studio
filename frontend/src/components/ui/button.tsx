import * as React from "react";
import { cva, type VariantProps } from "class-variance-authority";
import { cn } from "../../lib/utils";

const buttonVariants = cva(
  "inline-flex items-center justify-center gap-1.5 whitespace-nowrap rounded-[8px] text-[13px] font-medium transition-colors disabled:pointer-events-none disabled:opacity-50 cursor-pointer select-none",
  {
    variants: {
      variant: {
        default: "bg-[var(--accent)] text-[var(--accent-fg)] border border-[var(--accent)] hover:bg-[var(--accent-hover)] hover:border-[var(--accent-hover)]",
        secondary: "bg-[var(--panel)] text-[var(--text)] border border-[var(--border)] hover:bg-[var(--panel-subtle)] hover:border-[var(--border-strong)]",
        outline: "bg-transparent text-[var(--text)] border border-[var(--border)] hover:bg-[var(--panel-subtle)] hover:border-[var(--border-strong)]",
        ghost: "bg-transparent text-[var(--text-muted)] border border-transparent hover:bg-[var(--panel-subtle)] hover:text-[var(--text)]",
        destructive: "bg-[var(--error-soft)] text-[var(--error)] border border-[var(--error-border)] hover:opacity-90",
        link: "bg-transparent border-0 p-0 h-auto text-[var(--accent)] underline-offset-4 hover:underline",
      },
      size: {
        default: "h-8 px-3 py-1.5",
        sm: "h-7 px-2.5 text-[12px]",
        lg: "h-9 px-4 text-[13.5px]",
        icon: "h-7 w-7 p-0",
      },
    },
    defaultVariants: {
      variant: "secondary",
      size: "default",
    },
  },
);

export interface ButtonProps extends React.ButtonHTMLAttributes<HTMLButtonElement>, VariantProps<typeof buttonVariants> {}

export const Button = React.forwardRef<HTMLButtonElement, ButtonProps>(
  ({ className, variant, size, type = "button", ...props }, ref) => (
    <button ref={ref} type={type} className={cn(buttonVariants({ variant, size }), className)} {...props} />
  ),
);
Button.displayName = "Button";

export { buttonVariants };
