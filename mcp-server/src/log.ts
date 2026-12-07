/**
 * Diagnostics go to stderr only: stdout is the MCP stdio channel.
 * Never log secrets, message bodies or memory contents here.
 */
export function log(level: "info" | "warn" | "error", msg: string, extra?: Record<string, unknown>): void {
  if (level === "info" && process.env.PROMPTLAB_MCP_QUIET === "1") return;
  const line = `[promptlab-mcp] ${new Date().toISOString()} ${level.toUpperCase()} ${msg}`;
  process.stderr.write(extra ? `${line} ${JSON.stringify(extra)}\n` : `${line}\n`);
}
