import { useState } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { ArrowLeft, CheckCircle2, Clock, XCircle } from "lucide-react";
import { get } from "../api";
import ExperimentResults from "../components/ExperimentResults";
import { Card, CardContent } from "../components/ui/card";
import { Input, Label } from "../components/ui/input";
import { NativeSelect } from "../components/ui/select";
import { TableSkeleton } from "../components/ui/skeleton";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";
import type { Model, Page } from "../types";
import { Badge, Empty, ErrorBox, Pager, fmtDate, fmtNum, fmtUsd, useLoad } from "../ui";

export default function History() {
  const { id } = useParams();
  const nav = useNavigate();
  const [f, setF] = useState({ q: "", modelId: "", status: "", from: "", to: "", mine: false });
  const [page, setPage] = useState(0);
  const models = useLoad(() => get<Model[]>("/api/models", { includeDisabled: true }), []);
  const list = useLoad(() => get<Page<any>>("/api/experiments", { ...f, page, size: 15 }), [JSON.stringify(f), page]);

  if (id) {
    return (
      <div className="space-y-4">
        <Link to="/history" className="inline-flex items-center gap-1.5 text-[13px] font-medium text-[var(--accent)] hover:underline">
          <ArrowLeft className="h-3.5 w-3.5" /> Back to history
        </Link>
        <ExperimentResults experimentId={Number(id)} />
      </div>
    );
  }

  const set = (k: string, v: unknown) => {
    setF({ ...f, [k]: v });
    setPage(0);
  };

  return (
    <div className="space-y-5">
      <div>
        <h1 className="text-[24px] font-semibold m-0">Execution History</h1>
        <p className="mt-1 text-[13px] text-[var(--text-muted)]">
          Filter past playground runs by prompt title, model, status, or date range.
        </p>
      </div>

      <Card>
        <CardContent className="flex flex-wrap items-end gap-3">
          <div className="min-w-[180px] flex-1">
            <Label htmlFor="hist-search">Title</Label>
            <Input id="hist-search" placeholder="Search title" value={f.q} onChange={(e) => set("q", e.target.value)} />
          </div>
          <div className="w-48">
            <Label htmlFor="hist-model">Model</Label>
            <NativeSelect id="hist-model" value={f.modelId} onChange={(e) => set("modelId", e.target.value)}>
              <option value="">All models</option>
              {models.data?.map((m) => <option key={m.id} value={m.id}>{m.modelIdentifier}</option>)}
            </NativeSelect>
          </div>
          <div className="w-36">
            <Label htmlFor="hist-status">Status</Label>
            <NativeSelect id="hist-status" value={f.status} onChange={(e) => set("status", e.target.value)}>
              <option value="">Any status</option>
              <option>SUCCEEDED</option>
              <option>FAILED</option>
              <option>TIMEOUT</option>
            </NativeSelect>
          </div>
          <div className="w-40">
            <Label htmlFor="hist-from">From</Label>
            <Input id="hist-from" type="date" value={f.from} onChange={(e) => set("from", e.target.value)} />
          </div>
          <div className="w-40">
            <Label htmlFor="hist-to">To</Label>
            <Input id="hist-to" type="date" value={f.to} onChange={(e) => set("to", e.target.value)} />
          </div>
          <label className="inline-flex h-8 items-center gap-1.5 px-1 text-[13px] text-[var(--text)] cursor-pointer">
            <input
              type="checkbox"
              checked={f.mine}
              onChange={(e) => set("mine", e.target.checked)}
              className="h-3.5 w-3.5 accent-[var(--accent)]"
            />
            only mine
          </label>
        </CardContent>
      </Card>

      <ErrorBox error={list.error} />

      {list.loading && !list.data && (
        <Card><CardContent><TableSkeleton rows={6} cols={8} /></CardContent></Card>
      )}

      {list.data?.items.length === 0 && <Empty>No experiments match these filters.</Empty>}

      {list.data && list.data.items.length > 0 && (
        <Card>
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>#</TableHead>
                <TableHead>Title</TableHead>
                <TableHead>Prompt</TableHead>
                <TableHead>Models</TableHead>
                <TableHead>Runs</TableHead>
                <TableHead className="text-right">Tokens</TableHead>
                <TableHead className="text-right">Est. cost</TableHead>
                <TableHead>Mode</TableHead>
                <TableHead>When</TableHead>
                <TableHead>By</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {list.data.items.map((e) => (
                <TableRow
                  key={e.id}
                  onClick={() => nav(`/history/${e.id}`)}
                  className="cursor-pointer hover:bg-[var(--panel-subtle)]"
                >
                  <TableCell className="font-mono text-[12px] tabular-nums text-[var(--text-muted)]">{e.id}</TableCell>
                  <TableCell className="font-medium">{e.title}</TableCell>
                  <TableCell className="text-[12.5px]">
                    {e.promptName ? `${e.promptName} v${e.promptVersionNumber}` : <span className="text-[var(--text-muted)]">ad-hoc</span>}
                  </TableCell>
                  <TableCell className="font-mono text-[11.5px] text-[var(--text-muted)]">{e.models.join(", ")}</TableCell>
                  <TableCell>
                    <div className="inline-flex items-center gap-2 font-mono text-[12px] tabular-nums">
                      <span className="inline-flex items-center gap-1 text-[var(--success)]">
                        <CheckCircle2 className="h-3.5 w-3.5" /> {e.succeeded}
                      </span>
                      {e.failed > 0 && (
                        <span className="inline-flex items-center gap-1 text-[var(--error)]">
                          <XCircle className="h-3.5 w-3.5" /> {e.failed}
                        </span>
                      )}
                      {e.pending > 0 && (
                        <span className="inline-flex items-center gap-1 text-[var(--warning)]">
                          <Clock className="h-3.5 w-3.5" /> {e.pending}
                        </span>
                      )}
                    </div>
                  </TableCell>
                  <TableCell className="text-right font-mono text-[12px] tabular-nums">{fmtNum(e.totalTokens)}</TableCell>
                  <TableCell className="text-right font-mono text-[12px] tabular-nums">{fmtUsd(e.totalCost)}</TableCell>
                  <TableCell><Badge value={e.executionMode} /></TableCell>
                  <TableCell className="font-mono text-[11.5px] tabular-nums text-[var(--text-muted)] whitespace-nowrap">{fmtDate(e.createdAt)}</TableCell>
                  <TableCell className="text-[12.5px] text-[var(--text-muted)]">{e.userName}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </Card>
      )}

      {list.data && <Pager page={list.data.page} totalPages={list.data.totalPages} onPage={setPage} />}
    </div>
  );
}
