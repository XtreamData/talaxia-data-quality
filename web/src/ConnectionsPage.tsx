import { useCallback, useEffect, useState } from "react";
import { api, fullDate, shortDate, type ConnectionView, type MyProject } from "./api";
import { ConnectionDialog } from "./ConnectionDialog";
import { go, href } from "./route";

/** How the last test went. */
export function TestBadge({ c }: { c: ConnectionView }) {
  if (c.testOk === undefined || c.testOk === null) return <span className="status none">Not tested</span>;
  return (
    <span className={`status ${c.testOk ? "ok" : "err"}`} title={`${fullDate(c.testedAt)}${c.testMessage ? ": " + c.testMessage : ""}`}>
      {c.testOk ? "OK" : "Failed"} · {shortDate(c.testedAt)}
    </span>
  );
}

/** The project's connections (Data Stewards): the list and New connection. */
export function ConnectionsPage({ project, onChanged }: { project: MyProject; onChanged: (count: number) => void }) {
  const [list, setList] = useState<ConnectionView[] | null>(null);
  const [q, setQ] = useState("");
  const [creating, setCreating] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(() => {
    api
      .connections(project.id)
      .then((l) => {
        setList(l);
        onChanged(l.length);
      })
      .catch((e) => setError(e.message));
  }, [project.id, onChanged]);
  useEffect(load, [load]);

  const shown = (list ?? []).filter((c) => {
    const s = q.trim().toLowerCase();
    return !s || c.name.toLowerCase().includes(s) || c.url.toLowerCase().includes(s) || (c.label ?? "").toLowerCase().includes(s);
  });

  return (
    <div className="page">
      <div className="page-head">
        <div>
          <h1>Connections</h1>
          <div className="muted small">The databases {project.name} profiles. Kept in Data Quality only; Data Stewards manage them.</div>
        </div>
        <div className="actions">
          <input type="search" placeholder="Search connections" aria-label="Search connections" value={q} onChange={(e) => setQ(e.target.value)} style={{ width: 240 }} />
          <button className="btn primary" onClick={() => setCreating(true)}>
            New connection…
          </button>
        </div>
      </div>
      {error && <div className="error">{error}</div>}
      <div className="card" style={{ overflow: "auto" }}>
        {list && list.length === 0 ? (
          <div className="empty">
            <p>No connection yet.</p>
            <button className="btn primary" onClick={() => setCreating(true)}>
              New connection…
            </button>
          </div>
        ) : (
          <table className="list">
            <thead>
              <tr>
                <th>Name</th>
                <th>Form</th>
                <th>SQL flavour</th>
                <th>Host or JDBC URL</th>
                <th>Label</th>
                <th className="num">Used by</th>
                <th>Last test</th>
                <th>Changed</th>
              </tr>
            </thead>
            <tbody>
              {shown.map((c) => (
                <tr key={c.id} className="click" onClick={() => go({ page: "connection", project: project.id, connection: c.id })}>
                  <td>
                    <a href={href({ page: "connection", project: project.id, connection: c.id })} className="mono" onClick={(e) => e.stopPropagation()}>
                      <b>{c.name}</b>
                    </a>
                  </td>
                  <td>{c.form === "KNOWN" ? "Known" : "Generic JDBC"}</td>
                  <td>{c.flavourLabel}</td>
                  <td className="mono">{c.form === "KNOWN" ? `${c.host}:${c.port} / ${c.database}` : c.url}</td>
                  <td>{c.label && <span className="pill">{c.label}</span>}</td>
                  <td className="num">{c.usedBy ? `${c.usedBy} analys${c.usedBy === 1 ? "is" : "es"}` : <span className="faint">—</span>}</td>
                  <td>
                    <TestBadge c={c} />
                  </td>
                  <td title={`${fullDate(c.updatedAt)} by ${c.updatedBy}`}>{shortDate(c.updatedAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
      <div className="note">
        Drivers come from the studio; administrators upload vendor drivers in Ops Center › Configuration › JDBC Drivers. Passwords are stored
        encrypted and never shown again.
      </div>
      {creating && (
        <ConnectionDialog
          projectId={project.id}
          onClose={() => setCreating(false)}
          onSaved={(c) => {
            setCreating(false);
            go({ page: "connection", project: project.id, connection: c.id });
          }}
        />
      )}
    </div>
  );
}
