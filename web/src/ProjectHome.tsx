import { useEffect, useState } from "react";
import { api, duration, fullDate, pct, ROLE_LABEL, shortDate, type AnalysisList, type ConnectionView, type MyProject, type ProjectDetail } from "./api";
import { RunBadge, RunSquares, ScoreBar, scoreClass } from "./analyses/Results";
import { href } from "./route";
import { TestBadge } from "./ConnectionsPage";

/** A project's home: its analyses with their last runs, then (for Data Stewards) its connections, and its members. */
export function ProjectHome({ project, onNewAnalysis }: { project: MyProject; onNewAnalysis: () => void }) {
  const [detail, setDetail] = useState<ProjectDetail | null>(null);
  const [connections, setConnections] = useState<ConnectionView[] | null>(null);
  const [list, setList] = useState<AnalysisList | null>(null);
  const [search, setSearch] = useState("");
  const [error, setError] = useState<string | null>(null);
  const steward = project.role !== "VIEWER";

  useEffect(() => {
    setDetail(null);
    setConnections(null);
    setList(null);
    api.project(project.id).then(setDetail).catch((e) => setError(e.message));
    const load = () => api.analyses(project.id).then(setList).catch(() => undefined);
    load();
    if (steward) api.connections(project.id).then(setConnections).catch(() => setConnections([]));
    window.addEventListener("dq-analyses-changed", load);
    // a run going on: refresh every 3 seconds
    const t = window.setInterval(() => {
      if (document.visibilityState === "visible") load();
    }, 3000);
    return () => {
      window.removeEventListener("dq-analyses-changed", load);
      window.clearInterval(t);
    };
  }, [project.id, steward]);

  if (error) return <div className="page"><div className="error">{error}</div></div>;
  if (!detail || !list) return null;
  const stewards = detail.members.filter((m) => m.role === "STEWARD").length;
  const failing = connections?.filter((c) => c.testOk === false).length ?? 0;
  const rows = list.analyses.filter((a) => `${a.name} ${a.folder} ${a.table} ${a.connectionName}`.toLowerCase().includes(search.toLowerCase()));
  const scored = list.analyses.filter((a) => a.lastRun?.score !== undefined && a.lastRun?.score !== null);
  const lowest = scored.sort((a, b) => (a.lastRun!.score ?? 0) - (b.lastRun!.score ?? 0))[0];
  const week = Date.now() - 7 * 86400000;
  const ranThisWeek = list.analyses.filter((a) => a.lastRun && new Date(a.lastRun.queuedAt).getTime() >= week).length;
  const tables = new Set(list.analyses.map((a) => `${a.connectionId}:${a.container}.${a.table}`)).size;
  const conns = new Set(list.analyses.map((a) => a.connectionId)).size;

  return (
    <div className="page">
      <div className="page-head">
        <div>
          <h1>{detail.name}</h1>
          <div className="muted small">{detail.description || "Column profiling of this project's database tables."}</div>
        </div>
        <div className="actions">
          <span className={`pill ${project.role === "VIEWER" ? "" : "steward"}`} title="Your role">
            {ROLE_LABEL[project.role]}
          </span>
          {list.analyses.length > 3 && <input placeholder="Search analyses" value={search} onChange={(e) => setSearch(e.target.value)} style={{ width: 240 }} />}
          {steward && (
            <button className="btn primary" onClick={onNewAnalysis}>
              New analysis…
            </button>
          )}
        </div>
      </div>
      <div className="tiles">
        <div className="card pad tile">
          <div className="k">Analyses</div>
          <div className="v">{list.analyses.length}</div>
          <div className="note">{ranThisWeek} run in the last 7 days</div>
        </div>
        <div className="card pad tile">
          <div className="k">Runs, last 7 days</div>
          <div className="v">{list.runs.total}</div>
          <div className="note">
            {list.runs.succeeded} succeeded · {list.runs.failed} failed or stopped{list.runs.running ? ` · ${list.runs.running} running` : ""}
          </div>
        </div>
        <div className="card pad tile">
          <div className="k">Lowest score</div>
          <div className={`v ${scoreClass(lowest?.lastRun?.score)}`}>{lowest ? pct(lowest.lastRun?.score) : "—"}</div>
          <div className="note">{lowest ? lowest.name : "no run yet"}</div>
        </div>
        <div className="card pad tile">
          <div className="k">Columns profiled</div>
          <div className="v">{list.analyses.reduce((n, a) => n + a.columns, 0)}</div>
          <div className="note">
            in {tables} table{tables === 1 ? "" : "s"}, {conns} connection{conns === 1 ? "" : "s"}
          </div>
        </div>
      </div>
      <section className="card">
        {list.analyses.length === 0 ? (
          <div className="empty">
            <h2>No analysis yet</h2>
            <p>{steward ? "A column analysis profiles the columns of a table: nulls, blanks, duplicates, lengths, ranges and frequent values." : "A Data Steward creates them; their results show here."}</p>
            {steward && (
              <button className="btn primary" onClick={onNewAnalysis} disabled={connections !== null && connections.length === 0}>
                New analysis…
              </button>
            )}
            {steward && connections !== null && connections.length === 0 && (
              <p className="small">
                First add a connection in <a href={href({ page: "connections", project: project.id })}>Connections</a>.
              </p>
            )}
          </div>
        ) : (
          <div style={{ overflowX: "auto" }}>
            <table className="list">
              <thead>
                <tr>
                  <th>Analysis</th>
                  <th>Connection</th>
                  <th>Table</th>
                  <th className="num">Columns</th>
                  <th>Last run</th>
                  <th>Status</th>
                  <th className="num">Run time</th>
                  <th>Score</th>
                  <th>Last 14 runs</th>
                </tr>
              </thead>
              <tbody>
                {rows.map((a) => (
                  <tr key={a.id}>
                    <td className="wrap">
                      <a href={href({ page: "analysis", project: project.id, analysis: a.id, tab: "results" })}>
                        <b>{a.name}</b>
                      </a>
                      {a.folder && <div className="faint small">{a.folder}</div>}
                    </td>
                    <td className="wrap">
                      <span className="mono">{a.connectionName}</span> {a.connectionLabel && <span className="pill">{a.connectionLabel}</span>}
                    </td>
                    <td className="mono wrap">
                      {a.container ? `${a.container}.` : ""}
                      {a.table}
                    </td>
                    <td className="num">{a.columns}</td>
                    <td title={fullDate(a.lastRun?.queuedAt)}>{a.lastRun ? shortDate(a.lastRun.startedAt ?? a.lastRun.queuedAt) : "Never run"}</td>
                    <td>
                      <RunBadge run={a.lastRun} />
                    </td>
                    <td className="num">{a.lastRun?.endedAt ? duration(a.lastRun.millis) : "—"}</td>
                    <td>
                      <ScoreBar score={a.lastRun?.status === "QUEUED" || a.lastRun?.status === "RUNNING" ? undefined : a.lastRun?.score} />
                    </td>
                    <td>
                      <RunSquares statuses={a.recent} />
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
      <div className="note">
        Score: the share of checked values that pass (not null, not blank). Squares: green succeeded, red failed, grey stopped, outlined running.
      </div>
      <div className="two">
        {steward && (
          <section className="card">
            <div className="page-head" style={{ padding: "12px 14px" }}>
              <h2>Connections</h2>
              {failing > 0 && <span className="status err">{failing} failed their last test</span>}
              <div className="actions">
                <a className="btn small" href={href({ page: "connections", project: project.id })}>
                  All connections
                </a>
              </div>
            </div>
            {connections && connections.length === 0 ? (
              <div className="empty">No connection yet. A Data Steward adds one in Connections.</div>
            ) : (
              <table className="list">
                <thead>
                  <tr>
                    <th>Name</th>
                    <th>SQL flavour</th>
                    <th>Last test</th>
                  </tr>
                </thead>
                <tbody>
                  {connections?.map((c) => (
                    <tr key={c.id}>
                      <td>
                        <a href={href({ page: "connection", project: project.id, connection: c.id })} className="mono">
                          <b>{c.name}</b>
                        </a>{" "}
                        {c.label && <span className="pill">{c.label}</span>}
                      </td>
                      <td>{c.flavourLabel}</td>
                      <td>
                        <TestBadge c={c} />
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </section>
        )}
        <section className="card">
          <div style={{ padding: "12px 14px" }}>
            <h2>
              Members <span className="muted small">· {stewards} Data Steward{stewards === 1 ? "" : "s"}, {detail.members.length - stewards} Viewer{detail.members.length - stewards === 1 ? "" : "s"}</span>
            </h2>
          </div>
          <table className="list">
            <thead>
              <tr>
                <th>User</th>
                <th>Role</th>
                <th>Since</th>
              </tr>
            </thead>
            <tbody>
              {detail.members.map((m) => (
                <tr key={m.userId}>
                  <td>
                    <b>{m.displayName}</b> <span className="faint small">{m.username}</span>
                    {!m.enabled && <span className="pill"> disabled</span>}
                  </td>
                  <td>{ROLE_LABEL[m.role]}</td>
                  <td title={fullDate(m.addedAt)}>{shortDate(m.addedAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
          <div className="note" style={{ padding: "8px 14px 12px" }}>
            Administrators add members in Administration › Projects.
          </div>
        </section>
      </div>
    </div>
  );
}
