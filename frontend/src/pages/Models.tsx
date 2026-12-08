import { useState } from "react";
import { Activity, AlertTriangle, DollarSign, ExternalLink, Pencil, Plus, RefreshCw, ShieldCheck } from "lucide-react";
import { get, patch, post } from "../api";
import { useAuth } from "../auth";
import { Alert } from "../components/ui/alert";
import { Badge as UiBadge, ProviderBadge } from "../components/ui/badge";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle, SectionLabel } from "../components/ui/card";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "../components/ui/dialog";
import { Input, Label } from "../components/ui/input";
import { NativeSelect } from "../components/ui/select";
import { TableSkeleton } from "../components/ui/skeleton";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";
import { useToast } from "../components/ui/toast";
import { cn } from "../lib/utils";
import type { LiteLlmImportResult, LiteLlmPreviewResult, Model, ModelHealthReport, Pricing, SyncResult } from "../types";
import { Badge, ErrorBox, NoModels, Spinner, fmtDate, fmtNum, useLoad } from "../ui";

interface Provider {
  code: string;
  display_name: string;
  base_url: string | null;
  api_key_env_var: string;
  enabled: boolean;
  docs_url: string | null;
  credentialConfigured: boolean;
  pinnedModels: string[];
}

const SOURCE_LABEL: Record<Model["source"], { label: string; title: string }> = {
  DISCOVERED: { label: "FROM KEY", title: "Listed by the provider for your API key" },
  CONFIGURED: { label: "PINNED", title: "Named in OPENAI_MODELS / ANTHROPIC_MODELS" },
  MANUAL: { label: "MANUAL", title: "Added by an admin on this page" },
};
const SYNC_TONE: Record<string, string> = { OK: "ok", WARNING: "warn", ERROR: "bad", NO_KEY: "muted" };

const usd = (n: number | null | undefined) => (n === null || n === undefined ? "—" : `$${Number(n)}`);

const PRICE_SOURCE_META: Record<string, { label: string; tone: "success" | "accent" | "neutral"; title: string }> = {
  COMMUNITY: {
    label: "community source",
    tone: "accent",
    title: "Imported from LiteLLM model_prices_and_context_window.json",
  },
  CATALOG: {
    label: "bundled catalog",
    tone: "neutral",
    title: "Pre-filled from PromptLab bundled catalog",
  },
  ADMIN: {
    label: "admin",
    tone: "success",
    title: "Entered manually by an admin (protected from automatic overwrites)",
  },
};

function PriceSourceTag({ pricing }: { pricing: Pricing | null }) {
  if (!pricing) {
    return <span className="text-[11.5px] text-[var(--text-muted)]">price not set</span>;
  }
  const meta = PRICE_SOURCE_META[pricing.priceSource] ?? PRICE_SOURCE_META.ADMIN;
  return (
    <div className="space-y-0.5">
      <UiBadge tone={meta.tone} title={meta.title}>
        {meta.label}
      </UiBadge>
      {pricing.verifiedOn && (
        <div className="font-mono text-[10.5px] text-[var(--text-muted)]">{pricing.verifiedOn}</div>
      )}
    </div>
  );
}

export default function Models() {
  const { has } = useAuth();
  const toast = useToast();
  const admin = has("ADMIN");
  const models = useLoad(() => get<Model[]>("/api/models", { includeDisabled: admin }), [admin]);
  const providers = useLoad(() => get<Provider[]>("/api/providers"), []);
  const lastSync = useLoad(() => get<SyncResult | undefined>("/api/models/sync"), []);
  const [syncing, setSyncing] = useState(false);
  const [loadingPrices, setLoadingPrices] = useState(false);
  const [applyingPrices, setApplyingPrices] = useState(false);
  const [checkingHealth, setCheckingHealth] = useState(false);
  const [disablingFailing, setDisablingFailing] = useState(false);
  const [healthReport, setHealthReport] = useState<ModelHealthReport | null>(null);
  const [pricePreview, setPricePreview] = useState<LiteLlmPreviewResult | null>(null);
  const [overwriteAdmin, setOverwriteAdmin] = useState(false);
  const [pricingTick, setPricingTick] = useState(0);
  const [selected, setSelected] = useState<number | null>(null);
  const [editing, setEditing] = useState<Model | "new" | null>(null);
  const [error, setError] = useState<unknown>(null);

  const toggleProvider = async (p: Provider) => {
    try {
      providers.setData(await patch<Provider[]>(`/api/providers/${p.code}`, { enabled: !p.enabled }));
      toast.success(`${p.display_name} ${p.enabled ? "disabled" : "enabled"}`);
    } catch (e) {
      setError(e);
    }
  };

  const refresh = async () => {
    setSyncing(true);
    setError(null);
    try {
      lastSync.setData(await post<SyncResult>("/api/models/sync"));
      models.reload();
      providers.reload();
      toast.success("Model catalog refreshed from configured API keys");
    } catch (e) {
      setError(e);
    } finally {
      setSyncing(false);
    }
  };

  const openPricePreview = async () => {
    setLoadingPrices(true);
    setError(null);
    setOverwriteAdmin(false);
    try {
      const preview = await post<LiteLlmPreviewResult>("/api/pricing/litellm/preview", { refreshRemote: true });
      setPricePreview(preview);
    } catch (e) {
      setError(e);
    } finally {
      setLoadingPrices(false);
    }
  };

  const applyPriceImport = async () => {
    setApplyingPrices(true);
    setError(null);
    try {
      const res = await post<LiteLlmImportResult>("/api/pricing/litellm/import", {
        overwriteAdmin,
        useRemote: pricePreview?.sourceMode !== "BUNDLED",
      });
      setPricePreview(null);
      models.reload();
      setPricingTick((t) => t + 1);
      toast.success(
        "Community prices imported",
        `${res.updatedCount} updated, ${res.skippedAdminCount} admin-protected skipped`
      );
    } catch (e) {
      setError(e);
    } finally {
      setApplyingPrices(false);
    }
  };

  const runHealthCheck = async (disableFailing = false) => {
    setCheckingHealth(true);
    setError(null);
    try {
      const report = await post<ModelHealthReport>("/api/models/health-check", { disableFailing });
      setHealthReport(report);
      if (disableFailing && report.disabledCount > 0) {
        models.reload();
        toast.info("Disabled failing models", `${report.disabledCount} model(s) hidden from pickers`);
      }
    } catch (e) {
      setError(e);
    } finally {
      setCheckingHealth(false);
    }
  };

  const disableFailedModels = async () => {
    if (!healthReport) return;
    const failing = healthReport.results.filter((r) => !r.ok && !r.disabled);
    if (failing.length === 0) return;
    setDisablingFailing(true);
    setError(null);
    try {
      await Promise.all(failing.map((r) => patch(`/api/models/${r.modelId}`, { enabled: false })));
      setHealthReport({
        ...healthReport,
        disabledCount: healthReport.disabledCount + failing.length,
        results: healthReport.results.map((r) => (!r.ok ? { ...r, disabled: true } : r)),
      });
      models.reload();
      toast.success("Failing models disabled", `${failing.length} model(s) removed from Playground and Compare Chat`);
    } catch (e) {
      setError(e);
    } finally {
      setDisablingFailing(false);
    }
  };

  const usableCount = (models.data ?? []).filter((m) => m.usable).length;

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div className="space-y-1">
          <h2 className="font-serif text-[22px] font-semibold tracking-tight text-[var(--text)]">
            Model Registry
          </h2>
          <p className="max-w-3xl text-[13px] leading-relaxed text-[var(--text-muted)]">
            No model names are hardcoded. When the backend starts (and when refreshed), it asks configured providers
            which models your keys can access. Pricing changes create versioned rates so past runs preserve exact costs.
          </p>
        </div>

        {admin && (
          <div className="flex flex-wrap items-center gap-2">
            <Button disabled={syncing} onClick={refresh}>
              <RefreshCw className={cn("h-3.5 w-3.5", syncing && "animate-spin")} />
              {syncing ? "Asking providers…" : "Refresh from API keys"}
            </Button>
            <Button variant="outline" disabled={loadingPrices} onClick={openPricePreview}>
              <DollarSign className={cn("h-3.5 w-3.5", loadingPrices && "animate-pulse")} />
              {loadingPrices ? "Loading LiteLLM…" : "Refresh prices"}
            </Button>
            <Button variant="outline" disabled={checkingHealth} onClick={() => void runHealthCheck(false)}>
              <Activity className={cn("h-3.5 w-3.5", checkingHealth && "animate-pulse")} />
              {checkingHealth ? "Checking models…" : "Check models"}
            </Button>
            <Button variant="outline" onClick={() => setEditing("new")}>
              <Plus className="h-3.5 w-3.5" />
              Add model by hand
            </Button>
          </div>
        )}
      </div>

      <ErrorBox error={error ?? models.error ?? providers.error} onClose={() => setError(null)} />

      <Card>
        <CardHeader>
          <SectionLabel>Connections</SectionLabel>
          <CardTitle>Providers</CardTitle>
          <CardDescription>
            API keys are read only on the backend from environment variables and never exposed to the browser.
          </CardDescription>
        </CardHeader>
        <CardContent className="space-y-3 p-0 pb-4">
          {providers.loading && !providers.data ? (
            <div className="px-4">
              <TableSkeleton rows={3} cols={5} />
            </div>
          ) : (
            <Table>
              <TableHeader>
                <TableRow className="hover:bg-transparent">
                  <TableHead>Provider</TableHead>
                  <TableHead>API key (.env)</TableHead>
                  <TableHead>Credential</TableHead>
                  <TableHead>Last refresh</TableHead>
                  <TableHead>Status</TableHead>
                  {admin && <TableHead className="text-right">Action</TableHead>}
                </TableRow>
              </TableHeader>
              <TableBody>
                {(providers.data ?? []).map((p) => {
                  const r = lastSync.data?.providers.find((x) => x.provider === p.code);
                  return (
                    <TableRow key={p.code}>
                      <TableCell>
                        <div className="flex items-center gap-2">
                          <ProviderBadge providerCode={p.code} />
                          <span className="font-medium text-[var(--text)]">{p.display_name}</span>
                        </div>
                      </TableCell>
                      <TableCell>
                        <code className="rounded bg-[var(--panel-subtle)] px-1.5 py-0.5 font-mono text-[11.5px] text-[var(--text)]">
                          {p.api_key_env_var}
                        </code>
                        {p.pinnedModels?.length > 0 && (
                          <div className="mt-1 text-[11.5px] text-[var(--text-muted)]">
                            pinned: <span className="font-mono">{p.pinnedModels.join(", ")}</span>
                          </div>
                        )}
                      </TableCell>
                      <TableCell>
                        {p.credentialConfigured ? (
                          <Badge value="SET" tone="ok" />
                        ) : (
                          <Badge value="NOT SET" tone="warn" />
                        )}
                      </TableCell>
                      <TableCell className="text-[12px]">
                        {r ? (
                          <div className="space-y-0.5">
                            <div className="flex flex-wrap items-center gap-1.5">
                              <Badge value={r.status} tone={SYNC_TONE[r.status]} />
                              <span className="text-[var(--text)]">{r.message}</span>
                            </div>
                            {r.keyConfigured && r.status !== "ERROR" && (
                              <div className="font-mono text-[11px] text-[var(--text-muted)]">
                                {r.found} offered · {r.added} new · {r.markedUnavailable} removed · {r.priced} priced
                              </div>
                            )}
                          </div>
                        ) : (
                          <span className="text-[var(--text-muted)]">Not run yet</span>
                        )}
                      </TableCell>
                      <TableCell>
                        {p.enabled ? (
                          <Badge value="ENABLED" tone="ok" />
                        ) : (
                          <Badge value="DISABLED" tone="muted" />
                        )}
                      </TableCell>
                      {admin && (
                        <TableCell className="text-right">
                          <Button size="sm" variant="outline" onClick={() => toggleProvider(p)}>
                            {p.enabled ? "Disable" : "Enable"}
                          </Button>
                        </TableCell>
                      )}
                    </TableRow>
                  );
                })}
              </TableBody>
            </Table>
          )}
          {lastSync.data && (
            <div className="px-4 text-[12px] text-[var(--text-muted)]">
              Last refresh: {fmtDate(lastSync.data.finishedAt)}.
            </div>
          )}
        </CardContent>
      </Card>

      {editing && (
        <ModelForm
          model={editing === "new" ? null : editing}
          providers={providers.data ?? []}
          onDone={(m) => {
            setEditing(null);
            if (m) {
              models.reload();
              setSelected(m.id);
              toast.success("Model saved");
            }
          }}
        />
      )}

      <Card>
        <CardHeader>
          <SectionLabel>Catalog</SectionLabel>
          <CardTitle>Models</CardTitle>
        </CardHeader>
        <CardContent className="p-0">
          {models.loading && !models.data ? (
            <div className="p-4">
              <TableSkeleton rows={6} cols={8} />
            </div>
          ) : models.data && usableCount === 0 ? (
            <div className="p-4">
              <NoModels admin={admin} />
            </div>
          ) : models.data && models.data.length > 0 ? (
            <Table>
              <TableHeader>
                <TableRow className="hover:bg-transparent">
                  <TableHead>Model</TableHead>
                  <TableHead>Provider</TableHead>
                  <TableHead className="text-right">Input / MTok</TableHead>
                  <TableHead className="text-right">Output / MTok</TableHead>
                  <TableHead className="text-right">Cached input</TableHead>
                  <TableHead>Price source</TableHead>
                  <TableHead>Long context</TableHead>
                  <TableHead>Structured output</TableHead>
                  <TableHead>Source</TableHead>
                  <TableHead>Status</TableHead>
                  <TableHead className="text-right">Actions</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {(models.data ?? []).map((m) => {
                  const p = m.activePricing;
                  return (
                    <TableRow
                      key={m.id}
                      className={cn(
                        selected === m.id && "bg-[var(--accent-soft)]/50",
                        !m.usable && "opacity-60"
                      )}
                    >
                      <TableCell>
                        <div className="font-medium text-[var(--text)]">{m.displayName}</div>
                        <div className="font-mono text-[11px] text-[var(--text-muted)]">{m.modelIdentifier}</div>
                      </TableCell>
                      <TableCell>
                        <ProviderBadge providerCode={m.providerCode} />
                      </TableCell>
                      <TableCell className="text-right font-mono text-[12px] tabular-nums">
                        {p ? (
                          usd(p.inputPricePerMtok)
                        ) : (
                          <span
                            className="font-sans text-[11.5px] text-[var(--text-muted)]"
                            title="Runs still work; tokens are tracked and cost shows once a price is added"
                          >
                            price not set
                          </span>
                        )}
                      </TableCell>
                      <TableCell className="text-right font-mono text-[12px] tabular-nums">
                        {p ? usd(p.outputPricePerMtok) : <span className="font-sans text-[11.5px] text-[var(--text-muted)]">price not set</span>}
                      </TableCell>
                      <TableCell className="text-right font-mono text-[12px] tabular-nums">
                        {usd(p?.cachedInputPricePerMtok)}
                      </TableCell>
                      <TableCell>
                        <PriceSourceTag pricing={p} />
                      </TableCell>
                      <TableCell className="font-mono text-[11.5px] tabular-nums text-[var(--text-muted)]">
                        {p?.longContextThresholdTokens
                          ? `>${fmtNum(p.longContextThresholdTokens)} tok: ${usd(p.longInputPricePerMtok)} / ${usd(
                              p.longOutputPricePerMtok
                            )}`
                          : "—"}
                      </TableCell>
                      <TableCell className="text-[12px] text-[var(--text-muted)]">
                        {m.supportsNativeJsonSchema
                          ? "Native schema"
                          : m.supportsJsonMode
                            ? "JSON mode"
                            : "Prompt only"}
                      </TableCell>
                      <TableCell>
                        <UiBadge tone="neutral" mono>
                          <span title={SOURCE_LABEL[m.source]?.title}>
                            {SOURCE_LABEL[m.source]?.label ?? m.source}
                          </span>
                        </UiBadge>
                      </TableCell>
                      <TableCell>
                        {!m.available ? (
                          <Badge
                            value="NOT OFFERED"
                            tone="warn"
                            title="The provider key is missing or no longer lists this model"
                          />
                        ) : m.enabled ? (
                          <Badge value="ENABLED" tone="ok" />
                        ) : (
                          <Badge value="DISABLED" tone="muted" />
                        )}
                      </TableCell>
                      <TableCell className="text-right">
                        <div className="flex justify-end gap-1.5">
                          <Button
                            size="sm"
                            variant={selected === m.id ? "default" : "outline"}
                            onClick={() => setSelected(selected === m.id ? null : m.id)}
                          >
                            <DollarSign className="h-3 w-3" />
                            Pricing
                          </Button>
                          {admin && (
                            <Button size="sm" variant="outline" onClick={() => setEditing(m)}>
                              <Pencil className="h-3 w-3" />
                              Edit
                            </Button>
                          )}
                        </div>
                      </TableCell>
                    </TableRow>
                  );
                })}
              </TableBody>
            </Table>
          ) : null}
        </CardContent>
      </Card>

      {selected !== null && <PricingPanel modelId={selected} admin={admin} reloadKey={pricingTick} onChanged={models.reload} />}

      <Dialog open={pricePreview !== null} onOpenChange={(open) => { if (!open && !applyingPrices) setPricePreview(null); }}>
        <DialogContent className="max-w-4xl max-h-[85vh] overflow-hidden flex flex-col">
          <DialogHeader>
            <DialogTitle>LiteLLM community pricing preview</DialogTitle>
            <DialogDescription>
              Review current vs. imported rates and context limits from LiteLLM before saving new pricing versions.
              Imported prices are labelled <span className="font-medium text-[var(--text)]">community source</span>.
            </DialogDescription>
          </DialogHeader>

          {pricePreview && (
            <div className="mt-3 flex flex-1 flex-col gap-3 overflow-hidden">
              <div className="flex flex-wrap items-center justify-between gap-2 text-[12px] text-[var(--text-muted)]">
                <div className="flex flex-wrap items-center gap-2">
                  <UiBadge tone={pricePreview.sourceMode === "REMOTE" ? "success" : "warning"}>
                    {pricePreview.sourceMode === "REMOTE"
                      ? "Live GitHub snapshot"
                      : pricePreview.sourceMode === "BUNDLED_FALLBACK"
                        ? "Bundled fallback"
                        : "Bundled snapshot"}
                  </UiBadge>
                  <span>{fmtNum(pricePreview.catalogSize)} models indexed</span>
                  <span className="font-mono">Verified {pricePreview.verifiedOn}</span>
                </div>
                <label className="inline-flex cursor-pointer items-center gap-2 text-[12.5px] text-[var(--text)] select-none">
                  <input
                    type="checkbox"
                    checked={overwriteAdmin}
                    onChange={(e) => setOverwriteAdmin(e.target.checked)}
                    className="h-3.5 w-3.5 accent-[var(--accent)]"
                  />
                  <span>Overwrite admin-entered prices</span>
                </label>
              </div>

              {pricePreview.warning && (
                <Alert tone="warn">
                  <div className="flex items-center gap-2 text-[12px]">
                    <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
                    <span>{pricePreview.warning}</span>
                  </div>
                </Alert>
              )}

              <div className="flex-1 overflow-auto rounded-[8px] border border-[var(--border)]">
                <Table>
                  <TableHeader>
                    <TableRow className="hover:bg-transparent">
                      <TableHead>Model</TableHead>
                      <TableHead>Current price / limits</TableHead>
                      <TableHead>Community source price / limits</TableHead>
                      <TableHead>Action</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    {pricePreview.items.map((item) => {
                      const protectedAdmin = item.adminEntered && !overwriteAdmin;
                      const willApply =
                        item.imported !== null &&
                        item.action !== "UNMATCHED" &&
                        item.action !== "UNCHANGED" &&
                        !protectedAdmin;
                      const willOverwrite = item.adminEntered && overwriteAdmin && item.imported !== null;
                      return (
                        <TableRow key={item.modelId}>
                          <TableCell>
                            <div className="font-medium text-[var(--text)]">{item.displayName}</div>
                            <div className="font-mono text-[11px] text-[var(--text-muted)]">{item.modelIdentifier}</div>
                            {item.matchedKey && (
                              <div className="font-mono text-[10.5px] text-[var(--accent)]">
                                matched: {item.matchedKey}
                              </div>
                            )}
                          </TableCell>
                          <TableCell className="font-mono text-[11.5px] tabular-nums">
                            {item.current.inputPricePerMtok !== null ? (
                              <div className="space-y-0.5">
                                <div>
                                  {usd(item.current.inputPricePerMtok)} / {usd(item.current.outputPricePerMtok)} MTok
                                </div>
                                {item.current.priceSource && (
                                  <div className="text-[10.5px] text-[var(--text-muted)]">
                                    {PRICE_SOURCE_META[item.current.priceSource]?.label ?? item.current.priceSource}
                                    {item.current.version ? ` v${item.current.version}` : ""}
                                  </div>
                                )}
                              </div>
                            ) : (
                              <span className="font-sans text-[var(--text-muted)]">price not set</span>
                            )}
                            <div className="text-[10.5px] text-[var(--text-muted)]">
                              ctx {fmtNum(item.current.contextWindowTokens)} · out {fmtNum(item.current.maxOutputTokens)}
                            </div>
                          </TableCell>
                          <TableCell className="font-mono text-[11.5px] tabular-nums">
                            {item.imported ? (
                              <div className="space-y-0.5">
                                <div>
                                  {usd(item.imported.inputPricePerMtok)} / {usd(item.imported.outputPricePerMtok)} MTok
                                </div>
                                {item.imported.cachedInputPricePerMtok !== null && (
                                  <div className="text-[10.5px] text-[var(--text-muted)]">
                                    cached {usd(item.imported.cachedInputPricePerMtok)}
                                  </div>
                                )}
                                <div className="text-[10.5px] text-[var(--text-muted)]">
                                  ctx {fmtNum(item.imported.contextWindowTokens)} · out {fmtNum(item.imported.maxOutputTokens)}
                                </div>
                              </div>
                            ) : (
                              <span className="font-sans text-[var(--text-muted)]">No LiteLLM match (price not set)</span>
                            )}
                          </TableCell>
                          <TableCell>
                            {item.action === "UNMATCHED" ? (
                              <UiBadge tone="muted">Unmatched</UiBadge>
                            ) : protectedAdmin ? (
                              <UiBadge tone="success" title="Protected because an admin set this price">
                                <ShieldCheck className="h-3 w-3" />
                                Admin protected
                              </UiBadge>
                            ) : willOverwrite ? (
                              <UiBadge tone="warning">Overwrite (new version)</UiBadge>
                            ) : willApply ? (
                              <UiBadge tone="accent">
                                {item.action === "CREATE" ? "Add community price" : "New version"}
                              </UiBadge>
                            ) : (
                              <UiBadge tone="muted">Up to date</UiBadge>
                            )}
                          </TableCell>
                        </TableRow>
                      );
                    })}
                  </TableBody>
                </Table>
              </div>
            </div>
          )}

          <DialogFooter>
            <Button variant="outline" disabled={applyingPrices} onClick={() => setPricePreview(null)}>
              Cancel
            </Button>
            <Button
              disabled={
                applyingPrices ||
                !pricePreview ||
                pricePreview.items.every(
                  (i) => i.action === "UNMATCHED" || i.action === "UNCHANGED" || (i.adminEntered && !overwriteAdmin)
                )
              }
              onClick={applyPriceImport}
            >
              {applyingPrices ? "Importing…" : "Apply community prices"}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog open={healthReport !== null} onOpenChange={(open) => { if (!open && !checkingHealth && !disablingFailing) setHealthReport(null); }}>
        <DialogContent className="max-w-3xl max-h-[85vh] overflow-hidden flex flex-col">
          <DialogHeader>
            <DialogTitle>Model health check</DialogTitle>
            <DialogDescription>
              Probes enabled models in {healthReport?.executionMode ?? ""} mode. Failing models can be disabled so they
              do not appear in Playground or Compare Chat pickers.
            </DialogDescription>
          </DialogHeader>

          {healthReport && (
            <div className="mt-3 flex flex-1 flex-col gap-3 overflow-hidden">
              <div className="flex flex-wrap items-center gap-2 text-[12px] text-[var(--text-muted)]">
                <UiBadge tone="success">{healthReport.healthyCount} working</UiBadge>
                {healthReport.failingCount > 0 && (
                  <UiBadge tone="error">{healthReport.failingCount} failing</UiBadge>
                )}
                {healthReport.disabledCount > 0 && (
                  <UiBadge tone="muted">{healthReport.disabledCount} disabled</UiBadge>
                )}
              </div>

              <div className="flex-1 overflow-auto rounded-[8px] border border-[var(--border)]">
                <Table>
                  <TableHeader>
                    <TableRow className="hover:bg-transparent">
                      <TableHead>Model</TableHead>
                      <TableHead>Status</TableHead>
                      <TableHead className="text-right">Latency</TableHead>
                      <TableHead>Details</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    {healthReport.results.map((r) => (
                      <TableRow key={r.modelId}>
                        <TableCell>
                          <div className="font-medium text-[var(--text)]">{r.displayName}</div>
                          <div className="font-mono text-[11px] text-[var(--text-muted)]">{r.modelIdentifier}</div>
                        </TableCell>
                        <TableCell>
                          {r.ok ? (
                            <UiBadge tone="success">Working</UiBadge>
                          ) : r.disabled ? (
                            <UiBadge tone="muted">Disabled</UiBadge>
                          ) : (
                            <UiBadge tone="error">{r.errorType ?? "FAILED"}</UiBadge>
                          )}
                        </TableCell>
                        <TableCell className="text-right font-mono text-[11.5px] tabular-nums text-[var(--text-muted)]">
                          {r.latencyMs !== null ? `${fmtNum(r.latencyMs)} ms` : "—"}
                        </TableCell>
                        <TableCell className="text-[12px] text-[var(--text-muted)]">
                          {r.ok ? "Responded cleanly" : r.errorMessage ?? "Request failed"}
                        </TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              </div>
            </div>
          )}

          <DialogFooter>
            <Button variant="outline" disabled={checkingHealth || disablingFailing} onClick={() => void runHealthCheck(false)}>
              {checkingHealth ? "Checking…" : "Re-check"}
            </Button>
            {healthReport && healthReport.results.some((r) => !r.ok && !r.disabled) && (
              <Button disabled={disablingFailing || checkingHealth} onClick={() => void disableFailedModels()}>
                {disablingFailing ? "Disabling…" : "Disable failing models"}
              </Button>
            )}
            <Button variant="outline" disabled={checkingHealth || disablingFailing} onClick={() => setHealthReport(null)}>
              Close
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  );
}

function ModelForm({
  model,
  providers,
  onDone,
}: {
  model: Model | null;
  providers: Provider[];
  onDone: (m: Model | null) => void;
}) {
  const [f, setF] = useState({
    providerCode: model?.providerCode ?? providers[0]?.code ?? "openai",
    modelIdentifier: model?.modelIdentifier ?? "",
    displayName: model?.displayName ?? "",
    supportsNativeJsonSchema: model?.supportsNativeJsonSchema ?? false,
    supportsJsonMode: model?.supportsJsonMode ?? false,
    supportsEffort: model?.supportsEffort ?? false,
    contextWindowTokens: model?.contextWindowTokens ?? 128000,
    maxOutputTokens: model?.maxOutputTokens ?? 8192,
    enabled: model?.enabled ?? true,
    notes: model?.notes ?? "",
  });
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const set = (k: string, v: unknown) => setF((x) => ({ ...x, [k]: v }));

  const save = async () => {
    if (!Number.isFinite(f.contextWindowTokens) || f.contextWindowTokens <= 0 || !Number.isFinite(f.maxOutputTokens) || f.maxOutputTokens <= 0) {
      setError(new Error("Context window and max output tokens must be positive numbers."));
      return;
    }
    if (f.maxOutputTokens > f.contextWindowTokens) {
      setError(new Error("Max output tokens cannot exceed context window tokens."));
      return;
    }
    setError(null);
    setBusy(true);
    try {
      const m = model ? await patch<Model>(`/api/models/${model.id}`, f) : await post<Model>("/api/models", f);
      onDone(m);
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Card>
      <CardHeader>
        <SectionLabel>Registry entry</SectionLabel>
        <CardTitle>{model ? `Edit ${model.displayName}` : "Add model"}</CardTitle>
      </CardHeader>
      <CardContent className="space-y-4">
        <ErrorBox error={error} />
        <div className="grid gap-3 md:grid-cols-2">
          <div>
            <Label>Provider</Label>
            <NativeSelect
              value={f.providerCode}
              disabled={!!model}
              onChange={(e) => set("providerCode", e.target.value)}
            >
              {providers.map((p) => (
                <option key={p.code} value={p.code}>
                  {p.display_name}
                </option>
              ))}
            </NativeSelect>
          </div>
          <div>
            <Label>Model ID (exact provider identifier)</Label>
            <Input
              mono
              value={f.modelIdentifier}
              disabled={!!model}
              onChange={(e) => set("modelIdentifier", e.target.value)}
              placeholder="Exact ID from your provider's model list"
            />
          </div>
          <div>
            <Label>Display name</Label>
            <Input value={f.displayName} onChange={(e) => set("displayName", e.target.value)} />
          </div>
          <div>
            <Label>Notes</Label>
            <Input value={f.notes} onChange={(e) => set("notes", e.target.value)} />
          </div>
          <div>
            <Label>Context window (tokens)</Label>
            <Input
              mono
              type="number"
              min={1}
              value={f.contextWindowTokens || ""}
              onChange={(e) => set("contextWindowTokens", Number(e.target.value))}
            />
          </div>
          <div>
            <Label>Max output tokens</Label>
            <Input
              mono
              type="number"
              min={1}
              value={f.maxOutputTokens || ""}
              onChange={(e) => set("maxOutputTokens", Number(e.target.value))}
            />
          </div>
        </div>

        <div className="flex flex-wrap gap-4 text-[12.5px] text-[var(--text)]">
          <label className="flex cursor-pointer items-center gap-2 select-none">
            <input
              type="checkbox"
              className="h-3.5 w-3.5 rounded accent-[var(--accent)]"
              checked={f.supportsNativeJsonSchema}
              onChange={(e) => set("supportsNativeJsonSchema", e.target.checked)}
            />
            Native JSON schema
          </label>
          <label className="flex cursor-pointer items-center gap-2 select-none">
            <input
              type="checkbox"
              className="h-3.5 w-3.5 rounded accent-[var(--accent)]"
              checked={f.supportsJsonMode}
              onChange={(e) => set("supportsJsonMode", e.target.checked)}
            />
            JSON mode
          </label>
          <label
            className="flex cursor-pointer items-center gap-2 select-none"
            title="Anthropic models that accept output_config.effort"
          >
            <input
              type="checkbox"
              className="h-3.5 w-3.5 rounded accent-[var(--accent)]"
              checked={f.supportsEffort}
              onChange={(e) => set("supportsEffort", e.target.checked)}
            />
            Effort setting
          </label>
          <label className="flex cursor-pointer items-center gap-2 select-none">
            <input
              type="checkbox"
              className="h-3.5 w-3.5 rounded accent-[var(--accent)]"
              checked={f.enabled}
              onChange={(e) => set("enabled", e.target.checked)}
            />
            Enabled
          </label>
        </div>

        {!model && (
          <Alert tone="info">
            Usually not needed: models your API key lists are discovered automatically. Use this for custom gateways or
            unlisted model IDs.
          </Alert>
        )}

        <div className="flex items-center gap-2">
          <Button disabled={busy} onClick={save}>
            {busy ? "Saving…" : "Save"}
          </Button>
          <Button variant="outline" onClick={() => onDone(null)}>
            Cancel
          </Button>
        </div>
      </CardContent>
    </Card>
  );
}

function PricingPanel({
  modelId,
  admin,
  reloadKey,
  onChanged,
}: {
  modelId: number;
  admin: boolean;
  reloadKey: number;
  onChanged: () => void;
}) {
  const toast = useToast();
  const history = useLoad(() => get<Pricing[]>(`/api/models/${modelId}/pricing`), [modelId, reloadKey]);
  const blank = {
    inputPricePerMtok: "",
    outputPricePerMtok: "",
    cachedInputPricePerMtok: "",
    longContextThresholdTokens: "",
    longInputPricePerMtok: "",
    longOutputPricePerMtok: "",
    sourceUrl: "",
    verifiedOn: new Date().toISOString().slice(0, 10),
    notes: "",
  };
  const [f, setF] = useState(blank);
  const [error, setError] = useState<unknown>(null);
  const num = (s: string) => (s.trim() === "" ? null : Number(s));

  const add = async () => {
    try {
      await post(`/api/models/${modelId}/pricing`, {
        inputPricePerMtok: num(f.inputPricePerMtok),
        outputPricePerMtok: num(f.outputPricePerMtok),
        cachedInputPricePerMtok: num(f.cachedInputPricePerMtok),
        longContextThresholdTokens: num(f.longContextThresholdTokens),
        longInputPricePerMtok: num(f.longInputPricePerMtok),
        longOutputPricePerMtok: num(f.longOutputPricePerMtok),
        sourceUrl: f.sourceUrl || null,
        verifiedOn: f.verifiedOn || null,
        notes: f.notes || null,
      });
      setF(blank);
      toast.success("New pricing version added");
      history.reload();
      onChanged();
    } catch (e) {
      setError(e);
    }
  };

  return (
    <Card>
      <CardHeader>
        <SectionLabel>Billing versions</SectionLabel>
        <CardTitle>Pricing history</CardTitle>
      </CardHeader>
      <CardContent className="space-y-5 p-0 pb-5">
        <div className="px-5">
          <ErrorBox error={error ?? history.error} onClose={() => setError(null)} />
        </div>
        {history.loading ? (
          <div className="px-5">
            <Spinner />
          </div>
        ) : (
          <Table>
            <TableHeader>
              <TableRow className="hover:bg-transparent">
                <TableHead>Version</TableHead>
                <TableHead className="text-right">Input</TableHead>
                <TableHead className="text-right">Output</TableHead>
                <TableHead className="text-right">Cached</TableHead>
                <TableHead>Long context</TableHead>
                <TableHead>Source</TableHead>
                <TableHead>Verified</TableHead>
                <TableHead>Created</TableHead>
                <TableHead>Status</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {(history.data ?? []).map((p) => (
                <TableRow key={p.id}>
                  <TableCell className="font-mono text-[12px]">v{p.version}</TableCell>
                  <TableCell className="text-right font-mono text-[12px] tabular-nums">
                    {usd(p.inputPricePerMtok)}
                  </TableCell>
                  <TableCell className="text-right font-mono text-[12px] tabular-nums">
                    {usd(p.outputPricePerMtok)}
                  </TableCell>
                  <TableCell className="text-right font-mono text-[12px] tabular-nums">
                    {usd(p.cachedInputPricePerMtok)}
                  </TableCell>
                  <TableCell className="font-mono text-[11.5px] tabular-nums text-[var(--text-muted)]">
                    {p.longContextThresholdTokens
                      ? `>${fmtNum(p.longContextThresholdTokens)}: ${usd(p.longInputPricePerMtok)} / ${usd(
                          p.longOutputPricePerMtok
                        )}`
                      : "—"}
                  </TableCell>
                  <TableCell className="text-[12px] space-y-1">
                    <div>
                      <UiBadge tone={(PRICE_SOURCE_META[p.priceSource] ?? PRICE_SOURCE_META.ADMIN).tone}>
                        {(PRICE_SOURCE_META[p.priceSource] ?? PRICE_SOURCE_META.ADMIN).label}
                      </UiBadge>
                    </div>
                    {p.sourceUrl ? (
                      /^https?:\/\//i.test(p.sourceUrl) ? (
                        <a
                          href={p.sourceUrl}
                          target="_blank"
                          rel="noreferrer noopener"
                          className="inline-flex items-center gap-1 text-[var(--accent)] hover:underline"
                        >
                          source
                          <ExternalLink className="h-3 w-3" />
                        </a>
                      ) : (
                        <span className="text-[var(--text-muted)]" title="Blocked unsafe link protocol">
                          source
                        </span>
                      )
                    ) : null}
                    {p.notes && <div className="mt-0.5 text-[11px] text-[var(--text-muted)]">{p.notes}</div>}
                  </TableCell>
                  <TableCell className="font-mono text-[12px] text-[var(--text-muted)]">
                    {p.verifiedOn ?? "—"}
                  </TableCell>
                  <TableCell className="text-[12px] text-[var(--text-muted)]">{fmtDate(p.createdAt)}</TableCell>
                  <TableCell>
                    {p.active ? <Badge value="ACTIVE" tone="ok" /> : <Badge value="RETIRED" tone="muted" />}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}

        {admin && (
          <div className="space-y-4 border-t border-[var(--border)] px-5 pt-4">
            <SectionLabel>Add pricing version (USD per million tokens)</SectionLabel>
            <div className="grid gap-3 md:grid-cols-2 lg:grid-cols-4">
              <div>
                <Label>
                  Input <span className="text-[var(--error)]">*</span>
                </Label>
                <Input
                  mono
                  value={f.inputPricePerMtok}
                  onChange={(e) => setF({ ...f, inputPricePerMtok: e.target.value })}
                />
              </div>
              <div>
                <Label>
                  Output <span className="text-[var(--error)]">*</span>
                </Label>
                <Input
                  mono
                  value={f.outputPricePerMtok}
                  onChange={(e) => setF({ ...f, outputPricePerMtok: e.target.value })}
                />
              </div>
              <div>
                <Label>Cached input</Label>
                <Input
                  mono
                  value={f.cachedInputPricePerMtok}
                  onChange={(e) => setF({ ...f, cachedInputPricePerMtok: e.target.value })}
                />
              </div>
              <div>
                <Label>Long-context threshold</Label>
                <Input
                  mono
                  value={f.longContextThresholdTokens}
                  onChange={(e) => setF({ ...f, longContextThresholdTokens: e.target.value })}
                />
              </div>
              <div>
                <Label>Long-context input</Label>
                <Input
                  mono
                  value={f.longInputPricePerMtok}
                  onChange={(e) => setF({ ...f, longInputPricePerMtok: e.target.value })}
                />
              </div>
              <div>
                <Label>Long-context output</Label>
                <Input
                  mono
                  value={f.longOutputPricePerMtok}
                  onChange={(e) => setF({ ...f, longOutputPricePerMtok: e.target.value })}
                />
              </div>
              <div>
                <Label>Source URL</Label>
                <Input
                  value={f.sourceUrl}
                  onChange={(e) => setF({ ...f, sourceUrl: e.target.value })}
                />
              </div>
              <div>
                <Label>Verified on</Label>
                <Input
                  type="date"
                  value={f.verifiedOn}
                  onChange={(e) => setF({ ...f, verifiedOn: e.target.value })}
                />
              </div>
            </div>
            <div>
              <Label>Notes</Label>
              <Input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} />
            </div>
            <Button onClick={add}>Add version (retires current rate)</Button>
          </div>
        )}
      </CardContent>
    </Card>
  );
}
