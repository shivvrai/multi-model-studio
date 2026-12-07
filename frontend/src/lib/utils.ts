import { clsx, type ClassValue } from "clsx";
import { twMerge } from "tailwind-merge";

export function cn(...inputs: ClassValue[]) {
  return twMerge(clsx(inputs));
}

export type ProviderKey = "openai" | "anthropic" | "gemini" | "other";

export function providerKind(providerCode?: string, modelIdentifier?: string, displayName?: string): ProviderKey {
  const hay = `${providerCode ?? ""} ${modelIdentifier ?? ""} ${displayName ?? ""}`.toLowerCase();
  if (hay.includes("gemini") || hay.includes("gemma") || hay.includes("google")) return "gemini";
  if (hay.includes("anthropic") || hay.includes("claude")) return "anthropic";
  if (hay.includes("openai") || hay.includes("gpt") || hay.includes("o1") || hay.includes("o3") || hay.includes("o4")) return "openai";
  return "other";
}

export function providerLabel(code: string): string {
  const k = code.toLowerCase();
  if (k === "openai") return "OpenAI";
  if (k === "anthropic") return "Anthropic";
  if (k === "gemini") return "Gemini";
  if (k === "google") return "Google";
  return code;
}

const ROLE_LABELS: Record<string, string> = {
  ADMIN: "Admin",
  PROMPT_CREATOR: "Prompt Creator",
  PROMPT_WRITER: "Prompt Writer",
  CONSUMER: "Consumer",
  ANALYST: "Analyst",
};

export function roleLabel(role: string): string {
  return ROLE_LABELS[role] ?? role.replace(/_/g, " ");
}

export function formatRoleList(roles: string[]): string {
  const labels = roles.map(roleLabel);
  if (labels.length === 0) return "none";
  if (labels.length === 1) return labels[0];
  if (labels.length === 2) return `${labels[0]} or ${labels[1]}`;
  return `${labels.slice(0, -1).join(", ")}, or ${labels[labels.length - 1]}`;
}
