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
