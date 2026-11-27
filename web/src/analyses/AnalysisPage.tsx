import { useCallback, useEffect, useMemo, useState } from "react";
import {
  api,
  duration,
  fullDate,
  num,
  pct,
  shortDate,
  type AnalysisBody,
  type AnalysisView,
  type Column,
  type ColumnDef,
  type DrillRequest,
  type IndicatorCatalog,
  type MyProject,
  type PatternLibrary,
  type PatternView,
  type RunDetail,
  type RunView,
} from "../api";
import { DrillDialog } from "./DrillDialog";
import { Confirm, Dialog } from "../Dialog";
import { go, href, type AnalysisTab } from "../route";
import { IndicatorGrid, patternIndex, queryCount } from "./IndicatorGrid";
import { ColumnPicker, FolderInput, toDef } from "./NewAnalysisDialog";
import { label as indicatorLabel, Progress, ResultsView, RunBadge, STATUS_LABEL } from "./Results";
import { DependencyResults, kindIcon, kindLabel, RedundancyResults, RELATION_LABELS, RelationSetupTab } from "./Relations";
import { MATCH_LABELS, MatchingTab, MatchKeysTab, MatchResults, useTableColumns } from "./Match";
import { CORRELATION_LABELS, CorrelationResults, CorrelationSetupTab } from "./Correlation";
import { RULES_LABELS, RulesResults, RulesSetupTab, useRuleLibrary } from "./RulesAnalysis";

export function changed() {
  window.dispatchEvent(new Event("dq-analyses-changed"));
}

function body(a: AnalysisView, patch: Partial<AnalysisBody> = {}): AnalysisBody {
  return {
    name: a.name,
    folder: a.folder,
    kind: a.kind,
    redundancy: a.definition.redundancy ?? undefined,
    dependency: a.definition.dependency ?? undefined,
    match: a.definition.match ?? undefined,
    correlation: a.definition.correlation ?? undefined,
    rules: a.definition.rules ?? undefined,
    connectionId: a.connectionId,
    containerKind: a.containerKind,
    container: a.container,
    table: a.table,
    columns: a.definition.columns,
    rowFilter: a.definition.rowFilter,
    frequencyValues: a.definition.frequencyValues,
    ...patch,
  };
}

const TABS: [AnalysisTab, string][] = [
  ["results", "Results"],
  ["matching", "Matching"],
  ["source", "Source and columns"],
  ["indicators", "Indicators"],
  ["options", "Options"],
  ["history", "History"],
];

/** The tabs of a kind: redundancy and dependency have no indicators; their source tab says what they compare. */
function tabs(kind: AnalysisView["kind"]): [AnalysisTab, string][] {
  if (kind === "redundancy") return TABS.filter(([t]) => t !== "indicators").map(([t, l]) => [t, t === "source" ? "Tables and keys" : l]);
  if (kind === "dependency") return TABS.filter(([t]) => t !== "indicators").map(([t, l]) => [t, t === "source" ? "Table and dependencies" : l]);
  if (kind === "correlation")
    return [
      ["results", "Results"],
      ["source", "Table and correlations"],
      ["options", "Options"],
      ["history", "History"],
    ];
  if (kind === "rules")
    return [
      ["results", "Results"],
      ["source", "Table and rules"],
      ["options", "Options"],
      ["history", "History"],
    ];
  if (kind === "match")
    return [
      ["results", "Results"],
      ["matching", "Matching"],
      ["source", "Table and keys"],
      ["options", "Options"],
      ["history", "History"],
    ];
  return TABS.filter(([t]) => t !== "matching");
}

/** An analysis: its results (the last run, or the one picked), its source, indicators, options and history; Run. */
export function AnalysisPage({
  project,
  analysisId,
  tab,
  runId,
  folders,
}: {
  project: MyProject;
  analysisId: number;
  tab: AnalysisTab;
  runId?: number;
  folders: string[];
}) {
  const steward = project.role !== "VIEWER";
  const [a, setA] = useState<AnalysisView | null>(null);
  const [runs, setRuns] = useState<RunView[] | null>(null);
  const [detail, setDetail] = useState<RunDetail | null>(null);
  const [catalog, setCatalog] = useState<IndicatorCatalog | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [library, setLibrary] = useState<PatternLibrary | null>(null);
  const [drill, setDrill] = useState<{ req: DrillRequest; title: string; count?: number } | null>(null);
  useEffect(() => {
    api.patterns(project.id).then(setLibrary).catch(() => setLibrary({ system: [], project: [] }));
  }, [project.id]);
  const patterns = useMemo(() => patternIndex(library), [library]);
  const tableCols = useTableColumns(project.id, a);

  const load = useCallback(async () => {
    try {
      const [x, r] = await Promise.all([api.analysis(project.id, analysisId), api.runs(project.id, analysisId)]);
      setA(x);
      setRuns(r);
      setError(null);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  }, [project.id, analysisId]);

  useEffect(() => {
    setA(null);
    setRuns(null);
    setDetail(null);
    load();
  }, [load]);
  useEffect(() => {
    if (a?.flavour) api.indicators(a.flavour).then(setCatalog).catch(() => undefined);
  }, [a?.flavour]);

  // the run shown: the one in the address, else the newest
  const shownRun = runId ?? runs?.[0]?.id;
  const loadRun = useCallback(async () => {
    if (!shownRun) {
      setDetail(null);
      return;
    }
    try {
      setDetail(await api.run(project.id, shownRun));
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  }, [project.id, shownRun]);
  useEffect(() => {
    loadRun();
  }, [loadRun]);

  // while a run goes on: refresh every second
  const active = detail && (detail.run.status === "QUEUED" || detail.run.status === "RUNNING");
  useEffect(() => {
    if (!active) return;
    const t = window.setInterval(async () => {
      const d = await api.run(project.id, detail.run.id).catch(() => null);
      if (!d) return;
      setDetail(d);
      if (d.run.status !== "QUEUED" && d.run.status !== "RUNNING") {
        load();
        changed();
      }
    }, 1000);
    return () => window.clearInterval(t);
  }, [active, project.id, detail?.run.id, load]);

  const labels = useMemo(() => {
    const m: Record<string, string> = { rowCount: "Row count", ...RELATION_LABELS, ...MATCH_LABELS, ...CORRELATION_LABELS, ...RULES_LABELS };
    catalog?.groups.forEach((g) => g.indicators.forEach((i) => (m[i.id] = i.label)));
    return m;
  }, [catalog]);

  const run = async () => {
    if (!a) return;
    setError(null);
    try {
      const r = await api.runAnalysis(project.id, a.id);
      await load();
      changed();
      go({ page: "analysis", project: project.id, analysis: a.id, tab: "results", run: r.id });
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  };

  const stop = async () => {
    if (!detail) return;
    await api.stopRun(project.id, detail.run.id).catch((e) => setError(e.message));
    loadRun();
  };

  const save = async (patch: Partial<AnalysisBody>, message: string) => {
    if (!a) return false;
    try {
      const x = await api.updateAnalysis(project.id, a.id, body(a, patch));
      setA(x);
      setNotice(`${message} Version ${x.version}.`);
      setError(null);
      changed();
      return true;
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
      return false;
    }
  };

  if (error && !a) return <div className="page"><div className="error">{error}</div></div>;
  if (!a) return null;
  const running = a.activeRun ?? (active ? detail?.run : undefined);
  const kind = a.kind ?? "column";
  const relation = kind === "redundancy" || kind === "dependency";
  const red = a.definition.redundancy;
  const size =
    kind === "redundancy" && red
      ? `${red.columnsA.length} key column${red.columnsA.length === 1 ? "" : "s"} · in ${red.container ? red.container + "." : ""}${red.table}`
      : kind === "dependency"
        ? `${a.definition.dependency?.pairs.length ?? 0} dependenc${a.definition.dependency?.pairs.length === 1 ? "y" : "ies"}`
        : kind === "rules"
          ? `${a.definition.rules?.refs.length ?? 0} rule${a.definition.rules?.refs.length === 1 ? "" : "s"}`
        : kind === "correlation"
          ? `${a.definition.correlation?.items.length ?? 0} correlation${a.definition.correlation?.items.length === 1 ? "" : "s"}`
          : kind === "match" && a.definition.match
          ? `${a.definition.match.rules.length} rule${a.definition.match.rules.length === 1 ? "" : "s"} · blocking on ${a.definition.match.blocking.map((b) => b.column).join(" + ")}`
          : `${a.definition.columns.length} columns`;
  const match = kind === "match";
  const correlation = kind === "correlation";
  const rulesKind = kind === "rules";
  const tab2 = (relation || match || correlation || rulesKind) && tab === "indicators" ? "results" : !match && tab === "matching" ? "results" : tab;

  return (
    <div className="page">
      <div className="page-head">
        <div>
          <div className="muted small">
            <a href={href({ page: "home", project: project.id })}>Analyses</a>
            {a.folder && ` › ${a.folder.split("/").join(" › ")}`} ›
          </div>
          <h1 style={{ display: "flex", gap: 10, alignItems: "center" }}>
            {(relation || match || correlation || rulesKind) && <span className="kind-icon" aria-hidden="true">{kindIcon(kind)}</span>}
            {a.name}
            {(relation || match || correlation || rulesKind) && <span className="pill">{kindLabel(kind)}</span>}
          </h1>
          <div className="muted small" style={{ display: "flex", gap: 6, alignItems: "center", flexWrap: "wrap" }}>
            <span className="mono">{a.connectionName}</span> {a.connectionLabel && <span className="pill">{a.connectionLabel}</span>} ·
            <span className="mono">
              {a.container ? `${a.container}.` : ""}
              {a.table}
            </span>
            · {size} · version {a.version}, changed by {a.updatedBy} <span title={fullDate(a.updatedAt)}>{shortDate(a.updatedAt)}</span>
          </div>
        </div>
        <div className="actions">
          {runs && runs.length > 0 && (
            <label className="small muted" style={{ display: "flex", gap: 6, alignItems: "center" }}>
              Run
              <select
                value={shownRun ?? ""}
                onChange={(e) => go({ page: "analysis", project: project.id, analysis: a.id, tab: "results", run: Number(e.target.value) })}
              >
                {runs.map((r) => (
                  <option key={r.id} value={r.id}>
                    {shortDate(r.startedAt ?? r.queuedAt)} · {STATUS_LABEL[r.status]}
                    {r.millis !== undefined && r.status !== "QUEUED" ? ` · ${duration(r.millis)}` : ""}
                  </option>
                ))}
              </select>
            </label>
          )}
          {steward && (
            <button className="btn primary" onClick={run} disabled={!!running} title={running ? "One run at a time" : undefined}>
              ▶ {running ? "Running…" : "Run"}
            </button>
          )}
        </div>
      </div>
      <nav className="tabs" aria-label="Analysis">
        {tabs(kind).map(([t, label]) => (
          <a key={t} href={href({ page: "analysis", project: project.id, analysis: a.id, tab: t })} className={t === tab2 ? "on" : ""} aria-current={t === tab2 ? "page" : undefined}>
            {t === "history" && runs ? `${label} · ${runs.length} run${runs.length === 1 ? "" : "s"}` : label}
          </a>
        ))}
      </nav>
      {error && <div className="error">{error}</div>}
      {notice && tab2 !== "results" && tab2 !== "history" && <div className="okbox">✓ {notice}</div>}

      {tab2 === "results" && (
        <>
          {detail && active && <Progress run={detail.run} canStop={steward} onStop={stop} />}
          {detail && rulesKind ? (
            <RulesResults detail={detail} project={project.id} onDrill={steward && !active ? (req, title, count) => setDrill({ req, title, count }) : undefined} />
          ) : detail && correlation ? (
            <CorrelationResults detail={detail} a={a} onDrill={steward && !active ? (req, title, count) => setDrill({ req, title, count }) : undefined} />
          ) : detail && match ? (
            <MatchResults detail={detail} a={a} project={project.id} steward={steward} active={!!active} />
          ) : detail && kind === "redundancy" ? (
            <RedundancyResults detail={detail} a={a} onDrill={steward && !active ? (req, title, count) => setDrill({ req, title, count }) : undefined} />
          ) : detail && kind === "dependency" ? (
            <DependencyResults detail={detail} a={a} onDrill={steward && !active ? (req, title, count) => setDrill({ req, title, count }) : undefined} />
          ) : detail ? (
            <ResultsView
              detail={detail}
              labels={labels}
              patterns={patterns}
              table={`${a.container ? a.container + "." : ""}${a.table}`}
              onDrill={steward && !active ? (req, title, count) => setDrill({ req, title, count }) : undefined}
            />
          ) : (
            runs && (
              <div className="card empty">
                <h2>Not run yet</h2>
                <p>
                  {steward
                    ? rulesKind
                      ? `Run sends one query per rule to ${a.connectionName}, and one for the rows that meet them all.`
                      : correlation
                      ? `Run sends one GROUP BY per correlation to ${a.connectionName}; the groups fill in as they come.`
                      : match
                      ? `Run reads the table's key, blocking and compared columns (at most 200,000 rows) and matches them in Data Quality. Set and try the rules in Matching first.`
                      : relation
                      ? `Run sends its queries to ${a.connectionName}${red && red.connectionId !== a.connectionId ? " and table B's connection" : ""}; the figures fill in as they come.`
                      : `Run sends about ${queryCount(a.definition.columns, catalog)} queries to ${a.connectionName}; the figures fill in as they come.`
                    : "A Data Steward runs it; its results show here."}
                </p>
                {steward && (
                  <button className="btn primary" onClick={run}>
                    ▶ Run
                  </button>
                )}
              </div>
            )
          )}
        </>
      )}
      {tab2 === "matching" && match && <MatchingTab a={a} project={project.id} steward={steward} cols={tableCols} onSave={save} />}
      {tab2 === "source" && rulesKind && <RulesSetupTab a={a} project={project.id} steward={steward} onSave={save} />}
      {tab2 === "source" && correlation && <CorrelationSetupTab a={a} steward={steward} cols={tableCols} onSave={save} />}
      {tab2 === "source" && match && <MatchKeysTab a={a} steward={steward} cols={tableCols} onSave={save} />}
      {tab2 === "source" && relation && <RelationSetupTab a={a} project={project.id} steward={steward} onSave={save} />}
      {tab2 === "source" && !relation && !match && !correlation && !rulesKind && <SourceTab a={a} project={project} steward={steward} catalog={catalog} onSave={save} />}
      {tab2 === "indicators" && catalog && <IndicatorsTab a={a} catalog={catalog} steward={steward} onSave={save} library={library} />}
      {tab2 === "options" && <OptionsTab a={a} project={project} steward={steward} folders={folders} onSave={save} onChanged={setA} />}
      {tab2 === "history" && runs && <HistoryTab project={project} a={a} runs={runs} labels={labels} patterns={patterns} />}
      {drill && detail && (
        <DrillDialog
          project={project.id}
          runId={detail.run.id}
          request={drill.req}
          title={drill.title}
          count={drill.count}
          source={
            kind === "redundancy" && red && drill.req.column === "ba"
              ? `table B · ${red.container ? red.container + "." : ""}${red.table}`
              : `${a.connectionName} · ${a.container ? a.container + "." : ""}${a.table}`
          }
          onClose={() => setDrill(null)}
        />
      )}
    </div>
  );
}

function SaveBar({ dirty, onSave, onDiscard, note }: { dirty: boolean; onSave: () => void; onDiscard: () => void; note?: string }) {
  if (!dirty) return null;
  return (
    <div className="savebar">
      <span className="small">{note ?? "Unsaved changes."} Saving makes a new version; past runs keep showing what they ran.</span>
      <span className="grow" />
      <button className="btn" onClick={onDiscard}>
        Discard
      </button>
      <button className="btn primary" onClick={onSave}>
        Save
      </button>
    </div>
  );
}

function SourceTab({ a, project, steward, catalog, onSave }: {
  a: AnalysisView;
  project: MyProject;
  steward: boolean;
  catalog: IndicatorCatalog | null;
  onSave: (p: Partial<AnalysisBody>, m: string) => Promise<boolean>;
}) {
  const [picking, setPicking] = useState(false);
  const [tableColumns, setTableColumns] = useState<Column[] | null>(null);
  const [chosen, setChosen] = useState<Set<string>>(new Set());
  const [error, setError] = useState<string | null>(null);

  const open = async () => {
    setError(null);
    try {
      const cols = await api.columns(project.id, a.connectionId, a.containerKind, a.container ?? "", a.table);
      setTableColumns(cols);
      setChosen(new Set(a.definition.columns.map((c) => c.name)));
      setPicking(true);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  };

  const apply = async () => {
    if (!tableColumns || !catalog) return;
    const kept = new Map(a.definition.columns.map((c) => [c.name, c]));
    const columns = tableColumns.filter((c) => chosen.has(c.name)).map((c) => kept.get(c.name) ?? toDef(c, catalog));
    if (await onSave({ columns }, "Columns saved.")) setPicking(false);
  };

  return (
    <>
      {error && <div className="error">{error}</div>}
      <section className="card pad">
        <div className="form" style={{ gridTemplateColumns: "150px minmax(0, 1fr)" }}>
          <label>Connection</label>
          <span>
            <span className="mono">{a.connectionName}</span> {a.connectionLabel && <span className="pill">{a.connectionLabel}</span>}{" "}
            <span className="muted small">{a.flavourLabel}</span>
          </span>
          <label>{a.containerKind === "catalog" ? "Database" : "Schema"}</label>
          <span className="mono">{a.container ?? "—"}</span>
          <label>Table</label>
          <span className="mono">{a.table}</span>
        </div>
      </section>
      <section className="card">
        <div className="page-head" style={{ padding: "12px 14px" }}>
          <h2>Columns · {a.definition.columns.length}</h2>
          {steward && (
            <div className="actions">
              <button className="btn small" onClick={open}>
                Change columns…
              </button>
            </div>
          )}
        </div>
        <table className="list">
          <thead>
            <tr>
              <th>Column</th>
              <th>Type</th>
              <th>Holds</th>
              <th>Nulls</th>
              <th className="num">Indicators</th>
              <th>Default value</th>
              <th>Counts only</th>
            </tr>
          </thead>
          <tbody>
            {a.definition.columns.map((c: ColumnDef) => (
              <tr key={c.name}>
                <td className="mono">
                  <b>{c.name}</b>
                </td>
                <td className="mono small">{c.type}</td>
                <td className="small">{c.kind.toLowerCase()}</td>
                <td className="small">{c.nullable === false ? "not null" : "nullable"}</td>
                <td className="num">{c.indicators.length}</td>
                <td className="mono small">{c.defaultValue ?? <span className="faint">—</span>}</td>
                <td>{c.countsOnly ? "yes" : <span className="faint">no</span>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>
      {picking && tableColumns && (
        <Dialog
          title="Columns to profile"
          sub={`${a.container ? a.container + "." : ""}${a.table}`}
          width={760}
          onClose={() => setPicking(false)}
          foot={
            <>
              <span className="muted small">New columns get the defaults for their type; the others keep their indicators.</span>
              <span className="grow" />
              <button className="btn" onClick={() => setPicking(false)}>
                Cancel
              </button>
              <button className="btn primary" disabled={chosen.size === 0} onClick={apply}>
                Save
              </button>
            </>
          }
        >
          <ColumnPicker columns={tableColumns} chosen={chosen} onChange={setChosen} />
        </Dialog>
      )}
    </>
  );
}

function IndicatorsTab({ a, catalog, steward, onSave, library }: {
  a: AnalysisView;
  catalog: IndicatorCatalog;
  steward: boolean;
  onSave: (p: Partial<AnalysisBody>, m: string) => Promise<boolean>;
  library: PatternLibrary | null;
}) {
  const [cols, setCols] = useState<ColumnDef[]>(a.definition.columns);
  useEffect(() => setCols(a.definition.columns), [a]);
  const dirty = JSON.stringify(cols) !== JSON.stringify(a.definition.columns);
  return (
    <>
      <SaveBar dirty={dirty} onSave={() => onSave({ columns: cols }, "Indicators saved.")} onDiscard={() => setCols(a.definition.columns)} />
      <section className="card pad">
        <IndicatorGrid columns={cols} catalog={catalog} onChange={setCols} readOnly={!steward} library={library} />
        <div className="note" style={{ marginTop: 8 }}>
          About {queryCount(cols, catalog)} queries per run. Greyed: the connection's SQL flavour ({a.flavourLabel}) can't run it, the reason on hover.
        </div>
      </section>
    </>
  );
}

function OptionsTab({ a, project, steward, folders, onSave, onChanged }: {
  a: AnalysisView;
  project: MyProject;
  steward: boolean;
  folders: string[];
  onSave: (p: Partial<AnalysisBody>, m: string) => Promise<boolean>;
  onChanged: (a: AnalysisView) => void;
}) {
  const [name, setName] = useState(a.name);
  const [folder, setFolder] = useState(a.folder);
  const [filter, setFilter] = useState(a.definition.rowFilter ?? "");
  const [values, setValues] = useState(String(a.definition.frequencyValues));
  const [sample, setSample] = useState(String(a.definition.match?.sampleEvery ?? ""));
  const [deleting, setDeleting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    setName(a.name);
    setFolder(a.folder);
    setFilter(a.definition.rowFilter ?? "");
    setValues(String(a.definition.frequencyValues));
    setSample(String(a.definition.match?.sampleEvery ?? ""));
  }, [a]);

  const moved = name !== a.name || folder !== a.folder;
  const content =
    filter !== (a.definition.rowFilter ?? "") || values !== String(a.definition.frequencyValues) || sample !== String(a.definition.match?.sampleEvery ?? "");

  const saveAll = async () => {
    setError(null);
    if (content) {
      await onSave(
        {
          name,
          folder,
          rowFilter: filter || null,
          frequencyValues: Number(values),
          ...(a.definition.match ? { match: { ...a.definition.match, sampleEvery: Number(sample) > 1 ? Number(sample) : null } } : {}),
        },
        "Options saved.",
      );
    } else if (moved) {
      try {
        onChanged(await api.moveAnalysis(project.id, a.id, { name, folder }));
        changed();
      } catch (e) {
        setError(e instanceof Error ? e.message : String(e));
      }
    }
  };

  const duplicate = async () => {
    try {
      const copy = await api.duplicateAnalysis(project.id, a.id);
      changed();
      go({ page: "analysis", project: project.id, analysis: copy.id, tab: "options" });
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  };

  return (
    <>
      <SaveBar
        dirty={moved || content}
        note={content ? "Unsaved changes." : "Name or folder changed (no new version)."}
        onSave={saveAll}
        onDiscard={() => {
          setName(a.name);
          setFolder(a.folder);
          setFilter(a.definition.rowFilter ?? "");
          setValues(String(a.definition.frequencyValues));
          setSample(String(a.definition.match?.sampleEvery ?? ""));
        }}
      />
      {error && <div className="error">{error}</div>}
      <section className="card pad">
        <div className="form">
          <label htmlFor="o-name">Name</label>
          <input id="o-name" value={name} disabled={!steward} onChange={(e) => setName(e.target.value)} />
          <label htmlFor="o-folder">Folder</label>
          <span className="row">
            <FolderInput id="o-folder" value={folder} folders={folders} onChange={setFolder} />
            <span className="note">names separated by /, for subfolders</span>
          </span>
          {a.kind !== "redundancy" && <>
          <label htmlFor="o-filter">Row filter</label>
          <span>
            <span className="row">
              <span className="mono muted">WHERE</span>
              <input id="o-filter" className="mono" style={{ flex: 1 }} value={filter} disabled={!steward} placeholder="all rows" onChange={(e) => setFilter(e.target.value)} />
            </span>
            <span className="note">One SQL condition in the database's own SQL, such as country = 'SE' AND created_at &gt;= '2026-01-01'.</span>
          </span>
          {a.kind === "match" ? (
            <>
              <label htmlFor="o-sample">Sample</label>
              <span className="row">
                every <input id="o-sample" type="number" min={2} max={1000} style={{ width: 90 }} value={sample} disabled={!steward} placeholder="all" onChange={(e) => setSample(e.target.value)} />
                th row
                <span className="note">for tables over the row limit of a match run (200,000); empty: every row.</span>
              </span>
            </>
          ) : a.kind === "rules" ? null : (
          <>
          <label htmlFor="o-values">{a.kind === "dependency" ? "Conflicts kept" : a.kind === "correlation" ? "Groups kept" : "Values kept"}</label>
          <span className="row">
            <input id="o-values" type="number" min={5} max={1000} style={{ width: 100 }} value={values} disabled={!steward} onChange={(e) => setValues(e.target.value)} />
            <span className="note">
              {a.kind === "dependency"
                ? "the largest conflicts kept per dependency, each with its dependent values."
                : a.kind === "correlation"
                ? "per correlation: the groups with the most rows. Counts only is set per correlation."
                : "per frequency table (top values and least frequent). Counts only is set per column, in Indicators."}
            </span>
          </span>
          </>
          )}
          </>}
        </div>
      </section>
      {steward && (
        <section className="card pad" style={{ display: "flex", gap: 8, alignItems: "center" }}>
          <span className="muted small">Created by {a.createdBy} {shortDate(a.createdAt)}.</span>
          <span style={{ flex: 1 }} />
          <button className="btn" onClick={duplicate}>
            Duplicate
          </button>
          <button className="btn danger" onClick={() => setDeleting(true)}>
            Delete…
          </button>
        </section>
      )}
      {deleting && (
        <Confirm
          title="Delete the analysis?"
          text={
            <>
              <b>{a.name}</b> and all its runs and results are deleted. This can't be undone.
            </>
          }
          action="Delete"
          danger
          onClose={() => setDeleting(false)}
          onConfirm={async () => {
            try {
              await api.deleteAnalysis(project.id, a.id);
              changed();
              go({ page: "home", project: project.id });
            } catch (e) {
              setError(e instanceof Error ? e.message : String(e));
            }
          }}
        />
      )}
    </>
  );
}

/** Which way a change goes for quality: fewer nulls is better, a higher score is better; others say nothing. */
function direction(indicator: string): 1 | -1 | 0 {
  if (["nullCount", "blankCount", "duplicateCount", "defaultValueCount", "fd:conflicts", "fd:conflictRows", "fd:skipped"].includes(indicator)) return -1;
  if (indicator.startsWith("nomatch:") || indicator.endsWith(":notFound") || indicator.endsWith(":nullKey")) return -1;
  if (indicator === "score" || indicator.startsWith("match:") || indicator.endsWith(":found") || indicator === "fd:strength") return 1;
  return 0;
}

interface Change {
  column: string;
  indicator: string;
  label: string;
  before?: string | null;
  after?: string | null;
}

/** The figures of two runs side by side: column, indicator, older, newer. Frequency tables are left out. */
export function compare(older: RunDetail, newer: RunDetail, labels: Record<string, string>, patterns: Map<string, PatternView>): Change[] {
  const out: Change[] = [];
  const key = (c: string, i: string) => `${c}\u0000${i}`;
  const kept = (i: string) => !i.endsWith("Table") && !i.startsWith("fd:split:") && i !== "fd:largest";
  const a = new Map(older.results.filter((r) => r.ok && kept(r.indicator)).map((r) => [key(r.column, r.indicator), r.value ?? null]));
  const b = new Map(newer.results.filter((r) => r.ok && kept(r.indicator)).map((r) => [key(r.column, r.indicator), r.value ?? null]));
  const keys = [...new Set([...a.keys(), ...b.keys()])];
  const order = new Map(newer.definition.columns.map((c, k) => [c.name, k]));
  keys.sort((x, y) => {
    const [cx] = x.split("\u0000");
    const [cy] = y.split("\u0000");
    return (cx === "" ? -1 : order.get(cx) ?? 999) - (cy === "" ? -1 : order.get(cy) ?? 999);
  });
  const fmt = (v?: number) => (v === undefined ? undefined : v.toFixed(1));
  out.push({ column: "", indicator: "score", label: "Score", before: fmt(older.scores[""]), after: fmt(newer.scores[""]) });
  for (const k of keys) {
    const [column, indicator] = k.split("\u0000");
    out.push({ column, indicator, label: indicatorLabel(indicator, labels, patterns), before: a.get(k), after: b.get(k) });
  }
  for (const c of newer.definition.columns) {
    if (older.scores[c.name] !== undefined || newer.scores[c.name] !== undefined)
      out.push({ column: c.name, indicator: "score", label: "Score", before: fmt(older.scores[c.name]), after: fmt(newer.scores[c.name]) });
  }
  return out;
}

function HistoryTab({ project, a, runs, labels, patterns }: {
  project: MyProject;
  a: AnalysisView;
  runs: RunView[];
  labels: Record<string, string>;
  patterns: Map<string, PatternView>;
}) {
  const [picked, setPicked] = useState<number[]>(() => runs.filter((r) => r.status !== "QUEUED" && r.status !== "RUNNING").slice(0, 2).map((r) => r.id));
  const [pair, setPair] = useState<[RunDetail, RunDetail] | null>(null);
  const [unchanged, setUnchanged] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [showAll, setShowAll] = useState(false);
  const ruleLib = useRuleLibrary(project.id);
  const colName = (c: string) =>
    a.kind === "rules" && c ? ([...(ruleLib?.installation ?? []), ...(ruleLib?.project ?? [])].find((r) => r.ref === c)?.name ?? c) : c || "(table)";

  useEffect(() => {
    setPair(null);
    if (picked.length !== 2) return;
    const [x, y] = [...picked].sort((p, q) => p - q);
    Promise.all([api.run(project.id, x), api.run(project.id, y)])
      .then(([o, n]) => setPair([o, n]))
      .catch((e) => setError(e instanceof Error ? e.message : String(e)));
  }, [project.id, picked]);

  const toggle = (id: number) => setPicked((p) => (p.includes(id) ? p.filter((x) => x !== id) : [...p, id].slice(-2)));

  if (!runs.length) return <div className="card empty">No runs yet.</div>;
  const list = showAll ? runs : runs.slice(0, 12);
  const changes = pair ? compare(pair[0], pair[1], labels, patterns) : [];
  const differ = (c: Change) => (c.before ?? "") !== (c.after ?? "");
  const rows = changes.filter((c) => unchanged || differ(c));
  const when = (r: RunView) => shortDate(r.startedAt ?? r.queuedAt);
  return (
    <div className="two history">
      <section className="card">
        <div style={{ padding: "12px 14px" }}>
          <h2>
            Runs <span className="muted small">newest first · pick two to compare</span>
          </h2>
        </div>
        <table className="list">
          <thead>
            <tr>
              <th />
              <th>Started</th>
              <th>Status</th>
              <th>By</th>
              <th className="num">Version</th>
              <th className="num">Score</th>
              <th className="num">Run time</th>
            </tr>
          </thead>
          <tbody>
            {list.map((r) => (
              <tr key={r.id} className={picked.includes(r.id) ? "sel" : ""}>
                <td>
                  <input type="checkbox" aria-label={`Compare the run of ${when(r)}`} checked={picked.includes(r.id)} onChange={() => toggle(r.id)} />
                </td>
                <td title={fullDate(r.startedAt ?? r.queuedAt)}>
                  <a href={href({ page: "analysis", project: project.id, analysis: a.id, tab: "results", run: r.id })}>{when(r)}</a>
                </td>
                <td>
                  <RunBadge run={r} />
                </td>
                <td>{r.startedBy}</td>
                <td className="num">v{r.version}</td>
                <td className="num">{pct(r.score)}</td>
                <td className="num">{duration(r.millis)}</td>
              </tr>
            ))}
          </tbody>
        </table>
        {runs.length > list.length && (
          <div className="note" style={{ padding: "8px 14px 12px" }}>
            {runs.length - list.length} older runs ·{" "}
            <button className="link small" onClick={() => setShowAll(true)}>
              Show all
            </button>
          </div>
        )}
      </section>
      <section className="card">
        <div style={{ padding: "12px 14px" }}>
          <h2>Compare two runs</h2>
          {pair ? (
            <div className="muted small">
              {when(pair[1].run)} against {when(pair[0].run)} ·{" "}
              {pair[0].run.version === pair[1].run.version ? "same analysis version" : `versions ${pair[0].run.version} and ${pair[1].run.version}: their columns or indicators differ`} ·{" "}
              {unchanged ? "all figures" : "only changed figures"}
            </div>
          ) : (
            <div className="muted small">{picked.length === 2 ? "Reading…" : "Pick two runs on the left."}</div>
          )}
        </div>
        {error && <div className="error">{error}</div>}
        {pair && (
          <>
            {rows.length === 0 ? (
              <div className="empty">No figure changed.</div>
            ) : (
              <table className="list">
                <thead>
                  <tr>
                    <th>Column</th>
                    <th>Indicator</th>
                    <th className="num">{when(pair[0].run)}</th>
                    <th className="num">{when(pair[1].run)}</th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map((c) => {
                    const d = direction(c.indicator);
                    const delta = Number(c.after) - Number(c.before);
                    const cls = !differ(c) || !d || !Number.isFinite(delta) ? "" : delta * d > 0 ? "better" : "worse";
                    return (
                      <tr key={`${c.column}.${c.indicator}`}>
                        <td className="mono">{colName(c.column)}</td>
                        <td>{c.label}</td>
                        <td className="num">{c.indicator === "score" ? pct(c.before ? Number(c.before) : undefined) : num(c.before)}</td>
                        <td className={`num ${cls}`}>{c.indicator === "score" ? pct(c.after ? Number(c.after) : undefined) : num(c.after)}</td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            )}
            <div className="note" style={{ padding: "8px 14px 12px", display: "flex", gap: 12 }}>
              <label className="check">
                <input type="checkbox" checked={unchanged} onChange={() => setUnchanged(!unchanged)} />
                Show unchanged figures
              </label>
              <span style={{ marginLeft: "auto" }}>Red: worse for quality · green: better</span>
            </div>
          </>
        )}
      </section>
    </div>
  );
}
