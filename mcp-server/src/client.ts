import { log } from "./log.js";

export interface BackendConfig {
  baseUrl: string;
  username: string;
  password: string;
  timeoutMs?: number;
}

/** Error returned by the PromptLab backend, carrying its HTTP status and machine-readable code. */
export class BackendError extends Error {
  constructor(
    public readonly status: number,
    public readonly code: string,
    message: string,
    public readonly details: string[] = [],
  ) {
    super(message);
  }
}

export function configFromEnv(env: NodeJS.ProcessEnv = process.env): BackendConfig {
  const baseUrl = (env.PROMPTLAB_API_URL ?? "http://localhost:8080").replace(/\/+$/, "");
  const username = env.PROMPTLAB_USERNAME ?? "";
  const password = env.PROMPTLAB_PASSWORD ?? "";
  if (!username || !password) {
    throw new Error("PROMPTLAB_USERNAME and PROMPTLAB_PASSWORD must be set (the MCP server acts as that PromptLab user).");
  }
  return { baseUrl, username, password, timeoutMs: Number(env.PROMPTLAB_TIMEOUT_MS ?? 30000) };
}

/**
 * Thin client for the same authenticated Context API the PromptLab web UI uses.
 * It holds no data of its own: PostgreSQL behind the backend is the only store.
 */
export class PromptLabClient {
  private readonly auth: string;

  constructor(private readonly cfg: BackendConfig, private readonly fetchImpl: typeof fetch = fetch) {
    this.auth = "Basic " + Buffer.from(`${cfg.username}:${cfg.password}`).toString("base64");
  }

  async request<T>(method: string, path: string, body?: unknown, query?: Record<string, unknown>): Promise<T> {
    const url = new URL(this.cfg.baseUrl + path);
    for (const [k, v] of Object.entries(query ?? {})) {
      if (v !== undefined && v !== null && v !== "") url.searchParams.set(k, String(v));
    }
    const started = Date.now();
    let res: Response;
    try {
      res = await this.fetchImpl(url, {
        method,
        headers: { Authorization: this.auth, "Content-Type": "application/json", Accept: "application/json" },
        body: body === undefined ? undefined : JSON.stringify(body),
        signal: AbortSignal.timeout(this.cfg.timeoutMs ?? 30000),
      });
    } catch (e) {
      log("error", "backend unreachable", { method, path, error: (e as Error).name });
      throw new BackendError(0, "BACKEND_UNREACHABLE", `Cannot reach PromptLab at ${this.cfg.baseUrl}. Is the backend running?`);
    }
    // log method, path and status only: never bodies
    log("info", "backend call", { method, path, status: res.status, ms: Date.now() - started });
    if (res.status === 204) return undefined as T;
    const text = await res.text();
    let json: any = undefined;
    try {
      json = text ? JSON.parse(text) : undefined;
    } catch {
      /* non-JSON */
    }
    if (!res.ok) {
      const code = json?.code ?? `HTTP_${res.status}`;
      const message =
        res.status === 401
          ? "PromptLab rejected the MCP server's credentials (check PROMPTLAB_USERNAME / PROMPTLAB_PASSWORD)."
          : json?.message ?? `PromptLab returned HTTP ${res.status}`;
      throw new BackendError(res.status, code, message, json?.details ?? []);
    }
    return json as T;
  }

  get<T>(path: string, query?: Record<string, unknown>) { return this.request<T>("GET", path, undefined, query); }
  post<T>(path: string, body: unknown) { return this.request<T>("POST", path, body); }
  put<T>(path: string, body: unknown) { return this.request<T>("PUT", path, body); }
}
