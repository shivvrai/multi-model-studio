/** Fetch wrapper for the PromptLab API. Credentials live in sessionStorage (local demo auth only). */
export class ApiError extends Error {
  constructor(public status: number, public code: string, message: string, public details: string[] = []) {
    super(message);
  }
}

const KEY = "promptlab.auth";

export function setCredentials(username: string, password: string) {
  sessionStorage.setItem(KEY, btoa(`${username}:${password}`));
}
export function clearCredentials() {
  sessionStorage.removeItem(KEY);
}
export function hasCredentials() {
  return !!sessionStorage.getItem(KEY);
}

let onUnauthorized: () => void = () => {};
export function setUnauthorizedHandler(fn: () => void) {
  onUnauthorized = fn;
}

export async function api<T = any>(method: string, path: string, body?: unknown, query?: Record<string, unknown>): Promise<T> {
  const url = new URL(path, window.location.origin);
  for (const [k, v] of Object.entries(query ?? {})) {
    if (v !== undefined && v !== null && v !== "") url.searchParams.set(k, String(v));
  }
  const token = sessionStorage.getItem(KEY);
  const res = await fetch(url.toString(), {
    method,
    headers: {
      "Content-Type": "application/json",
      ...(token ? { Authorization: `Basic ${token}` } : {}),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  if (res.status === 204) return undefined as T;
  const text = await res.text();
  let data: any;
  try {
    data = text ? JSON.parse(text) : undefined;
  } catch {
    data = undefined;
  }
  if (!res.ok) {
    if (res.status === 401 && !path.endsWith("/auth/me")) onUnauthorized();
    throw new ApiError(res.status, data?.code ?? `HTTP_${res.status}`, data?.message ?? `Request failed (${res.status})`, data?.details ?? []);
  }
  return data as T;
}

export const get = <T = any>(p: string, q?: Record<string, unknown>) => api<T>("GET", p, undefined, q);
export const post = <T = any>(p: string, b?: unknown, q?: Record<string, unknown>) => api<T>("POST", p, b, q);
export const put = <T = any>(p: string, b?: unknown) => api<T>("PUT", p, b);
export const patch = <T = any>(p: string, b?: unknown) => api<T>("PATCH", p, b);
export const del = <T = any>(p: string) => api<T>("DELETE", p);
