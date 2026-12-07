import { useState } from "react";
import { FolderPlus, UserPlus } from "lucide-react";
import { get, patch, post, put } from "../api";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle, SectionLabel } from "../components/ui/card";
import { Input, Label } from "../components/ui/input";
import { TableSkeleton } from "../components/ui/skeleton";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";
import { useToast } from "../components/ui/toast";
import { cn } from "../lib/utils";
import type { Project, Role } from "../types";
import { Badge, ErrorBox, fmtDate, useLoad } from "../ui";

interface UserRow {
  id: number;
  username: string;
  displayName: string;
  active: boolean;
  roles: Role[];
  projectIds: number[];
  createdAt: string;
}

const ROLES: { role: Role; hint: string }[] = [
  { role: "ADMIN", hint: "Users, roles, models, pricing, settings" },
  { role: "PROMPT_CREATOR", hint: "Create prompts, approve their own prompts" },
  { role: "PROMPT_WRITER", hint: "Edit any existing prompt (each edit is a new version)" },
  { role: "CONSUMER", hint: "Run approved prompts only" },
  { role: "ANALYST", hint: "Usage, spend and all execution history" },
];

export default function Team() {
  const toast = useToast();
  const users = useLoad(() => get<UserRow[]>("/api/users"), []);
  const projects = useLoad(() => get<Project[]>("/api/projects"), []);
  const [error, setError] = useState<unknown>(null);
  const [form, setForm] = useState({ username: "", displayName: "", password: "", roles: ["CONSUMER"] as Role[] });
  const [project, setProject] = useState({ name: "", description: "" });

  const act = async (fn: () => Promise<unknown>, successMsg?: string) => {
    try {
      await fn();
      setError(null);
      if (successMsg) toast.success(successMsg);
      users.reload();
      projects.reload();
    } catch (e) {
      setError(e);
    }
  };

  const toggleRole = (u: UserRow, r: Role) => {
    const roles = u.roles.includes(r) ? u.roles.filter((x) => x !== r) : [...u.roles, r];
    void act(() => put(`/api/users/${u.id}/roles`, roles), `Updated roles for ${u.displayName}`);
  };

  const toggleMember = (p: Project, userId: number) => {
    const ids = p.memberIds.includes(userId)
      ? p.memberIds.filter((x) => x !== userId)
      : [...p.memberIds, userId];
    void act(() => put(`/api/projects/${p.id}/members`, { userIds: ids }), `Updated ${p.name} membership`);
  };

  return (
    <div className="space-y-6">
      <div className="space-y-1">
        <h2 className="font-serif text-[22px] font-semibold tracking-tight text-[var(--text)]">
          Team &amp; Roles
        </h2>
        <p className="max-w-3xl text-[13px] leading-relaxed text-[var(--text-muted)]">
          Roles are enforced by the backend on every request; UI visibility simply mirrors permissions.
        </p>
      </div>

      <ErrorBox error={error ?? users.error ?? projects.error} onClose={() => setError(null)} />

      <Card>
        <CardHeader>
          <SectionLabel>Access control</SectionLabel>
          <CardTitle>Users</CardTitle>
        </CardHeader>
        <CardContent className="p-0">
          {users.loading && !users.data ? (
            <div className="p-4">
              <TableSkeleton rows={5} cols={9} />
            </div>
          ) : (
            <Table>
              <TableHeader>
                <TableRow className="hover:bg-transparent">
                  <TableHead>User</TableHead>
                  {ROLES.map((r) => (
                    <TableHead key={r.role} className="text-center" title={r.hint}>
                      {r.role.replace("_", " ")}
                    </TableHead>
                  ))}
                  <TableHead>Status</TableHead>
                  <TableHead>Created</TableHead>
                  <TableHead className="text-right">Action</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {(users.data ?? []).map((u) => (
                  <TableRow key={u.id} className={cn(!u.active && "opacity-60")}>
                    <TableCell>
                      <div className="font-medium text-[var(--text)]">{u.displayName}</div>
                      <div className="font-mono text-[11.5px] text-[var(--text-muted)]">{u.username}</div>
                    </TableCell>
                    {ROLES.map((r) => (
                      <TableCell key={r.role} className="text-center">
                        <input
                          type="checkbox"
                          className="h-3.5 w-3.5 cursor-pointer rounded accent-[var(--accent)]"
                          aria-label={`${u.username} ${r.role}`}
                          checked={u.roles.includes(r.role)}
                          onChange={() => toggleRole(u, r.role)}
                        />
                      </TableCell>
                    ))}
                    <TableCell>
                      {u.active ? <Badge value="ACTIVE" tone="ok" /> : <Badge value="INACTIVE" tone="muted" />}
                    </TableCell>
                    <TableCell className="text-[12px] text-[var(--text-muted)]">{fmtDate(u.createdAt)}</TableCell>
                    <TableCell className="text-right">
                      <Button
                        size="sm"
                        variant="outline"
                        onClick={() =>
                          void act(
                            () => patch(`/api/users/${u.id}`, { active: !u.active }),
                            u.active ? `Deactivated ${u.displayName}` : `Activated ${u.displayName}`
                          )
                        }
                      >
                        {u.active ? "Deactivate" : "Activate"}
                      </Button>
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          )}
        </CardContent>
      </Card>

      <div className="grid gap-5 lg:grid-cols-2">
        <Card>
          <CardHeader>
            <SectionLabel>Provisioning</SectionLabel>
            <CardTitle>Add user</CardTitle>
          </CardHeader>
          <CardContent className="space-y-4">
            <div>
              <Label>Username</Label>
              <Input
                mono
                value={form.username}
                onChange={(e) => setForm({ ...form, username: e.target.value })}
                placeholder="lowercase, e.g. riya"
              />
            </div>
            <div>
              <Label>Display name</Label>
              <Input
                value={form.displayName}
                onChange={(e) => setForm({ ...form, displayName: e.target.value })}
              />
            </div>
            <div>
              <Label>Initial password (min 8 chars)</Label>
              <Input
                type="password"
                value={form.password}
                onChange={(e) => setForm({ ...form, password: e.target.value })}
              />
            </div>
            <div>
              <SectionLabel className="mb-2">Roles</SectionLabel>
              <div className="flex flex-wrap gap-2">
                {ROLES.map((r) => {
                  const checked = form.roles.includes(r.role);
                  return (
                    <label
                      key={r.role}
                      title={r.hint}
                      className={cn(
                        "flex cursor-pointer items-center gap-1.5 rounded-[6px] border px-2.5 py-1.5 text-[12px] select-none transition-colors",
                        checked
                          ? "border-[var(--accent-border)] bg-[var(--accent-soft)] text-[var(--accent)]"
                          : "border-[var(--border)] bg-[var(--panel)] text-[var(--text-muted)] hover:border-[var(--border-strong)]"
                      )}
                    >
                      <input
                        type="checkbox"
                        className="h-3.5 w-3.5 rounded accent-[var(--accent)]"
                        checked={checked}
                        onChange={() =>
                          setForm({
                            ...form,
                            roles: checked ? form.roles.filter((x) => x !== r.role) : [...form.roles, r.role],
                          })
                        }
                      />
                      <span className="font-mono">{r.role}</span>
                    </label>
                  );
                })}
              </div>
            </div>
            <Button
              onClick={() =>
                void act(async () => {
                  await post("/api/users", form);
                  setForm({ username: "", displayName: "", password: "", roles: ["CONSUMER"] });
                }, "User created")
              }
            >
              <UserPlus className="h-3.5 w-3.5" />
              Create user
            </Button>
          </CardContent>
        </Card>

        <Card>
          <CardHeader>
            <SectionLabel>Workspaces</SectionLabel>
            <CardTitle>Projects</CardTitle>
            <CardDescription>Project-scoped memories are visible only to assigned project members.</CardDescription>
          </CardHeader>
          <CardContent className="space-y-4">
            <div className="space-y-2.5">
              {(projects.data ?? []).map((p) => (
                <div
                  key={p.id}
                  className="space-y-2 rounded-[8px] border border-[var(--border)] bg-[var(--panel-subtle)] p-3"
                >
                  <div>
                    <div className="font-medium text-[var(--text)]">{p.name}</div>
                    {p.description && <div className="text-[12px] text-[var(--text-muted)]">{p.description}</div>}
                  </div>
                  <div className="flex flex-wrap gap-2">
                    {(users.data ?? [])
                      .filter((u) => u.active)
                      .map((u) => {
                        const checked = p.memberIds.includes(u.id);
                        return (
                          <label
                            key={u.id}
                            className={cn(
                              "flex cursor-pointer items-center gap-1.5 rounded-[6px] border px-2 py-1 text-[12px] select-none transition-colors",
                              checked
                                ? "border-[var(--accent-border)] bg-[var(--accent-soft)] text-[var(--accent)]"
                                : "border-[var(--border)] bg-[var(--panel)] text-[var(--text-muted)]"
                            )}
                          >
                            <input
                              type="checkbox"
                              className="h-3 w-3 rounded accent-[var(--accent)]"
                              checked={checked}
                              onChange={() => toggleMember(p, u.id)}
                            />
                            <span>{u.displayName}</span>
                          </label>
                        );
                      })}
                  </div>
                </div>
              ))}
            </div>

            <div className="space-y-3 border-t border-[var(--border)] pt-4">
              <SectionLabel>New project</SectionLabel>
              <div>
                <Label>Name</Label>
                <Input value={project.name} onChange={(e) => setProject({ ...project, name: e.target.value })} />
              </div>
              <div>
                <Label>Description</Label>
                <Input
                  value={project.description}
                  onChange={(e) => setProject({ ...project, description: e.target.value })}
                />
              </div>
              <Button
                variant="outline"
                onClick={() =>
                  void act(async () => {
                    await post("/api/projects", project);
                    setProject({ name: "", description: "" });
                  }, "Project created")
                }
              >
                <FolderPlus className="h-3.5 w-3.5" />
                Create project
              </Button>
            </div>
          </CardContent>
        </Card>
      </div>
    </div>
  );
}
