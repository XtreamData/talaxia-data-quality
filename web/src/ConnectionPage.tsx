import { useCallback, useEffect, useState } from "react";
import { api, fullDate, shortDate, type Column, type ConnectionView, type Containers, type MyProject, type Table, type TestResult } from "./api";
import { ConnectionDialog } from "./ConnectionDialog";
import { TestBadge } from "./ConnectionsPage";
import { Confirm } from "./Dialog";
import { FolderIcon, TableIcon } from "./icons";
import { go, href } from "./route";

/** One connection: what it is, Test, Edit, Delete, and its schemas, tables and columns. */
export function ConnectionPage({ project, connectionId }: { project: MyProject; connectionId: number }) {
  const [c, setC] = useState<ConnectionView | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [editing, setEditing] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const [test, setTest] = useState<TestResult | null>(null);
  const [testing, setTesting] = useState(false);
  const [browseKey, setBrowseKey] = useState(0);

  const load = useCallback(() => {
    api.connection(project.id, connectionId).then(setC).catch((e) => setError(e.message));
  }, [project.id, connectionId]);
  useEffect(load, [load]);

  const runTest = async () => {
    setTesting(true);
    try {
      setTest(await api.testConnection(project.id, connectionId));
      load();
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setTesting(false);
    }
  };

  if (error && !c) return <div className="page"><div className="error">{error}</div></div>;
  if (!c) return null;

  const rows: [string, React.ReactNode][] = [
    ["Form", c.form === "KNOWN" ? "Known database" : "Generic JDBC"],
    ["SQL flavour", `${c.flavourLabel}${c.regex ? "" : " (pattern matching in Data Quality)"}`],
    ["JDBC URL", <span className="mono">{c.url}</span>],
    ["Driver", <span className="mono">{c.driver}</span>],
    ["Driver class", <span className="mono">{c.driverClass}</span>],
    ["Schema", c.schema || <span className="faint">the user's default</span>],
    ["User", c.username || <span className="faint">none</span>],
    ["Password", c.hasPassword ? "•••••••• (stored encrypted)" : <span className="faint">none</span>],
    ["Label", c.label ? <span className="pill">{c.label}</span> : <span className="faint">none</span>],
    ["Created", <span title={fullDate(c.createdAt)}>{shortDate(c.createdAt)} by {c.createdBy}</span>],
    ["Changed", <span title={fullDate(c.updatedAt)}>{shortDate(c.updatedAt)} by {c.updatedBy}</span>],
    ["Last test", <><TestBadge c={c} /> {c.testMessage && <span className="muted small">{c.testMessage}</span>}</>],
  ];

  return (
    <div className="page">
      <div className="page-head">
        <div>
          <div className="muted small">
            <a href={href({ page: "connections", project: project.id })}>Connections</a> ›
          </div>
          <h1 className="mono" style={{ display: "flex", gap: 8, alignItems: "center" }}>
            {c.name} {c.label && <span className="pill">{c.label}</span>}
          </h1>
        </div>
        <div className="actions">
          <button className="btn danger" onClick={() => setDeleting(true)}>
            Delete…
          </button>
          <button className="btn" onClick={() => setEditing(true)}>
            Edit…
          </button>
          <button className="btn primary" onClick={runTest} disabled={testing}>
            {testing ? "Testing…" : "Test connection"}
          </button>
        </div>
      </div>
      {test && test.ok && (
        <div className="okbox">
          ✓ Connected · {test.product} {test.productVersion} · driver {test.driverName} {test.driverVersion} · {test.millis} ms
        </div>
      )}
      {test?.ok && test.canWrite && <div className="warnbox">This user can change tables. Profiling only reads: a read-only user is safer.</div>}
      {test && !test.ok && <div className="error">{test.message}</div>}
      {error && <div className="error">{error}</div>}
      <section className="card pad">
        <dl style={{ display: "grid", gridTemplateColumns: "150px minmax(0, 1fr)", gap: "6px 14px", margin: 0, fontSize: 13.5 }}>
          {rows.map(([k, v]) => (
            <div key={k} style={{ display: "contents" }}>
              <dt className="muted">{k}</dt>
              <dd style={{ margin: 0, overflowWrap: "anywhere" }}>{v}</dd>
            </div>
          ))}
        </dl>
      </section>
      <Browse key={browseKey} projectId={project.id} connectionId={c.id} />
      {editing && (
        <ConnectionDialog
          projectId={project.id}
          existing={c}
          onClose={() => setEditing(false)}
          onSaved={(x) => {
            setC(x);
            setEditing(false);
            setTest(null);
            setBrowseKey((k) => k + 1);
          }}
        />
      )}
      {deleting && (
        <Confirm
          title="Delete connection"
          text={<>Delete the connection <b>{c.name}</b>? Its password goes with it.</>}
          action="Delete"
          danger
          onClose={() => setDeleting(false)}
          onConfirm={async () => {
            await api.deleteConnection(project.id, c.id);
            go({ page: "connections", project: project.id });
          }}
        />
      )}
    </div>
  );
}

/** Schemas (or catalogs) › tables › columns, read from the database when asked. */
function Browse({ projectId, connectionId }: { projectId: number; connectionId: number }) {
  const [open, setOpen] = useState(false);
  const [containers, setContainers] = useState<Containers | null>(null);
  const [container, setContainer] = useState<string | null>(null);
  const [tables, setTables] = useState<Table[] | null>(null);
  const [table, setTable] = useState<string | null>(null);
  const [columns, setColumns] = useState<Column[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const pickContainer = useCallback(
    async (kind: string, name: string) => {
      setContainer(name);
      setTable(null);
      setColumns(null);
      setTables(null);
      setError(null);
      try {
        setTables(await api.tables(projectId, connectionId, kind, name));
      } catch (e) {
        setError(e instanceof Error ? e.message : String(e));
      }
    },
    [projectId, connectionId],
  );

  const start = async () => {
    setOpen(true);
    setBusy(true);
    setError(null);
    try {
      const c = await api.containers(projectId, connectionId);
      setContainers(c);
      const first = c.current && c.names.includes(c.current) ? c.current : c.names[0];
      if (first) await pickContainer(c.kind, first);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setBusy(false);
    }
  };

  const pickTable = async (name: string) => {
    if (!containers || !container) return;
    setTable(name);
    setColumns(null);
    try {
      setColumns(await api.columns(projectId, connectionId, containers.kind, container, name));
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  };

  return (
    <section className="card">
      <div className="page-head" style={{ padding: "12px 14px" }}>
        <div>
          <h2>Tables</h2>
          <div className="note">Read from the database with the connection's user, read-only.</div>
        </div>
        <div className="actions">
          <button className="btn small" onClick={start} disabled={busy}>
            {busy ? "Reading…" : open ? "Read again" : "Browse tables"}
          </button>
        </div>
      </div>
      {error && <div className="error" style={{ margin: "0 14px 14px" }}>{error}</div>}
      {open && containers && (
        <div className="browse" style={{ borderTop: "1px solid var(--line)" }}>
          <div>
            <div className="head">{containers.kind === "schema" ? "Schemas" : "Catalogs"} · {containers.names.length}</div>
            <ul>
              {containers.names.map((n) => (
                <li key={n}>
                  <button className={n === container ? "sel" : ""} onClick={() => pickContainer(containers.kind, n)}>
                    <FolderIcon /> {n}
                  </button>
                </li>
              ))}
            </ul>
          </div>
          <div>
            <div className="head">Tables and views{tables ? ` · ${tables.length}` : ""}</div>
            {tables && tables.length === 0 && <div className="empty small">None here.</div>}
            <ul>
              {tables?.map((t) => (
                <li key={t.name}>
                  <button className={t.name === table ? "sel" : ""} onClick={() => pickTable(t.name)} title={t.remarks ?? ""}>
                    <TableIcon /> {t.name} {t.type !== "TABLE" && <span className="faint small">{t.type.toLowerCase()}</span>}
                  </button>
                </li>
              ))}
            </ul>
          </div>
          <div>
            <div className="head">{table ? `Columns of ${table}` : "Columns"}{columns ? ` · ${columns.length}` : ""}</div>
            {columns && (
              <table className="list">
                <thead>
                  <tr>
                    <th>Column</th>
                    <th>Type</th>
                    <th>Nulls</th>
                  </tr>
                </thead>
                <tbody>
                  {columns.map((col) => (
                    <tr key={col.name}>
                      <td className="mono" title={col.remarks ?? ""}>
                        {col.name}
                      </td>
                      <td>
                        {col.type}
                        {col.size > 0 && /CHAR|DECIMAL|NUMERIC|BINARY/i.test(col.type) ? `(${col.size}${col.scale > 0 ? `,${col.scale}` : ""})` : ""}
                      </td>
                      <td>{col.nullable ? "nullable" : <span className="faint">not null</span>}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
            {!table && <div className="empty small">Choose a table.</div>}
          </div>
        </div>
      )}
    </section>
  );
}
