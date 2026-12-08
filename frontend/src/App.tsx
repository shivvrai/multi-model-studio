import { Suspense, lazy, useEffect, useMemo, useState, type ReactNode } from "react";
import { Link, NavLink, Navigate, Route, Routes, useLocation, useNavigate } from "react-router-dom";
import {
  Activity,
  BarChart3,
  BookOpen,
  CheckCircle2,
  Columns3,
  Command,
  Cpu,
  FlaskConical,
  History as HistoryIcon,
  LayoutDashboard,
  LogOut,
  MessageSquare,
  Moon,
  PanelLeftClose,
  PanelLeftOpen,
  Settings as SettingsIcon,
  ShieldAlert,
  Sparkles,
  Sun,
  Users,
  Wrench,
} from "lucide-react";
import { useAuth } from "./auth";
import { useTheme } from "./lib/theme";
import { cn, formatRoleList, roleLabel } from "./lib/utils";
import { Badge } from "./components/ui/badge";
import { Button, buttonVariants } from "./components/ui/button";
import { Card, CardContent } from "./components/ui/card";
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "./components/ui/dialog";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "./components/ui/dropdown-menu";
import { Input } from "./components/ui/input";
import { TooltipProvider } from "./components/ui/tooltip";
import { ModeBanner, Spinner } from "./ui";
import Login from "./pages/Login";
import Dashboard from "./pages/Dashboard";
import type { Role } from "./types";

const Ask = lazy(() => import("./pages/Ask"));
const Playground = lazy(() => import("./pages/Playground"));
const Prompts = lazy(() => import("./pages/Prompts"));
const SharedContext = lazy(() => import("./pages/SharedContext"));
const History = lazy(() => import("./pages/History"));
const Usage = lazy(() => import("./pages/Usage"));
const Models = lazy(() => import("./pages/Models"));
const Team = lazy(() => import("./pages/Team"));
const Settings = lazy(() => import("./pages/Settings"));
const Evals = lazy(() => import("./pages/Evals"));
const CompareChat = lazy(() => import("./pages/CompareChat"));
const Improvements = lazy(() => import("./pages/Improvements"));

/** UI convenience only: the backend enforces the same roles and returns 403 regardless. */
function Guard({ roles, children }: { roles: Role[]; children: ReactNode }) {
  const { me, has } = useAuth();
  if (has(...roles)) return <>{children}</>;
  return (
    <Card className="mx-auto my-8 max-w-lg">
      <CardContent className="space-y-4 pt-6">
        <div className="flex items-start gap-3">
          <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-[8px] border border-[var(--warning-border)] bg-[var(--warning-soft)] text-[var(--warning)]">
            <ShieldAlert className="h-4 w-4" />
          </div>
          <div className="min-w-0 space-y-1.5">
            <div className="flex flex-wrap items-center gap-2">
              <Badge tone="warning">Access restricted</Badge>
              {me && me.roles.length > 0 && (
                <span className="text-[11.5px] text-[var(--text-muted)]">
                  Your role{me.roles.length === 1 ? "" : "s"}:{" "}
                  <span className="font-medium text-[var(--text)]">{me.roles.map(roleLabel).join(", ")}</span>
                </span>
              )}
            </div>
            <h3 className="font-serif text-[18px] font-semibold tracking-tight text-[var(--text)]">
              You don&apos;t have {formatRoleList(roles)} access
            </h3>
            <p className="text-[13px] leading-relaxed text-[var(--text-muted)]">
              This page requires <span className="font-medium text-[var(--text)]">{formatRoleList(roles)}</span>{" "}
              permission. Ask a workspace admin to grant it in <span className="font-medium text-[var(--text)]">Team &amp; Roles</span>, then refresh this page.
            </p>
          </div>
        </div>
        <div className="flex justify-end border-t border-[var(--border)] pt-3">
          <Link to="/" className={buttonVariants({ variant: "outline", size: "sm" })}>
            Back to Dashboard
          </Link>
        </div>
      </CardContent>
    </Card>
  );
}

const EVAL_ROLES: Role[] = ["ADMIN", "PROMPT_CREATOR", "PROMPT_WRITER", "ANALYST"];
const COMPARE_ROLES: Role[] = ["ADMIN", "PROMPT_CREATOR", "PROMPT_WRITER"];
const IMPROVEMENTS_ROLES: Role[] = ["ADMIN", "PROMPT_CREATOR"];
const PLAYGROUND_ROLES: Role[] = ["ADMIN", "PROMPT_CREATOR", "PROMPT_WRITER"];
const ASK_ROLES: Role[] = ["CONSUMER", "ADMIN", "PROMPT_CREATOR"];
const NON_CONSUMER_ONLY: Role[] = ["ADMIN", "PROMPT_CREATOR", "PROMPT_WRITER", "ANALYST"];

interface NavItem {
  to: string;
  label: string;
  group: "Build" | "Observe" | "Workspace";
  icon: typeof LayoutDashboard;
  roles?: Role[];
  end?: boolean;
}

const NAV: NavItem[] = [
  { to: "/", label: "Dashboard", group: "Build", icon: LayoutDashboard, roles: NON_CONSUMER_ONLY, end: true },
  { to: "/ask", label: "Ask", group: "Build", icon: Sparkles, roles: ASK_ROLES },
  { to: "/playground", label: "Playground", group: "Build", icon: FlaskConical, roles: PLAYGROUND_ROLES },
  { to: "/compare", label: "Compare Chat", group: "Build", icon: Columns3, roles: COMPARE_ROLES },
  { to: "/improvements", label: "Improvements", group: "Build", icon: Wrench, roles: IMPROVEMENTS_ROLES },
  { to: "/prompts", label: "Prompt Library", group: "Build", icon: BookOpen, roles: NON_CONSUMER_ONLY },
  { to: "/evals", label: "LLM Evals", group: "Build", icon: CheckCircle2, roles: EVAL_ROLES },
  { to: "/context", label: "Shared Context", group: "Build", icon: MessageSquare },
  { to: "/history", label: "Execution History", group: "Observe", icon: HistoryIcon },
  { to: "/usage", label: "Usage & Spend", group: "Observe", icon: BarChart3, roles: ["ADMIN", "ANALYST"] },
  { to: "/models", label: "Model Registry", group: "Workspace", icon: Cpu },
  { to: "/team", label: "Team & Roles", group: "Workspace", icon: Users, roles: ["ADMIN"] },
  { to: "/settings", label: "Settings", group: "Workspace", icon: SettingsIcon },
];

const GROUPS: NavItem["group"][] = ["Build", "Observe", "Workspace"];

function routeTitle(pathname: string): string {
  if (pathname === "/") return "Dashboard";
  if (pathname.startsWith("/ask")) return "Ask";
  if (pathname.startsWith("/playground")) return "Playground";
  if (pathname.startsWith("/compare")) return "Compare Chat";
  if (pathname.startsWith("/improvements")) return "Improvements";
  if (pathname.startsWith("/prompts")) return "Prompt Library";
  if (pathname.startsWith("/evals")) return "LLM Evals";
  if (pathname.startsWith("/context")) return "Shared Context";
  if (pathname.startsWith("/history")) return "Execution History";
  if (pathname.startsWith("/usage")) return "Usage & Spend";
  if (pathname.startsWith("/models")) return "Model Registry";
  if (pathname.startsWith("/team")) return "Team & Roles";
  if (pathname.startsWith("/settings")) return "Settings";
  return "PromptLab";
}

export default function App() {
  const { me, loading, logout, has } = useAuth();
  const { theme, toggle } = useTheme();
  const location = useLocation();
  const nav = useNavigate();

  const [collapsed, setCollapsed] = useState<boolean>(() => {
    try { return localStorage.getItem("promptlab-sidebar") === "collapsed"; } catch { return false; }
  });
  const [cmdOpen, setCmdOpen] = useState(false);
  const [cmdQuery, setCmdQuery] = useState("");

  useEffect(() => {
    try { localStorage.setItem("promptlab-sidebar", collapsed ? "collapsed" : "expanded"); } catch { /* ignore */ }
  }, [collapsed]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "k") {
        e.preventDefault();
        setCmdOpen((v) => !v);
        setCmdQuery("");
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  const visibleNav = useMemo(
    () => NAV.filter((item) => !item.roles || has(...item.roles)),
    [me], // eslint-disable-line react-hooks/exhaustive-deps
  );

  const filteredCmd = useMemo(() => {
    const q = cmdQuery.trim().toLowerCase();
    return q ? visibleNav.filter((n) => n.label.toLowerCase().includes(q) || n.group.toLowerCase().includes(q)) : visibleNav;
  }, [visibleNav, cmdQuery]);

  if (loading) return <div className="flex min-h-screen items-center justify-center"><Spinner /></div>;
  if (!me) return <Login />;

  const consumerOnly = me.roles.includes("CONSUMER") && !has("ADMIN", "PROMPT_CREATOR", "PROMPT_WRITER", "ANALYST");
  const pageTitle = routeTitle(location.pathname);

  return (
    <TooltipProvider delayDuration={300}>
      <div className="flex min-h-screen bg-[var(--bg)] text-[var(--text)]">
        {/* Left Navigation Sidebar */}
        <aside
          className={cn(
            "sticky top-0 flex h-screen shrink-0 flex-col border-r border-[var(--border)] bg-[var(--panel)] transition-[width] duration-150",
            collapsed ? "w-14" : "w-56",
          )}
        >
          <div className="flex h-12 items-center justify-between border-b border-[var(--border)] px-3">
            {!collapsed && (
              <div className="flex items-center gap-2">
                <span className="inline-flex h-6 w-6 items-center justify-center rounded-[6px] bg-[var(--accent)] font-mono text-[12px] font-semibold text-[var(--accent-fg)]">
                  P
                </span>
                <span className="font-serif text-[16px] font-semibold tracking-tight text-[var(--text)]">PromptLab</span>
              </div>
            )}
            <button
              type="button"
              onClick={() => setCollapsed((v) => !v)}
              aria-label={collapsed ? "Expand sidebar" : "Collapse sidebar"}
              title={collapsed ? "Expand sidebar" : "Collapse sidebar"}
              className={cn(
                "inline-flex h-7 w-7 items-center justify-center rounded-[6px] text-[var(--text-muted)] hover:bg-[var(--panel-subtle)] hover:text-[var(--text)] cursor-pointer bg-transparent border-0",
                collapsed && "mx-auto",
              )}
            >
              {collapsed ? <PanelLeftOpen className="h-4 w-4" /> : <PanelLeftClose className="h-4 w-4" />}
            </button>
          </div>

          <nav className="flex-1 overflow-y-auto px-2 py-3 space-y-4">
            {GROUPS.map((group) => {
              const items = visibleNav.filter((n) => n.group === group);
              if (items.length === 0) return null;
              return (
                <div key={group} className="space-y-1">
                  {!collapsed && (
                    <div className="px-2 pb-1 text-[10.5px] font-semibold uppercase tracking-[0.07em] text-[var(--text-muted)]">
                      {group}
                    </div>
                  )}
                  {items.map((item) => {
                    const Icon = item.icon;
                    return (
                      <NavLink
                        key={item.to}
                        to={item.to}
                        end={item.end}
                        title={collapsed ? item.label : undefined}
                        className={({ isActive }) =>
                          cn(
                            "flex items-center gap-2.5 rounded-[8px] px-2.5 py-1.5 text-[13px] font-medium transition-colors no-underline",
                            collapsed && "justify-center px-0",
                            isActive
                              ? "bg-[var(--accent-soft)] text-[var(--accent)]"
                              : "text-[var(--text-muted)] hover:bg-[var(--panel-subtle)] hover:text-[var(--text)]",
                          )
                        }
                      >
                        <Icon className="h-4 w-4 shrink-0" />
                        {!collapsed && <span className="truncate">{item.label}</span>}
                      </NavLink>
                    );
                  })}
                </div>
              );
            })}
          </nav>

          <div className="border-t border-[var(--border)] p-2">
            {!collapsed ? (
              <div className="rounded-[8px] bg-[var(--panel-subtle)] px-2.5 py-2 text-[11.5px]">
                <div className="truncate font-medium text-[var(--text)]">{me.displayName}</div>
                <div className="truncate text-[var(--text-muted)]">{me.roles.join(", ")}</div>
              </div>
            ) : (
              <div
                title={`${me.displayName} (${me.roles.join(", ")})`}
                className="mx-auto flex h-8 w-8 items-center justify-center rounded-[6px] bg-[var(--panel-subtle)] font-mono text-[11px] font-semibold text-[var(--text)]"
              >
                {me.displayName.slice(0, 2).toUpperCase()}
              </div>
            )}
          </div>
        </aside>

        {/* Main Column */}
        <div className="flex min-w-0 flex-1 flex-col">
          {/* Top Bar */}
          <header className="sticky top-0 z-30 flex h-12 items-center justify-between gap-4 border-b border-[var(--border)] bg-[var(--panel)] px-6">
            <div className="flex items-center gap-3 min-w-0">
              <span className="font-serif text-[17px] font-semibold text-[var(--text)] truncate">{pageTitle}</span>
              <Badge
                tone={me.executionMode === "DEMO" ? "accent" : "success"}
                mono
                title={me.executionMode === "DEMO" ? "Simulated responses, no paid API calls" : "Live provider calls"}
              >
                <Activity className="h-3 w-3" />
                {me.executionMode}
              </Badge>
            </div>

            <div className="flex items-center gap-2">
              <Button
                variant="outline"
                size="sm"
                onClick={() => { setCmdQuery(""); setCmdOpen(true); }}
                className="hidden sm:inline-flex text-[var(--text-muted)] gap-2"
              >
                <Command className="h-3.5 w-3.5" />
                <span>Jump to…</span>
                <kbd className="inline-flex items-center gap-0.5 rounded border border-[var(--border)] bg-[var(--panel-subtle)] px-1 font-mono text-[10px]">
                  <Command className="h-2.5 w-2.5" />K
                </kbd>
              </Button>

              <Button
                variant="outline"
                size="icon"
                onClick={toggle}
                aria-label={theme === "dark" ? "Switch to light mode" : "Switch to dark mode"}
                title={theme === "dark" ? "Light mode" : "Dark mode"}
              >
                {theme === "dark" ? <Sun className="h-4 w-4" /> : <Moon className="h-4 w-4" />}
              </Button>

              <DropdownMenu>
                <DropdownMenuTrigger asChild>
                  <Button variant="outline" size="sm" className="gap-2">
                    <span className="inline-flex h-5 w-5 items-center justify-center rounded-full bg-[var(--accent-soft)] font-mono text-[10px] font-semibold text-[var(--accent)]">
                      {me.displayName.slice(0, 1).toUpperCase()}
                    </span>
                    <span className="max-w-[140px] truncate">{me.displayName}</span>
                  </Button>
                </DropdownMenuTrigger>
                <DropdownMenuContent align="end">
                  <DropdownMenuLabel>
                    <div className="font-medium text-[var(--text)]">{me.displayName}</div>
                    <div className="text-[11px] text-[var(--text-muted)]">@{me.username} · {me.roles.join(", ")}</div>
                  </DropdownMenuLabel>
                  <DropdownMenuSeparator />
                  <DropdownMenuItem onSelect={() => nav("/settings")}>
                    <SettingsIcon className="h-3.5 w-3.5 text-[var(--text-muted)]" />
                    Settings
                  </DropdownMenuItem>
                  <DropdownMenuItem onSelect={logout} className="text-[var(--error)]">
                    <LogOut className="h-3.5 w-3.5" />
                    Sign out
                  </DropdownMenuItem>
                </DropdownMenuContent>
              </DropdownMenu>
            </div>
          </header>

          {/* Content Container */}
          <main className="mx-auto w-full max-w-[1440px] flex-1 px-6 py-6">
            <ModeBanner mode={me.executionMode} />
            <Suspense fallback={<div className="py-12"><Spinner /></div>}>
              <Routes>
                <Route path="/" element={consumerOnly ? <Navigate to="/ask" replace /> : <Dashboard />} />
                <Route path="/ask" element={<Guard roles={ASK_ROLES}><Ask /></Guard>} />
                <Route
                  path="/playground"
                  element={
                    consumerOnly ? (
                      <Navigate to="/ask" replace />
                    ) : (
                      <Guard roles={PLAYGROUND_ROLES}>
                        <Playground />
                      </Guard>
                    )
                  }
                />
                <Route path="/compare" element={<Guard roles={COMPARE_ROLES}><CompareChat /></Guard>} />
                <Route path="/compare/:sessionId" element={<Guard roles={COMPARE_ROLES}><CompareChat /></Guard>} />
                <Route path="/improvements" element={<Guard roles={IMPROVEMENTS_ROLES}><Improvements /></Guard>} />
                <Route path="/prompts" element={<Prompts />} />
                <Route path="/prompts/:id" element={<Prompts />} />
                <Route path="/evals" element={<Guard roles={EVAL_ROLES}><Evals /></Guard>} />
                <Route path="/evals/runs/:runId" element={<Guard roles={EVAL_ROLES}><Evals /></Guard>} />
                <Route path="/evals/:suiteId" element={<Guard roles={EVAL_ROLES}><Evals /></Guard>} />
                <Route path="/context" element={<SharedContext />} />
                <Route path="/context/:threadId" element={<SharedContext />} />
                <Route path="/history" element={<History />} />
                <Route path="/history/:id" element={<History />} />
                <Route path="/usage" element={<Guard roles={["ADMIN", "ANALYST"]}><Usage /></Guard>} />
                <Route path="/models" element={<Models />} />
                <Route path="/team" element={<Guard roles={["ADMIN"]}><Team /></Guard>} />
                <Route path="/settings" element={<Settings />} />
                <Route path="*" element={<Navigate to="/" />} />
              </Routes>
            </Suspense>
          </main>
        </div>

        {/* Cmd/Ctrl+K Command Palette */}
        <Dialog open={cmdOpen} onOpenChange={setCmdOpen}>
          <DialogContent className="max-w-md p-0 overflow-hidden">
            <DialogHeader className="border-b border-[var(--border)] px-4 py-3">
              <DialogTitle className="text-[13px] font-medium text-[var(--text-muted)]">Jump to page</DialogTitle>
            </DialogHeader>
            <div className="p-3 space-y-2">
              <Input
                autoFocus
                placeholder="Type a page name…"
                value={cmdQuery}
                onChange={(e) => setCmdQuery(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === "Enter" && filteredCmd.length > 0) {
                    nav(filteredCmd[0].to);
                    setCmdOpen(false);
                  }
                }}
              />
              <div className="max-h-72 overflow-y-auto space-y-0.5">
                {filteredCmd.length === 0 ? (
                  <div className="py-6 text-center text-[12.5px] text-[var(--text-muted)]">No matching pages.</div>
                ) : (
                  filteredCmd.map((item) => {
                    const Icon = item.icon;
                    return (
                      <button
                        key={item.to}
                        type="button"
                        onClick={() => { nav(item.to); setCmdOpen(false); }}
                        className="flex w-full items-center justify-between rounded-[6px] px-2.5 py-2 text-left text-[13px] text-[var(--text)] hover:bg-[var(--panel-subtle)] cursor-pointer bg-transparent border-0"
                      >
                        <span className="flex items-center gap-2.5">
                          <Icon className="h-4 w-4 text-[var(--text-muted)]" />
                          <span>{item.label}</span>
                        </span>
                        <span className="text-[11px] uppercase tracking-wider text-[var(--text-muted)]">{item.group}</span>
                      </button>
                    );
                  })
                )}
              </div>
            </div>
          </DialogContent>
        </Dialog>
      </div>
    </TooltipProvider>
  );
}
