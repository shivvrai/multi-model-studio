import { useMemo, useState } from "react";
import { Check, ChevronDown, ChevronRight, Copy, Download, Maximize2, Minimize2 } from "lucide-react";
import { download } from "../ui";
import { Alert } from "./ui/alert";
import { Button } from "./ui/button";
import { Tabs, TabsList, TabsTrigger } from "./ui/tabs";
import Markdown from "./Markdown";

export type AnswerViewMode = "text" | "json";

const STORAGE_PREFIX = "promptlab.answerView.";

function readSessionChoice(key: string): AnswerViewMode | null {
  try {
    const v = sessionStorage.getItem(STORAGE_PREFIX + key);
    return v === "text" || v === "json" ? v : null;
  } catch {
    return null;
  }
}

function saveSessionChoice(key: string, mode: AnswerViewMode) {
  try {
    sessionStorage.setItem(STORAGE_PREFIX + key, mode);
  } catch {
    // ignore storage errors in restricted contexts
  }
}

type ParsedJsonResult =
  | { ok: true; value: unknown; pretty: string; fromFence: boolean }
  | { ok: false; error: string };

function tryParseJson(raw: string): ParsedJsonResult {
  const trimmed = raw.trim();
  if (!trimmed) {
    return { ok: false, error: "Response is empty" };
  }
  try {
    const value = JSON.parse(trimmed);
    return { ok: true, value, pretty: JSON.stringify(value, null, 2), fromFence: false };
  } catch (directErr) {
    const fence = trimmed.match(/^```(?:json)?\s*\n([\s\S]*?)\n?```$/i);
    if (fence) {
      try {
        const value = JSON.parse(fence[1].trim());
        return { ok: true, value, pretty: JSON.stringify(value, null, 2), fromFence: true };
      } catch (fenceErr) {
        return { ok: false, error: (fenceErr as Error).message };
      }
    }
    return { ok: false, error: (directErr as Error).message };
  }
}

function JsonNodeView({
  name,
  value,
  depth,
  defaultExpandDepth,
  resetEpoch,
  isLast,
}: {
  name?: string;
  value: unknown;
  depth: number;
  defaultExpandDepth: number;
  resetEpoch: number;
  isLast: boolean;
}) {
  const isArray = Array.isArray(value);
  const isObject = value !== null && typeof value === "object" && !isArray;
  const isExpandable = isArray || isObject;

  const entries = useMemo(() => {
    if (isArray) return (value as unknown[]).map((v, i) => [String(i), v] as const);
    if (isObject) return Object.entries(value as Record<string, unknown>);
    return [];
  }, [value, isArray, isObject]);

  const [openState, setOpenState] = useState<{ epoch: number; open: boolean }>(() => ({
    epoch: resetEpoch,
    open: depth < defaultExpandDepth,
  }));

  const isOpen = openState.epoch === resetEpoch ? openState.open : depth < defaultExpandDepth;
  const toggle = () => setOpenState({ epoch: resetEpoch, open: !isOpen });

  const comma = isLast ? "" : ",";

  const keyLabel = name !== undefined ? (
    <>
      <span className="text-sky-700 dark:text-sky-300">{JSON.stringify(name)}</span>
      <span className="text-[var(--text-muted)]">: </span>
    </>
  ) : null;

  if (!isExpandable) {
    let rendered: React.ReactNode;
    if (value === null) {
      rendered = <span className="italic text-[var(--text-muted)]">null</span>;
    } else if (typeof value === "string") {
      rendered = <span className="text-emerald-700 dark:text-emerald-300 break-all">{JSON.stringify(value)}</span>;
    } else if (typeof value === "number") {
      rendered = <span className="text-amber-700 dark:text-amber-300">{String(value)}</span>;
    } else if (typeof value === "boolean") {
      rendered = <span className="text-violet-700 dark:text-violet-300">{String(value)}</span>;
    } else {
      rendered = <span>{String(value)}</span>;
    }
    return (
      <div className="leading-[1.55]" style={{ paddingLeft: depth > 0 ? 16 : 0 }}>
        {keyLabel}
        {rendered}
        <span className="text-[var(--text-muted)]">{comma}</span>
      </div>
    );
  }

  const openBracket = isArray ? "[" : "{";
  const closeBracket = isArray ? "]" : "}";

  if (entries.length === 0) {
    return (
      <div className="leading-[1.55]" style={{ paddingLeft: depth > 0 ? 16 : 0 }}>
        {keyLabel}
        <span className="text-[var(--text-muted)]">
          {openBracket}
          {closeBracket}
          {comma}
        </span>
      </div>
    );
  }

  return (
    <div className="leading-[1.55]" style={{ paddingLeft: depth > 0 ? 16 : 0 }}>
      <div className="inline-flex items-baseline gap-1">
        <button
          type="button"
          onClick={toggle}
          aria-expanded={isOpen}
          aria-label={isOpen ? "Collapse node" : "Expand node"}
          className="inline-flex h-4 w-4 -ml-4 items-center justify-center rounded text-[var(--text-muted)] hover:bg-[var(--panel)] hover:text-[var(--text)] cursor-pointer bg-transparent border-0 p-0 align-middle"
        >
          {isOpen ? <ChevronDown className="h-3 w-3" /> : <ChevronRight className="h-3 w-3" />}
        </button>
        <span>
          {keyLabel}
          <span className="text-[var(--text-muted)]">{openBracket}</span>
          {!isOpen && (
            <button
              type="button"
              onClick={toggle}
              className="mx-1 rounded px-1 text-[11px] text-[var(--text-muted)] hover:bg-[var(--panel)] hover:text-[var(--text)] cursor-pointer bg-transparent border border-[var(--border)]"
            >
              {isArray ? `${entries.length} item${entries.length === 1 ? "" : "s"}` : `${entries.length} key${entries.length === 1 ? "" : "s"}`}
            </button>
          )}
          {!isOpen && (
            <span className="text-[var(--text-muted)]">
              {closeBracket}
              {comma}
            </span>
          )}
        </span>
      </div>
      {isOpen && (
        <div>
          {entries.map(([k, v], idx) => (
            <JsonNodeView
              key={k}
              name={isArray ? undefined : k}
              value={v}
              depth={depth + 1}
              defaultExpandDepth={defaultExpandDepth}
              resetEpoch={resetEpoch}
              isLast={idx === entries.length - 1}
            />
          ))}
          <div className="text-[var(--text-muted)]">
            {closeBracket}
            {comma}
          </div>
        </div>
      )}
    </div>
  );
}

/** "customer_name" / "customerName" -> "Customer name" */
function humanize(key: string): string {
  const spaced = key.replace(/[_-]+/g, " ").replace(/([a-z0-9])([A-Z])/g, "$1 $2").trim();
  return spaced ? spaced.charAt(0).toUpperCase() + spaced.slice(1).toLowerCase() : key;
}

function scalarText(v: unknown): string {
  if (v === null || v === undefined) return "—";
  if (typeof v === "boolean") return v ? "Yes" : "No";
  return String(v);
}

/** Plain reading view of a JSON answer: labelled fields, nested groups indented, arrays as bullet lists. */
function ReadableValue({ value, depth = 0 }: { value: unknown; depth?: number }) {
  if (Array.isArray(value)) {
    if (value.length === 0) return <span className="text-[var(--text-muted)]">(none)</span>;
    return (
      <ul className="m-0 list-disc space-y-1 pl-5">
        {value.map((item, i) => (
          <li key={i}>
            <ReadableValue value={item} depth={depth + 1} />
          </li>
        ))}
      </ul>
    );
  }
  if (value !== null && typeof value === "object") {
    const entries = Object.entries(value as Record<string, unknown>);
    if (entries.length === 0) return <span className="text-[var(--text-muted)]">(empty)</span>;
    return (
      <dl className={`m-0 space-y-1.5 ${depth > 0 ? "border-l border-[var(--border)] pl-3" : ""}`}>
        {entries.map(([k, v]) => {
          const nested = v !== null && typeof v === "object";
          return (
            <div key={k} className={nested ? "" : "flex flex-wrap gap-x-2"}>
              <dt className="font-semibold text-[var(--text)]">{humanize(k)}:</dt>
              <dd className={`m-0 ${nested ? "mt-1" : ""} whitespace-pre-wrap break-words text-[var(--text)]`}>
                <ReadableValue value={v} depth={depth + 1} />
              </dd>
            </div>
          );
        })}
      </dl>
    );
  }
  return <span className="whitespace-pre-wrap break-words">{scalarText(value)}</span>;
}

/** Renders a model answer with session-remembered "Text" (Markdown) and interactive "JSON" tabs. */
export default function AnswerView({
  text,
  defaultMode = "text",
  storageKey,
  downloadFilename = "response.json",
  maxHeightClass = "max-h-80",
}: {
  text: string;
  defaultMode?: AnswerViewMode;
  storageKey: string;
  downloadFilename?: string;
  maxHeightClass?: string;
}) {
  const [mode, setMode] = useState<AnswerViewMode>(() => readSessionChoice(storageKey) ?? defaultMode);
  const [copied, setCopied] = useState(false);
  const [expandDepth, setExpandDepth] = useState(6);
  const [resetEpoch, setResetEpoch] = useState(0);

  const parsed = useMemo(() => tryParseJson(text), [text]);

  const switchMode = (next: string) => {
    const m: AnswerViewMode = next === "json" ? "json" : "text";
    setMode(m);
    saveSessionChoice(storageKey, m);
  };

  const copyPayload = async () => {
    const content = mode === "json" && parsed.ok ? parsed.pretty : text;
    await navigator.clipboard.writeText(content);
    setCopied(true);
    setTimeout(() => setCopied(false), 1200);
  };

  return (
    <div className="space-y-2">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <Tabs value={mode} onValueChange={switchMode}>
          <TabsList className="h-7 p-0.5">
            <TabsTrigger value="text" className="h-6 px-2 text-[11.5px]">
              Text
            </TabsTrigger>
            <TabsTrigger value="json" className="h-6 px-2 text-[11.5px]">
              JSON
            </TabsTrigger>
          </TabsList>
        </Tabs>

        {mode === "json" && (
          <div className="flex flex-wrap items-center gap-1.5">
            {parsed.ok && (
              <>
                <Button
                  size="sm"
                  variant="ghost"
                  className="h-6 px-1.5 text-[11px]"
                  title="Expand all nodes"
                  onClick={() => {
                    setExpandDepth(100);
                    setResetEpoch((n) => n + 1);
                  }}
                >
                  <Maximize2 className="h-3 w-3" />
                  <span>Expand</span>
                </Button>
                <Button
                  size="sm"
                  variant="ghost"
                  className="h-6 px-1.5 text-[11px]"
                  title="Collapse all nodes"
                  onClick={() => {
                    setExpandDepth(0);
                    setResetEpoch((n) => n + 1);
                  }}
                >
                  <Minimize2 className="h-3 w-3" />
                  <span>Collapse</span>
                </Button>
              </>
            )}
            <Button size="sm" variant="outline" className="h-6 px-2 text-[11px]" onClick={() => void copyPayload()}>
              {copied ? <Check className="h-3 w-3 text-[var(--success)]" /> : <Copy className="h-3 w-3" />}
              <span>{copied ? "Copied" : "Copy"}</span>
            </Button>
            {parsed.ok && (
              <Button
                size="sm"
                variant="outline"
                className="h-6 px-2 text-[11px]"
                onClick={() => download(downloadFilename, parsed.pretty, "application/json")}
              >
                <Download className="h-3 w-3" />
                <span>Download .json</span>
              </Button>
            )}
          </div>
        )}
      </div>

      {mode === "text" ? (
        // a JSON answer is shown as readable labelled fields here; the raw JSON lives in the JSON tab
        text && parsed.ok && parsed.value !== null && typeof parsed.value === "object" ? (
          <div className={`${maxHeightClass} overflow-auto text-[13px] leading-relaxed`}>
            <ReadableValue value={parsed.value} />
          </div>
        ) : text ? (
          <div className="text-[13px] leading-relaxed text-[var(--text)]">
            <Markdown text={text} />
          </div>
        ) : (
          <div className="rounded-[8px] border border-dashed border-[var(--border)] p-3 text-[12px] text-[var(--text-muted)]">
            (empty response)
          </div>
        )
      ) : parsed.ok ? (
        <div
          className={`${maxHeightClass} overflow-auto rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] py-2.5 pr-3 pl-6 font-mono text-[12px] text-[var(--text)]`}
        >
          <JsonNodeView
            value={parsed.value}
            depth={0}
            defaultExpandDepth={expandDepth}
            resetEpoch={resetEpoch}
            isLast={true}
          />
        </div>
      ) : (
        <div className="space-y-2">
          <Alert tone="warn">Invalid JSON: {parsed.error}</Alert>
          <pre
            className={`${maxHeightClass} overflow-auto rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] p-3 font-mono text-[12px] leading-relaxed text-[var(--text)] whitespace-pre-wrap break-words`}
          >
            {text || "(empty response)"}
          </pre>
        </div>
      )}
    </div>
  );
}
