import { useEffect, useState } from "react";
import { api, num, type DrillRequest, type DrillRows } from "../api";
import { Dialog } from "../Dialog";

/** Leading or trailing spaces made visible: _ for each. */
export function visible(v: string): string {
  const lead = v.length - v.trimStart().length;
  const trail = v.length - v.trimEnd().length;
  if (!lead && !trail) return v;
  if (v.trim() === "") return "_".repeat(v.length);
  return "_".repeat(lead) + v.trim() + "_".repeat(trail);
}

/**
 * The rows behind a figure: the first 100, fetched live from the source with the run's analysis version and row
 * filter, never stored. The column the figure is about is marked; the SQL used is shown and can be copied.
 */
export function DrillDialog({
  project,
  runId,
  request,
  title,
  count,
  source,
  onClose,
}: {
  project: number;
  runId: number;
  request: DrillRequest;
  title: string;
  count?: number;
  source: string;
  onClose: () => void;
}) {
  const [all, setAll] = useState(false);
  const [rows, setRows] = useState<DrillRows | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [filter, setFilter] = useState("");
  const [fetched, setFetched] = useState<Date | null>(null);

  useEffect(() => {
    setRows(null);
    setError(null);
    api
      .rows(project, runId, { ...request, allColumns: all })
      .then((r) => {
        setRows(r);
        setFetched(new Date());
      })
      .catch((e) => setError(e instanceof Error ? e.message : String(e)));
  }, [project, runId, request, all]);

  const at = rows ? rows.columns.findIndex((c) => c.toLowerCase() === request.column.toLowerCase()) : -1;
  const shown = rows?.rows.filter((r) => !filter || r.some((v) => v !== null && v.toLowerCase().includes(filter.toLowerCase()))) ?? [];
  const time = fetched?.toLocaleTimeString("en-GB", { hour: "2-digit", minute: "2-digit" });

  return (
    <Dialog
      title={title}
      sub={
        <>
          {source} · {rows ? `first ${rows.rows.length}${count !== undefined ? ` of ${num(count)}` : rows.more ? "+" : ""} rows, fetched live at ${time}, not stored` : "fetching…"}
        </>
      }
      width={1100}
      onClose={onClose}
      foot={
        <>
          <button className="btn" disabled={!rows} onClick={() => navigator.clipboard?.writeText(rows?.sql ?? "")}>
            Copy SQL
          </button>
          <span className="muted small">Data Stewards and administrators only; the audit log records which rows were looked at, not their values.</span>
          <span className="grow" />
          <button className="btn primary" onClick={onClose}>
            Close
          </button>
        </>
      }
    >
      <div style={{ display: "flex", gap: 14, alignItems: "center" }}>
        <input placeholder="Filter these rows" value={filter} onChange={(e) => setFilter(e.target.value)} style={{ width: 260 }} />
        <label className="check">
          <input type="checkbox" checked={!all} onChange={() => setAll(!all)} />
          Profiled columns only
        </label>
        <span className="faint small" style={{ marginLeft: "auto" }}>
          _ marks a leading or trailing space
        </span>
      </div>
      {error && <div className="error">{error}</div>}
      {rows?.note && <div className="warnbox">{rows.note}</div>}
      {rows && (
        <div className="card drill-rows">
          {rows.rows.length === 0 ? (
            <div className="empty">No rows: the data has changed since the run.</div>
          ) : (
            <table className="list">
              <thead>
                <tr>
                  {rows.columns.map((c, k) => (
                    <th key={k} className={k === at ? "hit" : ""}>
                      {c}
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {shown.map((r, i) => (
                  <tr key={i}>
                    {r.map((v, k) => (
                      <td key={k} className={`mono ${k === at ? "hit" : ""}`}>
                        {v === null ? <span className="faint">(null)</span> : v.trim() === "" && v !== "" ? <span className="faint">{visible(v)}</span> : v === "" ? <span className="faint">(empty)</span> : visible(v)}
                      </td>
                    ))}
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>
      )}
      {rows && (
        <details open>
          <summary className="small">SQL used</summary>
          <pre className="sqlblock">{rows.sql}</pre>
        </details>
      )}
    </Dialog>
  );
}
