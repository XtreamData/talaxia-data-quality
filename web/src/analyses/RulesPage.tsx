import { useCallback, useEffect, useState } from "react";
import { api, fullDate, num, shortDate, type MyProject, type RuleBody, type RuleJoin, type RuleLibrary, type RuleTried, type RuleView } from "../api";
import { Confirm, Dialog } from "../Dialog";
import { go, href } from "../route";
import { visible } from "./DrillDialog";
import { SourcePicker, type Source } from "./NewAnalysisDialog";

export const CRITICALITY: Record<number, string> = { 1: "1 · minor", 2: "2 · low", 3: "3 · medium", 4: "4 · high", 5: "5 · critical" };

/** What a rule checks, in one line: its condition, and the table it joins. */
export function ruleLine(r: { condition?: string | null; join?: RuleJoin | null }): string {
  const j = r.join;
  const joined = j
    ? `${r.condition ? " · " : ""}joins ${j.container ? j.container + "." : ""}${j.table} on ${j.columnsA.map((a, i) => `${a} = ${j.columnsB[i] ?? "?"}`).join(", ")}${j.connectionId ? " (another connection: a matching row exists)" : ""}`
    : "";
  return `${r.condition ?? ""}${joined}` || "—";
}

const toBody = (r: RuleView): RuleBody => ({
  name: r.name,
  folder: r.folder,
  description: r.description,
  criticality: r.criticality,
  condition: r.condition,
  join: r.join,
});

/**
 * The business rule libraries: the installation's rules (shared by every project, changed by Administrators) and the
 * project's own (its Data Stewards). A rule's condition, its join, the analyses using it, and Try it on a table.
 */
export function RulesPage({ project, admin, selected }: { project: MyProject; admin: boolean; selected?: string }) {
  const steward = project.role !== "VIEWER";
  const [lib, setLib] = useState<RuleLibrary | null>(null);
  const [search, setSearch] = useState("");
  const [editing, setEditing] = useState<{ body: RuleBody; id?: number; installation: boolean } | null>(null);
  const [deleting, setDeleting] = useState<RuleView | null>(null);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(() => {
    api.rules(project.id).then(setLib).catch((e) => setError(e.message));
  }, [project.id]);
  useEffect(load, [load]);

  if (!lib) return error ? <div className="page"><div className="error">{error}</div></div> : null;
  const all = [...lib.installation, ...lib.project];
  const r = all.find((x) => x.ref === selected) ?? null;
  const q = search.trim().toLowerCase();
  const hit = (x: RuleView) => !q || `${x.name} ${x.folder} ${x.description ?? ""} ${x.condition ?? ""}`.toLowerCase().includes(q);
  const canEdit = (x: RuleView) => (x.installation ? admin : steward);

  const save = async (body: RuleBody, installation: boolean, id?: number) => {
    const saved = installation
      ? id
        ? await api.updateInstallationRule(id, body)
        : await api.createInstallationRule(body)
      : id
        ? await api.updateRule(project.id, id, body)
        : await api.createRule(project.id, body);
    setEditing(null);
    load();
    window.dispatchEvent(new Event("dq-rules-changed"));
    go({ page: "rules", project: project.id, rule: saved.ref });
  };
  const copy = async (x: RuleView) => {
    try {
      const made = await api.copyRule(project.id, x.ref);
      load();
      window.dispatchEvent(new Event("dq-rules-changed"));
      go({ page: "rules", project: project.id, rule: made.ref });
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  };

  const list = (rules: RuleView[], icon: string) =>
    rules.filter(hit).map((x) => (
      <li key={x.ref}>
        <a href={href({ page: "rules", project: project.id, rule: x.ref })} className={x.ref === selected ? "sel" : ""} style={{ paddingLeft: 16 }}>
          {icon} <span className="ellipsis">{x.name}</span>
          {x.folder && <span className="count">{x.folder}</span>}
        </a>
      </li>
    ));

  return (
    <div className="lib">
      <aside className="lib-tree" aria-label="Business rules">
        <div className="row" style={{ display: "flex", gap: 8, padding: 12 }}>
          <input placeholder={`Search ${all.length} rules`} value={search} onChange={(e) => setSearch(e.target.value)} style={{ flex: 1 }} />
          {steward && (
            <button className="btn" onClick={() => setEditing({ installation: false, body: { name: "", folder: "", criticality: 3, condition: "" } })}>
              New…
            </button>
          )}
        </div>
        <ul className="tree">
          <li className="tree-h">
            Installation rules · {admin ? "you can change them" : "read-only"}
            {admin && (
              <button className="link small" style={{ marginLeft: 8 }} onClick={() => setEditing({ installation: true, body: { name: "", folder: "", criticality: 3, condition: "" } })}>
                New…
              </button>
            )}
          </li>
          {lib.installation.length === 0 && <li className="faint small" style={{ padding: "4px 14px" }}>None: an Administrator adds them.</li>}
          {list(lib.installation, admin ? "◆" : "🔒")}
          <li className="tree-h">{project.name} rules</li>
          {lib.project.length === 0 && <li className="faint small" style={{ padding: "4px 14px" }}>None yet{steward ? ": copy an installation rule, or New…" : "."}</li>}
          {list(lib.project, "§")}
        </ul>
      </aside>
      <div className="page" style={{ flex: 1 }}>
        {error && <div className="error">{error}</div>}
        {!r ? (
          <div className="card empty">
            <h2>Business rules</h2>
            <p>
              A rule is one SQL condition a row must meet, written with the table's column names, such as <span className="mono">birth_date &lt;= CURRENT_DATE</span>. It can join a
              second table: <span className="mono">b.status = 'active'</span> for orders whose customer is active. A row fails when the condition is false or unknown (a null in it).
            </p>
            <p>
              The installation's rules ({lib.installation.length}) are shared by every project and changed by Administrators; {project.name}'s own ({lib.project.length}) by its Data
              Stewards. Check them on a table with a <b>Business rules</b> analysis.
            </p>
          </div>
        ) : (
          <RuleDetail
            key={r.ref}
            r={r}
            project={project}
            editable={canEdit(r)}
            steward={steward}
            onCopy={() => copy(r)}
            onEdit={() => setEditing({ id: r.id, installation: r.installation, body: toBody(r) })}
            onDelete={() => setDeleting(r)}
          />
        )}
      </div>
      {editing && (
        <RuleDialog
          project={project}
          installation={editing.installation}
          initial={editing.body}
          id={editing.id}
          steward={steward}
          onClose={() => setEditing(null)}
          onSave={(b) => save(b, editing.installation, editing.id)}
        />
      )}
      {deleting && (
        <Confirm
          title="Delete the rule?"
          text={
            <>
              <b>{deleting.name}</b> is deleted from {deleting.installation ? "the installation's rules" : `${project.name}'s rules`}. Past runs keep their figures.
            </>
          }
          action="Delete"
          danger
          onClose={() => setDeleting(null)}
          onConfirm={async () => {
            try {
              if (deleting.installation) await api.deleteInstallationRule(deleting.id);
              else await api.deleteRule(project.id, deleting.id);
              load();
              window.dispatchEvent(new Event("dq-rules-changed"));
              go({ page: "rules", project: project.id });
            } catch (e) {
              setError(e instanceof Error ? e.message : String(e));
            }
          }}
        />
      )}
    </div>
  );
}

function RuleDetail({ r, project, editable, steward, onCopy, onEdit, onDelete }: {
  r: RuleView;
  project: MyProject;
  editable: boolean;
  steward: boolean;
  onCopy: () => void;
  onEdit: () => void;
  onDelete: () => void;
}) {
  const here = r.usedBy.filter((u) => u.projectId === project.id);
  return (
    <>
      <div className="page-head">
        <div>
          <div className="muted small">
            {r.installation ? "Installation rules" : `${project.name} rules`}
            {r.folder && ` › ${r.folder}`}
          </div>
          <h1 style={{ display: "flex", gap: 8, alignItems: "center" }}>
            {r.name} <span className="pill">criticality {CRITICALITY[r.criticality]}</span>
            {r.installation && !editable && <span className="pill">🔒 read-only</span>}
          </h1>
        </div>
        <div className="actions">
          {r.installation && steward && (
            <button className={`btn${editable ? "" : " primary"}`} onClick={onCopy}>
              Copy to {project.name} rules
            </button>
          )}
          {editable && (
            <>
              <button className="btn danger" onClick={onDelete} disabled={r.usedBy.length > 0} title={r.usedBy.length ? "Used by analyses: remove it there first" : undefined}>
                Delete…
              </button>
              <button className="btn primary" onClick={onEdit}>
                Edit…
              </button>
            </>
          )}
        </div>
      </div>
      <section className="card pad">
        <div className="form" style={{ gridTemplateColumns: "150px minmax(0, 1fr)" }}>
          <label>Description</label>
          <span>{r.description || <span className="faint">none</span>}</span>
          <label>Condition</label>
          <span className="mono wrap">{r.condition || <span className="faint">none: only the join</span>}</span>
          <label>Join</label>
          <span>{r.join ? <span className="mono wrap">{ruleLine({ join: r.join })}</span> : <span className="faint">none: one table</span>}</span>
          {r.copiedFrom && (
            <>
              <label>Copied from</label>
              <a href={href({ page: "rules", project: project.id, rule: r.copiedFrom })}>Installation rules › the original</a>
            </>
          )}
          {r.updatedAt && (
            <>
              <label>Changed</label>
              <span title={fullDate(r.updatedAt)}>
                {shortDate(r.updatedAt)} by {r.updatedBy}
              </span>
            </>
          )}
          <label>Used by</label>
          <span>
            {here.length === 0 ? (
              <span className="faint">no analysis{r.usedBy.length > here.length ? ` here (${r.usedBy.length - here.length} in other projects)` : ""}</span>
            ) : (
              <>
                {here.map((u, k) => (
                  <span key={u.analysisId}>
                    {k > 0 && ", "}
                    <a href={href({ page: "analysis", project: project.id, analysis: u.analysisId, tab: "results" })}>{u.analysisName}</a>
                  </span>
                ))}
                {r.usedBy.length > here.length && <span className="muted"> · {r.usedBy.length - here.length} in other projects</span>}
              </>
            )}
          </span>
        </div>
      </section>
      {steward && <TryRule project={project.id} rule={toBody(r)} />}
    </>
  );
}

/** Try it: the rule (saved or not) on a table of the project, with a row filter: its counts and the first rows failing it. */
export function TryRule({ project, rule }: { project: number; rule: RuleBody }) {
  const [source, setSource] = useState<Partial<Source>>({});
  const [filter, setFilter] = useState("");
  const [out, setOut] = useState<RuleTried | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const go2 = async () => {
    if (!source.connection || !source.table) return;
    setBusy(true);
    setError(null);
    try {
      setOut(
        await api.tryRule(project, {
          rule,
          connectionId: source.connection.id,
          containerKind: source.containerKind ?? "none",
          container: source.container,
          table: source.table,
          rowFilter: filter.trim() || null,
        }),
      );
    } catch (e) {
      setOut(null);
      setError(e instanceof Error ? e.message : String(e));
    }
    setBusy(false);
  };
  return (
    <section className="card pad" aria-label="Try it">
      <h2>Try it</h2>
      <div className="muted small" style={{ margin: "4px 0 8px" }}>
        Counts the rows of a table that meet the rule, live, and shows the first five that fail it. Nothing is kept.
      </div>
      <SourcePicker project={project} value={source} onChange={setSource} />
      <div className="row" style={{ display: "flex", gap: 8, marginTop: 8, alignItems: "center" }}>
        <label htmlFor="try-filter" className="small">
          Row filter
        </label>
        <input id="try-filter" className="mono" style={{ flex: 1 }} placeholder="none: every row" value={filter} onChange={(e) => setFilter(e.target.value)} />
        <button className="btn primary" disabled={busy || !source.table || (!rule.condition?.trim() && !rule.join)} onClick={go2}>
          {busy ? "Trying…" : "Try"}
        </button>
      </div>
      {error && <div className="error">{error}</div>}
      {out && (
        <div style={{ marginTop: 10 }}>
          <div>
            <b>{num(out.met)}</b> of {num(out.rows)} rows meet it · <b className={out.failed ? "worse" : "better"}>{num(out.failed)}</b> fail
            {out.rows > 0 && <span className="muted"> · {((100 * out.met) / out.rows).toFixed(2)} %</span>}
          </div>
          {out.failing.length > 0 && (
            <div style={{ overflow: "auto", marginTop: 8 }}>
              <table className="list">
                <thead>
                  <tr>
                    {out.columns.map((c) => (
                      <th key={c}>{c}</th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {out.failing.map((row, i) => (
                    <tr key={i}>
                      {row.map((v, j) => (
                        <td key={j} className="mono">
                          {v === null ? <span className="faint">(null)</span> : visible(v)}
                        </td>
                      ))}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          <details className="small">
            <summary className="muted">SQL</summary>
            <pre className="mono sql">{out.sql}</pre>
          </details>
        </div>
      )}
    </section>
  );
}

const cols = (s: string) =>
  s
    .split(",")
    .map((x) => x.trim())
    .filter(Boolean);

/** A rule: new, or a change. Name, folder, criticality, description, the condition, an optional join; Try it. */
function RuleDialog({ project, installation, initial, id, steward, onClose, onSave }: {
  project: MyProject;
  installation: boolean;
  initial: RuleBody;
  id?: number;
  steward: boolean;
  onClose: () => void;
  onSave: (b: RuleBody) => Promise<void>;
}) {
  const [b, setB] = useState<RuleBody>(initial);
  const [joinA, setJoinA] = useState((initial.join?.columnsA ?? []).join(", "));
  const [joinB, setJoinB] = useState((initial.join?.columnsB ?? []).join(", "));
  const [other, setOther] = useState<Partial<Source>>({});
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const j = b.join;
  const setJoin = (p: Partial<RuleJoin>) => setB({ ...b, join: { ...(j ?? { containerKind: "none", table: "", columnsA: [], columnsB: [] }), ...p } });
  const across = !!j?.connectionId;
  const body: RuleBody = {
    ...b,
    condition: b.condition?.trim() || null,
    join: j ? { ...j, columnsA: cols(joinA), columnsB: cols(joinB) } : null,
  };
  const joinOk = !body.join || (!!body.join.table.trim() && body.join.columnsA.length > 0 && body.join.columnsA.length === body.join.columnsB.length);
  const valid = !!b.name.trim() && (!!body.condition || !!body.join) && joinOk;
  const submit = async () => {
    setBusy(true);
    setError(null);
    try {
      await onSave(body);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
      setBusy(false);
    }
  };
  return (
    <Dialog
      title={id ? "Change the rule" : "New rule"}
      sub={installation ? "Installation rules: every project" : `${project.name} rules`}
      width={900}
      onClose={onClose}
      foot={
        <>
          <span className="grow" />
          <button className="btn" onClick={onClose}>
            Cancel
          </button>
          <button className="btn primary" disabled={busy || !valid} onClick={submit}>
            Save
          </button>
        </>
      }
    >
      {error && <div className="error">{error}</div>}
      <div className="form">
        <label htmlFor="ru-name">Name</label>
        <input id="ru-name" value={b.name} onChange={(e) => setB({ ...b, name: e.target.value })} />
        <label htmlFor="ru-folder">Folder</label>
        <input id="ru-folder" value={b.folder} placeholder="none" onChange={(e) => setB({ ...b, folder: e.target.value })} />
        <label>Criticality</label>
        <div className="seg" role="radiogroup" aria-label="Criticality">
          {[1, 2, 3, 4, 5].map((c) => (
            <button key={c} role="radio" aria-checked={b.criticality === c} className={b.criticality === c ? "on" : ""} onClick={() => setB({ ...b, criticality: c })}>
              {CRITICALITY[c]}
            </button>
          ))}
        </div>
        <label htmlFor="ru-desc">Description</label>
        <input id="ru-desc" value={b.description ?? ""} onChange={(e) => setB({ ...b, description: e.target.value })} />
        <label htmlFor="ru-cond">Condition</label>
        <span>
          <textarea id="ru-cond" className="mono" rows={3} style={{ width: "100%" }} value={b.condition ?? ""} placeholder="birth_date <= CURRENT_DATE"
            onChange={(e) => setB({ ...b, condition: e.target.value })} />
          <span className="note">
            One SQL condition in the database's own SQL, with the table's column names (the table is <span className="mono">a</span>
            {j && !across ? <>, the joined one <span className="mono">b</span></> : ""}). No <span className="mono">;</span>, no comments. A row fails when it is false or unknown.
          </span>
        </span>
        <label>Join</label>
        <div className="seg">
          <button className={!j ? "on" : ""} onClick={() => setB({ ...b, join: null })}>
            None
          </button>
          <button className={j && !across ? "on" : ""} onClick={() => setJoin({ connectionId: null })}>
            A table of the same connection
          </button>
          {!installation && (
            <button className={across ? "on" : ""} onClick={() => setJoin({ connectionId: other.connection?.id ?? -1 })}>
              A table on another connection
            </button>
          )}
        </div>
        {j && across && (
          <>
            <label>Other table</label>
            <span>
              <SourcePicker
                project={project.id}
                value={other}
                onChange={(s) => {
                  setOther(s);
                  setJoin({ connectionId: s.connection?.id ?? -1, containerKind: s.containerKind ?? "none", container: s.container, table: s.table ?? "" });
                }}
              />
              <span className="note">Across connections a rule only checks that a matching row exists, as redundancy does: both tables' keys are read (at most 200,000).</span>
            </span>
          </>
        )}
        {j && !across && (
          <>
            <label htmlFor="ru-jschema">Schema</label>
            <input id="ru-jschema" className="mono" placeholder="the analysed table's" value={j.container ?? ""}
              onChange={(e) => setJoin({ container: e.target.value || null, containerKind: e.target.value ? "schema" : "none" })} />
            <label htmlFor="ru-jtable">Table</label>
            <input id="ru-jtable" className="mono" value={j.table} placeholder="customers" onChange={(e) => setJoin({ table: e.target.value })} />
          </>
        )}
        {j && (
          <>
            <label htmlFor="ru-ja">Columns</label>
            <span className="row" style={{ display: "flex", gap: 8, alignItems: "center" }}>
              <input id="ru-ja" className="mono" style={{ flex: 1 }} placeholder="customer_id" aria-label="Columns of the analysed table" value={joinA} onChange={(e) => setJoinA(e.target.value)} />
              =
              <input className="mono" style={{ flex: 1 }} placeholder="customer_id" aria-label="Columns of the joined table" value={joinB} onChange={(e) => setJoinB(e.target.value)} />
            </span>
            {!joinOk && (
              <>
                <span />
                <span className="bad small">a table, and as many columns on each side (comma separated)</span>
              </>
            )}
          </>
        )}
      </div>
      {steward && valid && (!across || (j?.connectionId ?? -1) > 0) && (
        <details style={{ marginTop: 12 }}>
          <summary>Try it on a table before saving</summary>
          <TryRule project={project.id} rule={body} />
        </details>
      )}
    </Dialog>
  );
}
