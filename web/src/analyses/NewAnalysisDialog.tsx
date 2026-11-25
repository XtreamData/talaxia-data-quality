import { useEffect, useMemo, useState } from "react";
import {
  api,
  type AnalysisView,
  type Column,
  type ColumnDef,
  type ConnectionView,
  type Containers,
  type ContainerKind,
  type IndicatorCatalog,
  type PatternLibrary,
  type Table,
} from "../api";
import { Dialog } from "../Dialog";
import { IndicatorGrid, defaultIndicators, queryCount } from "./IndicatorGrid";

export interface Source {
  connection: ConnectionView;
  containerKind: ContainerKind;
  container: string | null;
  table: string;
}

/** A table column as the analysis keeps it, with the defaults for its kind. */
export function toDef(c: Column, catalog: IndicatorCatalog): ColumnDef {
  return {
    name: c.name,
    type: c.type,
    size: c.size,
    scale: c.scale,
    nullable: c.nullable,
    kind: c.kind,
    defaultValue: c.defaultValue ?? null,
    countsOnly: false,
    indicators: defaultIndicators(catalog, c.kind, !!c.defaultValue),
    patterns: [],
  };
}

/** Step 1: connection, schema (or catalog) and table. */
export function SourcePicker({
  project,
  value,
  onChange,
}: {
  project: number;
  value: Partial<Source>;
  onChange: (s: Partial<Source>) => void;
}) {
  const [connections, setConnections] = useState<ConnectionView[] | null>(null);
  const [containers, setContainers] = useState<Containers | null>(null);
  const [tables, setTables] = useState<Table[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [filter, setFilter] = useState("");

  useEffect(() => {
    api.connections(project).then(setConnections).catch((e) => setError(e.message));
  }, [project]);
  const connection = value.connection;
  useEffect(() => {
    setContainers(null);
    setTables(null);
    setError(null);
    if (!connection) return;
    api
      .containers(project, connection.id)
      .then((c) => {
        setContainers(c);
        if (!value.container) {
          const current = c.current && c.names.includes(c.current) ? c.current : c.names.length === 1 ? c.names[0] : null;
          onChange({ ...value, containerKind: c.kind, container: current, table: undefined });
        }
      })
      .catch((e) => setError(e.message));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [project, connection?.id]);
  useEffect(() => {
    setTables(null);
    if (!connection || !containers || !value.container) return;
    api.tables(project, connection.id, containers.kind, value.container).then(setTables).catch((e) => setError(e.message));
  }, [project, connection, containers, value.container]);

  const shown = tables?.filter((t) => t.name.toLowerCase().includes(filter.toLowerCase())) ?? [];
  return (
    <div className="source">
      {error && <div className="error">{error}</div>}
      <div className="browse">
        <div>
          <div className="head">Connection</div>
          {connections && connections.length === 0 && <div className="empty small">No connection yet: add one in Connections.</div>}
          <ul>
            {connections?.map((c) => (
              <li key={c.id}>
                <button className={connection?.id === c.id ? "sel" : ""} onClick={() => onChange({ connection: c, container: null, table: undefined })}>
                  <span className="mono">{c.name}</span> {c.label && <span className="pill">{c.label}</span>}
                  <span className="faint small" style={{ marginLeft: "auto" }}>
                    {c.flavourLabel}
                  </span>
                </button>
              </li>
            ))}
          </ul>
        </div>
        <div>
          <div className="head">{containers?.kind === "catalog" ? "Database" : "Schema"}</div>
          {connection && !containers && !error && <div className="empty small">Reading…</div>}
          <ul>
            {containers?.names.map((n) => (
              <li key={n}>
                <button className={value.container === n ? "sel" : ""} onClick={() => onChange({ ...value, containerKind: containers.kind, container: n, table: undefined })}>
                  {n}
                </button>
              </li>
            ))}
          </ul>
        </div>
        <div>
          <div className="head" style={{ display: "flex", gap: 8, alignItems: "center" }}>
            Table
            {tables && tables.length > 12 && (
              <input placeholder="Filter" value={filter} onChange={(e) => setFilter(e.target.value)} style={{ padding: "2px 6px", fontSize: 12, marginLeft: "auto" }} />
            )}
          </div>
          {value.container && !tables && !error && <div className="empty small">Reading…</div>}
          {tables && tables.length === 0 && <div className="empty small">No tables here.</div>}
          <ul>
            {shown.map((t) => (
              <li key={t.name}>
                <button className={value.table === t.name ? "sel" : ""} onClick={() => onChange({ ...value, table: t.name })}>
                  <span className="mono">{t.name}</span>
                  {t.type === "VIEW" && <span className="pill">view</span>}
                </button>
              </li>
            ))}
          </ul>
        </div>
      </div>
    </div>
  );
}

/** Step 2: the table's columns to profile. */
export function ColumnPicker({ columns, chosen, onChange }: { columns: Column[]; chosen: Set<string>; onChange: (s: Set<string>) => void }) {
  const all = columns.length > 0 && chosen.size === columns.length;
  return (
    <div className="card" style={{ maxHeight: 420, overflow: "auto" }}>
      <table className="list">
        <thead>
          <tr>
            <th style={{ width: 36 }}>
              <input type="checkbox" aria-label="All columns" checked={all} onChange={() => onChange(all ? new Set() : new Set(columns.map((c) => c.name)))} />
            </th>
            <th>Column</th>
            <th>Type</th>
            <th>Holds</th>
            <th>Nulls</th>
            <th>Default</th>
          </tr>
        </thead>
        <tbody>
          {columns.map((c) => (
            <tr
              key={c.name}
              className="click"
              onClick={() => {
                const s = new Set(chosen);
                if (s.has(c.name)) s.delete(c.name);
                else s.add(c.name);
                onChange(s);
              }}
            >
              <td>
                <input type="checkbox" aria-label={c.name} checked={chosen.has(c.name)} readOnly />
              </td>
              <td className="mono">
                <b>{c.name}</b>
              </td>
              <td className="mono small">
                {c.type}
                {c.kind === "TEXT" || c.type.toUpperCase().includes("DEC") || c.type.toUpperCase().includes("NUMERIC") ? `(${c.size}${c.scale ? "," + c.scale : ""})` : ""}
              </td>
              <td className="small">{c.kind.toLowerCase()}</td>
              <td className="small">{c.nullable ? "nullable" : "not null"}</td>
              <td className="mono small">{c.defaultValue ?? <span className="faint">—</span>}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** New column analysis: source, columns, indicators; Create, or Create and run. */
export function NewAnalysisDialog({
  project,
  folders,
  folder,
  onClose,
  onCreated,
}: {
  project: number;
  folders: string[];
  folder?: string;
  onClose: () => void;
  onCreated: (a: AnalysisView, ran: boolean) => void;
}) {
  const [step, setStep] = useState(1);
  const [source, setSource] = useState<Partial<Source>>({});
  const [tableColumns, setTableColumns] = useState<Column[] | null>(null);
  const [chosen, setChosen] = useState<Set<string>>(new Set());
  const [catalog, setCatalog] = useState<IndicatorCatalog | null>(null);
  const [defs, setDefs] = useState<ColumnDef[]>([]);
  const [name, setName] = useState("");
  const [folderName, setFolderName] = useState(folder ?? "");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [library, setLibrary] = useState<PatternLibrary | null>(null);
  useEffect(() => {
    api.patterns(project).then(setLibrary).catch(() => undefined);
  }, [project]);

  const flavour = source.connection?.flavour;
  useEffect(() => {
    if (flavour) api.indicators(flavour).then(setCatalog).catch((e) => setError(e.message));
  }, [flavour]);

  const loadColumns = async () => {
    if (!source.connection || !source.table) return;
    setError(null);
    try {
      const cols = await api.columns(project, source.connection.id, source.containerKind ?? "schema", source.container ?? "", source.table);
      setTableColumns(cols);
      setChosen(new Set(cols.map((c) => c.name)));
      if (!name) setName(`${source.table.charAt(0).toUpperCase()}${source.table.slice(1)} profile`);
      setStep(2);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  };

  const toIndicators = () => {
    if (!tableColumns || !catalog) return;
    const kept = new Map(defs.map((d) => [d.name, d]));
    setDefs(tableColumns.filter((c) => chosen.has(c.name)).map((c) => kept.get(c.name) ?? toDef(c, catalog)));
    setStep(3);
  };

  const queries = useMemo(() => queryCount(defs, catalog), [defs, catalog]);

  const create = async (run: boolean) => {
    if (!source.connection || !source.table) return;
    setBusy(true);
    setError(null);
    try {
      const a = await api.createAnalysis(project, {
        name,
        folder: folderName,
        connectionId: source.connection.id,
        containerKind: source.containerKind ?? "none",
        container: source.container,
        table: source.table,
        columns: defs,
        frequencyValues: catalog?.frequencyValues,
      });
      if (run) await api.runAnalysis(project, a.id);
      onCreated(a, run);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
      setBusy(false);
    }
  };

  const steps = [
    { n: 1, title: "Source", sub: source.table ? `${source.connection?.name} · ${source.container ? source.container + "." : ""}${source.table}` : "Connection, schema and table" },
    { n: 2, title: "Columns", sub: tableColumns ? `${chosen.size} of ${tableColumns.length} columns` : "The columns to profile" },
    { n: 3, title: "Indicators", sub: "Defaults by type, change any box" },
  ];

  return (
    <Dialog
      title="New column analysis"
      sub={folderName ? `in Analyses / ${folderName}` : "in Analyses"}
      width={1160}
      onClose={onClose}
      foot={
        <>
          {step > 1 && (
            <button className="btn" onClick={() => setStep(step - 1)} disabled={busy}>
              Back
            </button>
          )}
          <span className="muted small">{step === 3 ? `About ${queries} queries · nothing runs until you press Run` : ""}</span>
          <span className="grow" />
          <button className="btn" onClick={onClose} disabled={busy}>
            Cancel
          </button>
          {step === 1 && (
            <button className="btn primary" disabled={!source.table} onClick={loadColumns}>
              Next
            </button>
          )}
          {step === 2 && (
            <button className="btn primary" disabled={chosen.size === 0 || !catalog} onClick={toIndicators}>
              Next
            </button>
          )}
          {step === 3 && (
            <>
              <button className="btn" disabled={busy || !name.trim()} onClick={() => create(false)}>
                Create
              </button>
              <button className="btn primary" disabled={busy || !name.trim()} onClick={() => create(true)}>
                Create and run
              </button>
            </>
          )}
        </>
      }
    >
      <ol className="steps">
        {steps.map((s) => (
          <li key={s.n} className={step === s.n ? "on" : step > s.n ? "done" : ""}>
            <span className="n">{step > s.n ? "✓" : s.n}</span>
            <div>
              <b>
                {s.n} {s.title}
              </b>
              <div className="muted small">{s.sub}</div>
            </div>
          </li>
        ))}
      </ol>
      {error && <div className="error">{error}</div>}
      {step === 1 && <SourcePicker project={project} value={source} onChange={setSource} />}
      {step === 2 && tableColumns && <ColumnPicker columns={tableColumns} chosen={chosen} onChange={setChosen} />}
      {step === 3 && catalog && (
        <>
          <div className="form" style={{ gridTemplateColumns: "60px minmax(0, 340px) 60px minmax(0, 260px)" }}>
            <label htmlFor="an-name">Name</label>
            <input id="an-name" value={name} onChange={(e) => setName(e.target.value)} />
            <label htmlFor="an-folder">Folder</label>
            <FolderInput id="an-folder" value={folderName} folders={folders} onChange={setFolderName} />
          </div>
          <IndicatorGrid columns={defs} catalog={catalog} onChange={setDefs} library={library} />
          <div className="note">— : not for this column's type. Patterns come from Libraries › Patterns (system patterns and the project's own).</div>
        </>
      )}
    </Dialog>
  );
}

/** A folder: one of the project's, or a new one (names separated by /). */
export function FolderInput({ id, value, folders, onChange }: { id?: string; value: string; folders: string[]; onChange: (v: string) => void }) {
  return (
    <>
      <input id={id} list={`${id}-list`} value={value} placeholder="Analyses (no folder)" onChange={(e) => onChange(e.target.value)} />
      <datalist id={`${id}-list`}>
        {folders.map((f) => (
          <option key={f} value={f} />
        ))}
      </datalist>
    </>
  );
}
