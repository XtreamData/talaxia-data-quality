import { useCallback, useEffect, useState } from "react";
import { api, fullDate, shortDate, type MyProject, type PatternBody, type PatternKind, type PatternLibrary, type PatternView } from "../api";
import { Confirm, Dialog } from "../Dialog";
import { go, href } from "../route";

const LANGUAGES = ["SQL", "PostgreSQL", "MySQL", "Oracle", "Java", "Microsoft SQL Server", "Snowflake", "Teradata", "Vertica Database", "HDB", "Hive",
  "Google BigQuery", "EXASolution"];
const LANGUAGE_LABEL: Record<string, string> = {
  SQL: "SQL (generic, used where a database has none of its own)",
  "Vertica Database": "Vertica",
  HDB: "SAP HANA",
  EXASolution: "Exasol",
};

/** The expression Data Quality itself checks values with, as the server picks it. */
export function javaExpression(p: PatternView): string {
  for (const l of ["Java", "SQL", "PostgreSQL", "Oracle", "MySQL"]) if (p.expressions[l]) return p.expressions[l];
  return Object.values(p.expressions)[0] ?? "";
}

/** The pattern library: system patterns (read-only, by folder) and the project's own; a pattern's expressions and a tester. */
export function PatternsPage({ project, selected }: { project: MyProject; selected?: string }) {
  const steward = project.role !== "VIEWER";
  const [lib, setLib] = useState<PatternLibrary | null>(null);
  const [search, setSearch] = useState("");
  const [open, setOpen] = useState<Set<string>>(new Set());
  const [editing, setEditing] = useState<{ body: PatternBody; id?: number } | null>(null);
  const [deleting, setDeleting] = useState<PatternView | null>(null);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(() => {
    api.patterns(project.id).then(setLib).catch((e) => setError(e.message));
  }, [project.id]);
  useEffect(load, [load]);

  const all = lib ? [...lib.system, ...lib.project] : [];
  const p = all.find((x) => x.ref === selected) ?? null;
  useEffect(() => {
    if (p?.system) setOpen((o) => new Set(o).add(p.folder));
  }, [p?.ref, p?.system, p?.folder]);

  if (!lib) return error ? <div className="page"><div className="error">{error}</div></div> : null;
  const q = search.trim().toLowerCase();
  const hit = (x: PatternView) => !q || `${x.name} ${x.folder} ${x.description ?? ""}`.toLowerCase().includes(q);
  const folders = new Map<string, PatternView[]>();
  for (const x of lib.system.filter(hit)) folders.set(x.folder, [...(folders.get(x.folder) ?? []), x]);
  const mine = lib.project.filter(hit);

  const save = async (body: PatternBody, id?: number) => {
    const saved = id ? await api.updatePattern(project.id, id, body) : await api.createPattern(project.id, body);
    setEditing(null);
    load();
    go({ page: "patterns", project: project.id, pattern: saved.ref });
  };

  return (
    <div className="lib">
      <aside className="lib-tree" aria-label="Patterns">
        <div className="row" style={{ display: "flex", gap: 8, padding: 12 }}>
          <input placeholder={`Search ${all.length} patterns`} value={search} onChange={(e) => setSearch(e.target.value)} style={{ flex: 1 }} />
          {steward && (
            <button className="btn" onClick={() => setEditing({ body: { name: "", folder: "", kind: "REGEX", expressions: { SQL: "" } } })}>
              New…
            </button>
          )}
        </div>
        <ul className="tree">
          <li className="tree-h">System patterns · read-only</li>
          {[...folders.entries()].map(([f, ps]) => {
            const isOpen = open.has(f) || !!q;
            return (
              <li key={f}>
                <button className="tree-folder link" aria-expanded={isOpen} onClick={() => setOpen((o) => {
                  const n = new Set(o);
                  if (n.has(f)) n.delete(f);
                  else n.add(f);
                  return n;
                })}>
                  <span className="caret">{isOpen ? "▾" : "▸"}</span> {f}
                  <span className="count">{ps.length}</span>
                </button>
                {isOpen && (
                  <ul className="tree">
                    {ps.map((x) => (
                      <li key={x.ref}>
                        <a href={href({ page: "patterns", project: project.id, pattern: x.ref })} className={x.ref === selected ? "sel" : ""} style={{ paddingLeft: 30 }}>
                          🔒 <span className="ellipsis">{x.name}</span>
                        </a>
                      </li>
                    ))}
                  </ul>
                )}
              </li>
            );
          })}
          <li className="tree-h">{project.name} patterns</li>
          {mine.length === 0 && <li className="faint small" style={{ padding: "4px 14px" }}>None yet{steward ? ": copy a system pattern, or New…" : "."}</li>}
          {mine.map((x) => (
            <li key={x.ref}>
              <a href={href({ page: "patterns", project: project.id, pattern: x.ref })} className={x.ref === selected ? "sel" : ""} style={{ paddingLeft: 16 }}>
                <span className="mono" style={{ color: "var(--ops)" }}>{"</>"}</span> <span className="ellipsis">{x.name}</span>
                {x.folder && <span className="count">{x.folder}</span>}
              </a>
            </li>
          ))}
        </ul>
      </aside>
      <div className="page" style={{ flex: 1 }}>
        {error && <div className="error">{error}</div>}
        {!p ? (
          <div className="card empty">
            <h2>The pattern library</h2>
            <p>
              {lib.system.length} system patterns from Talaxie Open Studio for Data Quality, read-only, and the project's own ({lib.project.length}). A copy of a
              system pattern can be changed: for example the Email Address pattern rejects top-level domains longer than 4 letters, such as .travel.
            </p>
            <p className="small">Choose patterns for a column in an analysis, under Indicators › Pattern matching.</p>
          </div>
        ) : (
          <PatternDetail
            key={p.ref}
            p={p}
            project={project}
            steward={steward}
            onCopy={() =>
              setEditing({
                body: { name: p.name, folder: p.folder, kind: p.kind, description: p.description ?? p.purpose, expressions: { ...p.expressions }, copiedFrom: p.ref },
              })
            }
            onEdit={() => setEditing({ id: p.id, body: { name: p.name, folder: p.folder, kind: p.kind, description: p.description, expressions: { ...p.expressions } } })}
            onDelete={() => setDeleting(p)}
          />
        )}
      </div>
      {editing && <PatternDialog project={project} initial={editing.body} id={editing.id} onClose={() => setEditing(null)} onSave={save} />}
      {deleting && (
        <Confirm
          title="Delete the pattern?"
          text={
            <>
              <b>{deleting.name}</b> is deleted from {project.name}'s patterns. Past runs keep their figures.
            </>
          }
          action="Delete"
          danger
          onClose={() => setDeleting(null)}
          onConfirm={async () => {
            try {
              await api.deletePattern(project.id, deleting.id!);
              load();
              go({ page: "patterns", project: project.id });
            } catch (e) {
              setError(e instanceof Error ? e.message : String(e));
            }
          }}
        />
      )}
    </div>
  );
}

function PatternDetail({ p, project, steward, onCopy, onEdit, onDelete }: {
  p: PatternView;
  project: MyProject;
  steward: boolean;
  onCopy: () => void;
  onEdit: () => void;
  onDelete: () => void;
}) {
  return (
    <>
      <div className="page-head">
        <div>
          <div className="muted small">
            {p.system ? "System patterns" : `${project.name} patterns`}
            {p.folder && ` › ${p.folder}`}
          </div>
          <h1 style={{ display: "flex", gap: 8, alignItems: "center" }}>
            {p.name} {p.system && <span className="pill">🔒 read-only</span>}
          </h1>
        </div>
        {steward && (
          <div className="actions">
            {p.system ? (
              <button className="btn primary" onClick={onCopy}>
                Copy to {project.name} patterns…
              </button>
            ) : (
              <>
                <button className="btn danger" onClick={onDelete} disabled={p.usedBy.length > 0} title={p.usedBy.length ? "Used by analyses: remove it there first" : undefined}>
                  Delete…
                </button>
                <button className="btn primary" onClick={onEdit}>
                  Edit…
                </button>
              </>
            )}
          </div>
        )}
      </div>
      <section className="card pad">
        <div className="form" style={{ gridTemplateColumns: "150px minmax(0, 1fr)" }}>
          {p.purpose && (
            <>
              <label>Purpose</label>
              <span>{p.purpose}</span>
            </>
          )}
          <label>Description</label>
          <span>{p.description ?? <span className="faint">none</span>}</span>
          <label>Kind</label>
          <span>{p.kind === "SQL" ? "SQL LIKE pattern, matched in the database" : "Regular expression, matched in the database (or by Data Quality where the database has none)"}</span>
          {p.copiedFrom && (
            <>
              <label>Copied from</label>
              <a href={href({ page: "patterns", project: project.id, pattern: p.copiedFrom })}>{p.copiedFrom.replace(/^sys:/, "System patterns › ").replace("/", " › ")}</a>
            </>
          )}
          {!p.system && p.updatedAt && (
            <>
              <label>Changed</label>
              <span title={fullDate(p.updatedAt)}>
                {shortDate(p.updatedAt)} by {p.updatedBy}
              </span>
            </>
          )}
          <label>Used by</label>
          <span>
            {p.usedBy.length === 0 ? (
              <span className="faint">no analysis</span>
            ) : (
              p.usedBy.map((u, k) => (
                <span key={k}>
                  {k > 0 && ", "}
                  <a href={href({ page: "analysis", project: project.id, analysis: u.analysisId, tab: "indicators" })}>{u.analysisName}</a> · <span className="mono">{u.column}</span>
                </span>
              ))
            )}
          </span>
        </div>
      </section>
      <section className="card">
        <div style={{ padding: "12px 14px" }}>
          <h2>Expression per database</h2>
          <div className="muted small">A database with no expression of its own uses the generic SQL one.</div>
        </div>
        <table className="list">
          <thead>
            <tr>
              <th>Database</th>
              <th>Expression</th>
            </tr>
          </thead>
          <tbody>
            {Object.entries(p.expressions).map(([l, e]) => (
              <tr key={l}>
                <td>{l === "SQL" ? "SQL (generic)" : LANGUAGE_LABEL[l] ?? l}</td>
                <td className="mono wrap">{e}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>
      <Tester kind={p.kind} expression={p.kind === "SQL" ? p.expressions.SQL ?? Object.values(p.expressions)[0] : javaExpression(p)} />
    </>
  );
}

/** Try it: one value per line, checked as Data Quality checks them (the Java expression; SQL LIKE as LIKE). */
function Tester({ kind, expression }: { kind: PatternKind; expression: string }) {
  const [text, setText] = useState("");
  const [results, setResults] = useState<{ value: string; matches: boolean }[]>([]);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    const values = text.split("\n").filter((v) => v !== "");
    if (!values.length || !expression) {
      setResults([]);
      return;
    }
    const t = window.setTimeout(() => {
      api
        .testPattern(kind, expression, values.slice(0, 500))
        .then((r) => {
          setResults(r);
          setError(null);
        })
        .catch((e) => setError(e.message));
    }, 250);
    return () => window.clearTimeout(t);
  }, [text, kind, expression]);
  return (
    <section className="card pad tester">
      <div>
        <h2>Try it</h2>
        <div className="muted small" style={{ margin: "4px 0 8px" }}>
          One value per line, checked {kind === "SQL" ? "as SQL LIKE" : "with the Java expression, as Data Quality checks values"}.
        </div>
        <textarea aria-label="Values to try" rows={8} className="mono" value={text} onChange={(e) => setText(e.target.value)} placeholder="anna.berg@telia.se" />
      </div>
      <div>
        {error && <div className="error">{error}</div>}
        {results.length > 0 && (
          <table className="list">
            <thead>
              <tr>
                <th>Value</th>
                <th>Result</th>
              </tr>
            </thead>
            <tbody>
              {results.map((r, k) => (
                <tr key={k}>
                  <td className="mono wrap">{r.value}</td>
                  <td className={r.matches ? "better" : "worse"}>{r.matches ? "✓ matches" : "✗ no match"}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
    </section>
  );
}

/** A project pattern: new, a copy of a system one, or a change. The generic expression, and others per database. */
function PatternDialog({ project, initial, id, onClose, onSave }: {
  project: MyProject;
  initial: PatternBody;
  id?: number;
  onClose: () => void;
  onSave: (b: PatternBody, id?: number) => Promise<void>;
}) {
  const [b, setB] = useState<PatternBody>(initial);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const others = Object.keys(b.expressions).filter((l) => l !== "SQL");
  const setExpr = (l: string, v: string) => setB({ ...b, expressions: { ...b.expressions, [l]: v } });
  const remove = (l: string) => {
    const e = { ...b.expressions };
    delete e[l];
    setB({ ...b, expressions: e });
  };
  const submit = async () => {
    setBusy(true);
    setError(null);
    try {
      await onSave(b, id);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
      setBusy(false);
    }
  };
  return (
    <Dialog
      title={id ? "Change the pattern" : initial.copiedFrom ? "Copy to the project's patterns" : "New pattern"}
      sub={`${project.name} patterns`}
      width={760}
      onClose={onClose}
      foot={
        <>
          <span className="grow" />
          <button className="btn" onClick={onClose}>
            Cancel
          </button>
          <button className="btn primary" disabled={busy || !b.name.trim() || !b.expressions.SQL} onClick={submit}>
            Save
          </button>
        </>
      }
    >
      {error && <div className="error">{error}</div>}
      <div className="form">
        <label htmlFor="pt-name">Name</label>
        <input id="pt-name" value={b.name} onChange={(e) => setB({ ...b, name: e.target.value })} />
        <label htmlFor="pt-folder">Folder</label>
        <input id="pt-folder" value={b.folder} placeholder="none" onChange={(e) => setB({ ...b, folder: e.target.value })} />
        <label>Kind</label>
        <div className="seg">
          {(["REGEX", "SQL"] as PatternKind[]).map((k) => (
            <button key={k} className={b.kind === k ? "on" : ""} onClick={() => setB({ ...b, kind: k })}>
              {k === "REGEX" ? "Regular expression" : "SQL LIKE"}
            </button>
          ))}
        </div>
        <label htmlFor="pt-desc">Description</label>
        <input id="pt-desc" value={b.description ?? ""} onChange={(e) => setB({ ...b, description: e.target.value })} />
        <label htmlFor="pt-sql">Expression</label>
        <span>
          <input id="pt-sql" className="mono" style={{ width: "100%" }} value={b.expressions.SQL ?? ""} placeholder={b.kind === "SQL" ? "%@example.com" : "^[A-Z]{2}$"}
            onChange={(e) => setExpr("SQL", e.target.value)} />
          <span className="note">The generic one: every database without its own uses it{b.kind === "REGEX" ? ", and Data Quality where a database has no regular expressions" : ""}.</span>
        </span>
        {others.map((l) => (
          <FragmentRow key={l} label={LANGUAGE_LABEL[l] ?? l} value={b.expressions[l]} onChange={(v) => setExpr(l, v)} onRemove={() => remove(l)} />
        ))}
        <label>For one database</label>
        <select value="" onChange={(e) => e.target.value && setExpr(e.target.value, b.expressions.SQL ?? "")}>
          <option value="">Add an expression for…</option>
          {LANGUAGES.filter((l) => l !== "SQL" && !others.includes(l)).map((l) => (
            <option key={l} value={l}>
              {LANGUAGE_LABEL[l] ?? l}
            </option>
          ))}
        </select>
      </div>
      <Tester kind={b.kind} expression={b.kind === "REGEX" ? b.expressions.Java ?? b.expressions.SQL ?? "" : b.expressions.SQL ?? ""} />
    </Dialog>
  );
}

function FragmentRow({ label, value, onChange, onRemove }: { label: string; value: string; onChange: (v: string) => void; onRemove: () => void }) {
  return (
    <>
      <label>{label}</label>
      <span className="row">
        <input className="mono" style={{ flex: 1 }} value={value} onChange={(e) => onChange(e.target.value)} />
        <button className="btn small ghost" onClick={onRemove}>
          Remove
        </button>
      </span>
    </>
  );
}
