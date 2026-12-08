import type { PromptVariable, PromptVariableType, Run } from "../types";

export function humanizeFieldName(raw: string): string {
  if (!raw) return "";
  const spaced = raw
    .replace(/([a-z0-9])([A-Z])/g, "$1 $2")
    .replace(/[_-]+/g, " ")
    .replace(/\s+/g, " ")
    .trim();
  if (!spaced) return "";
  return spaced.charAt(0).toUpperCase() + spaced.slice(1).toLowerCase();
}

export function variableLabel(v: PromptVariable): string {
  const custom = v.label?.trim();
  return custom ? custom : humanizeFieldName(v.name);
}

export function variableHelp(v: PromptVariable): string | undefined {
  const h = v.helpText?.trim() || v.description?.trim();
  return h || undefined;
}

export function variableType(v: PromptVariable): PromptVariableType {
  return (v.type as PromptVariableType | undefined) || "TEXT";
}

export function validateAskInputs(
  variables: PromptVariable[],
  values: Record<string, string>,
): Record<string, string> {
  const errors: Record<string, string> = {};
  for (const v of variables) {
    const label = variableLabel(v);
    const raw = values[v.name] ?? "";
    const trimmed = raw.trim();
    if (v.required && !trimmed) {
      errors[v.name] = `${label} is required`;
      continue;
    }
    if (!trimmed) continue;
    const t = variableType(v);
    if (t === "NUMBER") {
      const n = Number(trimmed);
      if (!Number.isFinite(n)) {
        errors[v.name] = `${label} must be a valid number`;
      }
    } else if (t === "SELECT" && v.options && v.options.length > 0) {
      if (!v.options.includes(raw) && !v.options.includes(trimmed)) {
        errors[v.name] = `Choose one of: ${v.options.join(", ")}`;
      }
    } else if (t === "DATE") {
      if (!/^\d{4}-\d{2}-\d{2}$/.test(trimmed) || Number.isNaN(Date.parse(trimmed))) {
        errors[v.name] = `${label} must be a valid date`;
      }
    } else if (t === "BOOLEAN") {
      if (!["true", "false", "yes", "no"].includes(trimmed.toLowerCase())) {
        errors[v.name] = `${label} must be Yes or No`;
      }
    }
  }
  return errors;
}

const FENCE_RE = /^```(?:json|JSON)?\s*\n([\s\S]*?)\n?```\s*$/;

export function tryParseJsonOutput(text: string | null | undefined): unknown | null {
  if (!text || !text.trim()) return null;
  let candidate = text.trim();
  const m = FENCE_RE.exec(candidate);
  if (m) candidate = m[1].trim();
  try {
    const parsed = JSON.parse(candidate);
    if (parsed !== null && typeof parsed === "object") return parsed;
    return null;
  } catch {
    return null;
  }
}

export function extractConfidenceScore(
  text: string | null | undefined,
  serverConfidence?: number | null,
): number | null {
  if (typeof serverConfidence === "number" && Number.isFinite(serverConfidence)) {
    return serverConfidence > 1 ? Math.min(1, serverConfidence / 100) : Math.max(0, serverConfidence);
  }
  const parsed = tryParseJsonOutput(text);
  if (!parsed || Array.isArray(parsed) || typeof parsed !== "object") return null;
  for (const [k, v] of Object.entries(parsed)) {
    const lk = k.toLowerCase();
    if (lk === "confidence" || lk === "confidence_score" || lk === "confidencescore") {
      if (typeof v !== "number" || !Number.isFinite(v) || v < 0 || v > 100) return null;
      return v > 1 ? v / 100 : v;
    }
  }
  return null;
}

function runGroupRank(r: Run): number {
  if (r.status === "SUCCEEDED") {
    return extractConfidenceScore(r.responseText, r.confidence) !== null ? 0 : 1;
  }
  if (r.status === "FAILED" || r.status === "TIMEOUT") return 3;
  return 2;
}

function timeMs(v: string | null | undefined): number {
  if (!v) return Number.MAX_SAFE_INTEGER;
  const t = Date.parse(v);
  return Number.isFinite(t) ? t : Number.MAX_SAFE_INTEGER;
}

export function sortAskRuns(runs: Run[]): Run[] {
  const active = runs.filter((r) => !r.superseded);
  return [...active].sort((a, b) => {
    const ga = runGroupRank(a);
    const gb = runGroupRank(b);
    if (ga !== gb) return ga - gb;
    if (ga === 0) {
      const ca = extractConfidenceScore(a.responseText, a.confidence) ?? -1;
      const cb = extractConfidenceScore(b.responseText, b.confidence) ?? -1;
      if (cb !== ca) return cb - ca;
    }
    const ta = timeMs(a.completedAt);
    const tb = timeMs(b.completedAt);
    if (ta !== tb) return ta - tb;
    return a.id - b.id;
  });
}

export function friendlyAskError(r: Run): string {
  if (r.status === "TIMEOUT") {
    return "This model took too long to reply. You can try again without repeating the other models.";
  }
  const type = (r.errorType ?? "").toUpperCase();
  if (type === "RATE_LIMIT") {
    return "This model is temporarily busy (rate limit reached). Wait a moment and try again.";
  }
  if (type === "AUTH_ERROR") {
    return "This model is not configured right now. Contact your workspace admin or pick another model.";
  }
  if (type === "MODEL_NOT_AVAILABLE") {
    return "This model is currently unavailable.";
  }
  if (r.errorMessage && !r.errorMessage.includes("Exception") && r.errorMessage.length < 180) {
    return r.errorMessage;
  }
  return "Something went wrong while generating this answer. You can retry just this model.";
}
