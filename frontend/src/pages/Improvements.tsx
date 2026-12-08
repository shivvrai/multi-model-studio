import { useState } from "react";
import { Link, useNavigate } from "react-router-dom";
import { ExternalLink, MessageSquare, ThumbsDown, ThumbsUp, Wrench } from "lucide-react";
import { get } from "../api";
import { Badge as UiBadge, ProviderBadge } from "../components/ui/badge";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardHeader, CardTitle, SectionLabel } from "../components/ui/card";
import { Input, Label } from "../components/ui/input";
import { NativeSelect } from "../components/ui/select";
import { TableSkeleton } from "../components/ui/skeleton";
import type { FeedbackGroup, ImprovementsResponse } from "../types";
import { Badge, Empty, ErrorBox, fmtDate, useLoad } from "../ui";

export default function Improvements() {
  const nav = useNavigate();
  const [promptFilter, setPromptFilter] = useState("");
  const [modelId, setModelId] = useState("");
  const [from, setFrom] = useState("");
  const [to, setTo] = useState("");
  const [onlyUnaddressed, setOnlyUnaddressed] = useState(false);

  const data = useLoad(
    () =>
      get<ImprovementsResponse>("/api/improvements", {
        promptFilter: promptFilter || undefined,
        modelId: modelId || undefined,
        from: from || undefined,
        to: to || undefined,
        onlyUnaddressed,
      }),
    [promptFilter, modelId, from, to, onlyUnaddressed],
  );

  const groups = data.data?.groups ?? [];
  const promptOptions = data.data?.promptOptions ?? [];
  const modelOptions = data.data?.modelOptions ?? [];

  function openImprove(g: FeedbackGroup) {
    const unaddressedIds = g.items.filter((x) => !x.addressed).map((x) => x.id);
    const ids = unaddressedIds.length > 0 ? unaddressedIds : g.items.map((x) => x.id);
    const params = new URLSearchParams();
    params.set("improve", "1");
    params.set("feedbackIds", ids.join(","));
    if (g.promptId) {
      nav(`/prompts/${g.promptId}?${params.toString()}`);
    } else {
      if (g.systemPrompt) params.set("systemPrompt", g.systemPrompt);
      nav(`/prompts/new?${params.toString()}`);
    }
  }

  return (
    <div className="space-y-5">
      <div>
        <h1 className="m-0 text-[24px] font-semibold">Improvements</h1>
        <p className="mt-1 text-[13px] text-[var(--text-muted)]">
          Compare Chat feedback grouped by prompt and model, newest first. Open any prompt as a new draft version or request an AI-suggested fix.
        </p>
      </div>

      {/* Filters */}
      <Card>
        <CardContent className="flex flex-wrap items-end gap-3">
          <div className="min-w-[200px] flex-1">
            <Label htmlFor="imp-prompt">Prompt / System prompt</Label>
            <NativeSelect id="imp-prompt" value={promptFilter} onChange={(e) => setPromptFilter(e.target.value)}>
              <option value="">All prompts</option>
              {promptOptions.map((p) => (
                <option key={p.key} value={p.key}>
                  {p.label}
                </option>
              ))}
            </NativeSelect>
          </div>
          <div className="w-56">
            <Label htmlFor="imp-model">Model</Label>
            <NativeSelect id="imp-model" value={modelId} onChange={(e) => setModelId(e.target.value)}>
              <option value="">All models</option>
              {modelOptions.map((m) => (
                <option key={m.modelId} value={m.modelId}>
                  {m.displayName} ({m.providerCode})
                </option>
              ))}
            </NativeSelect>
          </div>
          <div className="w-40">
            <Label htmlFor="imp-from">From</Label>
            <Input id="imp-from" type="date" value={from} onChange={(e) => setFrom(e.target.value)} />
          </div>
          <div className="w-40">
            <Label htmlFor="imp-to">To</Label>
            <Input id="imp-to" type="date" value={to} onChange={(e) => setTo(e.target.value)} />
          </div>
          <label className="inline-flex h-8 cursor-pointer items-center gap-1.5 px-1 text-[13px] text-[var(--text)]">
            <input
              type="checkbox"
              checked={onlyUnaddressed}
              onChange={(e) => setOnlyUnaddressed(e.target.checked)}
              className="h-3.5 w-3.5 accent-[var(--accent)]"
            />
            Hide addressed
          </label>
        </CardContent>
      </Card>

      <ErrorBox error={data.error} />

      {data.loading && !data.data && (
        <Card><CardContent><TableSkeleton rows={4} cols={4} /></CardContent></Card>
      )}

      {!data.loading && groups.length === 0 && (
        <Empty>
          No Compare Chat feedback matches these filters yet. Give 👍 or 👎 ratings (with optional notes) on model answers in Compare Chat.
        </Empty>
      )}

      <div className="space-y-4">
        {groups.map((g) => (
          <Card key={g.groupKey}>
            <CardHeader className="border-b border-[var(--border)] pb-3">
              <div className="flex flex-wrap items-start justify-between gap-3">
                <div className="min-w-0 space-y-1.5">
                  <div className="flex flex-wrap items-center gap-2">
                    <SectionLabel className="mb-0">
                      {g.promptId ? "Saved prompt" : "Custom system prompt"}
                    </SectionLabel>
                    {g.promptStatus && <Badge value={g.promptStatus} />}
                    {g.unaddressedCount > 0 ? (
                      <UiBadge tone="warning">{g.unaddressedCount} unaddressed 👎</UiBadge>
                    ) : (
                      <UiBadge tone="success">All addressed</UiBadge>
                    )}
                  </div>
                  <div className="flex flex-wrap items-center gap-2.5">
                    <CardTitle className="m-0">
                      {g.promptName ?? (g.systemPrompt ? "Ad-hoc system prompt" : "Ad-hoc compare (no system prompt)")}
                    </CardTitle>
                    <span className="text-[var(--text-muted)]">·</span>
                    <div className="flex items-center gap-1.5">
                      <ProviderBadge
                        providerCode={g.providerCode}
                        modelIdentifier={g.modelIdentifier}
                        displayName={g.modelDisplayName}
                      />
                      <span className="text-[13px] font-medium text-[var(--text)]">{g.modelDisplayName}</span>
                      <code className="font-mono text-[11px] text-[var(--text-muted)]">{g.modelIdentifier}</code>
                    </div>
                  </div>
                  {g.systemPrompt && (
                    <div className="line-clamp-2 max-w-3xl font-mono text-[11.5px] text-[var(--text-muted)]">
                      {g.systemPrompt}
                    </div>
                  )}
                </div>

                <div className="flex flex-wrap items-center gap-2">
                  <div className="flex items-center gap-2 rounded-[6px] border border-[var(--border)] bg-[var(--panel-subtle)] px-2.5 py-1 font-mono text-[12px]">
                    <span className="inline-flex items-center gap-1 text-[var(--error)]" title="Thumbs down">
                      <ThumbsDown className="h-3.5 w-3.5" /> {g.thumbsDownCount}
                    </span>
                    <span className="text-[var(--border-strong)]">|</span>
                    <span className="inline-flex items-center gap-1 text-[var(--success)]" title="Thumbs up">
                      <ThumbsUp className="h-3.5 w-3.5" /> {g.thumbsUpCount}
                    </span>
                    <span className="text-[var(--border-strong)]">|</span>
                    <span className="inline-flex items-center gap-1 text-[var(--text-muted)]" title="Comments">
                      <MessageSquare className="h-3.5 w-3.5" /> {g.commentCount}
                    </span>
                  </div>

                  <Button size="sm" onClick={() => openImprove(g)}>
                    <Wrench className="h-3.5 w-3.5" />
                    Improve prompt
                  </Button>
                </div>
              </div>
              <div className="mt-1 font-mono text-[11px] text-[var(--text-muted)]">
                Latest feedback: {fmtDate(g.latestAt)}
              </div>
            </CardHeader>

            <CardContent className="divide-y divide-[var(--border)] pt-0">
              {g.items.map((item) => (
                <div key={item.id} className="space-y-2 py-3 text-[13px]">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="flex flex-wrap items-center gap-2">
                      {item.vote < 0 ? (
                        <UiBadge tone="error">
                          <ThumbsDown className="h-3 w-3" /> 👎
                        </UiBadge>
                      ) : (
                        <UiBadge tone="success">
                          <ThumbsUp className="h-3 w-3" /> 👍
                        </UiBadge>
                      )}
                      <span className="font-medium text-[var(--text)]">{item.userName}</span>
                      <span className="font-mono text-[11px] text-[var(--text-muted)]">
                        {fmtDate(item.updatedAt)}
                      </span>
                      {item.addressed && (
                        <UiBadge tone="success">
                          Addressed in{" "}
                          {item.addressedByPromptName
                            ? `${item.addressedByPromptName} v${item.addressedByVersionNumber}`
                            : `v${item.addressedByVersionNumber}`}
                        </UiBadge>
                      )}
                    </div>

                    <Link
                      to={item.experimentId ? `/history/${item.experimentId}` : `/compare/${item.sessionId}`}
                      className="inline-flex items-center gap-1 text-[12px] font-medium text-[var(--accent)] hover:underline"
                    >
                      {item.sessionTitle}
                      <ExternalLink className="h-3 w-3" />
                    </Link>
                  </div>

                  <div className="text-[12.5px] text-[var(--text-muted)]">
                    <span className="font-medium text-[var(--text)]">Question:</span> {item.question}
                  </div>

                  {item.comment && (
                    <div className="rounded-[6px] border border-[var(--error)]/25 bg-[var(--error-soft)]/30 px-3 py-2 text-[12.5px] text-[var(--text)]">
                      {item.comment}
                    </div>
                  )}

                  {item.answerSnippet && (
                    <div className="rounded-[6px] border border-[var(--border)] bg-[var(--panel-subtle)]/50 px-3 py-1.5 text-[12px] text-[var(--text-muted)]">
                      <span className="font-medium text-[var(--text)]">Answer excerpt:</span> {item.answerSnippet}
                    </div>
                  )}
                </div>
              ))}
            </CardContent>
          </Card>
        ))}
      </div>
    </div>
  );
}
