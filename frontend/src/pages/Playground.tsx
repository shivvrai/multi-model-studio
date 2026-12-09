import { useEffect, useMemo, useRef, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { CheckCircle2, Play, ShieldAlert, Square } from "lucide-react";
import { get, post, put, streamSse } from "../api";
import { useAuth } from "../auth";
import CostEstimate from "../components/CostEstimate";
import DetailModePicker from "../components/DetailModePicker";
import ExperimentResults from "../components/ExperimentResults";
import ModelPicker from "../components/ModelPicker";
import SchemaFromExample from "../components/SchemaFromExample";
import { Alert } from "../components/ui/alert";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardHeader, CardTitle, SectionLabel } from "../components/ui/card";
import { Label, Textarea } from "../components/ui/input";
import { NativeSelect } from "../components/ui/select";
import { Skeleton } from "../components/ui/skeleton";
import { useToast } from "../components/ui/toast";
import type { Experiment, Model, Page, Prompt, PromptVariable, ResponseDetail, Run } from "../types";
import { ErrorBox, NoModels, useLoad } from "../ui";

const VAR_RE = /\{\{\s*([A-Za-z_][A-Za-z0-9_]{0,63})\s*}}/g;
function varsIn(...texts: string[]) {
  const out: string[] = [];
  for (const t of texts) for (const m of t.matchAll(VAR_RE)) if (!out.includes(m[1])) out.push(m[1]);
  return out;
}

function estTokens(text: string) {
  return text.length === 0 ? 0 : Math.max(1, Math.ceil(text.length / 4));
}

export default function Playground() {
  const { me, has } = useAuth();
  const { success, error: toastError } = useToast();
  const [params] = useSearchParams();
  const canAdhoc = has("ADMIN", "PROMPT_CREATOR", "PROMPT_WRITER");
  const models = useLoad(() => get<Model[]>("/api/models"), []);
  const prompts = useLoad(() => get<Page<Prompt>>("/api/prompts", { size: 100 }), []);
  const settings = useLoad(
    () => (has("ADMIN") ? get<{ settings: Record<string, string> }>("/api/settings") : Promise.resolve(null)),
    [me?.id]
  );

  const [promptId, setPromptId] = useState<number | "">(params.get("prompt") ? Number(params.get("prompt")) : "");
  const [system, setSystem] = useState("");
  const [template, setTemplate] = useState("");
  const [declared, setDeclared] = useState<PromptVariable[]>([]);
  const [values, setValues] = useState<Record<string, string>>({});
  const [format, setFormat] = useState<"TEXT" | "JSON">("TEXT");
  const [detail, setDetail] = useState<ResponseDetail>("MEDIUM");
  const [schemaText, setSchemaText] = useState("");
  const [selected, setSelected] = useState<number[]>([]);
  const [busy, setBusy] = useState(false);
  const [streaming, setStreaming] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [savingPrompt, setSavingPrompt] = useState(false);
  const [exp, setExp] = useState<Experiment | null>(null);
  const [schemaCheck, setSchemaCheck] = useState<{ valid: boolean; problems: string[] } | null>(null);
  const abortRef = useRef<AbortController | null>(null);

  useEffect(() => () => abortRef.current?.abort(), []);

  const executable = (prompts.data?.items ?? []).filter((p) => p.canExecute);
  const prompt = executable.find((p) => p.id === promptId);
  const promptModified = !!prompt?.currentVersion
    && (system !== prompt.currentVersion.systemInstructions || template !== prompt.currentVersion.userTemplate);

  useEffect(() => {
    if (!prompt?.currentVersion) return;
    const v = prompt.currentVersion;
    setSystem(v.systemInstructions);
    setTemplate(v.userTemplate);
    setDeclared(v.variables);
    setFormat(v.outputFormat);
    setSchemaText(v.outputFormat === "JSON" && v.outputSchema ? JSON.stringify(v.outputSchema, null, 2) : "");
    setSchemaCheck(null);
    const next: Record<string, string> = {};
    for (const pv of v.variables) next[pv.name] = pv.defaultValue ?? "";
    setValues(next);
  }, [prompt?.id]); // eslint-disable-line react-hooks/exhaustive-deps

  const varNames = useMemo(() => {
    const names = declared.map((d) => d.name);
    for (const n of varsIn(system, template)) if (!names.includes(n)) names.push(n);
    return names;
  }, [declared, system, template]);

  const missing = varNames.filter((n) => {
    const d = declared.find((x) => x.name === n);
    const required = d ? d.required : true;
    return required && !(values[n] ?? "").trim() && !d?.defaultValue;
  });

  const settingsMaxOut = useMemo(() => {
    const n = Number(settings.data?.settings?.["execution.max_output_tokens"]);
    return Number.isFinite(n) && n > 0 ? n : 4096;
  }, [settings.data]);

  const estimate = useMemo(() => {
    const valMap = new Map<string, string>();
    for (const n of varNames) {
      const def = declared.find((d) => d.name === n)?.defaultValue ?? "";
      valMap.set(n, values[n] || def);
    }
    const resolveVars = (src: string) =>
      src.replace(VAR_RE, (full, name: string) => valMap.get(name) ?? full);
    const promptTokens = estTokens(resolveVars(system)) + estTokens(resolveVars(template));
    // models without native structured output get the JSON Schema written into the system prompt
    const schemaTokens = format === "JSON" && schemaText.trim() ? estTokens(schemaText) + 60 : 0;
    return (models.data ?? []).filter((m) => selected.includes(m.id)).map((m) => {
      const tokens = promptTokens + (m.supportsNativeJsonSchema ? 0 : schemaTokens);
      const baseCap = Math.min(m.maxOutputTokens, settingsMaxOut);
      const maxOut =
        format === "JSON" || detail === "HIGH"
          ? baseCap
          : Math.min(baseCap, detail === "LOW" ? 600 : 1500);
      return {
      id: m.id,
      displayName: m.displayName,
      tokens,
      maxOut,
      contextWindowTokens: m.contextWindowTokens,
      cost: m.activePricing ? (tokens * m.activePricing.inputPricePerMtok) / 1e6 : null,
      };
    });
  }, [system, template, values, varNames, declared, selected, models.data, settingsMaxOut, format, schemaText, detail]);
  const overLimit = estimate.filter((e) => e.tokens + e.maxOut > e.contextWindowTokens);

  /** The request the Run button sends; null while it cannot be sent (no models, no template, schema not JSON yet). */
  const estimateBody = useMemo(() => {
    if (selected.length === 0 || (!prompt && (!template.trim() || !canAdhoc))) return null;
    let schema: unknown = null;
    if (format === "JSON" && schemaText.trim()) {
      try {
        schema = JSON.parse(schemaText);
      } catch {
        return null;
      }
    }
    const body: Record<string, unknown> = {
      values,
      modelIds: selected,
      outputFormat: format,
      outputSchema: format === "JSON" ? schema : null,
      responseDetail: detail,
    };
    if (prompt && !promptModified) body.promptId = prompt.id;
    else Object.assign(body, { systemInstructions: system, userTemplate: template, variables: declared });
    return body;
  }, [selected, prompt, promptModified, template, canAdhoc, format, schemaText, values, system, declared, detail]);

  function cancelStream() {
    abortRef.current?.abort();
    abortRef.current = null;
    setStreaming(false);
    setBusy(false);
  }

  async function run() {
    abortRef.current?.abort();
    const ac = new AbortController();
    abortRef.current = ac;
    setBusy(true);
    setStreaming(true);
    setError(null);
    let started = false;
    try {
      let schema: unknown = null;
      if (format === "JSON" && schemaText.trim()) {
        try {
          schema = JSON.parse(schemaText);
        } catch (e) {
          throw new Error("The JSON Schema is not valid JSON: " + (e as Error).message);
        }
      }
      const body: Record<string, unknown> = {
        values,
        modelIds: selected,
        outputFormat: format,
        outputSchema: format === "JSON" ? schema : null,
        responseDetail: detail,
      };
      if (prompt && !promptModified) body.promptId = prompt.id;
      else Object.assign(body, { systemInstructions: system, userTemplate: template, variables: declared });

      await streamSse<any>("/api/experiments/stream", body, {
        signal: ac.signal,
        onEvent: (ev) => {
          if (ev.type === "init" && ev.experiment) {
            started = true;
            const seeded: Experiment = {
              ...ev.experiment,
              runs: (ev.experiment.runs as Run[]).map((r) => ({
                ...r,
                status: r.status === "PENDING" ? "RUNNING" : r.status,
                streaming: r.status === "PENDING" || r.status === "RUNNING",
                responseText: r.responseText ?? "",
              })),
            };
            setExp(seeded);
            setBusy(false);
            success("Streaming started", `${selected.length} model(s) running in parallel`);
          } else if (ev.type === "delta") {
            setExp((prev) =>
              prev
                ? {
                    ...prev,
                    runs: prev.runs.map((r) =>
                      r.id === ev.runId || (!ev.runId && r.modelId === ev.modelId)
                        ? {
                            ...r,
                            status: "RUNNING",
                            streaming: true,
                            responseText: (r.responseText ?? "") + (ev.text ?? ""),
                            ttftMs: ev.ttftMs ?? r.ttftMs,
                          }
                        : r
                    ),
                  }
                : prev
            );
          } else if ((ev.type === "done" || ev.type === "error") && ev.run) {
            const finished: Run = { ...ev.run, streaming: false, ttftMs: ev.ttftMs ?? ev.run.ttftMs };
            setExp((prev) => {
              if (!prev) return prev;
              const nextRuns = prev.runs.map((r) => (r.id === finished.id ? finished : r));
              const complete = nextRuns.every((r) => r.status !== "PENDING" && r.status !== "RUNNING");
              return { ...prev, runs: nextRuns, complete };
            });
          } else if (ev.type === "complete") {
            setExp((prev) => (prev ? { ...prev, complete: true } : prev));
          }
        },
      });
    } catch (e) {
      if ((e as Error)?.name === "AbortError") {
        toastError("Stream cancelled");
      } else if (!started) {
        setError(e);
        toastError("Failed to start run");
      } else {
        setError(e);
      }
    } finally {
      if (abortRef.current === ac) abortRef.current = null;
      setStreaming(false);
      setBusy(false);
    }
  }

  if (models.loading || prompts.loading) {
    return (
      <div className="space-y-4">
        <Skeleton className="h-8 w-48" />
        <div className="grid grid-cols-1 gap-4 lg:grid-cols-[440px_1fr]">
          <Card><CardContent className="space-y-3"><Skeleton className="h-10 w-full" /><Skeleton className="h-24 w-full" /><Skeleton className="h-32 w-full" /></CardContent></Card>
          <Card><CardContent className="space-y-3"><Skeleton className="h-10 w-full" /><Skeleton className="h-40 w-full" /></CardContent></Card>
        </div>
      </div>
    );
  }

  async function savePromptChanges() {
    if (!prompt) return;
    setSavingPrompt(true);
    setError(null);
    try {
      let schema: unknown = null;
      if (format === "JSON" && schemaText.trim()) {
        schema = JSON.parse(schemaText);
      }
      const saved = await put<Prompt>(`/api/prompts/${prompt.id}`, {
        name: prompt.name,
        description: prompt.description ?? "",
        category: prompt.category ?? "",
        systemInstructions: system,
        userTemplate: template,
        variables: declared,
        outputFormat: format,
        outputSchema: format === "JSON" ? schema : null,
        changeNote: "Updated from Playground",
      });
      await prompts.reload();
      success(`Saved as v${saved.currentVersion?.versionNumber}`);
    } catch (e) {
      setError(e);
      toastError("Failed to save prompt changes");
    } finally {
      setSavingPrompt(false);
    }
  }

  const readOnly = !!prompt && !prompt.canEdit && !canAdhoc;
  const usableModels = (models.data ?? []).filter((m) => m.usable);

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-[24px] font-semibold m-0">Playground</h1>
        <p className="mt-1 text-[13px] text-[var(--text-muted)]">
          Run one resolved prompt against several models concurrently and compare validation, tokens, latency, and cost.
        </p>
      </div>

      <ErrorBox error={models.error || prompts.error} />

      <div className="grid grid-cols-1 items-start gap-4 lg:grid-cols-[minmax(360px,460px)_1fr]">
        <Card>
          <CardHeader className="border-b border-[var(--border)] pb-3">
            <CardTitle>Prompt &amp; Schema</CardTitle>
          </CardHeader>
          <CardContent className="space-y-4">
            <div>
              <Label htmlFor="pg-prompt">Saved prompt</Label>
              <NativeSelect
                id="pg-prompt"
                value={promptId}
                onChange={(e) => {
                  const next = e.target.value ? Number(e.target.value) : "";
                  setPromptId(next);
                  setExp(null);
                  setSchemaCheck(null);
                  if (!next) {
                    setFormat("TEXT");
                    setSchemaText("");
                  }
                }}
              >
                <option value="">{canAdhoc ? "— new ad-hoc prompt —" : "— choose an approved prompt —"}</option>
                {executable.map((p) => (
                  <option key={p.id} value={p.id}>
                    {p.name} (v{p.currentVersion?.versionNumber}, {p.status.toLowerCase()})
                  </option>
                ))}
              </NativeSelect>
            </div>

            {!prompt && !canAdhoc && (
              <Alert tone="warn">Your role can only execute saved, approved prompts.</Alert>
            )}

            {(prompt || canAdhoc) && (
              <>
                <div>
                  <Label htmlFor="pg-system">System instructions</Label>
                  <Textarea
                    id="pg-system"
                    mono
                    rows={3}
                    value={system}
                    readOnly={readOnly}
                    onChange={(e) => setSystem(e.target.value)}
                    placeholder="Optional system instructions"
                  />
                </div>

                <div>
                  <div className="mb-1 flex items-center justify-between">
                    <Label htmlFor="pg-template" className="mb-0">User template</Label>
                    <span className="text-[11px] text-[var(--text-muted)]">
                      Use <code>{"{{variable}}"}</code> placeholders
                    </span>
                  </div>
                  <Textarea
                    id="pg-template"
                    mono
                    rows={5}
                    value={template}
                    readOnly={readOnly}
                    onChange={(e) => setTemplate(e.target.value)}
                    placeholder={"e.g. Extract salary fields for {{employee_name}} from:\n{{document_text}}"}
                  />
                  {readOnly ? (
                    <p className="mt-1 text-[11.5px] text-[var(--text-muted)] mb-0">
                      Template is read-only for your role.
                    </p>
                  ) : prompt && promptModified && (
                    <div className="mt-1.5 flex items-center justify-between gap-2">
                      <span className="text-[11.5px] text-[var(--text-muted)]">
                        Running with your edited instructions/template.
                      </span>
                      {prompt.canEdit && (
                        <Button type="button" size="sm" variant="outline" disabled={savingPrompt} onClick={savePromptChanges}>
                          {savingPrompt ? "Saving…" : "Save as new version"}
                        </Button>
                      )}
                    </div>
                  )}
                </div>

                {varNames.length > 0 && (
                  <div className="space-y-2.5 rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)]/40 p-3">
                    <SectionLabel>Variables</SectionLabel>
                    {varNames.map((n) => {
                      const d = declared.find((x) => x.name === n);
                      return (
                        <div key={n}>
                          <Label className="flex items-center gap-1.5">
                            <code>{`{{${n}}}`}</code>
                            {(d ? d.required : true)
                              ? <span className="text-[11px] font-medium text-[var(--error)]">required</span>
                              : <span className="text-[11px] text-[var(--text-muted)]">optional</span>}
                            {d?.description && <span className="text-[11px] text-[var(--text-muted)]">· {d.description}</span>}
                          </Label>
                          <Textarea
                            rows={n.includes("text") || n.includes("doc") ? 5 : 2}
                            value={values[n] ?? ""}
                            placeholder={d?.defaultValue ? `default: ${d.defaultValue}` : ""}
                            onChange={(e) => setValues({ ...values, [n]: e.target.value })}
                          />
                        </div>
                      );
                    })}
                  </div>
                )}

                <div className="space-y-2">
                  <SectionLabel>Output format</SectionLabel>
                  <div className="flex items-center gap-4">
                    <label className="inline-flex items-center gap-1.5 text-[13px] cursor-pointer">
                      <input
                        type="radio"
                        checked={format === "TEXT"}
                        onChange={() => {
                          setFormat("TEXT");
                          setSchemaText("");
                          setSchemaCheck(null);
                        }}
                        className="accent-[var(--accent)]"
                      />
                      Text
                    </label>
                    <label className="inline-flex items-center gap-1.5 text-[13px] cursor-pointer">
                      <input
                        type="radio"
                        checked={format === "JSON"}
                        onChange={() => setFormat("JSON")}
                        className="accent-[var(--accent)]"
                      />
                      JSON
                    </label>
                  </div>
                </div>

                {format === "JSON" && (
                  <div className="space-y-3">
                    <SchemaFromExample onSchema={(t) => { setSchemaText(t); setSchemaCheck(null); }} />
                    <div>
                      <Label htmlFor="pg-schema">JSON Schema (optional, draft 2020-12)</Label>
                      <Textarea
                        id="pg-schema"
                        mono
                        rows={7}
                        value={schemaText}
                        onChange={(e) => { setSchemaText(e.target.value); setSchemaCheck(null); }}
                        placeholder='{"type":"object","properties":{...}}'
                      />
                      <div className="mt-2 flex flex-wrap items-center gap-2">
                        <Button
                          size="sm"
                          variant="outline"
                          onClick={async () => {
                            try {
                              setSchemaCheck(await post("/api/json/check-schema", JSON.parse(schemaText || "null")));
                            } catch (e) {
                              setSchemaCheck({ valid: false, problems: [(e as Error).message] });
                            }
                          }}
                        >
                          Check schema
                        </Button>
                        {schemaCheck && (schemaCheck.valid ? (
                          <span className="inline-flex items-center gap-1 text-[12px] text-[var(--success)]">
                            <CheckCircle2 className="h-3.5 w-3.5" /> Schema is valid
                          </span>
                        ) : (
                          <span className="inline-flex items-center gap-1 text-[12px] text-[var(--error)]">
                            <ShieldAlert className="h-3.5 w-3.5" /> {schemaCheck.problems.join("; ")}
                          </span>
                        ))}
                      </div>
                      {prompt && (
                        <p className="mt-1.5 text-[11.5px] text-[var(--text-muted)] mb-0">
                          Authors can override format/schema per run; consumers use the approved version's locked settings.
                        </p>
                      )}
                    </div>
                  </div>
                )}
              </>
            )}
          </CardContent>
        </Card>

        <Card>
          <CardHeader className="border-b border-[var(--border)] pb-3">
            <CardTitle>Models</CardTitle>
          </CardHeader>
          <CardContent className="space-y-4">
            {usableModels.length > 0 ? (
              <ModelPicker models={models.data ?? []} selected={selected} onChange={setSelected} max={6} />
            ) : (
              <NoModels admin={has("ADMIN")} />
            )}

            {selected.length === 0 && usableModels.length > 0 && (
              <div className="text-[12px] text-[var(--text-muted)]">
                Select models to run. Pick two or more to compare outputs side by side.
              </div>
            )}
            {selected.length === 1 && (
              <div className="text-[12px] text-[var(--text-muted)]">Add another model to compare side by side.</div>
            )}

            <DetailModePicker value={detail} onChange={setDetail} format={format} disabled={streaming} />

            <CostEstimate body={missing.length > 0 ? null : estimateBody} disabled={streaming} />

            {overLimit.length > 0 && (
              <Alert tone="warn">
                Estimated input (~{overLimit[0].tokens.toLocaleString()} tokens) plus max output exceeds the configured context window for{" "}
                <span className="font-medium">
                  {overLimit.map((e) => `${e.displayName} (${e.contextWindowTokens.toLocaleString()} tok)`).join(", ")}
                </span>
                . Those runs will fail pre-flight unless you shorten the prompt or raise the limit in Model Registry.
              </Alert>
            )}

            {missing.length > 0 && (
              <Alert tone="warn">Missing values: {missing.map((m) => `{{${m}}}`).join(", ")}</Alert>
            )}

            <ErrorBox error={error} />

            <div className="flex gap-2">
              <Button
                variant="default"
                className="flex-1"
                disabled={busy || streaming || selected.length === 0 || (!prompt && !template.trim()) || (!prompt && !canAdhoc)}
                onClick={run}
              >
                <Play className="h-3.5 w-3.5" />
                <span>
                  {busy
                    ? "Starting…"
                    : streaming
                      ? "Streaming…"
                      : `Run on ${selected.length} model${selected.length === 1 ? "" : "s"}`}
                </span>
              </Button>
              {streaming && (
                <Button variant="outline" onClick={cancelStream}>
                  <Square className="h-3.5 w-3.5" />
                  <span>Cancel</span>
                </Button>
              )}
            </div>

            {me?.executionMode === "DEMO" && (
              <div className="text-[11.5px] text-[var(--text-muted)]">
                Demo tip: include <code>[[demo:flaky:anthropic]]</code> in a variable to test partial failure and single-model retry.
              </div>
            )}
          </CardContent>
        </Card>
      </div>

      {exp && (
        <ExperimentResults
          key={exp.id}
          experimentId={exp.id}
          initial={exp}
          streaming={streaming}
          onCancelStream={streaming ? cancelStream : undefined}
        />
      )}
    </div>
  );
}
