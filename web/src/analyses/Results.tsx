import { useState, type ReactNode } from "react";
import { duration, fullDate, num, pct, shortDate, type ColumnDef, type FrequencyValue, type Result, type RunDetail, type RunStatus, type RunView } from "../api";

export const STATUS_LABEL: Record<RunStatus, string> = {
  QUEUED: "Waiting",
  RUNNING: "Running",
  SUCCEEDED: "Succeeded",
  FAILED: "Failed",
  STOPPED: "Stopped",
};

export function RunBadge({ run }: { run?: RunView | null }) {
  if (!run) return <span className="status none">Not run</span>;
  const cls = run.status === "SUCCEEDED" ? "ok" : run.status === "FAILED" ? "err" : run.status === "STOPPED" ? "none" : "run";
  let text = STATUS_LABEL[run.status];
  if (run.status === "RUNNING" && run.queriesTotal) text += ` · ${Math.round((100 * run.queriesDone) / run.queriesTotal)} %`;
  if (run.status === "FAILED" && run.queriesFailed) text += `: ${run.queriesFailed} indicator${run.queriesFailed === 1 ? "" : "s"}`;
  return (
    <span className={`status ${cls}`} title={run.message ?? undefined}>
      {text}
    </span>
  );
}

/** The last runs as squares: green succeeded, red failed, grey stopped, outlined running; empty slots first. */
export function RunSquares({ statuses, slots = 14 }: { statuses: RunStatus[]; slots?: number }) {
  const s = statuses.slice(-slots);
  return (
    <span className="squares" aria-label={`Last ${s.length} runs`}>
      {Array.from({ length: slots - s.length }, (_, k) => (
        <i key={`e${k}`} className="sq slot" />
      ))}
      {s.map((x, k) => (
        <i key={k} className={`sq ${x.toLowerCase()}`} title={STATUS_LABEL[x]} />
      ))}
    </span>
  );
}

export function scoreClass(score?: number | null) {
  if (score === null || score === undefined) return "";
  return score >= 98 ? "good" : score >= 90 ? "fair" : "poor";
}

export function ScoreBar({ score }: { score?: number | null }) {
  if (score === null || score === undefined) return <span className="faint">—</span>;
  return (
    <span className="scorebar">
      <span className="track">
        <span className={`fill ${scoreClass(score)}`} style={{ width: `${Math.max(2, score)}%` }} />
      </span>
      {pct(score)}
    </span>
  );
}

type Figures = Map<string, Result>;

function figure(f: Figures, column: string, id: string): Result | undefined {
  return f.get(`${column}\u0000${id}`);
}

function Tile({ label, value, note, bad, title, wide }: { label: string; value: ReactNode; note?: ReactNode; bad?: boolean; title?: string; wide?: boolean }) {
  return (
    <div className={`mtile ${wide ? "wide" : ""}`} title={title}>
      <div className="k">{label}</div>
      <div className={`v ${bad ? "bad" : ""}`}>{value}</div>
      {note && <div className="note">{note}</div>}
    </div>
  );
}

/** Bars of a frequency table; NULL grey, values not kept (Counts only) as such. */
function Bars({ values, rows, scale }: { values: FrequencyValue[]; rows?: number; scale?: number }) {
  const max = Math.max(1, scale ?? 0, ...values.map((v) => v.count));
  return (
    <div className="bars">
      {values.map((v, k) => (
        <div className="bar" key={k}>
          <span className={`label mono ${v.isNull || v.hidden ? "faint" : ""}`} title={v.value ?? undefined}>
            {v.isNull ? "(null)" : v.hidden ? "(not kept)" : v.value === "" ? "(empty)" : v.value?.trim() === "" ? `(${v.value?.length} space${v.value?.length === 1 ? "" : "s"})` : v.value}
          </span>
          <span className="track">
            <span className={`fill ${v.isNull ? "null" : ""}`} style={{ width: `${(100 * v.count) / max}%` }} />
          </span>
          <span className="count" title={rows ? pct((100 * v.count) / rows) : undefined}>
            {num(v.count)}
          </span>
        </div>
      ))}
    </div>
  );
}

/** Minimum, quartiles, median and maximum on a line, the mean as a ring. */
function BoxPlot({ min, q1, median, q3, max, mean }: { min: number; q1?: number; median?: number; q3?: number; max: number; mean?: number }) {
  const w = 480;
  const pad = 8;
  const span = max - min || 1;
  const x = (v: number) => pad + ((v - min) / span) * (w - 2 * pad);
  return (
    <svg viewBox={`0 0 ${w} 40`} className="boxplot" role="img" aria-label="Box plot of the values">
      <line x1={x(min)} x2={x(max)} y1={18} y2={18} className="whisker" />
      <line x1={x(min)} x2={x(min)} y1={10} y2={26} className="whisker" />
      <line x1={x(max)} x2={x(max)} y1={10} y2={26} className="whisker" />
      {q1 !== undefined && q3 !== undefined && <rect x={x(q1)} y={8} width={Math.max(2, x(q3) - x(q1))} height={20} rx={3} className="box" />}
      {median !== undefined && <line x1={x(median)} x2={x(median)} y1={8} y2={28} className="median" />}
      {mean !== undefined && <circle cx={x(mean)} cy={18} r={4} className="mean" />}
    </svg>
  );
}

const LENGTHS: [string, string][] = [
  ["", "without blanks and nulls"],
  ["WithBlank", "with blanks"],
  ["WithNull", "with nulls"],
  ["WithBlankAndNull", "with blanks and nulls"],
];

/** A column's card: its score, simple statistics as tiles, lengths, summary statistics, frequency tables, failures, SQL. */
function ColumnCard({ def, f, values, rows, score, labels }: {
  def: ColumnDef;
  f: Figures;
  values: Record<string, FrequencyValue[]>;
  rows?: number;
  score?: number;
  labels: Record<string, string>;
}) {
  const [sql, setSql] = useState(false);
  const c = def.name;
  const v = (id: string) => {
    const r = figure(f, c, id);
    return r && r.ok ? r.value : undefined;
  };
  const share = (n?: string | null) => (rows && n !== undefined && n !== null ? pct((100 * Number(n)) / rows) : undefined);
  const mine = [...f.values()].filter((r) => r.column === c);
  const failed = mine.filter((r) => !r.ok);
  const has = (id: string) => def.indicators.includes(id) || mine.some((r) => r.indicator === id);
  const tiles: ReactNode[] = [];
  if (has("nullCount")) tiles.push(<Tile key="n" label="Nulls" value={num(v("nullCount"))} note={share(v("nullCount"))} bad={Number(v("nullCount")) > 0} />);
  if (has("blankCount")) tiles.push(<Tile key="b" label="Blanks" value={num(v("blankCount"))} note={share(v("blankCount"))} bad={Number(v("blankCount")) > 0} />);
  if (has("defaultValueCount"))
    tiles.push(<Tile key="d" label="Default value" value={num(v("defaultValueCount"))} note={<span className="mono">{def.defaultValue}</span>} />);
  if (has("distinctCount")) tiles.push(<Tile key="di" label="Distinct" value={num(v("distinctCount"))} />);
  if (has("uniqueCount")) tiles.push(<Tile key="u" label="Unique" value={num(v("uniqueCount"))} note="seen once" />);
  if (has("duplicateCount")) tiles.push(<Tile key="du" label="Duplicates" value={num(v("duplicateCount"))} note="values seen twice or more" />);
  const ordered = def.kind === "NUMBER" || def.kind === "DATE";
  if (ordered && has("minimum")) tiles.push(<Tile key="mi" label="Minimum" wide={def.kind === "DATE"} value={def.kind === "NUMBER" ? num(v("minimum")) : v("minimum") ?? "—"} bad={def.kind === "NUMBER" && Number(v("minimum")) < 0} />);
  if (ordered && has("maximum")) tiles.push(<Tile key="ma" label="Maximum" wide={def.kind === "DATE"} value={def.kind === "NUMBER" ? num(v("maximum")) : v("maximum") ?? "—"} />);
  if (def.kind === "NUMBER" && has("median")) tiles.push(<Tile key="me" label="Median" value={num(v("median"))} />);

  const lengths = LENGTHS.filter(([s]) => ["min", "max", "avg"].some((p) => has(`${p}Length${s}`)));
  const nmin = Number(v("minimum"));
  const nmax = Number(v("maximum"));
  const box = def.kind === "NUMBER" && v("minimum") !== undefined && v("maximum") !== undefined && Number.isFinite(nmin) && Number.isFinite(nmax);
  const opt = (id: string) => (v(id) !== undefined && v(id) !== null ? Number(v(id)) : undefined);
  const top = values.frequencyTable;
  const low = values.lowFrequencyTable;

  return (
    <section className="card ccard" aria-label={`Column ${c}`}>
      <div className="ccard-head">
        <b className="mono">{c}</b>
        <span className="faint small">
          {def.type}
          {def.kind === "TEXT" && def.size ? `(${def.size})` : ""}
        </span>
        {def.countsOnly && <span className="pill" title="Frequency tables keep counts, no values">Counts only</span>}
        {score !== undefined && <span className={`score ${scoreClass(score)}`}>Score {pct(score)}</span>}
      </div>
      {tiles.length > 0 && <div className="mtiles">{tiles}</div>}
      {lengths.length > 0 && (
        <div className="sect">
          <h4>Text lengths</h4>
          {lengths.map(([s, label]) => (
            <div key={s} className="small">
              <span className="muted">{label}:</span> min {v(`minLength${s}`) ?? "—"} · max {v(`maxLength${s}`) ?? "—"} · average {num(v(`avgLength${s}`), 1)}
            </div>
          ))}
        </div>
      )}
      {box && (
        <div className="sect">
          <h4>Summary statistics</h4>
          <BoxPlot min={nmin} max={nmax} q1={opt("lowerQuartile")} median={opt("median")} q3={opt("upperQuartile")} mean={opt("mean")} />
          <div className="small muted">
            {[
              ["minimum", "min"],
              ["lowerQuartile", "Q1"],
              ["median", "median"],
              ["upperQuartile", "Q3"],
              ["maximum", "max"],
              ["mean", "mean (○)"],
              ["iqr", "inter-quartile range"],
              ["range", "range"],
              ["sum", "sum"],
            ]
              .filter(([id]) => v(id) !== undefined)
              .map(([id, label]) => `${label} ${num(v(id))}`)
              .join(" · ")}
          </div>
        </div>
      )}
      {top && top.length > 0 && (
        <div className="sect">
          <h4>Top values</h4>
          <Bars values={top} rows={rows} />
        </div>
      )}
      {low && low.length > 0 && (
        <div className="sect">
          <h4>Least frequent values</h4>
          <Bars values={low} rows={rows} scale={top?.length ? Math.max(...top.map((x) => x.count)) : undefined} />
        </div>
      )}
      {failed.length > 0 && (
        <div className="sect">
          {failed.map((r) => (
            <div key={r.indicator} className="error small">
              {labels[r.indicator] ?? r.indicator}: {r.error}
            </div>
          ))}
        </div>
      )}
      <div className="sect">
        <button className="link small" onClick={() => setSql(!sql)} aria-expanded={sql}>
          {sql ? "Hide" : "Show"} figures and SQL ({mine.length})
        </button>
        {sql && (
          <table className="list sqltable">
            <tbody>
              {mine.map((r) => (
                <tr key={r.indicator}>
                  <td>{labels[r.indicator] ?? r.indicator}</td>
                  <td className="num">{r.ok ? (r.indicator.endsWith("Table") ? `${r.value} values` : r.value ?? "null") : <span className="bad">failed</span>}</td>
                  <td className="num faint">{r.millis !== undefined ? duration(r.millis) : ""}</td>
                  <td className="wrap">
                    {r.sql ? (
                      <code className="sql">
                        {r.sql}
                        <button className="btn small ghost" title="Copy the SQL" onClick={() => navigator.clipboard?.writeText(r.sql ?? "")}>
                          Copy
                        </button>
                      </code>
                    ) : (
                      <span className="faint small">worked out from other figures</span>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
    </section>
  );
}

/** The progress of a run that has not ended. */
export function Progress({ run, onStop, canStop }: { run: RunView; onStop: () => void; canStop: boolean }) {
  const p = run.queriesTotal ? Math.round((100 * run.queriesDone) / run.queriesTotal) : 0;
  return (
    <div className="card pad progress">
      <div style={{ display: "flex", alignItems: "center", gap: 12 }}>
        <RunBadge run={run} />
        <span className="small muted">
          {run.status === "QUEUED"
            ? "Waiting for a free slot on the server (Administration › Settings, runs at once)."
            : `${run.queriesDone} of ${run.queriesTotal || "?"} queries${run.queriesFailed ? `, ${run.queriesFailed} failed` : ""} · ${duration(run.millis)} · ${run.product ?? run.connectionName}`}
        </span>
        {canStop && (
          <button className="btn small danger" style={{ marginLeft: "auto" }} onClick={onStop}>
            Stop
          </button>
        )}
      </div>
      <div className="ptrack">
        <span style={{ width: `${p}%` }} />
      </div>
    </div>
  );
}

/**
 * A run's results: the summary line, then the table's columns on the left (in the table's order: name, type, score)
 * and the results of the column picked on the right. Figures fill in while the run goes on.
 */
export function ResultsView({ detail, labels, table }: { detail: RunDetail; labels: Record<string, string>; table: string }) {
  const [picked, setPicked] = useState<string | null>(null);
  const f: Figures = new Map(detail.results.map((r) => [`${r.column}\u0000${r.indicator}`, r]));
  const rows = detail.run.rowCount ?? undefined;
  const scores = detail.scores;
  const scored = [...detail.definition.columns].filter((c) => scores[c.name] !== undefined);
  const weakest = scored.sort((a, b) => scores[a.name] - scores[b.name])[0];
  const tableScore = scores[""];
  const run = detail.run;
  const ok = run.queriesDone - run.queriesFailed;
  const columns = detail.definition.columns;
  // the column picked, else the first (also when the picked one is not in this run)
  const current = columns.find((c) => c.name === picked) ?? columns[0];
  return (
    <>
      <div className="tiles five">
        <div className="card pad tile">
          <div className="k">Table score</div>
          <div className={`v ${scoreClass(tableScore)}`}>{pct(tableScore)}</div>
          <div className="note">share of checked values that pass</div>
        </div>
        <div className="card pad tile">
          <div className="k">Rows</div>
          <div className="v">{num(rows)}</div>
          <div className="note">{run.rowFilter ? <span className="mono">WHERE {run.rowFilter}</span> : "no row filter"}</div>
        </div>
        <div className="card pad tile">
          <div className="k">Queries run</div>
          <div className="v">{num(run.queriesDone)}</div>
          <div className="note">{run.queriesFailed ? <span className="bad">{run.queriesFailed} failed</span> : run.queriesDone ? `all ${ok} succeeded` : "—"}</div>
        </div>
        <div className="card pad tile">
          <div className="k">Run time</div>
          <div className="v">{duration(run.millis)}</div>
          <div className="note" title={fullDate(run.startedAt ?? run.queuedAt)}>
            {shortDate(run.startedAt ?? run.queuedAt)} by {run.startedBy} · version {run.version}
          </div>
        </div>
        <div className="card pad tile">
          <div className="k">Weakest column</div>
          <div className={`v mono ${weakest ? scoreClass(scores[weakest.name]) : ""}`} style={{ fontSize: 20 }}>
            {weakest ? (
              <button className="link mono" title="Show this column" onClick={() => setPicked(weakest.name)}>
                {weakest.name}
              </button>
            ) : (
              "—"
            )}
          </div>
          <div className="note">{weakest ? pct(scores[weakest.name]) : "no null counts run"}</div>
        </div>
      </div>
      {run.status === "FAILED" && run.message && <div className="error">{run.message}</div>}
      {run.status === "STOPPED" && <div className="warnbox">{run.message ?? "Stopped."} The figures found until then are shown.</div>}
      <div className="split">
        <nav className="card collist" aria-label={`Columns of ${table}`}>
          <div className="collist-head mono" title={table}>
            {table}
          </div>
          <ul>
            {columns.map((c) => (
              <li key={c.name}>
                <button className={c.name === current?.name ? "sel" : ""} aria-current={c.name === current?.name ? "true" : undefined} onClick={() => setPicked(c.name)}>
                  <span className="mono name">{c.name}</span>
                  <span className="faint small type">
                    {c.type}
                    {c.kind === "TEXT" && c.size ? `(${c.size})` : ""}
                  </span>
                  <span className={`small sc ${scoreClass(scores[c.name])}`}>{scores[c.name] !== undefined ? pct(scores[c.name]) : "—"}</span>
                </button>
              </li>
            ))}
          </ul>
        </nav>
        {current && (
          <ColumnCard key={current.name} def={current} f={f} values={detail.values[current.name] ?? {}} rows={rows} score={scores[current.name]} labels={labels} />
        )}
      </div>
      <div className="note">
        Red: values that count against the score (nulls and blanks). The rows behind a figure (drill-down) come in Data Quality 0.3.0.
      </div>
    </>
  );
}
