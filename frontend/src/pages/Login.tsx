import { useState } from "react";
import { Moon, Sun } from "lucide-react";
import { useAuth } from "../auth";
import { useTheme } from "../lib/theme";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../components/ui/card";
import { Input, Label } from "../components/ui/input";
import { ErrorBox } from "../ui";

export default function Login() {
  const { login } = useAuth();
  const { theme, toggle } = useTheme();
  const [username, setUsername] = useState("admin");
  const [password, setPassword] = useState("");
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  return (
    <div className="relative flex min-h-screen items-center justify-center bg-[var(--bg)] px-4">
      <div className="absolute right-4 top-4">
        <Button
          variant="outline"
          size="icon"
          onClick={toggle}
          aria-label={theme === "dark" ? "Switch to light mode" : "Switch to dark mode"}
        >
          {theme === "dark" ? <Sun className="h-4 w-4" /> : <Moon className="h-4 w-4" />}
        </Button>
      </div>

      <Card className="w-full max-w-[420px]">
        <CardHeader className="space-y-1.5 pb-4">
          <div className="flex items-center gap-2">
            <span className="inline-flex h-7 w-7 items-center justify-center rounded-[6px] bg-[var(--accent)] font-mono text-[13px] font-semibold text-[var(--accent-fg)]">
              P
            </span>
            <CardTitle className="font-serif text-[22px] font-semibold">PromptLab</CardTitle>
          </div>
          <CardDescription>Multi-model prompt engineering, evaluation, and spend workbench.</CardDescription>
        </CardHeader>

        <CardContent>
          <form
            className="space-y-4"
            onSubmit={async (e) => {
              e.preventDefault();
              setBusy(true);
              setError(null);
              try {
                await login(username, password);
              } catch (err) {
                setError(err);
              } finally {
                setBusy(false);
              }
            }}
          >
            <div>
              <Label htmlFor="login-username">Username</Label>
              <Input
                id="login-username"
                value={username}
                onChange={(e) => setUsername(e.target.value)}
                autoFocus
              />
            </div>

            <div>
              <Label htmlFor="login-password">Password</Label>
              <Input
                id="login-password"
                type="password"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
              />
            </div>

            <ErrorBox error={error} />

            <Button type="submit" variant="default" className="w-full" disabled={busy || !password}>
              {busy ? "Signing in…" : "Sign in"}
            </Button>

            <div className="rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] p-3 text-[12px] leading-relaxed text-[var(--text-muted)]">
              <div className="font-medium text-[var(--text)]">Demo mode credentials</div>
              <div className="mt-1">
                Roles: <code>admin</code>, <code>creator</code>, <code>writer</code>, <code>consumer</code>,{" "}
                <code>analyst</code>
              </div>
              <div className="mt-0.5">
                Password for all demo roles: <code>demo1234</code>
              </div>
            </div>
          </form>
        </CardContent>
      </Card>
    </div>
  );
}
