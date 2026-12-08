/** Line diff (longest common subsequence) shaped for a side-by-side view. */

export type DiffOp = { type: "eq" | "del" | "add"; text: string };

/** One row of the side-by-side view. A null side is an empty cell. */
export type DiffRow =
  | { kind: "line"; left: string | null; right: string | null; leftNo: number | null; rightNo: number | null; change: "eq" | "del" | "add" | "mod" }
  | { kind: "skip"; count: number };

const MAX_CELLS = 4_000_000; // above this the LCS table is too large; fall back to "all removed, all added"

export function diffLines(a: string, b: string): DiffOp[] {
  const A = a === "" ? [] : a.split("\n");
  const B = b === "" ? [] : b.split("\n");
  // trim the common head and tail first: most edits touch a few lines
  let start = 0;
  while (start < A.length && start < B.length && A[start] === B[start]) start++;
  let endA = A.length, endB = B.length;
  while (endA > start && endB > start && A[endA - 1] === B[endB - 1]) { endA--; endB--; }
  const head: DiffOp[] = A.slice(0, start).map((text) => ({ type: "eq", text }));
  const tail: DiffOp[] = A.slice(endA).map((text) => ({ type: "eq", text }));
  const a2 = A.slice(start, endA), b2 = B.slice(start, endB);
  const n = a2.length, m = b2.length;
  let middle: DiffOp[];
  if (n * m > MAX_CELLS) {
    middle = [...a2.map((text) => ({ type: "del" as const, text })), ...b2.map((text) => ({ type: "add" as const, text }))];
  } else {
    const L: Uint32Array[] = Array.from({ length: n + 1 }, () => new Uint32Array(m + 1));
    for (let i = n - 1; i >= 0; i--)
      for (let j = m - 1; j >= 0; j--)
        L[i][j] = a2[i] === b2[j] ? L[i + 1][j + 1] + 1 : Math.max(L[i + 1][j], L[i][j + 1]);
    middle = [];
    let i = 0, j = 0;
    while (i < n && j < m) {
      if (a2[i] === b2[j]) { middle.push({ type: "eq", text: a2[i] }); i++; j++; }
      else if (L[i + 1][j] >= L[i][j + 1]) middle.push({ type: "del", text: a2[i++] });
      else middle.push({ type: "add", text: b2[j++] });
    }
    while (i < n) middle.push({ type: "del", text: a2[i++] });
    while (j < m) middle.push({ type: "add", text: b2[j++] });
  }
  return [...head, ...middle, ...tail];
}

/** Pairs removed and added runs on the same row; folds long unchanged runs, keeping `context` lines around changes. */
export function sideBySide(ops: DiffOp[], context = 3): DiffRow[] {
  const rows: Extract<DiffRow, { kind: "line" }>[] = [];
  let ln = 1, rn = 1, k = 0;
  while (k < ops.length) {
    if (ops[k].type === "eq") {
      rows.push({ kind: "line", left: ops[k].text, right: ops[k].text, leftNo: ln++, rightNo: rn++, change: "eq" });
      k++;
      continue;
    }
    const dels: string[] = [], adds: string[] = [];
    while (k < ops.length && ops[k].type !== "eq") {
      (ops[k].type === "del" ? dels : adds).push(ops[k].text);
      k++;
    }
    for (let r = 0; r < Math.max(dels.length, adds.length); r++) {
      const l = r < dels.length ? dels[r] : null, rt = r < adds.length ? adds[r] : null;
      rows.push({
        kind: "line", left: l, right: rt,
        leftNo: l !== null ? ln++ : null, rightNo: rt !== null ? rn++ : null,
        change: l !== null && rt !== null ? "mod" : l !== null ? "del" : "add",
      });
    }
  }
  // fold unchanged stretches far from any change
  const near = rows.map(() => false);
  rows.forEach((r, i) => {
    if (r.change !== "eq") for (let d = -context; d <= context; d++) if (rows[i + d]) near[i + d] = true;
  });
  const out: DiffRow[] = [];
  let skipped = 0;
  rows.forEach((r, i) => {
    if (near[i]) {
      if (skipped) { out.push({ kind: "skip", count: skipped }); skipped = 0; }
      out.push(r);
    } else skipped++;
  });
  if (skipped) out.push({ kind: "skip", count: skipped });
  return out;
}

export function countChanges(ops: DiffOp[]) {
  return { added: ops.filter((o) => o.type === "add").length, removed: ops.filter((o) => o.type === "del").length };
}
