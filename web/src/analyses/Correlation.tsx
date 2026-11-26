import { useEffect, useState } from "react";
import {
  api,
  correlationKey,
  num,
  type AnalysisBody,
  type AnalysisView,
  type Column,
  type CorrelationItem,
  type CorrelationKind,
  type FrequencyValue,
  type Result,
  type RunDetail,
} from "../api";
import { Dialog } from "../Dialog";
import { visible } from "./DrillDialog";
import { FolderInput, SourcePicker, type Source } from "./NewAnalysisDialog";
import { type OnDrill } from "./Results";

export const CORRELATION_KIND: Record<CorrelationKind, string> = {
  NOMINAL: "combinations of values",
  NUMERIC: "a number by group",
  DATE: "dates by group",
};

/** For the History compare: labels of the correlation figures. */
export const CORRELATION_LABELS: Record<string, string> = {
  "corr:rows": "Rows",
  "corr:groups": "Groups",
  "corr:top": "Groups kept",
  "corr:measured": "Values measured",
  "corr:min": "Minimum",
  "corr:avg": "Average",
  "corr:max": "Maximum",
  "corr:first": "First date",
  "corr:last": "Last date",
  "corr:grid": "Rows in the grid",
};

/** A first correlation: a number by the first text column, else two text columns. */
export function defaultItems(cols: Column[]): CorrelationItem[] {
  const text = cols.filter((c) => c.kind === "TEXT" && !c.primaryKey);
  const number = cols.find((c) => c.kind === "NUMBER" && !c.primaryKey);
  const date = cols.find((c) => c.kind === "DATE");
  const out: CorrelationItem[] = [];
  if (text[0] && number) out.push({ kind: "NUMERIC", groupBy: [text[0].name], measure: number.name });
  if (text[0] && date) out.push({ kind: "DATE", groupBy: [text[0].name], measure: date.name });
  if (text.length >= 2) out.push({ kind: "NOMINAL", groupBy: [text[0].name, text[1].name] });
  return out.length ? out : [{ kind: "NOMINAL", groupBy: cols.slice(0, 2).map((c) => c.name) }];
}

/** The correlations of an analysis: kind, columns to group by, the number or date, Counts only. */
export function CorrelationEditor({ cols, items, onChange, disabled }: {
  cols: Column[];
  items: CorrelationItem[];
  onChange: (i: CorrelationItem[]) => void;
  disabled?: boolean;
}) {
  const set = (k: number, p: Partial<CorrelationItem>) => onChange(items.map((x, i) => (i === k ? { ...x, ...p } : x)));
  const measures = (kind: CorrelationKind) => cols.filter((c) => (kind === "NUMERIC" ? c.kind === "NUMBER" : c.kind === "DATE"));
  const keys = items.map(correlationKey);
  return (
    <div className="card pad">
      <table className="list rules">
        <thead>
          <tr>
            <th>Kind</th>
            <th>Group by</th>
            <th>Number or date</th>
            <th title="Keep the groups' counts, not their values">Counts only</th>
            <th />
          </tr>
        </thead>
        <tbody>
          {items.map((it, k) => (
            <tr key={k}>
              <td>
                <select
                  aria-label={`Kind of correlation ${k + 1}`}
                  value={it.kind}
                  disabled={disabled}
                  onChange={(e) => {
                    const kind = e.target.value as CorrelationKind;
                    set(k, { kind, measure: kind === "NOMINAL" ? null : (measures(kind).find((c) => c.name === it.measure) ?? measures(kind)[0])?.name ?? null });
                  }}
                >
                  <option value="NUMERIC">Numeric</option>
                  <option value="DATE">Date</option>
                  <option value="NOMINAL">Nominal</option>
                </select>
                <div className="faint small">{CORRELATION_KIND[it.kind]}</div>
              </td>
              <td className="wrap">
                {it.groupBy.map((g, i) => (
                  <span key={i} style={{ display: "inline-flex", gap: 4, marginRight: 6, marginBottom: 4 }}>
                    <select
                      aria-label={`Group column ${i + 1} of correlation ${k + 1}`}
                      value={g}
                      disabled={disabled}
                      onChange={(e) => set(k, { groupBy: it.groupBy.map((x, j) => (j === i ? e.target.value : x)) })}
                    >
                      {cols.map((c) => (
                        <option key={c.name}>{c.name}</option>
                      ))}
                    </select>
                    {!disabled && it.groupBy.length > 1 && (
                      <button className="btn small" aria-label={`Remove ${g}`} onClick={() => set(k, { groupBy: it.groupBy.filter((_, j) => j !== i) })}>
                        ×
                      </button>
                    )}
                  </span>
                ))}
                {!disabled && it.groupBy.length < 5 && (
                  <button
                    className="btn small"
                    onClick={() => set(k, { groupBy: [...it.groupBy, cols.find((c) => !it.groupBy.includes(c.name) && c.name !== it.measure)?.name ?? cols[0].name] })}
                  >
                    + column
                  </button>
                )}
                {it.kind === "NOMINAL" && it.groupBy.length < 2 && <div className="bad small">two columns or more</div>}
              </td>
              <td>
                {it.kind === "NOMINAL" ? (
                  <span className="faint">—</span>
                ) : (
                  <select aria-label={`Measure of correlation ${k + 1}`} value={it.measure ?? ""} disabled={disabled} onChange={(e) => set(k, { measure: e.target.value })}>
                    {measures(it.kind).length === 0 && <option value="">no {it.kind === "NUMERIC" ? "number" : "date"} column</option>}
                    {measures(it.kind).map((c) => (
                      <option key={c.name}>{c.name}</option>
                    ))}
                  </select>
                )}
                {keys.indexOf(keys[k]) !== k && <div className="bad small">there twice</div>}
              </td>
              <td>
                <input type="checkbox" aria-label={`Counts only for correlation ${k + 1}`} checked={!!it.countsOnly} disabled={disabled} onChange={(e) => set(k, { countsOnly: e.target.checked })} />
              </td>
              <td className="num">
                {!disabled && items.length > 1 && (
                  <button className="btn small" onClick={() => onChange(items.filter((_, i) => i !== k))}>
                    Remove
                  </button>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      {!disabled && items.length < 50 && (
        <button className="btn small" style={{ marginTop: 8 }} onClick={() => onChange([...items, ...defaultItems(cols).slice(0, 1)])}>
          Add correlation
        </button>
      )}
      <div className="note" style={{ marginTop: 8 }}>
        Numeric: count, minimum, average and maximum of the number per group. Date: first and last date per group. Nominal: the most frequent combinations, and a grid for two columns. Each keeps
        the groups with the most rows (Options › Groups kept). No score: a correlation describes.
      </div>
    </div>
  );
}

const valid = (items: CorrelationItem[]) => {
  const keys = items.map(correlationKey);
  return items.length > 0 && items.every((i, k) => (i.kind === "NOMINAL" ? i.groupBy.length >= 2 : i.groupBy.length >= 1 && !!i.measure && !i.groupBy.includes(i.measure)) && keys.indexOf(keys[k]) === k);
};

export function NewCorrelationDialog({ project, folders, folder, onClose, onCreated, onBack }: {
  project: number;
  folders: string[];
  folder?: string;
  onClose: () => void;
  onCreated: (a: AnalysisView, ran: boolean) => void;
  onBack: () => void;
}) {
  const [step, setStep] = useState(1);
  const [source, setSource] = useState<Partial<Source>>({});
  const [cols, setCols] = useState<Column[] | null>(null);
  const [items, setItems] = useState<CorrelationItem[]>([]);
  const [name, setName] = useState("");
  const [folderName, setFolderName] = useState(folder ?? "");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const next = async () => {
    if (!source.connection || !source.table) return;
    setError(null);
    try {
      const c = await api.columns(project, source.connection.id, source.containerKind ?? "schema", source.container ?? "", source.table);
      setCols(c);
      setItems(defaultItems(c));
      if (!name) setName(`${source.table} correlations`);
      setStep(2);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  };
  const create = async (run: boolean) => {
    if (!source.connection || !source.table) return;
    setBusy(true);
    setError(null);
    try {
      const a = await api.createAnalysis(project, {
        name,
        folder: folderName,
        kind: "correlation",
        connectionId: source.connection.id,
        containerKind: source.containerKind ?? "none",
        container: source.container,
        table: source.table,
        columns: [],
        correlation: { items },
      });
      if (run) await api.runAnalysis(project, a.id);
      onCreated(a, run);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
      setBusy(false);
    }
  };
  return (
    <Dialog
      title="New correlation analysis"
      sub={folderName ? `in Analyses / ${folderName}` : "in Analyses"}
      width={1160}
      onClose={onClose}
      foot={
        <>
          <button className="btn" onClick={() => (step === 1 ? onBack() : setStep(1))} disabled={busy}>
            Back
          </button>
          <span className="muted small">{step === 2 ? "Nothing runs until you press Run" : ""}</span>
          <span className="grow" />
          <button className="btn" onClick={onClose} disabled={busy}>
            Cancel
          </button>
          {step === 1 ? (
            <button className="btn primary" disabled={!source.table} onClick={next}>
              Next
            </button>
          ) : (
            <>
              <button className="btn" disabled={busy || !name.trim() || !valid(items)} onClick={() => create(false)}>
                Create
              </button>
              <button className="btn primary" disabled={busy || !name.trim() || !valid(items)} onClick={() => create(true)}>
                Create and run
              </button>
            </>
          )}
        </>
      }
    >
      <ol className="steps" style={{ gridTemplateColumns: "repeat(2, 1fr)" }}>
        <li className={step === 1 ? "on" : "done"}>
          <span className="n">{step > 1 ? "✓" : 1}</span>
          <div>
            <b>1 Table</b>
            <div className="muted small">{source.table ? `${source.connection?.name} · ${source.container ? source.container + "." : ""}${source.table}` : "Connection, schema and table"}</div>
          </div>
        </li>
        <li className={step === 2 ? "on" : ""}>
          <span className="n">2</span>
          <div>
            <b>2 Correlations</b>
            <div className="muted small">{step === 2 ? `${items.length} correlation${items.length === 1 ? "" : "s"}` : "What to group by, what to measure"}</div>
          </div>
        </li>
      </ol>
      {error && <div className="error">{error}</div>}
      {step === 1 && <SourcePicker project={project} value={source} onChange={setSource} />}
      {step === 2 && cols && (
        <>
          <div className="form" style={{ gridTemplateColumns: "60px minmax(0, 340px) 60px minmax(0, 260px)", marginBottom: 12 }}>
            <label htmlFor="c-name">Name</label>
            <input id="c-name" value={name} onChange={(e) => setName(e.target.value)} />
            <label htmlFor="c-folder">Folder</label>
            <FolderInput id="c-folder" value={folderName} folders={folders} onChange={setFolderName} />
          </div>
          <CorrelationEditor cols={cols} items={items} onChange={setItems} />
        </>
      )}
    </Dialog>
  );
}

export function CorrelationSetupTab({ a, steward, cols, onSave }: {
  a: AnalysisView;
  steward: boolean;
  cols: Column[] | null;
  onSave: (p: Partial<AnalysisBody>, m: string) => Promise<boolean>;
}) {
  const saved = a.definition.correlation?.items ?? [];
  const [items, setItems] = useState(saved);
  useEffect(() => setItems(a.definition.correlation?.items ?? []), [a]);
  const dirty = JSON.stringify(items) !== JSON.stringify(saved);
  const names = [...new Set(saved.flatMap((i) => [...i.groupBy, ...(i.measure ? [i.measure] : [])]))];
  const list = cols ?? names.map((name) => ({ name, type: "", kind: "OTHER" }) as Column);
  return (
    <>
      {dirty && steward && (
        <div className="savebar">
          <span className="small">Unsaved changes. Saving makes a new version; past runs keep showing what they ran.</span>
          <span className="grow" />
          <button className="btn" onClick={() => setItems(saved)}>
            Discard
          </button>
          <button className="btn primary" disabled={!valid(items)} onClick={() => onSave({ correlation: { items } }, "Correlations saved.")}>
            Save
          </button>
        </div>
      )}
      <section className="card pad">
        <div className="form" style={{ gridTemplateColumns: "150px minmax(0, 1fr)" }}>
          <label>Table</label>
          <span>
            <span className="mono">{a.connectionName}</span> · <span className="mono">{a.container ? `${a.container}.` : ""}{a.table}</span>
          </span>
        </div>
      </section>
      <CorrelationEditor cols={list} items={items} onChange={setItems} disabled={!steward} />
    </>
  );
}

// ------------------------------------------------------------------------------------------------------ Results

type Figures = Map<string, Result>;
const fig = (f: Figures, key: string, id: string) => {
  const r = f.get(`${key}\u0000${id}`);
  return r?.ok ? (r.value ?? undefined) : undefined;
};
const x = (v: FrequencyValue, k: string) => (v.extra ? (v.extra[k] as string | number | null | undefined) : undefined);

/** A position on a scale from lo to hi, 0 to 100. */
const at = (v: number, lo: number, hi: number) => (hi === lo ? 50 : (100 * (v - lo)) / (hi - lo));
const day = (s?: string | number | null) => (s == null ? NaN : Date.parse(String(s).slice(0, 10)));

export function CorrelationResults({ detail, a, onDrill }: { detail: RunDetail; a: AnalysisView; onDrill?: OnDrill }) {
  const items = detail.definition.correlation?.items ?? [];
  const keys = items.map(correlationKey);
  const [picked, setPicked] = useState<string | null>(null);
  const current = keys.includes(picked ?? "") ? (picked as string) : keys[0];
  const item = items[keys.indexOf(current)];
  const f: Figures = new Map(detail.results.map((r) => [`${r.column}\u0000${r.indicator}`, r]));
  const run = detail.run;
  const shown = keys.reduce((s, k) => s + (detail.values[k]?.["corr:top"]?.length ?? 0), 0);
  return (
    <>
      <div className="tiles">
        <div className="card pad tile">
          <div className="k">Correlations</div>
          <div className="v">{num(items.length)}</div>
          <div className="note">no score: they describe</div>
        </div>
        <div className="card pad tile">
          <div className="k">Table</div>
          <div className="v mono" style={{ fontSize: 20 }}>
            {a.table}
          </div>
          <div className="note">{a.connectionName}</div>
        </div>
        <div className="card pad tile">
          <div className="k">Rows</div>
          <div className="v">{num(run.rowCount)}</div>
          <div className="note">{run.rowFilter ? `WHERE ${run.rowFilter}` : "no row filter"}</div>
        </div>
        <div className="card pad tile">
          <div className="k">Groups shown</div>
          <div className="v">{num(shown)}</div>
          <div className="note">at most {detail.definition.frequencyValues} per correlation</div>
        </div>
      </div>
      {run.status === "FAILED" && run.message && <div className="error">{run.message}</div>}
      {run.status === "STOPPED" && <div className="warnbox">{run.message ?? "Stopped."} The figures found until then are shown.</div>}
      <div className="split">
        <nav className="card collist" aria-label="Correlations">
          <div className="collist-head">
            {a.table} · {items.length} correlation{items.length === 1 ? "" : "s"}
          </div>
          <ul>
            {items.map((it, k) => (
              <li key={keys[k]}>
                <button className={keys[k] === current ? "sel" : ""} aria-current={keys[k] === current ? "true" : undefined} onClick={() => setPicked(keys[k])}>
                  <span className="mono name">{keys[k]}</span>
                  <span className="faint small type">{CORRELATION_KIND[it.kind]}</span>
                  <span className="small sc muted">{num(fig(f, keys[k], "corr:groups"))}</span>
                </button>
              </li>
            ))}
          </ul>
        </nav>
        {item && <CorrelationCard key={current} item={item} k={current} f={f} values={detail.values[current] ?? {}} onDrill={onDrill} />}
      </div>
      <div className="note">{onDrill ? "Show rows fetches the first 100 rows of a group, live from the source." : ""}</div>
    </>
  );
}

function CorrelationCard({ item, k, f, values, onDrill }: {
  item: CorrelationItem;
  k: string;
  f: Figures;
  values: Record<string, FrequencyValue[]>;
  onDrill?: OnDrill;
}) {
  const top = values["corr:top"] ?? [];
  const groups = fig(f, k, "corr:groups");
  const failed = ["corr:groups", "corr:rows", "corr:top", "corr:grid"].map((i) => f.get(`${k}\u0000${i}`)).find((r) => r && !r.ok);
  const rows = Number(fig(f, k, "corr:rows") ?? 0);
  const label = (v: FrequencyValue) => (v.hidden ? <span className="faint">(counts only)</span> : v.isNull ? <span className="faint">(null)</span> : visible(v.value ?? ""));
  const drill = (v: FrequencyValue) =>
    onDrill && !v.hidden && Array.isArray(x(v, "parts") as unknown) ? (
      <button className="link" onClick={() => onDrill({ column: k, kind: "group", parts: v.extra?.parts as (string | null)[] }, `${k} · ${v.isNull ? "(null)" : v.value}`, v.count)}>
        Show rows
      </button>
    ) : null;
  // the scale of the bars: the whole table's minimum and maximum (or first and last date)
  const numeric = item.kind === "NUMERIC";
  const lo = numeric ? Number(fig(f, k, "corr:min")) : day(fig(f, k, "corr:first"));
  const hi = numeric ? Number(fig(f, k, "corr:max")) : day(fig(f, k, "corr:last"));
  const grid = values["corr:grid"]?.[0]?.extra as { rows: string[]; cols: string[]; cells: number[][]; rowTotals: number[] } | undefined;
  return (
    <section className="card pad" aria-label={k} style={{ display: "flex", flexDirection: "column", gap: 14, minWidth: 0 }}>
      <div style={{ display: "flex", gap: 10, alignItems: "center", flexWrap: "wrap" }}>
        <h2 className="mono" style={{ margin: 0 }}>
          {k}
        </h2>
        <span className="pill">{CORRELATION_KIND[item.kind]}</span>
        <span className="muted small">
          {num(groups)} groups · {top.length < Number(groups ?? 0) ? `the ${top.length} with the most rows` : "all shown"}
        </span>
      </div>
      {failed && <div className="error">{failed.error}</div>}
      {item.kind !== "NOMINAL" && (
        <div className="muted small">
          All rows:{" "}
          {numeric
            ? `minimum ${num(fig(f, k, "corr:min"))} · average ${num(fig(f, k, "corr:avg"), 2)} · maximum ${num(fig(f, k, "corr:max"))}`
            : `first ${fig(f, k, "corr:first") ?? "—"} · last ${fig(f, k, "corr:last") ?? "—"}`}
          {fig(f, k, "corr:measured") !== undefined && Number(fig(f, k, "corr:measured")) < rows ? ` · ${num(rows - Number(fig(f, k, "corr:measured")))} rows without a ${item.measure}` : ""}
        </div>
      )}
      <div style={{ overflow: "auto" }}>
        <table className="list">
          <thead>
            <tr>
              <th>{item.groupBy.join(" · ")}</th>
              <th className="num">rows</th>
              {numeric && (
                <>
                  <th className="num">min</th>
                  <th className="num">average</th>
                  <th className="num">max</th>
                  <th>min · average · max</th>
                </>
              )}
              {item.kind === "DATE" && (
                <>
                  <th>first</th>
                  <th>last</th>
                  <th>first – last</th>
                </>
              )}
              {item.kind === "NOMINAL" && <th>share of rows</th>}
              <th />
            </tr>
          </thead>
          <tbody>
            {top.map((v, i) => {
              const min = Number(x(v, "min")), avg = Number(x(v, "avg")), max = Number(x(v, "max"));
              const first = day(x(v, "first")), last = day(x(v, "last"));
              return (
                <tr key={i}>
                  <td className="mono">{label(v)}</td>
                  <td className="num">{num(v.count)}</td>
                  {numeric && (
                    <>
                      <td className="num">{num(x(v, "min") as string)}</td>
                      <td className="num">{num(x(v, "avg") as string, 2)}</td>
                      <td className="num">{num(x(v, "max") as string)}</td>
                      <td>
                        {Number.isFinite(min) && Number.isFinite(max) && (
                          <span className="range" title={`${x(v, "min")} · ${x(v, "avg")} · ${x(v, "max")}`}>
                            <span className="span" style={{ left: `${at(min, lo, hi)}%`, width: `${Math.max(0.6, at(max, lo, hi) - at(min, lo, hi))}%` }} />
                            {Number.isFinite(avg) && <span className="mark" style={{ left: `${at(avg, lo, hi)}%` }} />}
                          </span>
                        )}
                      </td>
                    </>
                  )}
                  {item.kind === "DATE" && (
                    <>
                      <td className="small">{x(v, "first") ?? "—"}</td>
                      <td className="small">{x(v, "last") ?? "—"}</td>
                      <td>
                        {Number.isFinite(first) && Number.isFinite(last) && (
                          <span className="range" title={`${x(v, "first")} – ${x(v, "last")}`}>
                            <span className="span" style={{ left: `${at(first, lo, hi)}%`, width: `${Math.max(0.6, at(last, lo, hi) - at(first, lo, hi))}%` }} />
                          </span>
                        )}
                      </td>
                    </>
                  )}
                  {item.kind === "NOMINAL" && (
                    <td>
                      <span className="range">
                        <span className="span" style={{ left: 0, width: `${rows ? Math.max(0.6, (100 * v.count) / rows) : 0}%` }} />
                      </span>{" "}
                      <span className="small muted">{rows ? ((100 * v.count) / rows).toFixed(1) : "—"} %</span>
                    </td>
                  )}
                  <td className="num">{drill(v)}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
      {grid && grid.rows.length > 0 && grid.cols.length > 0 && (
        <div style={{ borderTop: "1px solid var(--line)", paddingTop: 12 }}>
          <div style={{ display: "flex", gap: 8, alignItems: "baseline", marginBottom: 8 }}>
            <b className="small">
              {item.groupBy[0]} × {item.groupBy[1]}
            </b>
            <span className="muted small">
              share of each {item.groupBy[0]}'s rows · the 10 most frequent values of each, nulls left out
            </span>
          </div>
          <div style={{ overflow: "auto" }}>
            <table className="heat">
              <thead>
                <tr>
                  <th />
                  {grid.cols.map((c) => (
                    <th key={c} className="mono">
                      {visible(c)}
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {grid.rows.map((r, i) => (
                  <tr key={r}>
                    <th className="mono">{visible(r)}</th>
                    {grid.cells[i].map((n, j) => {
                      const share = grid.rowTotals[i] ? n / grid.rowTotals[i] : 0;
                      return (
                        <td key={j} title={`${num(n)} rows`} style={{ background: `color-mix(in srgb, var(--accent) ${Math.round(share * 100)}%, transparent)`, color: share > 0.45 ? "#fff" : undefined }}>
                          {(share * 100).toFixed(0)} %
                        </td>
                      );
                    })}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}
      <details className="small">
        <summary className="muted">SQL</summary>
        {["corr:groups", "corr:rows", "corr:top", "corr:grid"].map((i) => {
          const s = f.get(`${k}\u0000${i}`)?.sql;
          return s ? (
            <pre key={i} className="mono sql">
              {s}
            </pre>
          ) : null;
        })}
      </details>
    </section>
  );
}
