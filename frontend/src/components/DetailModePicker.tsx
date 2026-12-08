import { cn } from "../lib/utils";
import type { ResponseDetail } from "../types";
import { Label } from "./ui/input";
import { Tooltip, TooltipContent, TooltipTrigger } from "./ui/tooltip";

interface ModeOption {
  value: ResponseDetail;
  label: string;
  tooltip: string;
  jsonTooltip: string;
}

const OPTIONS: ModeOption[] = [
  {
    value: "LOW",
    label: "Brief",
    tooltip: "Target ~120 words; max 600 output tokens (safety net)",
    jsonTooltip: "Keep string values concise; full token window for valid JSON",
  },
  {
    value: "MEDIUM",
    label: "Balanced",
    tooltip: "Default detail; max 1,500 output tokens (safety net)",
    jsonTooltip: "Standard detail; full token window for valid JSON",
  },
  {
    value: "HIGH",
    label: "Detailed",
    tooltip: "Thorough, step-by-step answer; up to model/workspace max output tokens",
    jsonTooltip: "Full detail; full token window for valid JSON",
  },
];

export default function DetailModePicker({
  value,
  onChange,
  format = "TEXT",
  disabled,
}: {
  value: ResponseDetail;
  onChange: (next: ResponseDetail) => void;
  format?: "TEXT" | "JSON";
  disabled?: boolean;
}) {
  return (
    <div className="space-y-1.5">
      <div className="flex items-center justify-between gap-2">
        <Label className="mb-0">Answer detail</Label>
        <span className="text-[11px] text-[var(--text-muted)]">
          {format === "JSON"
            ? "JSON keeps full token limit"
            : value === "LOW"
              ? "Max 600 tok"
              : value === "MEDIUM"
                ? "Max 1,500 tok"
                : "Up to model max"}
        </span>
      </div>
      <div
        role="radiogroup"
        aria-label="Answer detail"
        className="grid grid-cols-3 rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] p-1 gap-1"
      >
        {OPTIONS.map((opt) => {
          const active = value === opt.value;
          const tip = format === "JSON" ? opt.jsonTooltip : opt.tooltip;
          return (
            <Tooltip key={opt.value}>
              <TooltipTrigger asChild>
                <button
                  type="button"
                  role="radio"
                  aria-checked={active}
                  disabled={disabled}
                  title={tip}
                  onClick={() => onChange(opt.value)}
                  className={cn(
                    "rounded-[6px] px-2.5 py-1.5 text-[12.5px] font-medium transition-colors border-0 cursor-pointer",
                    active
                      ? "bg-[var(--panel)] text-[var(--text)] shadow-xs ring-1 ring-[var(--border)]"
                      : "bg-transparent text-[var(--text-muted)] hover:text-[var(--text)]",
                    disabled && "opacity-50 cursor-not-allowed",
                  )}
                >
                  {opt.label}
                </button>
              </TooltipTrigger>
              <TooltipContent side="top">{tip}</TooltipContent>
            </Tooltip>
          );
        })}
      </div>
    </div>
  );
}
