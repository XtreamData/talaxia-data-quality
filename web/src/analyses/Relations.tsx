import { useEffect, useState } from "react";
import {
  api,
  num,
  pairKey,
  pct,
  type AnalysisKind,
  type AnalysisView,
  type Column,
  type Dependency,
  type Directions,
  type FrequencyValue,
  type Pair,
  type Redundancy,
  type Result,
  type RunDetail,
} from "../api";
import { Dialog } from "../Dialog";
import { FolderInput, NewAnalysisDialog, SourcePicker, type Source } from "./NewAnalysisDialog";
import { NewMatchDialog } from "./Match";
import { NewCorrelationDialog } from "./Correlation";
import { NewRulesDialog } from "./RulesAnalysis";
import { scoreClass, type OnDrill } from "./Results";
import { visible } from "./DrillDialog";

/** The kinds of analysis: what each looks at and its release. */
export const KINDS: { kind: AnalysisKind; icon: string; label: string; line: string; release: string; ready: boolean }[] = [
  { kind: "column", icon: "▦", label: "Column analysis", line: "The columns of one table: nulls, blanks, duplicates, lengths, ranges, values, patterns, dates.", release: "since 0.2.0", ready: true },
  { kind: "redundancy", icon: "⇄", label: "Redundancy", line: "Values of table A that are missing from table B: orphans and overlap, also between two connections.", release: "0.4.0", ready: true },
  { kind: "dependency", icon: "→", label: "Functional dependency", line: "One column decides another: each postal code one city. Shows the values in conflict.", release: "0.4.0", ready: true },
  { kind: "match", icon: "≋", label: "Match analysis", line: "Rows that describe the same thing: duplicate customers with typos, other e-mails, swapped names.", release: "0.5.0", ready: true },
  { kind: "correlation", icon: "▤", label: "Correlation", line: "How columns vary together: spend by country, dates by status, combinations of values.", release: "0.6.0", ready: true },
  { kind: "rules", icon: "§", label: "Business rules", line: "Rows that break a rule of yours: unknown statuses, future birth dates, orders of an inactive customer.", release: "0.7.0", ready: true },
];

export const kindIcon = (k?: AnalysisKind) => KINDS.find((x) => x.kind === (k ?? "column"))?.icon ?? "▦";
export const kindLabel = (k?: AnalysisKind) => KINDS.find((x) => x.kind === (k ?? "column"))?.label ?? "Column analysis";

/** Labels of the figures of redundancy and dependency runs (History compares them). */
export const RELATION_LABELS: Record<string, string> = {
  "red:bRows": "Rows in B",
  "red:ab:rows": "A in B · rows",
  "red:ab:found": "A in B · found",
  "red:ab:notFound": "A in B · not found",
  "red:ab:nullKey": "A in B · null key",
  "red:ba:rows": "B in A · rows",
  "red:ba:found": "B in A · found",
  "red:ba:notFound": "B in A · not found",
  "red:ba:nullKey": "B in A · null key",
  "fd:skipped": "Rows skipped (null)",
  "fd:determinants": "Determinant values",
  "fd:pairs": "Distinct pairs",
  "fd:strength": "Strength %",
  "fd:conflicts": "Values in conflict",
  "fd:conflictRows": "Rows in conflict",
};

// ------------------------------------------------------------------------------------------------- New analysis

/** New analysis: first the kind, then the kind's own steps. */
export function NewAnalysisFlow(props: {
  project: number;
  folders: string[];
  folder?: string;
  onClose: () => void;
  onCreated: (a: AnalysisView, ran: boolean) => void;
}) {
  const [kind, setKind] = useState<AnalysisKind>("column");
  const [chosen, setChosen] = useState<AnalysisKind | null>(null);
  if (chosen === "column") return <NewAnalysisDialog {...props} />;
  if (chosen === "redundancy" || chosen === "dependency") return <NewRelationDialog {...props} kind={chosen} onBack={() => setChosen(null)} />;
  if (chosen === "match") return <NewMatchDialog {...props} onBack={() => setChosen(null)} />;
  if (chosen === "correlation") return <NewCorrelationDialog {...props} onBack={() => setChosen(null)} />;
  if (chosen === "rules") return <NewRulesDialog {...props} onBack={() => setChosen(null)} />;
  const preview: Record<string, [string, string][]> = {
    column: [["Source", "Connection, schema and table"], ["Columns", "The columns to profile"], ["Indicators", "Defaults by type, change any box"]],
    redundancy: [["Tables", "Table A, and table B on any connection"], ["Keys", "Columns of A paired with columns of B, in order"], ["Directions", "A in B, B in A, or both"]],
    dependency: [["Table", "Connection, schema and table"], ["Dependencies", "Determinant → dependent, as many as needed"], ["Nulls", "Skipped, or counted as a value"]],
    correlation: [["Table", "Connection, schema and table"], ["Correlations", "Numeric, date or nominal: what to group by, what to measure"], ["Run", "No score: the groups that sit oddly stand out"]],
    rules: [["Table", "Connection, schema and table"], ["Rules", "From the installation's library and the project's"], ["Run", "Score: the share of rows that meet all the rules"]],
    match: [["Table", "Connection, schema and table"], ["Keys and columns", "Key columns, columns to compare, date of change"], ["Matching", "Blocking key, rules, Try it: in the analysis's Matching tab"]],
  };
  return (
    <Dialog
      title="New analysis"
      sub={props.folder ? `in Analyses / ${props.folder}` : "in Analyses"}
      width={1040}
      onClose={props.onClose}
      foot={
        <>
          <span className="grow" />
          <button className="btn" onClick={props.onClose}>
            Cancel
          </button>
          <button className="btn primary" onClick={() => setChosen(kind)}>
            Next
          </button>
        </>
      }
    >
      <div style={{ marginBottom: 12 }}>
        <b>What do you want to check?</b> <span className="muted">The kind decides the next steps; it can't be changed later.</span>
      </div>
      <div className="kinds" role="radiogroup" aria-label="Kind of analysis">
        {KINDS.map((k) => (
          <button
            key={k.kind}
            role="radio"
            aria-checked={kind === k.kind}
            className={`kind${kind === k.kind ? " sel" : ""}`}
            disabled={!k.ready}
            onClick={() => setKind(k.kind)}
            onDoubleClick={() => k.ready && setChosen(k.kind)}
          >
            <span className="kind-icon">{k.icon}</span>
            <b>{k.label}</b>
            <span className="muted small">{k.line}</span>
            <span className="pill">{k.ready ? k.release : `coming in ${k.release}`}</span>
          </button>
        ))}
      </div>
      {preview[kind] && (
        <div className="kind-steps">
          {preview[kind].map(([t, s], i) => (
            <div key={t}>
              <b>
                {i + 1} {t}
              </b>
              <div className="muted small">{s}</div>
            </div>
          ))}
        </div>
      )}
    </Dialog>
  );
}

/** The table's columns, read once. */
function useColumns(project: number, s: Partial<Source> | null) {
  const [cols, setCols] = useState<Column[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const id = s?.connection?.id;
  useEffect(() => {
    setCols(null);
    setError(null);
    if (!id || !s?.table) return;
    api
      .columns(project, id, s.containerKind ?? "schema", s.container ?? "", s.table)
      .then(setCols)
      .catch((e) => setError(e.message));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [project, id, s?.container, s?.table]);
  return { cols, error };
}

const tableName = (s: Partial<Source>) => `${s.container ? s.container + "." : ""}${s.table ?? ""}`;

/** The suggested key of B for a key column of A: the same name, else id. */
function suggest(a: string, b: Column[]): string {
  const same = b.find((c) => c.name.toLowerCase() === a.toLowerCase());
  if (same) return same.name;
  const id = b.find((c) => c.name.toLowerCase() === "id");
  return id?.name ?? b[0]?.name ?? "";
}

/** Key columns of A paired with columns of B, and the directions. */
export function KeysEditor({ colsA, colsB, value, onChange, disabled }: {
  colsA: Column[];
  colsB: Column[];
  value: { columnsA: string[]; columnsB: string[]; directions: Directions };
  onChange: (v: { columnsA: string[]; columnsB: string[]; directions: Directions }) => void;
  disabled?: boolean;
}) {
  const set = (k: number, side: "A" | "B", name: string) => {
    const a = [...value.columnsA];
    const b = [...value.columnsB];
    if (side === "A") {
      a[k] = name;
      if (!b[k]) b[k] = suggest(name, colsB);
    } else b[k] = name;
    onChange({ ...value, columnsA: a, columnsB: b });
  };
  return (
    <div className="card pad">
      <table className="list">
        <thead>
          <tr>
            <th>Key column of A</th>
            <th />
            <th>Column of B</th>
            <th />
          </tr>
        </thead>
        <tbody>
          {value.columnsA.map((a, k) => (
            <tr key={k}>
              <td>
                <select aria-label={`Key column ${k + 1} of A`} value={a} disabled={disabled} onChange={(e) => set(k, "A", e.target.value)}>
                  {colsA.map((c) => (
                    <option key={c.name} value={c.name}>
                      {c.name} · {c.type}
                    </option>
                  ))}
                </select>
              </td>
              <td className="muted">paired with</td>
              <td>
                <select aria-label={`Key column ${k + 1} of B`} value={value.columnsB[k] ?? ""} disabled={disabled} onChange={(e) => set(k, "B", e.target.value)}>
                  {colsB.map((c) => (
                    <option key={c.name} value={c.name}>
                      {c.name} · {c.type}
                    </option>
                  ))}
                </select>
              </td>
              <td>
                {value.columnsA.length > 1 && !disabled && (
                  <button
                    className="btn small"
                    onClick={() => onChange({ ...value, columnsA: value.columnsA.filter((_, i) => i !== k), columnsB: value.columnsB.filter((_, i) => i !== k) })}
                  >
                    Remove
                  </button>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      {!disabled && value.columnsA.length < 10 && (
        <button
          className="btn small"
          style={{ marginTop: 8 }}
          onClick={() => {
            const a = colsA.find((c) => !value.columnsA.includes(c.name))?.name ?? colsA[0]?.name ?? "";
            onChange({ ...value, columnsA: [...value.columnsA, a], columnsB: [...value.columnsB, suggest(a, colsB)] });
          }}
        >
          Add key column
        </button>
      )}
      <div className="row" style={{ display: "flex", gap: 16, marginTop: 14, alignItems: "center" }} role="radiogroup" aria-label="Directions">
        <b className="small">Directions</b>
        {(
          [
            ["AB", "A in B"],
            ["BA", "B in A"],
            ["BOTH", "Both"],
          ] as [Directions, string][]
        ).map(([d, l]) => (
          <label key={d} className="small" style={{ display: "flex", gap: 6, alignItems: "center" }}>
            <input type="radio" name="directions" checked={value.directions === d} disabled={disabled} onChange={() => onChange({ ...value, directions: d })} />
            {l}
          </label>
        ))}
        <span className="note">The score counts A in B (B in A when only that runs); nulls in the key are counted apart.</span>
      </div>
    </div>
  );
}

/** Determinant → dependent pairs over the table's columns, and the null option. */
export function PairsEditor({ cols, value, onChange, disabled }: {
  cols: Column[];
  value: Dependency;
  onChange: (d: Dependency) => void;
  disabled?: boolean;
}) {
  const set = (k: number, p: Partial<Pair>) => onChange({ ...value, pairs: value.pairs.map((x, i) => (i === k ? { ...x, ...p } : x)) });
  return (
    <div className="card pad">
      <table className="list">
        <thead>
          <tr>
            <th>Determinant</th>
            <th />
            <th>Dependent</th>
            <th />
          </tr>
        </thead>
        <tbody>
          {value.pairs.map((p, k) => (
            <tr key={k}>
              <td>
                <select aria-label={`Determinant ${k + 1}`} value={p.determinant} disabled={disabled} onChange={(e) => set(k, { determinant: e.target.value })}>
                  {cols.map((c) => (
                    <option key={c.name}>{c.name}</option>
                  ))}
                </select>
              </td>
              <td className="muted">decides</td>
              <td>
                <select aria-label={`Dependent ${k + 1}`} value={p.dependent} disabled={disabled} onChange={(e) => set(k, { dependent: e.target.value })}>
                  {cols.map((c) => (
                    <option key={c.name}>{c.name}</option>
                  ))}
                </select>
                {p.determinant === p.dependent && <span className="bad small"> a column can't decide itself</span>}
              </td>
              <td>
                {value.pairs.length > 1 && !disabled && (
                  <button className="btn small" onClick={() => onChange({ ...value, pairs: value.pairs.filter((_, i) => i !== k) })}>
                    Remove
                  </button>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      {!disabled && (
        <button
          className="btn small"
          style={{ marginTop: 8 }}
          onClick={() => onChange({ ...value, pairs: [...value.pairs, { determinant: cols[0]?.name ?? "", dependent: cols[1]?.name ?? cols[0]?.name ?? "" }] })}
        >
          Add dependency
        </button>
      )}
      <label className="small" style={{ display: "flex", gap: 8, alignItems: "center", marginTop: 14 }}>
        <input type="checkbox" checked={!!value.includeNulls} disabled={disabled} onChange={(e) => onChange({ ...value, includeNulls: e.target.checked })} />
        Count a null as a value <span className="note">(else rows with a null in either column are skipped, and counted)</span>
      </label>
    </div>
  );
}

function NewRelationDialog({ project, folders, folder, onClose, onCreated, kind, onBack }: {
  project: number;
  folders: string[];
  folder?: string;
  onClose: () => void;
  onCreated: (a: AnalysisView, ran: boolean) => void;
  kind: "redundancy" | "dependency";
  onBack: () => void;
}) {
  const red = kind === "redundancy";
  const [step, setStep] = useState(1);
  const [a, setA] = useState<Partial<Source>>({});
  const [b, setB] = useState<Partial<Source>>({});
  const { cols: colsA, error: errA } = useColumns(project, step >= 2 ? a : null);
  const { cols: colsB, error: errB } = useColumns(project, red && step >= 3 ? b : null);
  const [keys, setKeys] = useState<{ columnsA: string[]; columnsB: string[]; directions: Directions } | null>(null);
  const [dep, setDep] = useState<Dependency | null>(null);
  const [name, setName] = useState("");
  const [folderName, setFolderName] = useState(folder ?? "");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  // defaults once the columns are known
  useEffect(() => {
    if (red && colsA && colsB && !keys) {
      // a column both tables have (customer_id), else one that looks like a key of another table, else the first
      const k =
        colsA.find((c) => colsB.some((x) => x.name.toLowerCase() === c.name.toLowerCase())) ??
        colsA.slice(1).find((c) => c.name.toLowerCase().endsWith("_id")) ??
        colsA[0];
      setKeys({ columnsA: [k.name], columnsB: [suggest(k.name, colsB)], directions: "BOTH" });
    }
    if (!red && colsA && !dep) setDep({ pairs: [{ determinant: colsA[0]?.name ?? "", dependent: colsA[1]?.name ?? colsA[0]?.name ?? "" }], includeNulls: false });
  }, [red, colsA, colsB, keys, dep]);

  const last = red ? 3 : 2;
  const next = () => {
    if (step === 1 && !name) setName(red ? "" : `${a.table} dependencies`);
    if (red && step === 2 && !name) setName(`${a.table} to ${b.table}`);
    setStep(step + 1);
  };

  const create = async (run: boolean) => {
    if (!a.connection || !a.table) return;
    setBusy(true);
    setError(null);
    try {
      const redundancy: Redundancy | undefined =
        red && b.connection && b.table && keys
          ? { connectionId: b.connection.id, containerKind: b.containerKind ?? "none", container: b.container, table: b.table, ...keys }
          : undefined;
      const x = await api.createAnalysis(project, {
        name,
        folder: folderName,
        kind,
        connectionId: a.connection.id,
        containerKind: a.containerKind ?? "none",
        container: a.container,
        table: a.table,
        columns: [],
        redundancy,
        dependency: red ? undefined : dep ?? undefined,
      });
      if (run) await api.runAnalysis(project, x.id);
      onCreated(x, run);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
      setBusy(false);
    }
  };

  const steps = red
    ? [
        { n: 1, title: "Table A", sub: a.table ? `${a.connection?.name} · ${tableName(a)}` : "The table whose keys are looked for" },
        { n: 2, title: "Table B", sub: b.table ? `${b.connection?.name} · ${tableName(b)}` : "Where they are looked for, any connection" },
        { n: 3, title: "Keys", sub: keys ? `${keys.columnsA.join(", ")} → ${keys.columnsB.join(", ")}` : "Pairs of columns, directions" },
      ]
    : [
        { n: 1, title: "Table", sub: a.table ? `${a.connection?.name} · ${tableName(a)}` : "Connection, schema and table" },
        { n: 2, title: "Dependencies", sub: dep ? `${dep.pairs.length} dependenc${dep.pairs.length === 1 ? "y" : "ies"}` : "Determinant → dependent" },
      ];
  const canNext = step === 1 ? !!a.table : step === 2 ? !!b.table : false;
  const ready = name.trim() !== "" && (red ? !!keys && keys.columnsA.every((c, i) => c && keys.columnsB[i]) : !!dep && dep.pairs.every((p) => p.determinant !== p.dependent));

  return (
    <Dialog
      title={`New ${red ? "redundancy" : "functional dependency"} analysis`}
      sub={folderName ? `in Analyses / ${folderName}` : "in Analyses"}
      width={1160}
      onClose={onClose}
      foot={
        <>
          <button className="btn" onClick={() => (step === 1 ? onBack() : setStep(step - 1))} disabled={busy}>
            Back
          </button>
          <span className="muted small">{step === last ? "Nothing runs until you press Run" : ""}</span>
          <span className="grow" />
          <button className="btn" onClick={onClose} disabled={busy}>
            Cancel
          </button>
          {step < last ? (
            <button className="btn primary" disabled={!canNext} onClick={next}>
              Next
            </button>
          ) : (
            <>
              <button className="btn" disabled={busy || !ready} onClick={() => create(false)}>
                Create
              </button>
              <button className="btn primary" disabled={busy || !ready} onClick={() => create(true)}>
                Create and run
              </button>
            </>
          )}
        </>
      }
    >
      <ol className="steps" style={{ gridTemplateColumns: `repeat(${steps.length}, 1fr)` }}>
        {steps.map((s) => (
          <li key={s.n} className={step === s.n ? "on" : step > s.n ? "done" : ""}>
            <span className="n">{step > s.n ? "✓" : s.n}</span>
            <div>
              <b>
                {s.n} {s.title}
              </b>
              <div className="muted small">{s.sub}</div>
            </div>
          </li>
        ))}
      </ol>
      {(error || errA || errB) && <div className="error">{error ?? errA ?? errB}</div>}
      {step === 1 && <SourcePicker project={project} value={a} onChange={setA} />}
      {red && step === 2 && (
        <>
          <div className="note" style={{ marginBottom: 8 }}>
            Table B may be on another connection: Data Quality then reads both tables' keys (at most 200,000 each) and compares them itself.
          </div>
          <SourcePicker project={project} value={b} onChange={setB} />
        </>
      )}
      {step === last && (
        <>
          <div className="form" style={{ gridTemplateColumns: "60px minmax(0, 340px) 60px minmax(0, 260px)", marginBottom: 12 }}>
            <label htmlFor="rel-name">Name</label>
            <input id="rel-name" value={name} onChange={(e) => setName(e.target.value)} />
            <label htmlFor="rel-folder">Folder</label>
            <FolderInput id="rel-folder" value={folderName} folders={folders} onChange={setFolderName} />
          </div>
          {red && colsA && colsB && keys && <KeysEditor colsA={colsA} colsB={colsB} value={keys} onChange={setKeys} />}
          {!red && colsA && dep && <PairsEditor cols={colsA} value={dep} onChange={setDep} />}
          {(!colsA || (red && !colsB)) && !errA && !errB && <div className="empty small">Reading the columns…</div>}
        </>
      )}
    </Dialog>
  );
}

// ----------------------------------------------------------------------------------------------------- Setup tab

/** Tables and keys, or table and dependencies, of a saved analysis; Data Stewards change them (a new version). */
export function RelationSetupTab({ a, project, steward, onSave }: {
  a: AnalysisView;
  project: number;
  steward: boolean;
  onSave: (p: { redundancy?: Redundancy; dependency?: Dependency }, m: string) => Promise<boolean>;
}) {
  const red = a.definition.redundancy ?? null;
  const [colsA, setColsA] = useState<Column[] | null>(null);
  const [colsB, setColsB] = useState<Column[] | null>(null);
  const [keys, setKeys] = useState(red ? { columnsA: red.columnsA, columnsB: red.columnsB, directions: red.directions } : null);
  const [dep, setDep] = useState<Dependency | null>(a.definition.dependency ?? null);
  const [error, setError] = useState<string | null>(null);
  const [connB, setConnB] = useState<string | null>(null);
  useEffect(() => {
    setKeys(red ? { columnsA: red.columnsA, columnsB: red.columnsB, directions: red.directions } : null);
    setDep(a.definition.dependency ?? null);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [a]);
  useEffect(() => {
    api.columns(project, a.connectionId, a.containerKind, a.container ?? "", a.table).then(setColsA).catch((e) => setError(e.message));
    if (red) {
      api.columns(project, red.connectionId, red.containerKind, red.container ?? "", red.table).then(setColsB).catch((e) => setError(e.message));
      api.connections(project).then((cs) => setConnB(cs.find((c) => c.id === red.connectionId)?.name ?? "?")).catch(() => undefined);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [project, a.id]);
  const dirty = red
    ? JSON.stringify(keys) !== JSON.stringify({ columnsA: red.columnsA, columnsB: red.columnsB, directions: red.directions })
    : JSON.stringify(dep) !== JSON.stringify(a.definition.dependency);
  const save = () =>
    red && keys ? onSave({ redundancy: { ...red, ...keys } }, "Keys saved.") : dep ? onSave({ dependency: dep }, "Dependencies saved.") : Promise.resolve(false);
  // columns read from the source: fall back to the names kept, so the tab shows without the source
  const names = (n: string[]) => n.map((name) => ({ name, type: "", kind: "OTHER" }) as Column);
  return (
    <>
      {dirty && steward && (
        <div className="savebar">
          <span className="small">Unsaved changes. Saving makes a new version; past runs keep showing what they ran.</span>
          <span className="grow" />
          <button
            className="btn"
            onClick={() => {
              setKeys(red ? { columnsA: red.columnsA, columnsB: red.columnsB, directions: red.directions } : null);
              setDep(a.definition.dependency ?? null);
            }}
          >
            Discard
          </button>
          <button className="btn primary" onClick={save}>
            Save
          </button>
        </div>
      )}
      {error && <div className="warnbox">The source's columns could not be read ({error}); the analysis shows as saved.</div>}
      <section className="card pad">
        <div className="form" style={{ gridTemplateColumns: "150px minmax(0, 1fr)" }}>
          <label>{red ? "Table A" : "Table"}</label>
          <span>
            <span className="mono">{a.connectionName}</span> · <span className="mono">{a.container ? `${a.container}.` : ""}{a.table}</span>
          </span>
          {red && (
            <>
              <label>Table B</label>
              <span>
                <span className="mono">{connB ?? "…"}</span> · <span className="mono">{red.container ? `${red.container}.` : ""}{red.table}</span>
                {red.connectionId !== a.connectionId && <span className="note"> · another connection: keys compared in Data Quality, at most 200,000 each</span>}
              </span>
            </>
          )}
        </div>
      </section>
      {red && keys && (
        <KeysEditor colsA={colsA ?? names(red.columnsA)} colsB={colsB ?? names(red.columnsB)} value={keys} onChange={setKeys} disabled={!steward} />
      )}
      {dep && <PairsEditor cols={colsA ?? names([...new Set(dep.pairs.flatMap((p) => [p.determinant, p.dependent]))])} value={dep} onChange={setDep} disabled={!steward} />}
    </>
  );
}

// ------------------------------------------------------------------------------------------------------- Results

type Figures = Map<string, Result>;
const val = (f: Figures, column: string, id: string) => {
  const r = f.get(`${column}\u0000${id}`);
  return r?.ok && r.value != null ? Number(r.value) : undefined;
};
const failed = (f: Figures, column: string, id: string) => {
  const r = f.get(`${column}\u0000${id}`);
  return r && !r.ok ? r : undefined;
};

function Tile({ k, v, note, cls }: { k: string; v: string; note?: string; cls?: string }) {
  return (
    <div className="card pad tile">
      <div className="k">{k}</div>
      <div className={`v ${cls ?? ""}`}>{v}</div>
      {note && <div className="note">{note}</div>}
    </div>
  );
}

function Sql({ results }: { results: (Result | undefined)[] }) {
  const texts = [...new Set(results.filter((r): r is Result => !!r?.sql).map((r) => r.sql as string))];
  if (texts.length === 0) return null;
  return (
    <details className="small">
      <summary className="muted">SQL</summary>
      {texts.map((t) => (
        <pre key={t} className="mono sql">
          {t}
        </pre>
      ))}
    </details>
  );
}

/** One direction of a redundancy run: a bar of found / not found / null key, the counts, and the rows behind them. */
function Direction({ id, title, sub, f, onDrill, info }: { id: "ab" | "ba"; title: string; sub: string; f: Figures; onDrill?: OnDrill; info?: boolean }) {
  const p = `red:${id}:`;
  const err = failed(f, "", p + "rows");
  const rows = val(f, "", p + "rows");
  const parts: [string, string, number | undefined, string | null][] = [
    ["Found", "var(--ok)", val(f, "", p + "found"), null],
    ["Not found", "var(--err)", val(f, "", p + "notFound"), "notFound"],
    ["Null key", "var(--warn)", val(f, "", p + "nullKey"), "nullKey"],
  ];
  return (
    <section className="card pad" aria-label={title}>
      <div style={{ display: "flex", gap: 8, alignItems: "baseline", marginBottom: 10 }}>
        <b>{title}</b>
        <span className="muted small">{sub}</span>
      </div>
      {err ? (
        <div className="error">{err.error}</div>
      ) : rows === undefined ? (
        <div className="muted small">Not run yet.</div>
      ) : (
        <>
          <div className="stackbar" role="img" aria-label={`${title}: ${parts.map(([l, , v]) => `${l} ${v ?? 0}`).join(", ")}`}>
            {parts.map(([l, c, v]) => (rows > 0 && v ? <span key={l} style={{ width: `${(100 * v) / rows}%`, background: c }} /> : null))}
          </div>
          <table className="list" style={{ marginTop: 10 }}>
            <tbody>
              {parts.map(([l, c, v, kind]) => (
                <tr key={l}>
                  <td>
                    <span className="swatch" style={{ background: c }} /> {l}
                  </td>
                  <td className="num">{num(v)}</td>
                  <td className="num muted">{rows ? pct((100 * (v ?? 0)) / rows, 2) : "—"}</td>
                  <td className="num">
                    {kind && onDrill && (v ?? 0) > 0 && (
                      <button className="link" onClick={() => onDrill({ column: id, kind: kind as "notFound" | "nullKey" }, `${title} · ${l.toLowerCase()}`, v)}>
                        Show rows
                      </button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          {info && <div className="note">Informational: not part of the score.</div>}
        </>
      )}
      <Sql results={[f.get(`\u0000${p}rows`)]} />
    </section>
  );
}

export function RedundancyResults({ detail, a, onDrill }: { detail: RunDetail; a: AnalysisView; onDrill?: OnDrill }) {
  const r = detail.definition.redundancy;
  const f: Figures = new Map(detail.results.map((x) => [`${x.column}\u0000${x.indicator}`, x]));
  if (!r) return null;
  const tA = `${a.container ? a.container + "." : ""}${a.table}`;
  const tB = `${r.container ? r.container + "." : ""}${r.table}`;
  const score = detail.scores[""];
  const run = detail.run;
  const main: "ab" | "ba" = r.directions === "BA" ? "ba" : "ab";
  const across = r.connectionId !== a.connectionId;
  return (
    <>
      <div className="tiles five">
        <Tile k="Score" v={pct(score)} cls={scoreClass(score)} note={main === "ab" ? "rows of A found in B" : "rows of B found in A"} />
        <Tile k={`Rows in A · ${a.table}`} v={num(val(f, "", "rowCount"))} note={a.connectionName} />
        <Tile k={`Rows in B · ${r.table}`} v={num(val(f, "", "red:bRows"))} note={across ? "another connection" : a.connectionName} />
        <Tile k={main === "ab" ? "A not in B" : "B not in A"} v={num(val(f, "", `red:${main}:notFound`))} cls="poor" note="rows whose key is missing" />
        <Tile k={main === "ab" ? "A with a null key" : "B with a null key"} v={num(val(f, "", `red:${main}:nullKey`))} cls="fair" note="counted apart" />
      </div>
      {run.status === "FAILED" && run.message && <div className="error">{run.message}</div>}
      {run.status === "STOPPED" && <div className="warnbox">{run.message ?? "Stopped."} The figures found until then are shown.</div>}
      <section className="card pad" style={{ display: "flex", gap: 14, alignItems: "center", flexWrap: "wrap" }}>
        <span className="mono chip">
          {tA} ({r.columnsA.join(", ")})
        </span>
        <span className="muted">paired with</span>
        <span className="mono chip">
          {tB} ({r.columnsB.join(", ")})
        </span>
        <span className="muted small">
          {across
            ? "Another connection: Data Quality read both tables' keys (at most 200,000 each) and compared them."
            : "Same connection: compared in the database, one query per direction."}
        </span>
      </section>
      <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 14 }}>
        {r.directions !== "BA" && <Direction id="ab" title="A in B" sub={`Each row of ${a.table} has its key in ${r.table}`} f={f} onDrill={onDrill} />}
        {r.directions !== "AB" && (
          <Direction id="ba" title="B in A" sub={`Each row of ${r.table} has its key in ${a.table}`} f={f} onDrill={onDrill} info={r.directions === "BOTH"} />
        )}
      </div>
      <div className="note">{onDrill ? "Show rows fetches the first 100 rows, live from the source." : ""}</div>
    </>
  );
}

export function DependencyResults({ detail, a, onDrill }: { detail: RunDetail; a: AnalysisView; onDrill?: OnDrill }) {
  const d = detail.definition.dependency;
  const [picked, setPicked] = useState<string | null>(null);
  const [open, setOpen] = useState<number | null>(null);
  const [filter, setFilter] = useState("");
  const f: Figures = new Map(detail.results.map((x) => [`${x.column}\u0000${x.indicator}`, x]));
  if (!d) return null;
  const keys = d.pairs.map(pairKey);
  const current = keys.includes(picked ?? "") ? (picked as string) : keys[0];
  const pair = d.pairs[keys.indexOf(current)];
  const rows = detail.run.rowCount ?? undefined;
  const scores = detail.scores;
  const totalConflicts = keys.reduce((s, k) => s + (val(f, k, "fd:conflicts") ?? 0), 0);
  const withConflicts = keys.filter((k) => (val(f, k, "fd:conflicts") ?? 0) > 0).length;
  const largest: FrequencyValue[] = detail.values[current]?.["fd:largest"] ?? [];
  const shown = largest.map((v, k) => ({ v, k })).filter(({ v }) => !filter || (v.value ?? "(null)").toLowerCase().includes(filter.toLowerCase()));
  const strength = val(f, current, "fd:strength");
  const run = detail.run;
  const fail = ["fd:determinants", "fd:pairs", "fd:conflicts", "fd:largest", "fd:strength"].map((i) => failed(f, current, i)).find(Boolean);
  return (
    <>
      <div className="tiles five">
        <Tile k="Score" v={pct(scores[""])} cls={scoreClass(scores[""])} note={`mean strength of ${keys.length}`} />
        <Tile k="Table" v={a.table} note={a.connectionName} />
        <Tile k="Rows" v={num(rows)} note={run.rowFilter ? `WHERE ${run.rowFilter}` : "no row filter"} />
        <Tile k="Dependencies" v={num(keys.length)} note={`${withConflicts} with conflicts`} />
        <Tile k="Conflicts" v={num(totalConflicts)} cls={totalConflicts ? "fair" : "good"} note="determinant values" />
      </div>
      {run.status === "FAILED" && run.message && <div className="error">{run.message}</div>}
      {run.status === "STOPPED" && <div className="warnbox">{run.message ?? "Stopped."} The figures found until then are shown.</div>}
      <div className="split">
        <nav className="card collist" aria-label="Dependencies">
          <div className="collist-head">
            {a.table} · {keys.length} dependenc{keys.length === 1 ? "y" : "ies"}
          </div>
          <ul>
            {keys.map((k) => (
              <li key={k}>
                <button
                  className={k === current ? "sel" : ""}
                  aria-current={k === current ? "true" : undefined}
                  onClick={() => {
                    setPicked(k);
                    setOpen(null);
                  }}
                >
                  <span className="mono name">{k}</span>
                  <span className="faint small type">{(val(f, k, "fd:conflicts") ?? 0) > 0 ? `${num(val(f, k, "fd:conflicts"))} conflicts` : "no conflict"}</span>
                  <span className={`small sc ${scoreClass(scores[k])}`}>{scores[k] !== undefined ? pct(scores[k]) : "—"}</span>
                </button>
              </li>
            ))}
          </ul>
        </nav>
        <section className="card pad" aria-label={current} style={{ display: "flex", flexDirection: "column", gap: 14 }}>
          <div style={{ display: "flex", gap: 10, alignItems: "center" }}>
            <h2 className="mono" style={{ margin: 0 }}>
              {current}
            </h2>
            <span className="pill">{d.includeNulls ? "null is a value" : "nulls skipped"}</span>
          </div>
          {fail && <div className="error">{fail.error}</div>}
          <div className="tiles">
            <div className="tile">
              <div className="k">Strength</div>
              <div className={`v ${scoreClass(strength)}`}>{pct(strength)}</div>
              <div className="note">
                {num(val(f, current, "fd:determinants"))} {pair.determinant} values ÷ {num(val(f, current, "fd:pairs"))} pairs
              </div>
            </div>
            <div className="tile">
              <div className="k">{pair.determinant} values in conflict</div>
              <div className="v">{num(val(f, current, "fd:conflicts"))}</div>
              <div className="note">more than one {pair.dependent}</div>
            </div>
            <div className="tile">
              <div className="k">Rows in conflict</div>
              <div className="v">{num(val(f, current, "fd:conflictRows"))}</div>
              <div className="note">{rows ? `${pct((100 * (val(f, current, "fd:conflictRows") ?? 0)) / rows)} of ${num(rows)}` : ""}</div>
            </div>
            <div className="tile">
              <div className="k">Rows skipped</div>
              <div className="v">{d.includeNulls ? "—" : num(val(f, current, "fd:skipped"))}</div>
              <div className="note">{d.includeNulls ? "nulls are values" : `${pair.determinant} or ${pair.dependent} null`}</div>
            </div>
          </div>
          {largest.length > 0 && (
            <>
              <div style={{ display: "flex", gap: 10, alignItems: "center" }}>
                <b>Conflicts</b>
                <span className="muted small">
                  largest first{largest.length < (val(f, current, "fd:conflicts") ?? 0) ? ` · the ${largest.length} largest of ${num(val(f, current, "fd:conflicts"))}` : ""} ·{" "}
                  {pair.dependent} values with their rows · _ marks a leading or trailing space
                </span>
                <span className="grow" style={{ flex: 1 }} />
                {onDrill && (
                  <button className="btn small" onClick={() => onDrill({ column: current, kind: "conflict" }, `${current} · every conflict`, val(f, current, "fd:conflictRows"))}>
                    Rows of every conflict
                  </button>
                )}
                {largest.length > 8 && <input placeholder={`Filter ${pair.determinant}`} value={filter} onChange={(e) => setFilter(e.target.value)} style={{ width: 180 }} />}
              </div>
              <table className="list">
                <thead>
                  <tr>
                    <th>{pair.determinant}</th>
                    <th className="num">rows</th>
                    <th className="num">{pair.dependent} values</th>
                    <th>{pair.dependent} values (rows)</th>
                    <th />
                  </tr>
                </thead>
                <tbody>
                  {shown.map(({ v, k }) => {
                    const split = detail.values[current]?.[`fd:split:${k}`] ?? [];
                    return (
                      <tr key={k} className={open === k ? "sel click" : "click"} onClick={() => setOpen(open === k ? null : k)}>
                        <td className="mono">{v.isNull ? <span className="faint">(null)</span> : visible(v.value ?? "")}</td>
                        <td className="num">{num(v.count)}</td>
                        <td className="num">{split.length}</td>
                        <td className="small">
                          {split.slice(0, open === k ? split.length : 4).map((s, i) => (
                            <span key={i}>
                              {i > 0 && ", "}
                              <span className="mono" title={s.value ?? undefined}>{s.isNull ? "(null)" : visible(s.value ?? "")}</span> <span className="muted">({num(s.count)})</span>
                            </span>
                          ))}
                          {open !== k && split.length > 4 && <span className="muted"> … {split.length - 4} more</span>}
                        </td>
                        <td className="num">
                          {onDrill && (
                            <button
                              className="link"
                              onClick={(e) => {
                                e.stopPropagation();
                                onDrill(
                                  v.isNull ? { column: current, kind: "conflict", isNull: true } : { column: current, kind: "conflict", value: v.value },
                                  `${pair.determinant} ${v.isNull ? "(null)" : v.value}`,
                                  v.count,
                                );
                              }}
                            >
                              Show rows
                            </button>
                          )}
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </>
          )}
          {largest.length === 0 && !fail && val(f, current, "fd:conflicts") === 0 && (
            <div className="okbox">
              ✓ Each {pair.determinant} has one {pair.dependent}.
            </div>
          )}
          <Sql results={["fd:determinants", "fd:pairs", "fd:conflicts", "fd:conflictRows", "fd:largest"].map((i) => f.get(`${current}\u0000${i}`))} />
        </section>
      </div>
    </>
  );
}
