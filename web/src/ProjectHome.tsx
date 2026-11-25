import { useEffect, useState } from "react";
import { api, fullDate, ROLE_LABEL, shortDate, type ConnectionView, type MyProject, type ProjectDetail } from "./api";
import { href } from "./route";
import { TestBadge } from "./ConnectionsPage";

/** A project's home: who works in it, and (for Data Stewards) its connections and how their last test went. */
export function ProjectHome({ project }: { project: MyProject }) {
  const [detail, setDetail] = useState<ProjectDetail | null>(null);
  const [connections, setConnections] = useState<ConnectionView[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const steward = project.role !== "VIEWER";

  useEffect(() => {
    setDetail(null);
    setConnections(null);
    api.project(project.id).then(setDetail).catch((e) => setError(e.message));
    if (steward) api.connections(project.id).then(setConnections).catch(() => setConnections([]));
  }, [project.id, steward]);

  if (error) return <div className="page"><div className="error">{error}</div></div>;
  if (!detail) return null;
  const stewards = detail.members.filter((m) => m.role === "STEWARD").length;
  const failing = connections?.filter((c) => c.testOk === false).length ?? 0;

  return (
    <div className="page">
      <div className="page-head">
        <div>
          <h1>{detail.name}</h1>
          <div className="muted small">{detail.description || "Column profiling of this project's database tables."}</div>
        </div>
        <div className="actions">
          <span className="muted small">Your role</span>
          <span className={`pill ${project.role === "VIEWER" ? "" : "steward"}`}>{ROLE_LABEL[project.role]}</span>
        </div>
      </div>
      <div className="tiles">
        <div className="card pad tile">
          <div className="k">Members</div>
          <div className="v">{detail.members.length}</div>
          <div className="note">
            {stewards} Data Steward{stewards === 1 ? "" : "s"} · {detail.members.length - stewards} Viewer{detail.members.length - stewards === 1 ? "" : "s"}
          </div>
        </div>
        <div className="card pad tile">
          <div className="k">Connections</div>
          <div className="v">{detail.connections}</div>
          <div className="note">{steward ? (failing ? `${failing} failed their last test` : "kept in Data Quality only") : "managed by the Data Stewards"}</div>
        </div>
      </div>
      <div className="two">
        {steward && (
          <section className="card">
            <div className="page-head" style={{ padding: "12px 14px" }}>
              <h2>Connections</h2>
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
            <h2>Members</h2>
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
