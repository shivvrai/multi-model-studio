import { useEffect, useState } from "react";
import { Save } from "lucide-react";
import { get, put } from "../api";
import { useAuth } from "../auth";
import { Alert } from "../components/ui/alert";
import { ProviderBadge } from "../components/ui/badge";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle, SectionLabel } from "../components/ui/card";
import { Input, Label, Textarea } from "../components/ui/input";
import { NativeSelect } from "../components/ui/select";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";
import { useToast } from "../components/ui/toast";
import { Badge, ErrorBox, Spinner, useLoad } from "../ui";
import type { Model } from "../types";

interface SettingsResponse {
  settings: Record<string, string>;
  executionMode: "DEMO" | "LIVE";
  configuredMode: "AUTO" | "DEMO" | "LIVE";
  providerCredentials: Record<string, boolean>;
  authentication: string;
}

const FIELDS: { key: string; label: string; hint: string; textarea?: boolean }[] = [
  {
    key: "context.char_budget",
    label: "Context budget (characters)",
    hint: "Upper bound for the assembled context sent to a model (~4 chars per token).",
  },
  {
    key: "context.recent_messages",
    label: "Recent messages",
    hint: "Most recent thread messages always included (before trimming).",
  },
  {
    key: "context.relevant_messages",
    label: "Relevant older messages",
    hint: "Older messages retrieved by Postgres full-text search.",
  },
  {
    key: "context.max_memories",
    label: "Max memories",
    hint: "Pinned first, then thread, then by relevance.",
  },
  {
    key: "execution.timeout_seconds",
    label: "Provider timeout (seconds)",
    hint: "Per model call.",
  },
  {
    key: "execution.max_output_tokens",
    label: "Max output tokens",
    hint: "Caps spend per call; also capped by each model's limit.",
  },
  {
    key: "chat.system_instructions",
    label: "Chat system instructions",
    hint: "Provider-neutral instructions sent with every shared-context chat.",
    textarea: true,
  },
];

export default function Settings() {
  const { has, refresh } = useAuth();
  const toast = useToast();
  const admin = has("ADMIN");
  const s = useLoad(() => get<SettingsResponse>("/api/settings"), []);
  const models = useLoad(() => get<Model[]>("/api/models"), []);
  const [draft, setDraft] = useState<Record<string, string>>({});
  const [error, setError] = useState<unknown>(null);

  useEffect(() => {
    if (s.data) setDraft(s.data.settings);
  }, [s.data]);

  const save = async (changes: Record<string, string>) => {
    try {
      const r = await put<SettingsResponse>("/api/settings", changes);
      s.setData(r);
      toast.success("Settings saved");
      await refresh();
    } catch (e) {
      setError(e);
    }
  };

  if (s.loading && !s.data) return <Spinner />;
  const data = s.data;
  const creds = data?.providerCredentials ?? {};
  const liveReady = Object.values(creds).some(Boolean);

  return (
    <div className="space-y-6">
      <div className="space-y-1">
        <h2 className="font-serif text-[22px] font-semibold tracking-tight text-[var(--text)]">
          Settings
        </h2>
        <p className="max-w-3xl text-[13px] leading-relaxed text-[var(--text-muted)]">
          Configure execution mode, shared context budgets, provider timeouts, and runtime safety limits.
        </p>
      </div>

      <ErrorBox error={error ?? s.error} onClose={() => setError(null)} />

      {data && (
        <>
          <Card>
            <CardHeader>
              <SectionLabel>Runtime</SectionLabel>
              <CardTitle>Execution mode</CardTitle>
              <CardDescription>
                AUTO (default) calls real providers whenever keys are configured, falling back to clearly labelled
                simulated replies when none exist. LIVE requires real keys; DEMO never invokes paid APIs.
              </CardDescription>
            </CardHeader>
            <CardContent className="space-y-4">
              <div className="flex flex-wrap items-center gap-3">
                <span className="text-[13px] text-[var(--text-muted)]">Calls currently run in</span>
                <Badge value={data.executionMode} tone={data.executionMode === "DEMO" ? "demo" : "ok"} />
                {admin ? (
                  <div className="w-72">
                    <NativeSelect
                      aria-label="Execution mode setting"
                      value={data.configuredMode}
                      onChange={(e) => save({ "execution.mode": e.target.value })}
                    >
                      <option value="AUTO">AUTO (live when a key is set)</option>
                      <option value="LIVE">LIVE (always call providers)</option>
                      <option value="DEMO">DEMO (never call providers)</option>
                    </NativeSelect>
                  </div>
                ) : (
                  <span className="font-mono text-[12px] text-[var(--text-muted)]">
                    setting: {data.configuredMode}
                  </span>
                )}
              </div>

              <div className="flex flex-wrap items-center gap-3 pt-2 border-t border-[var(--border)]">
                <span className="text-[13px] text-[var(--text-muted)]">Default Ask Judge model</span>
                {admin ? (
                  <div className="w-72">
                    <NativeSelect
                      aria-label="Default Ask Judge model"
                      value={data.settings["ask.judge_model_id"] ?? "auto"}
                      onChange={(e) => save({ "ask.judge_model_id": e.target.value })}
                    >
                      <option value="auto">Auto (cheapest usable model)</option>
                      {(models.data ?? []).filter((m) => m.usable).map((m) => (
                        <option key={m.id} value={String(m.id)}>
                          {m.displayName} ({m.providerCode})
                        </option>
                      ))}
                    </NativeSelect>
                  </div>
                ) : (
                  <span className="font-mono text-[12px] text-[var(--text-muted)]">
                    {(models.data ?? []).find((m) => String(m.id) === data.settings["ask.judge_model_id"])?.displayName ?? "Auto (cheapest usable)"}
                  </span>
                )}
              </div>

              {data.executionMode === "LIVE" && !liveReady && (
                <Alert tone="warn">
                  Live mode is selected, but no provider API key is configured on the backend.
                </Alert>
              )}

              <Table>
                <TableHeader>
                  <TableRow className="hover:bg-transparent">
                    <TableHead>Provider</TableHead>
                    <TableHead>Backend credential</TableHead>
                  </TableRow>
                </TableHeader>
                <TableBody>
                  {Object.entries(creds).map(([k, v]) => (
                    <TableRow key={k}>
                      <TableCell>
                        <ProviderBadge providerCode={k} />
                      </TableCell>
                      <TableCell>
                        {v ? <Badge value="CONFIGURED" tone="ok" /> : <Badge value="MISSING" tone="warn" />}
                      </TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            </CardContent>
          </Card>

          <Card>
            <CardHeader>
              <SectionLabel>Guardrails</SectionLabel>
              <CardTitle>Context &amp; execution limits</CardTitle>
            </CardHeader>
            <CardContent className="space-y-4">
              {admin ? (
                <>
                  <div className="grid gap-4 md:grid-cols-2">
                    {FIELDS.map((f) => (
                      <div key={f.key} className={f.textarea ? "md:col-span-2" : undefined}>
                        <Label htmlFor={`setting-${f.key}`}>{f.label}</Label>
                        <p className="mb-1.5 text-[11.5px] text-[var(--text-muted)]">{f.hint}</p>
                        {f.textarea ? (
                          <Textarea
                            id={`setting-${f.key}`}
                            rows={4}
                            value={draft[f.key] ?? ""}
                            onChange={(e) => setDraft({ ...draft, [f.key]: e.target.value })}
                          />
                        ) : (
                          <Input
                            id={`setting-${f.key}`}
                            mono
                            value={draft[f.key] ?? ""}
                            onChange={(e) => setDraft({ ...draft, [f.key]: e.target.value })}
                          />
                        )}
                      </div>
                    ))}
                  </div>

                  <div className="flex justify-end">
                    <Button
                      onClick={() => {
                        const changes: Record<string, string> = {};
                        for (const f of FIELDS) {
                          if (draft[f.key] !== data.settings[f.key]) changes[f.key] = draft[f.key] ?? "";
                        }
                        if (Object.keys(changes).length) void save(changes);
                      }}
                    >
                      <Save className="h-3.5 w-3.5" />
                      Save limits
                    </Button>
                  </div>
                </>
              ) : (
                <Alert tone="warn">
                  You don&apos;t have Admin access to view or edit internal workspace limits and chat system instructions. Ask an admin to grant permission in Team &amp; Roles.
                </Alert>
              )}
            </CardContent>
          </Card>

          <Card>
            <CardHeader>
              <SectionLabel>Operations</SectionLabel>
              <CardTitle>Security &amp; billing notes</CardTitle>
            </CardHeader>
            <CardContent>
              <ul className="list-disc space-y-1.5 pl-4 text-[12.5px] text-[var(--text-muted)]">
                <li>
                  Authentication:{" "}
                  <code className="rounded bg-[var(--panel-subtle)] px-1.5 py-0.5 font-mono text-[11.5px] text-[var(--text)]">
                    {data.authentication}
                  </code>
                  . Local demo login with bcrypt-hashed passwords over HTTP Basic; not production SSO.
                </li>
                <li>
                  Provider API keys are read from environment variables on the backend only and are never sent to the
                  browser or logged.
                </li>
                <li>
                  Spend shown in PromptLab is an estimate computed from stored pricing versions. Your provider billing
                  dashboard remains the source of truth.
                </li>
                <li>
                  All bundled seed data is synthetic. Do not paste real customer, employee, PAN, bank, or payroll data.
                </li>
              </ul>
            </CardContent>
          </Card>
        </>
      )}
    </div>
  );
}
