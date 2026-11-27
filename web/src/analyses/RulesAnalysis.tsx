import { useEffect, useState } from "react";
import { api, num, type AnalysisBody, type AnalysisView, type Result, type RuleLibrary, type RuleView, type RunDetail } from "../api";
import { Dialog } from "../Dialog";
import { href } from "../route";
import { FolderInput, SourcePicker, type Source } from "./NewAnalysisDialog";
import { ScoreBar, scoreClass, type OnDrill } from "./Results";
import { CRITICALITY, ruleLine } from "./RulesPage";

/** For the History compare: labels of the rule figures. */
export const RULES_LABELS: Record<string, string> = {
  "rule:rows": "Rows checked",
  "rule:met": "Rows meeting the rule",
  "rule:failed": "Rows failing the rule",
  "rules:allMet": "Rows meeting all rules",
};

/** The rule libraries, loaded once per page; refreshed when a rule changes. */
export function useRuleLibrary(project: number): RuleLibrary | null {
  const [lib, setLib] = useState<RuleLibrary | null>(null);
  useEffect(() => {
    const load = () => api.rules(project).then(setLib).catch(() => setLib({ installation: [], project: [] }));
    load();
    window.addEventListener("dq-rules-changed", load);
    return () => window.removeEventListener("dq-rules-changed", load);
  }, [project]);
  return lib;
}

const byRef = (lib: RuleLibrary | null) => new Map([...(lib?.installation ?? []), ...(lib?.project ?? [])].map((r) => [r.ref, r]));

/** Pick rules from both libraries: a search, a box per rule, its criticality and what it checks. */
export function RuleChooser({ project, lib, refs, onChange, disabled }: {
  project: number;
  lib: RuleLibrary | null;
  refs: string[];
  onChange: (r: string[]) => void;
  disabled?: boolean;
}) {
  const [q, setQ] = useState("");
  if (!lib) return null;
  const hit = (r: RuleView) => !q.trim() || `${r.name} ${r.folder} ${r.condition ?? ""} ${r.description ?? ""}`.toLowerCase().includes(q.trim().toLowerCase());
  const toggle = (ref: string, on: boolean) => onChange(on ? [...refs, ref] : refs.filter((x) => x !== ref));
  const group = (title: string, rules: RuleView[]) => (
    <>
      <tr>
        <th colSpan={4} className="small muted" style={{ textAlign: "left", paddingTop: 10 }}>
          {title} · {rules.length}
        </th>
      </tr>
      {rules.filter(hit).map((r) => (
        <tr key={r.ref}>
          <td>
            <input type="checkbox" aria-label={`Check ${r.name}`} checked={refs.includes(r.ref)} disabled={disabled} onChange={(e) => toggle(r.ref, e.target.checked)} />
          </td>
          <td>
            <a href={href({ page: "rules", project, rule: r.ref })}>{r.name}</a>
            {r.folder && <span className="faint small"> · {r.folder}</span>}
          </td>
          <td className="small">{CRITICALITY[r.criticality]}</td>
          <td className="mono small wrap">{ruleLine(r)}</td>
        </tr>
      ))}
    </>
  );
  const missing = refs.filter((r) => !byRef(lib).has(r));
  return (
    <div className="card pad">
      <div className="row" style={{ display: "flex", gap: 8, alignItems: "center", marginBottom: 6 }}>
        <input placeholder="Search rules" value={q} onChange={(e) => setQ(e.target.value)} style={{ flex: 1 }} />
        <span className="muted small">{refs.length} checked</span>
      </div>
      <table className="list">
        <thead>
          <tr>
            <th style={{ width: 28 }} />
            <th>Rule</th>
            <th>Criticality</th>
            <th>Checks</th>
          </tr>
        </thead>
        <tbody>
          {group("Installation rules", lib.installation)}
          {group("Project rules", lib.project)}
        </tbody>
      </table>
      {lib.installation.length + lib.project.length === 0 && (
        <div className="note" style={{ marginTop: 8 }}>
          No rules yet: make them in <a href={href({ page: "rules", project })}>Libraries › Business rules</a>.
        </div>
      )}
      {missing.length > 0 && <div className="bad small">{missing.length} rule(s) no longer in the libraries</div>}
      <div className="note" style={{ marginTop: 8 }}>
        A rule's columns are the table's: a rule written for another table fails the run with the database's message. The score is the share of rows that meet all the rules.
      </div>
    </div>
  );
}

export function NewRulesDialog({ project, folders, folder, onClose, onCreated, onBack }: {
  project: number;
  folders: string[];
  folder?: string;
  onClose: () => void;
  onCreated: (a: AnalysisView, ran: boolean) => void;
  onBack: () => void;
}) {
  const lib = useRuleLibrary(project);
  const [step, setStep] = useState(1);
  const [source, setSource] = useState<Partial<Source>>({});
  const [refs, setRefs] = useState<string[]>([]);
  const [name, setName] = useState("");
  const [folderName, setFolderName] = useState(folder ?? "");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const create = async (run: boolean) => {
    if (!source.connection || !source.table) return;
    setBusy(true);
    setError(null);
    try {
      const a = await api.createAnalysis(project, {
        name,
        folder: folderName,
        kind: "rules",
        connectionId: source.connection.id,
        containerKind: source.containerKind ?? "none",
        container: source.container,
        table: source.table,
        columns: [],
        rules: { refs },
      });
      if (run) await api.runAnalysis(project, a.id);
      onCreated(a, run);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
      setBusy(false);
    }
  };
  const ok = !!name.trim() && refs.length > 0;
  return (
    <Dialog
      title="New business rules analysis"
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
            <button
              className="btn primary"
              disabled={!source.table}
              onClick={() => {
                if (!name) setName(`${source.table} rules`);
                setStep(2);
              }}
            >
              Next
            </button>
          ) : (
            <>
              <button className="btn" disabled={busy || !ok} onClick={() => create(false)}>
                Create
              </button>
              <button className="btn primary" disabled={busy || !ok} onClick={() => create(true)}>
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
            <b>2 Rules</b>
            <div className="muted small">{step === 2 ? `${refs.length} rule${refs.length === 1 ? "" : "s"}` : "From the installation's library and the project's"}</div>
          </div>
        </li>
      </ol>
      {error && <div className="error">{error}</div>}
      {step === 1 && <SourcePicker project={project} value={source} onChange={setSource} />}
      {step === 2 && (
        <>
          <div className="form" style={{ gridTemplateColumns: "60px minmax(0, 340px) 60px minmax(0, 260px)", marginBottom: 12 }}>
            <label htmlFor="r-name">Name</label>
            <input id="r-name" value={name} onChange={(e) => setName(e.target.value)} />
            <label htmlFor="r-folder">Folder</label>
            <FolderInput id="r-folder" value={folderName} folders={folders} onChange={setFolderName} />
          </div>
          <RuleChooser project={project} lib={lib} refs={refs} onChange={setRefs} />
        </>
      )}
    </Dialog>
  );
}

export function RulesSetupTab({ a, project, steward, onSave }: {
  a: AnalysisView;
  project: number;
  steward: boolean;
  onSave: (p: Partial<AnalysisBody>, m: string) => Promise<boolean>;
}) {
  const lib = useRuleLibrary(project);
  const saved = a.definition.rules?.refs ?? [];
  const [refs, setRefs] = useState(saved);
  useEffect(() => setRefs(a.definition.rules?.refs ?? []), [a]);
  const dirty = JSON.stringify(refs) !== JSON.stringify(saved);
  return (
    <>
      {dirty && steward && (
        <div className="savebar">
          <span className="small">Unsaved changes. Saving makes a new version; past runs keep showing what they ran.</span>
          <span className="grow" />
          <button className="btn" onClick={() => setRefs(saved)}>
            Discard
          </button>
          <button className="btn primary" disabled={refs.length === 0} onClick={() => onSave({ rules: { refs } }, "Rules saved.")}>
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
          <label>Row filter</label>
          <span className="mono">{a.definition.rowFilter || <span className="faint">none: every row (Options)</span>}</span>
        </div>
      </section>
      <RuleChooser project={project} lib={lib} refs={refs} onChange={setRefs} disabled={!steward} />
    </>
  );
}

// ------------------------------------------------------------------------------------------------------ Results

export function RulesResults({ detail, project, onDrill }: { detail: RunDetail; project: number; onDrill?: OnDrill }) {
  const lib = useRuleLibrary(project);
  const rules = byRef(lib);
  const refs = detail.definition.rules?.refs ?? [];
  const f = new Map<string, Result>(detail.results.map((r) => [`${r.column}\u0000${r.indicator}`, r]));
  const v = (col: string, ind: string) => {
    const r = f.get(`${col}\u0000${ind}`);
    return r?.ok && r.value != null ? Number(r.value) : undefined;
  };
  const run = detail.run;
  const rows = v("", "rowCount") ?? run.rowCount;
  const allMet = v("", "rules:allMet");
  const failAny = rows !== undefined && allMet !== undefined ? rows - allMet : undefined;
  const name = (ref: string) => rules.get(ref)?.name ?? ref;
  const failedRules = refs.filter((r) => (v(r, "rule:failed") ?? 0) > 0).length;
  // the worst first: most failed rows, then the higher criticality
  const order = [...refs].sort((x, y) => (v(y, "rule:failed") ?? -1) - (v(x, "rule:failed") ?? -1) || (rules.get(y)?.criticality ?? 0) - (rules.get(x)?.criticality ?? 0));
  return (
    <>
      <div className="tiles">
        <div className="card pad tile">
          <div className="k">Score</div>
          <div className={`v ${scoreClass(detail.scores[""])}`}>{detail.scores[""] !== undefined ? `${num(detail.scores[""], 2)} %` : "—"}</div>
          <div className="note">rows that meet all {refs.length} rules</div>
        </div>
        <div className="card pad tile">
          <div className="k">Rows</div>
          <div className="v">{num(rows)}</div>
          <div className="note">{run.rowFilter ? `WHERE ${run.rowFilter}` : "no row filter"}</div>
        </div>
        <div className="card pad tile">
          <div className="k">Rows failing a rule</div>
          <div className="v">{num(failAny)}</div>
          <div className="note">
            {onDrill && failAny ? (
              <button className="link" onClick={() => onDrill({ column: "", kind: "failed" }, "Rows failing any rule", failAny)}>
                Show rows
              </button>
            ) : (
              "one or more rules"
            )}
          </div>
        </div>
        <div className="card pad tile">
          <div className="k">Rules failed</div>
          <div className="v">
            {num(failedRules)} <span className="muted small">of {refs.length}</span>
          </div>
          <div className="note">by at least one row</div>
        </div>
      </div>
      {run.status === "FAILED" && run.message && <div className="error">{run.message}</div>}
      {run.status === "STOPPED" && <div className="warnbox">{run.message ?? "Stopped."} The figures found until then are shown.</div>}
      <section className="card" aria-label="Rules">
        <table className="list">
          <thead>
            <tr>
              <th>Rule</th>
              <th>Criticality</th>
              <th>Checks</th>
              <th className="num">rows</th>
              <th className="num">meet it</th>
              <th className="num">fail it</th>
              <th>score</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {order.map((ref) => {
              const r = rules.get(ref);
              const failed = v(ref, "rule:failed");
              const err = ["rule:rows", "rule:met", "rule:failed"].map((i) => f.get(`${ref}\u0000${i}`)).find((x) => x && !x.ok);
              const sql = f.get(`${ref}\u0000rule:met`)?.sql ?? f.get(`${ref}\u0000rule:rows`)?.sql;
              return (
                <tr key={ref}>
                  <td>
                    <a href={href({ page: "rules", project, rule: ref })}>{name(ref)}</a>
                    <div className="faint small">{r ? (r.installation ? "installation rule" : "project rule") : "no longer in the libraries"}</div>
                  </td>
                  <td className="small">{r ? CRITICALITY[r.criticality] : "—"}</td>
                  <td className="mono small wrap" title={sql}>
                    {r ? ruleLine(r) : "—"}
                    {err && <div className="bad small">{err.error}</div>}
                  </td>
                  <td className="num">{num(v(ref, "rule:rows"))}</td>
                  <td className="num">{num(v(ref, "rule:met"))}</td>
                  <td className={`num${failed ? " worse" : ""}`}>{num(failed)}</td>
                  <td>
                    <ScoreBar score={detail.scores[ref]} />
                  </td>
                  <td className="num">
                    {onDrill && failed ? (
                      <button className="link" onClick={() => onDrill({ column: ref, kind: "failed" }, `Rows failing ${name(ref)}`, failed)}>
                        Show failing rows
                      </button>
                    ) : null}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </section>
      <details className="small">
        <summary className="muted">SQL</summary>
        {[...refs.map((r) => f.get(`${r}\u0000rule:met`)?.sql), f.get(`\u0000rules:allMet`)?.sql].filter(Boolean).map((s, i) => (
          <pre key={i} className="mono sql">
            {s}
          </pre>
        ))}
      </details>
      <div className="note">
        A row fails a rule when its condition is false or unknown (a null in it).{onDrill ? " Show rows fetches the first 100, live from the source." : ""}
      </div>
    </>
  );
}
