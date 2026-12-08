import { useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { Check, ExternalLink, Sparkles, ThumbsDown, ThumbsUp, X } from "lucide-react";
import { get, post } from "../api";
import type { FeedbackItem, Model, SuggestFixResponse } from "../types";
import { Badge, ErrorBox, Spinner, fmtDate, fmtNum, useLoad } from "../ui";
import { Alert } from "./ui/alert";
import { Button } from "./ui/button";
import { Card, CardContent, CardHeader, CardTitle, SectionLabel } from "./ui/card";
import { Label } from "./ui/input";
import { NativeSelect } from "./ui/select";
import { useToast } from "./ui/toast";

interface Props {
  promptId?: number;
  feedbackIds: number[];
  currentSystemInstructions: string;
  currentUserTemplate: string;
  onAcceptFix: (systemInstructions: string, userTemplate: string) => void;
}

function LineDiff({ before, after, title }: { before: string; after: string; title: string }) {
  const oldLines = before.split("\n");
  const newLines = after.split("\n");
  const unchanged = before === after;
  const maxCommonPrefix = (() => {
    let i = 0;
    while (i < oldLines.length && i < newLines.length && oldLines[i] === newLines[i]) i++;
    return i;
  })();
  const maxCommonSuffix = (() => {
    let s = 0;
    while (
      s < oldLines.length - maxCommonPrefix &&
      s < newLines.length - maxCommonPrefix &&
      oldLines[oldLines.length - 1 - s] === newLines[newLines.length - 1 - s]
    ) {
      s++;
    }
    return s;
  })();

  const head = oldLines.slice(0, maxCommonPrefix);
  const removed = oldLines.slice(maxCommonPrefix, oldLines.length - maxCommonSuffix);
  const added = newLines.slice(maxCommonPrefix, newLines.length - maxCommonSuffix);
  const tail = maxCommonSuffix > 0 ? oldLines.slice(oldLines.length - maxCommonSuffix) : [];

  return (
    <div className="space-y-1">
      <div className="text-[11px] font-medium uppercase tracking-wider text-[var(--text-muted)]">{title}</div>
      {unchanged ? (
        <div className="rounded-[6px] border border-[var(--border)] bg-[var(--panel-subtle)] px-2.5 py-1.5 text-[11.5px] text-[var(--text-muted)]">
          No changes suggested.
        </div>
      ) : (
        <pre className="max-h-48 overflow-auto rounded-[6px] border border-[var(--border)] bg-[var(--panel-subtle)] p-2 font-mono text-[11.5px] leading-relaxed whitespace-pre-wrap break-words">
          {head.map((l, i) => (
            <div key={`h-${i}`} className="text-[var(--text-muted)]">{"  "}{l}</div>
          ))}
          {removed.map((l, i) => (
            <div key={`r-${i}`} className="bg-[var(--error-soft)]/70 text-[var(--error)]">{"- "}{l}</div>
          ))}
          {added.map((l, i) => (
            <div key={`a-${i}`} className="bg-[var(--success-soft)]/70 text-[var(--success)]">{"+ "}{l}</div>
          ))}
          {tail.map((l, i) => (
            <div key={`t-${i}`} className="text-[var(--text-muted)]">{"  "}{l}</div>
          ))}
        </pre>
      )}
    </div>
  );
}

/** Side panel displayed alongside Prompt Editor when opening an "Improve prompt" workflow from Improvements. */
export default function FeedbackImprovePanel({
  promptId,
  feedbackIds,
  currentSystemInstructions,
  currentUserTemplate,
  onAcceptFix,
}: Props) {
  const toast = useToast();
  const fb = useLoad(
    () =>
      get<FeedbackItem[]>("/api/improvements/feedback", {
        ids: feedbackIds.join(","),
        promptId,
      }),
    [feedbackIds.join(","), promptId],
  );
  const modelsLoad = useLoad(() => get<Model[]>("/api/models"), []);
  const usable = (modelsLoad.data ?? []).filter((m) => m.usable);
  const [chosenModelId, setChosenModelId] = useState<number | "">("");
  const [suggesting, setSuggesting] = useState(false);
  const [suggestErr, setSuggestErr] = useState<unknown>(null);
  const [suggestion, setSuggestion] = useState<SuggestFixResponse | null>(null);

  useEffect(() => {
    if (chosenModelId === "" && usable.length > 0) {
      setChosenModelId(usable[0].id);
    }
  }, [usable.length]); // eslint-disable-line react-hooks/exhaustive-deps

  const items = fb.data ?? [];
  const downs = items.filter((i) => i.vote === -1).length;
  const ups = items.filter((i) => i.vote === 1).length;

  async function requestFix() {
    if (!chosenModelId) return;
    setSuggesting(true);
    setSuggestErr(null);
    try {
      const res = await post<SuggestFixResponse>("/api/improvements/suggest-fix", {
        promptId,
        currentSystemInstructions,
        currentUserTemplate,
        modelId: Number(chosenModelId),
        feedbackIds,
      });
      setSuggestion(res);
    } catch (e) {
      setSuggestErr(e);
    } finally {
      setSuggesting(false);
    }
  }

  return (
    <Card className="sticky top-16">
      <CardHeader className="border-b border-[var(--border)] pb-3">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div>
            <SectionLabel>Feedback context</SectionLabel>
            <CardTitle className="mt-0.5">Related feedback ({items.length})</CardTitle>
          </div>
          {items.length > 0 && (
            <div className="flex items-center gap-2 font-mono text-[11.5px]">
              <span className="inline-flex items-center gap-1 rounded bg-[var(--error-soft)] px-1.5 py-0.5 text-[var(--error)]">
                <ThumbsDown className="h-3 w-3" /> {downs}
              </span>
              <span className="inline-flex items-center gap-1 rounded bg-[var(--success-soft)] px-1.5 py-0.5 text-[var(--success)]">
                <ThumbsUp className="h-3 w-3" /> {ups}
              </span>
            </div>
          )}
        </div>
      </CardHeader>

      <CardContent className="space-y-4">
        <ErrorBox error={fb.error} />
        {fb.loading && <Spinner label="Loading feedback…" />}

        {/* Suggest fix panel */}
        <div className="space-y-2.5 rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)]/50 p-3">
          <div className="flex items-center gap-1.5 text-[12.5px] font-semibold text-[var(--text)]">
            <Sparkles className="h-3.5 w-3.5 text-[var(--accent)]" />
            <span>Suggest fix with a model</span>
          </div>
          <div className="flex flex-col gap-2">
            <div>
              <Label htmlFor="imp-suggest-model" className="text-[11px]">Model</Label>
              <NativeSelect
                id="imp-suggest-model"
                value={chosenModelId}
                onChange={(e) => setChosenModelId(e.target.value ? Number(e.target.value) : "")}
                className="h-8 text-[12px]"
              >
                {usable.length === 0 && <option value="">No usable models</option>}
                {usable.map((m) => (
                  <option key={m.id} value={m.id}>
                    {m.displayName} ({m.providerCode})
                  </option>
                ))}
              </NativeSelect>
            </div>
            <Button
              size="sm"
              variant="outline"
              disabled={suggesting || !chosenModelId || items.length === 0}
              onClick={() => void requestFix()}
            >
              <Sparkles className="h-3.5 w-3.5" />
              {suggesting ? "Generating suggestion…" : "Suggest fix"}
            </Button>
          </div>
          <ErrorBox error={suggestErr} />

          {suggestion && (
            <div className="space-y-3 border-t border-[var(--border)] pt-3">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="text-[12px] font-medium text-[var(--text)]">
                  Proposed by {suggestion.modelDisplayName}
                </div>
                <div className="flex items-center gap-1.5">
                  {suggestion.demo && <Badge value="DEMO" />}
                  <span className="font-mono text-[10.5px] text-[var(--text-muted)]">
                    {fmtNum(suggestion.inputTokens + suggestion.outputTokens)} tok
                  </span>
                </div>
              </div>

              <Alert tone="info" className="text-[12px]">
                {suggestion.rationale}
              </Alert>

              <LineDiff
                before={currentSystemInstructions}
                after={suggestion.suggestedSystemInstructions}
                title="System instructions diff"
              />
              <LineDiff
                before={currentUserTemplate}
                after={suggestion.suggestedUserTemplate}
                title="User template diff"
              />

              <div className="flex flex-wrap items-center gap-2">
                <Button
                  size="sm"
                  onClick={() => {
                    onAcceptFix(suggestion.suggestedSystemInstructions, suggestion.suggestedUserTemplate);
                    setSuggestion(null);
                    toast.success("Suggestion applied to draft editor", "Review and click Save to create the DRAFT version");
                  }}
                >
                  <Check className="h-3.5 w-3.5" />
                  Accept suggestion
                </Button>
                <Button size="sm" variant="ghost" onClick={() => setSuggestion(null)}>
                  <X className="h-3.5 w-3.5" />
                  Discard
                </Button>
              </div>
            </div>
          )}
        </div>

        {/* Feedback item list */}
        <div className="max-h-[420px] space-y-2.5 overflow-y-auto pr-1">
          {items.map((it) => (
            <div key={it.id} className="space-y-1.5 rounded-[8px] border border-[var(--border)] bg-[var(--panel)] p-2.5 text-[12px]">
              <div className="flex flex-wrap items-center justify-between gap-1.5">
                <span className="inline-flex items-center gap-1 font-medium">
                  {it.vote < 0 ? (
                    <span className="inline-flex items-center gap-1 text-[var(--error)]">
                      <ThumbsDown className="h-3 w-3" /> Thumbs down
                    </span>
                  ) : (
                    <span className="inline-flex items-center gap-1 text-[var(--success)]">
                      <ThumbsUp className="h-3 w-3" /> Thumbs up
                    </span>
                  )}
                  <span className="text-[var(--text-muted)]">by {it.userName}</span>
                </span>
                {it.addressed && (
                  <Badge value={`v${it.addressedByVersionNumber} addressed`} tone="ok" />
                )}
              </div>

              <div className="text-[11.5px] text-[var(--text-muted)]">
                Q: <span className="text-[var(--text)]">{it.question}</span>
              </div>

              {it.comment && (
                <div className="rounded bg-[var(--error-soft)]/35 px-2 py-1 text-[12px] text-[var(--text)]">
                  &ldquo;{it.comment}&rdquo;
                </div>
              )}

              <div className="flex items-center justify-between gap-2 pt-0.5 text-[11px] text-[var(--text-muted)]">
                <span>{fmtDate(it.updatedAt)}</span>
                <Link
                  to={`/compare/${it.sessionId}`}
                  className="inline-flex items-center gap-1 text-[var(--accent)] hover:underline"
                >
                  {it.sessionTitle}
                  <ExternalLink className="h-2.5 w-2.5" />
                </Link>
              </div>
            </div>
          ))}
        </div>
      </CardContent>
    </Card>
  );
}
