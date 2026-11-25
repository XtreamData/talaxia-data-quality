import { Fragment, useEffect, useMemo, useState } from "react";
import {
  api,
  num,
  pct,
  type AnalysisBody,
  type AnalysisView,
  type BlockSizes,
  type BlockingKey,
  type Column,
  type GroupPage,
  type GroupRows,
  type Match,
  type MatchFunction,
  type MatchFunctions,
  type Nulls,
  type Result,
  type Rule,
  type RuleColumn,
  type RunDetail,
  type TryPair,
  type TryResult,
} from "../api";
import { Dialog } from "../Dialog";
import { visible } from "./DrillDialog";
import { FolderInput, SourcePicker, type Source } from "./NewAnalysisDialog";
import { scoreClass } from "./Results";

// ----------------------------------------------------------------------------------------------------- functions

let functionsCache: Promise<MatchFunctions> | null = null;
/** The matching functions, by library (read once). */
export function useFunctions() {
  const [f, setF] = useState<MatchFunctions | null>(null);
  useEffect(() => {
    functionsCache ??= api.matchFunctions();
    functionsCache.then(setF).catch(() => (functionsCache = null));
  }, []);
  return f;
}

function FunctionSelect({ functions, value, use, onChange, label, disabled }: {
  functions: MatchFunctions | null;
  value: string;
  use: "rule" | "blocking";
  onChange: (v: string) => void;
  label: string;
  disabled?: boolean;
}) {
  const all = functions ? Object.values(functions.libraries).flat() : [];
  const current = all.find((f) => f.id === value);
  return (
    <select aria-label={label} value={value} disabled={disabled} onChange={(e) => onChange(e.target.value)} title={current ? `${current.description} (${current.library})` : undefined}>
      {!functions && <option value={value}>{value}</option>}
      {functions &&
        Object.entries(functions.libraries).map(([lib, fs]) => (
          <optgroup key={lib} label={lib}>
            {fs.filter((f) => f[use]).map((f) => (
              <option key={f.id} value={f.id}>
                {f.label}
              </option>
            ))}
          </optgroup>
        ))}
    </select>
  );
}

const fn = (functions: MatchFunctions | null, id: string): MatchFunction | undefined =>
  functions ? Object.values(functions.libraries).flat().find((f) => f.id === id) : undefined;

// ------------------------------------------------------------------------------------------------- defaults

/** A first matching: block on a name-like column by Double Metaphone, one rule with every compared column. */
export function defaultMatch(cols: Column[], compared: string[], keys: string[], date: string | null): Match {
  const text = cols.filter((c) => compared.includes(c.name) && c.kind === "TEXT");
  // a family name blocks best, then any name, then the first text column compared
  const name =
    text.find((c) => /last|surname|family/i.test(c.name)) ?? text.find((c) => /name/i.test(c.name)) ?? text[0] ?? cols.find((c) => compared.includes(c.name));
  return {
    keyColumns: keys,
    dateColumn: date,
    blocking: name ? [{ column: name.name, function: name.kind === "TEXT" ? "doubleMetaphone" : "exact" }] : [],
    rules: [
      {
        name: "Rule 1",
        threshold: 0.85,
        confident: 0.95,
        columns: compared.map((c) => {
          const col = cols.find((x) => x.name === c);
          return { column: c, function: col?.kind === "TEXT" ? (/mail/i.test(c) ? "levenshtein" : "jaroWinkler") : "exact", weight: 1, nulls: "NONE" as Nulls };
        }),
      },
    ],
  };
}

// --------------------------------------------------------------------------------------------- New analysis

export function NewMatchDialog({ project, folders, folder, onClose, onCreated, onBack }: {
  project: number;
  folders: string[];
  folder?: string;
  onClose: () => void;
  onCreated: (a: AnalysisView, ran: boolean) => void;
  onBack: () => void;
}) {
  const [step, setStep] = useState(1);
  const [source, setSource] = useState<Partial<Source>>({});
  const [cols, setCols] = useState<Column[] | null>(null);
  const [keys, setKeys] = useState<string[]>([]);
  const [compared, setCompared] = useState<string[]>([]);
  const [date, setDate] = useState<string>("");
  const [name, setName] = useState("");
  const [folderName, setFolderName] = useState(folder ?? "");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const next = async () => {
    if (!source.connection || !source.table) return;
    setError(null);
    try {
      const c = await api.columns(project, source.connection.id, source.containerKind ?? "schema", source.container ?? "", source.table);
      setCols(c);
      const pk = c.filter((x) => x.primaryKey).map((x) => x.name);
      setKeys(pk.length ? pk : c.slice(0, 1).map((x) => x.name));
      setCompared(c.filter((x) => !x.primaryKey && x.kind === "TEXT").slice(0, 6).map((x) => x.name));
      setDate(c.find((x) => x.kind === "DATE" && /updat|modif|changed|created/i.test(x.name))?.name ?? "");
      if (!name) setName(`${source.table} duplicates`);
      setStep(2);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  };

  const create = async () => {
    if (!source.connection || !source.table || !cols) return;
    setBusy(true);
    setError(null);
    try {
      const a = await api.createAnalysis(project, {
        name,
        folder: folderName,
        kind: "match",
        connectionId: source.connection.id,
        containerKind: source.containerKind ?? "none",
        container: source.container,
        table: source.table,
        columns: [],
        match: defaultMatch(cols, compared, keys, date || null),
      });
      onCreated(a, false);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
      setBusy(false);
    }
  };

  const toggle = (list: string[], set: (l: string[]) => void, c: string) => set(list.includes(c) ? list.filter((x) => x !== c) : [...list, c]);
  return (
    <Dialog
      title="New match analysis"
      sub={folderName ? `in Analyses / ${folderName}` : "in Analyses"}
      width={1160}
      onClose={onClose}
      foot={
        <>
          <button className="btn" onClick={() => (step === 1 ? onBack() : setStep(1))} disabled={busy}>
            Back
          </button>
          <span className="muted small">{step === 2 ? "Then set the blocking key and rules in the Matching tab, and try them" : ""}</span>
          <span className="grow" />
          <button className="btn" onClick={onClose} disabled={busy}>
            Cancel
          </button>
          {step === 1 ? (
            <button className="btn primary" disabled={!source.table} onClick={next}>
              Next
            </button>
          ) : (
            <button className="btn primary" disabled={busy || !name.trim() || compared.length === 0} onClick={create}>
              Create
            </button>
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
            <b>2 Keys and columns</b>
            <div className="muted small">{step === 2 ? `${keys.length} key, ${compared.length} compared` : "Key columns, columns to compare"}</div>
          </div>
        </li>
      </ol>
      {error && <div className="error">{error}</div>}
      {step === 1 && <SourcePicker project={project} value={source} onChange={setSource} />}
      {step === 2 && cols && (
        <>
          <div className="form" style={{ gridTemplateColumns: "60px minmax(0, 340px) 60px minmax(0, 260px)", marginBottom: 12 }}>
            <label htmlFor="m-name">Name</label>
            <input id="m-name" value={name} onChange={(e) => setName(e.target.value)} />
            <label htmlFor="m-folder">Folder</label>
            <FolderInput id="m-folder" value={folderName} folders={folders} onChange={setFolderName} />
          </div>
          <div className="card" style={{ maxHeight: 420, overflow: "auto" }}>
            <table className="list">
              <thead>
                <tr>
                  <th>Column</th>
                  <th>Type</th>
                  <th title="Fetches a group's rows again">Key</th>
                  <th>Compare</th>
                  <th title="The most recent row is the suggested master">Date of change</th>
                </tr>
              </thead>
              <tbody>
                {cols.map((c) => (
                  <tr key={c.name}>
                    <td className="mono">
                      <b>{c.name}</b> {c.primaryKey && <span className="pill">primary key</span>}
                    </td>
                    <td className="mono small">{c.type}</td>
                    <td>
                      <input type="checkbox" aria-label={`${c.name} is a key column`} checked={keys.includes(c.name)} onChange={() => toggle(keys, setKeys, c.name)} />
                    </td>
                    <td>
                      <input type="checkbox" aria-label={`Compare ${c.name}`} checked={compared.includes(c.name)} onChange={() => toggle(compared, setCompared, c.name)} />
                    </td>
                    <td>
                      {c.kind === "DATE" && (
                        <input type="radio" name="m-date" aria-label={`${c.name} is the date of change`} checked={date === c.name} onChange={() => setDate(c.name)} />
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <div className="note" style={{ marginTop: 8 }}>
            The key fetches a group's rows again, live (Data Quality keeps only the key values). Without a key a table can be matched, but its groups can't be opened.
            {date && (
              <>
                {" "}
                <button className="link" onClick={() => setDate("")}>
                  No date of change
                </button>
              </>
            )}
          </div>
        </>
      )}
    </Dialog>
  );
}

// ------------------------------------------------------------------------------------------------- Matching tab

/** Bars of a chart of counts: labels under, counts over. */
function Columns({ values, warnLast, height = 110 }: { values: { value?: string | null; count: number }[]; warnLast?: boolean; height?: number }) {
  const max = Math.max(1, ...values.map((v) => v.count));
  return (
    <div className="vbars" style={{ height: height + 34 }}>
      {values.map((v, i) => (
        <div key={i} className="vbar">
          <span className="small muted">{num(v.count)}</span>
          <span className={`fill${warnLast && i === values.length - 1 && v.count > 0 ? " bad" : ""}`} style={{ height: Math.max(2, (height * v.count) / max) }} />
          <span className="small muted">{v.value}</span>
        </div>
      ))}
    </div>
  );
}

/** Blocking key, match rules and Try it, on the analysis's saved matching or the changes not saved yet. */
export function MatchingTab({ a, project, steward, cols, onSave }: {
  a: AnalysisView;
  project: number;
  steward: boolean;
  cols: Column[] | null;
  onSave: (p: Partial<AnalysisBody>, m: string) => Promise<boolean>;
}) {
  const saved = a.definition.match as Match;
  const functions = useFunctions();
  const [m, setM] = useState<Match>(saved);
  const [rule, setRule] = useState(0);
  const [blocks, setBlocks] = useState<BlockSizes | null>(null);
  const [tried, setTried] = useState<TryResult | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [filter, setFilter] = useState<"near" | "matched" | "not">("near");
  const [opened, setOpened] = useState<number | null>(null);
  useEffect(() => {
    setM(a.definition.match as Match);
    setBlocks(null);
    setTried(null);
  }, [a]);
  const dirty = JSON.stringify(m) !== JSON.stringify(saved);
  // the table's columns, else (source unreachable) those the matching uses
  const names =
    cols?.map((c) => c.name) ?? [...new Set([...m.keyColumns, ...m.blocking.map((b) => b.column), ...m.rules.flatMap((x) => x.columns.map((c) => c.column))])];
  const body: AnalysisBody = {
    name: a.name,
    folder: a.folder,
    kind: "match",
    connectionId: a.connectionId,
    containerKind: a.containerKind,
    container: a.container,
    table: a.table,
    columns: [],
    rowFilter: a.definition.rowFilter,
    match: m,
  };
  const call = async <T,>(what: string, f: () => Promise<T>, set: (t: T) => void) => {
    setBusy(what);
    setError(null);
    try {
      set(await f());
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setBusy(null);
    }
  };
  const showBlocks = () => call("blocks", () => api.blockSizes(project, body), setBlocks);
  const tryIt = () =>
    call("try", () => api.tryMatch(project, body), (t) => {
      setTried(t);
      setOpened(null);
    });
  useEffect(() => {
    if (steward && m.blocking.length) showBlocks();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [a.id]);

  const setBlocking = (k: number, p: Partial<BlockingKey>) => setM({ ...m, blocking: m.blocking.map((b, i) => (i === k ? { ...b, ...p } : b)) });
  const r: Rule | undefined = m.rules[rule] ?? m.rules[0];
  const setRuleField = (p: Partial<Rule>) => setM({ ...m, rules: m.rules.map((x, i) => (i === rule ? { ...x, ...p } : x)) });
  const setColumn = (k: number, p: Partial<RuleColumn>) => setRuleField({ columns: r.columns.map((c, i) => (i === k ? { ...c, ...p } : c)) });
  const columnList = names ?? [];
  const lowest = Math.min(...m.rules.map((x) => x.threshold));
  const shown = (tried?.pairs ?? []).filter((p) => (filter === "matched" ? p.matched : filter === "not" ? !p.matched : true));
  const weights = r ? r.columns.reduce((s, c) => s + (c.weight || 0), 0) : 0;
  const ruleIndex = (p: TryPair) => Math.max(0, m.rules.findIndex((x) => x.name === p.rule));

  return (
    <>
      {dirty && steward && (
        <div className="savebar">
          <span className="small">Unsaved changes: Try it and the block chart use them. Saving makes a new version.</span>
          <span className="grow" />
          <button className="btn" onClick={() => setM(saved)}>
            Discard
          </button>
          <button className="btn primary" onClick={() => onSave({ match: m }, "Matching saved.")}>
            Save
          </button>
        </div>
      )}
      {error && <div className="error">{error}</div>}
      <div className="match-grid">
        <div style={{ display: "flex", flexDirection: "column", gap: 14 }}>
          <section className="card pad" aria-label="Blocking keys">
            <div className="sec-head">
              <b>1 Blocking key</b>
              <span className="muted small">only rows with the same key are compared</span>
            </div>
            <table className="list">
              <thead>
                <tr>
                  <th>Column</th>
                  <th>Key</th>
                  <th>n</th>
                  <th />
                </tr>
              </thead>
              <tbody>
                {m.blocking.map((b, k) => (
                  <tr key={k}>
                    <td>
                      <select aria-label={`Blocking column ${k + 1}`} value={b.column} disabled={!steward} onChange={(e) => setBlocking(k, { column: e.target.value })}>
                        {columnList.map((c) => (
                          <option key={c}>{c}</option>
                        ))}
                      </select>
                    </td>
                    <td>
                      <FunctionSelect functions={functions} use="blocking" label={`Blocking function ${k + 1}`} value={b.function} disabled={!steward}
                        onChange={(v) => setBlocking(k, { function: v, n: fn(functions, v)?.needsN ? (b.n ?? 3) : null })} />
                    </td>
                    <td>
                      {fn(functions, b.function)?.needsN && (
                        <input type="number" min={1} max={50} style={{ width: 60 }} aria-label={`n of blocking key ${k + 1}`} value={b.n ?? 3} disabled={!steward}
                          onChange={(e) => setBlocking(k, { n: Number(e.target.value) })} />
                      )}
                    </td>
                    <td className="num">
                      {steward && m.blocking.length > 1 && (
                        <button className="btn small" onClick={() => setM({ ...m, blocking: m.blocking.filter((_, i) => i !== k) })}>
                          Remove
                        </button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
            {steward && m.blocking.length < 5 && (
              <button className="btn small" style={{ marginTop: 8 }} onClick={() => setM({ ...m, blocking: [...m.blocking, { column: columnList[0] ?? "", function: "exact" }] })}>
                Add key column
              </button>
            )}
            <div className="block-chart">
              <div style={{ display: "flex", gap: 8, alignItems: "baseline" }}>
                <b className="small">Block sizes</b>
                <span className="muted small">
                  {blocks
                    ? `first ${num(blocks.rowsSampled)} rows · ${num(blocks.blocks)} blocks · largest ${num(blocks.largest)}${blocks.notBlocked ? ` · ${num(blocks.notBlocked)} rows without a key` : ""}`
                    : "on the first 10,000 rows"}
                </span>
                <span className="grow" style={{ flex: 1 }} />
                {steward && (
                  <button className="btn small" disabled={busy === "blocks"} onClick={showBlocks}>
                    {busy === "blocks" ? "Reading…" : blocks ? "Again" : "Show"}
                  </button>
                )}
              </div>
              {blocks && <Columns values={blocks.sizes} warnLast />}
              {blocks && (
                <div className="note">
                  Blocks over {num(blocks.blockLimit)} rows (red) are not compared: a sharper key is needed. Largest:{" "}
                  {blocks.largestBlocks.map((b) => `${b.value} (${num(b.count)})`).join(", ")}
                </div>
              )}
            </div>
          </section>
          {r && (
            <section className="card pad" aria-label="Match rules">
              <div className="sec-head">
                <b>2 Match rules</b>
                <span className="muted small">a pair matches when any rule matches</span>
              </div>
              <div style={{ display: "flex", gap: 6, flexWrap: "wrap" }} role="tablist" aria-label="Rules">
                {m.rules.map((x, i) => (
                  <button key={i} role="tab" aria-selected={i === rule} className={`btn small${i === rule ? " on" : ""}`} onClick={() => setRule(i)}>
                    {x.name}
                  </button>
                ))}
                {steward && m.rules.length < 5 && (
                  <button
                    className="btn small"
                    onClick={() => {
                      setM({ ...m, rules: [...m.rules, { name: `Rule ${m.rules.length + 1}`, threshold: 0.85, confident: 0.95, columns: [{ column: columnList[0] ?? "", function: "exact", weight: 1, nulls: "NONE" }] }] });
                      setRule(m.rules.length);
                    }}
                  >
                    Add rule
                  </button>
                )}
                {steward && m.rules.length > 1 && (
                  <button
                    className="btn small"
                    onClick={() => {
                      setM({ ...m, rules: m.rules.filter((_, i) => i !== rule) });
                      setRule(0);
                    }}
                  >
                    Remove this rule
                  </button>
                )}
              </div>
              <table className="list rules">
                <thead>
                  <tr>
                    <th>Column</th>
                    <th>Function</th>
                    <th>Weight</th>
                    <th>Nulls</th>
                    <th />
                  </tr>
                </thead>
                <tbody>
                  {r.columns.map((c, k) => (
                    <tr key={k}>
                      <td>
                        <select aria-label={`Rule column ${k + 1}`} value={c.column} disabled={!steward} onChange={(e) => setColumn(k, { column: e.target.value })}>
                          {columnList.map((x) => (
                            <option key={x}>{x}</option>
                          ))}
                        </select>
                      </td>
                      <td>
                        <FunctionSelect functions={functions} use="rule" label={`Function of ${c.column}`} value={c.function} disabled={!steward} onChange={(v) => setColumn(k, { function: v })} />
                        <div className="faint small">{fn(functions, c.function)?.library}</div>
                      </td>
                      <td>
                        <input type="number" min={0.1} step={0.1} style={{ width: 64 }} aria-label={`Weight of ${c.column}`} value={c.weight} disabled={!steward}
                          onChange={(e) => setColumn(k, { weight: Number(e.target.value) })} />
                        <div className="faint small">{weights ? pct((100 * c.weight) / weights, 0) : ""}</div>
                      </td>
                      <td>
                        <select aria-label={`Nulls of ${c.column}`} value={c.nulls} disabled={!steward} onChange={(e) => setColumn(k, { nulls: e.target.value as Nulls })}>
                          <option value="NONE">match nothing</option>
                          <option value="NULLS">match nulls</option>
                          <option value="ANY">match anything</option>
                        </select>
                      </td>
                      <td className="num">
                        {steward && r.columns.length > 1 && (
                          <button className="btn small" onClick={() => setRuleField({ columns: r.columns.filter((_, i) => i !== k) })}>
                            Remove
                          </button>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
              {steward && (
                <button
                  className="btn small"
                  style={{ marginTop: 8 }}
                  onClick={() => setRuleField({ columns: [...r.columns, { column: columnList.find((x) => !r.columns.some((c) => c.column === x)) ?? columnList[0], function: "jaroWinkler", weight: 1, nulls: "NONE" }] })}
                >
                  Add column
                </button>
              )}
              <div className="form" style={{ gridTemplateColumns: "auto minmax(80px, 1fr) auto 76px auto 76px", marginTop: 12 }}>
                <label htmlFor="r-name">Name</label>
                <input id="r-name" value={r.name} disabled={!steward} onChange={(e) => setRuleField({ name: e.target.value })} />
                <label htmlFor="r-thr">Match threshold</label>
                <input id="r-thr" type="number" min={0.01} max={1} step={0.01} value={r.threshold} disabled={!steward} onChange={(e) => setRuleField({ threshold: Number(e.target.value) })} />
                <label htmlFor="r-conf">Confident above</label>
                <input id="r-conf" type="number" min={0.01} max={1} step={0.01} value={r.confident} disabled={!steward} onChange={(e) => setRuleField({ confident: Number(e.target.value) })} />
              </div>
              <div className="note">
                A pair's score: the weighted mean of its columns' similarities (0 to 1). Between the two thresholds: to review. Values are compared trimmed and in lower case, except by Exact.
                {functions && ` ${functions.note}`}
              </div>
            </section>
          )}
        </div>
        <section className="card pad" aria-label="Try it" style={{ display: "flex", flexDirection: "column", gap: 10 }}>
          <div className="sec-head">
            <b>3 Try it</b>
            <span className="muted small">{tried ? `the rules on the first ${num(tried.rows)} rows` : "the rules on the first 1,000 rows, before a full run"}</span>
            <span className="grow" style={{ flex: 1 }} />
            {steward && (
              <button className="btn primary small" disabled={busy === "try"} onClick={tryIt}>
                {busy === "try" ? "Trying…" : tried ? "Try again" : "Try it"}
              </button>
            )}
          </div>
          {!steward && <div className="muted small">Data Stewards try the rules: Try it shows values.</div>}
          {tried && (
            <>
              <div className="tiles">
                <div className="tile">
                  <div className="k">Pairs compared</div>
                  <div className="v">{num(tried.pairsCompared)}</div>
                </div>
                <div className="tile">
                  <div className="k">Matches</div>
                  <div className="v good">{num(tried.matched)}</div>
                </div>
                <div className="tile">
                  <div className="k">To review</div>
                  <div className="v fair">{num(tried.review)}</div>
                </div>
                <div className="tile">
                  <div className="k">Groups</div>
                  <div className="v">{num(tried.groups)}</div>
                </div>
              </div>
              <div style={{ display: "flex", gap: 6 }} role="tablist" aria-label="Pairs shown">
                {(
                  [
                    ["near", "Near the threshold"],
                    ["matched", "Matches"],
                    ["not", "Not matched"],
                  ] as const
                ).map(([k, l]) => (
                  <button key={k} role="tab" aria-selected={filter === k} className={`btn small${filter === k ? " on" : ""}`} onClick={() => setFilter(k)}>
                    {l}
                  </button>
                ))}
              </div>
              <div style={{ maxHeight: 640, overflow: "auto" }}>
                <table className="list pairs">
                  <colgroup>
                    <col style={{ width: "42%" }} />
                    <col style={{ width: "42%" }} />
                    <col style={{ width: "8%" }} />
                    <col style={{ width: "8%" }} />
                  </colgroup>
                  <thead>
                    <tr>
                      <th>Row A</th>
                      <th>Row B</th>
                      <th className="num">Score</th>
                      <th />
                    </tr>
                  </thead>
                  <tbody>
                    {shown.map((p) => {
                      const k = tried.pairs.indexOf(p);
                      const verdict = !p.matched ? "No match" : p.confident ? "Match" : "Review";
                      const cls = !p.matched ? "" : p.confident ? "good" : "fair";
                      const ri = ruleIndex(p);
                      const rcols = m.rules[ri]?.columns ?? [];
                      return (
                        <Fragment key={k}>
                          <tr className={opened === k ? "sel click" : "click"} onClick={() => setOpened(opened === k ? null : k)}>
                            <td className="small">
                              <PairCell values={p.a} columns={tried.columns} />
                            </td>
                            <td className="small">
                              <PairCell values={p.b} columns={tried.columns} />
                            </td>
                            <td className={`num v ${cls}`}>
                              <b>{p.score.toFixed(2)}</b>
                            </td>
                            <td>
                              <span className={`pill ${cls}`}>{verdict}</span>
                            </td>
                          </tr>
                          {opened === k && (
                            <tr>
                              <td colSpan={4}>
                                <table className="list breakdown">
                                  <thead>
                                    <tr>
                                      <th>{p.rule}</th>
                                      <th>Function</th>
                                      <th className="num">Similarity</th>
                                      <th className="num">× weight</th>
                                    </tr>
                                  </thead>
                                  <tbody>
                                    {rcols.map((c, i) => {
                                      const w = rcols.reduce((s, x) => s + x.weight, 0);
                                      const sim = p.similarities[ri]?.[i] ?? 0;
                                      return (
                                        <tr key={i}>
                                          <td className="mono">{c.column}</td>
                                          <td>{fn(functions, c.function)?.label ?? c.function}</td>
                                          <td className="num">{sim.toFixed(2)}</td>
                                          <td className="num">{((sim * c.weight) / w).toFixed(2)}</td>
                                        </tr>
                                      );
                                    })}
                                  </tbody>
                                </table>
                              </td>
                            </tr>
                          )}
                        </Fragment>
                      );
                    })}
                  </tbody>
                </table>
                {shown.length === 0 && <div className="empty small">No pairs here{filter === "near" ? ` within 0.15 of ${lowest.toFixed(2)}` : ""}.</div>}
              </div>
              <div className="note">Click a pair for its score by column. Values are read live and not kept.</div>
            </>
          )}
          <div className="note">A run reads at most 200,000 rows (Settings can set fewer) and compares blocks of at most the block limit.</div>
        </section>
      </div>
    </>
  );
}

function PairCell({ values, columns }: { values: Record<string, string | null>; columns: string[] }) {
  const [first, ...rest] = columns;
  return (
    <>
      {rest.slice(0, 2).map((c, i) => (
        <span key={c}>
          {i > 0 && " "}
          {values[c] == null ? <span className="faint">—</span> : visible(values[c] as string)}
        </span>
      ))}
      <div className="muted">
        {rest.slice(2).map((c, i) => (
          <span key={c}>
            {i > 0 && " · "}
            {values[c] == null ? <span className="faint">—</span> : visible(values[c] as string)}
          </span>
        ))}
      </div>
      <div className="faint mono">{values[first]}</div>
    </>
  );
}

// ------------------------------------------------------------------------------------------------- Table and keys

export function MatchKeysTab({ a, steward, cols, onSave }: {
  a: AnalysisView;
  steward: boolean;
  cols: Column[] | null;
  onSave: (p: Partial<AnalysisBody>, m: string) => Promise<boolean>;
}) {
  const saved = a.definition.match as Match;
  const [keys, setKeys] = useState(saved.keyColumns);
  const [date, setDate] = useState(saved.dateColumn ?? "");
  useEffect(() => {
    setKeys(saved.keyColumns);
    setDate(saved.dateColumn ?? "");
  }, [saved]);
  const dirty = JSON.stringify(keys) !== JSON.stringify(saved.keyColumns) || date !== (saved.dateColumn ?? "");
  const list = cols ?? saved.keyColumns.map((name) => ({ name, type: "", kind: "OTHER" }) as Column);
  return (
    <>
      {dirty && steward && (
        <div className="savebar">
          <span className="small">Unsaved changes. Saving makes a new version.</span>
          <span className="grow" />
          <button className="btn" onClick={() => { setKeys(saved.keyColumns); setDate(saved.dateColumn ?? ""); }}>
            Discard
          </button>
          <button className="btn primary" onClick={() => onSave({ match: { ...saved, keyColumns: keys, dateColumn: date || null } }, "Keys saved.")}>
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
          <label>Columns read</label>
          <span className="mono small">{[...new Set([...keys, ...saved.blocking.map((b) => b.column), ...saved.rules.flatMap((r) => r.columns.map((c) => c.column)), ...(date ? [date] : [])])].join(", ")}</span>
        </div>
      </section>
      <section className="card">
        <table className="list">
          <thead>
            <tr>
              <th>Column</th>
              <th>Type</th>
              <th>Key</th>
              <th>Date of change</th>
            </tr>
          </thead>
          <tbody>
            {list.map((c) => (
              <tr key={c.name}>
                <td className="mono">
                  <b>{c.name}</b> {c.primaryKey && <span className="pill">primary key</span>}
                </td>
                <td className="mono small">{c.type}</td>
                <td>
                  <input type="checkbox" aria-label={`${c.name} is a key column`} disabled={!steward} checked={keys.includes(c.name)}
                    onChange={() => setKeys(keys.includes(c.name) ? keys.filter((x) => x !== c.name) : [...keys, c.name])} />
                </td>
                <td>
                  {(c.kind === "DATE" || c.name === date) && (
                    <input type="radio" name="k-date" aria-label={`${c.name} is the date of change`} disabled={!steward} checked={date === c.name} onChange={() => setDate(c.name)} />
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>
      <div className="note">
        The key fetches a group's rows again, live. The suggested master of a group is its most complete row, the most recent by the date of change when one is chosen.
        {steward && date && (
          <>
            {" "}
            <button className="link" onClick={() => setDate("")}>
              No date of change
            </button>
          </>
        )}
      </div>
    </>
  );
}

// ------------------------------------------------------------------------------------------------------ Results

type Figures = Map<string, Result>;
const val = (f: Figures, id: string) => {
  const r = f.get(`\u0000${id}`);
  return r?.ok && r.value != null ? Number(r.value) : undefined;
};

export function MatchResults({ detail, a, project, steward, active }: {
  detail: RunDetail;
  a: AnalysisView;
  project: number;
  steward: boolean;
  active: boolean;
}) {
  const f: Figures = new Map(detail.results.map((x) => [`${x.column}\u0000${x.indicator}`, x]));
  const m = detail.definition.match as Match;
  const run = detail.run;
  const [review, setReview] = useState(false);
  const [key, setKey] = useState("");
  const [page, setPage] = useState<GroupPage | null>(null);
  const [offset, setOffset] = useState(0);
  const [picked, setPicked] = useState<number | null>(null);
  const [rows, setRows] = useState<GroupRows | null>(null);
  const [error, setError] = useState<string | null>(null);
  const read = val(f, "match:rowsRead");
  const grouped = val(f, "match:rowsInGroups");
  const done = run.status !== "QUEUED" && run.status !== "RUNNING";
  useEffect(() => {
    if (!done) return;
    const t = window.setTimeout(() => {
      api
        .groups(project, run.id, { review, key: key.trim() || undefined, offset, limit: 50 })
        .then((p) => {
          setPage(p);
          setError(null);
        })
        .catch((e) => setError(e.message));
    }, 200);
    return () => window.clearTimeout(t);
  }, [project, run.id, review, key, offset, done]);
  const current = page?.groups.find((g) => g.no === picked) ?? page?.groups[0];
  useEffect(() => {
    setRows(null);
    if (!current || !steward || active || m.keyColumns.length === 0) return;
    api.groupRows(project, run.id, current.no).then(setRows).catch((e) => setError(e.message));
  }, [project, run.id, current, steward, active, m.keyColumns.length]);
  const sizes = detail.values[""]?.["match:groupSizes"] ?? [];
  const score = detail.scores[""];
  const sample = val(f, "match:sampleEvery");
  const tooLarge = val(f, "match:blocksTooLarge") ?? 0;
  return (
    <>
      <div className="tiles five">
        <div className="card pad tile">
          <div className="k">Score</div>
          <div className={`v ${scoreClass(score)}`}>{pct(score)}</div>
          <div className="note">rows not in a group</div>
        </div>
        <div className="card pad tile">
          <div className="k">Rows read</div>
          <div className="v">{num(read)}</div>
          <div className="note">
            {sample ? `every ${sample}th of ${num(run.rowCount)}` : `${a.table} · ${a.connectionName}`}
            {run.rowFilter ? ` · WHERE ${run.rowFilter}` : ""}
          </div>
        </div>
        <div className="card pad tile">
          <div className="k">Rows in groups</div>
          <div className="v">{num(grouped)}</div>
          <div className="note">{read ? pct((100 * (grouped ?? 0)) / read) : "—"}</div>
        </div>
        <div className="card pad tile">
          <div className="k">Groups</div>
          <div className="v">{num(val(f, "match:groups"))}</div>
          <div className="note">groups of 2 rows or more</div>
        </div>
        <div className="card pad tile">
          <div className="k">To review</div>
          <div className={`v ${(val(f, "match:review") ?? 0) > 0 ? "fair" : ""}`}>{num(val(f, "match:review"))}</div>
          <div className="note">a pair below the confident threshold</div>
        </div>
      </div>
      {run.status === "FAILED" && run.message && <div className="error">{run.message}</div>}
      {run.status === "STOPPED" && <div className="warnbox">{run.message ?? "Stopped."}</div>}
      {tooLarge > 0 && (
        <div className="warnbox">
          {num(tooLarge)} block{tooLarge === 1 ? " was" : "s were"} too large to compare ({num(val(f, "match:rowsTooLarge"))} rows): a sharper blocking key is needed.
        </div>
      )}
      {error && <div className="error">{error}</div>}
      <div className="split" style={{ gridTemplateColumns: "320px minmax(0, 1fr)" }}>
        <div style={{ display: "flex", flexDirection: "column", gap: 14 }}>
          <section className="card pad" aria-label="Group sizes">
            <b className="small">Group sizes</b>
            <Columns values={sizes} height={80} />
            <div className="note">
              {num(val(f, "match:pairsCompared"))} pairs compared in {num(val(f, "match:blocks"))} blocks (largest {num(val(f, "match:largestBlock"))})
              {val(f, "match:rowsNotBlocked") ? ` · ${num(val(f, "match:rowsNotBlocked"))} rows without a blocking key` : ""}
            </div>
          </section>
          <nav className="card" aria-label="Groups">
            <div style={{ padding: "10px 12px", borderBottom: "1px solid var(--line)", display: "flex", gap: 6 }}>
              <button className={`btn small${!review ? " on" : ""}`} onClick={() => { setReview(false); setOffset(0); }}>
                Largest
              </button>
              <button className={`btn small${review ? " on" : ""}`} onClick={() => { setReview(true); setOffset(0); }}>
                To review · {num(page?.review)}
              </button>
              <input placeholder="Key" aria-label="Find a key" value={key} onChange={(e) => { setKey(e.target.value); setOffset(0); }} style={{ flex: 1, minWidth: 0 }} />
            </div>
            <ul className="grouplist">
              {page?.groups.map((g) => (
                <li key={g.no}>
                  <button className={g.no === current?.no ? "sel" : ""} aria-current={g.no === current?.no ? "true" : undefined} onClick={() => setPicked(g.no)}>
                    <span className="grow">
                      <span className="mono small">{g.keys.slice(0, 3).map((k) => k.join("·")).join(", ")}{g.keys.length > 3 ? " …" : ""}</span>
                      <br />
                      <span className="faint small">group {g.no}</span>
                    </span>
                    <span className="small muted">{g.size} rows</span>
                    {g.review && <span className="pill fair">review</span>}
                  </button>
                </li>
              ))}
            </ul>
            {page && (
              <div className="muted small" style={{ padding: "8px 12px", display: "flex", gap: 8, alignItems: "center" }}>
                {page.total === 0 ? "No groups." : `${num(offset + 1)}–${num(Math.min(offset + 50, page.total))} of ${num(page.total)}`}
                <span style={{ flex: 1 }} />
                <button className="btn small" disabled={offset === 0} onClick={() => setOffset(Math.max(0, offset - 50))}>
                  Previous
                </button>
                <button className="btn small" disabled={offset + 50 >= page.total} onClick={() => setOffset(offset + 50)}>
                  Next
                </button>
              </div>
            )}
          </nav>
        </div>
        {current && <GroupCard g={current} rows={rows} m={m} steward={steward} />}
      </div>
    </>
  );
}

function GroupCard({ g, rows, m, steward }: { g: GroupPage["groups"][number]; rows: GroupRows | null; m: Match; steward: boolean }) {
  const review = (rows?.pairs ?? []).filter((p) => !p.confident);
  const label = (i: number) => g.keys[i]?.join("·") ?? `row ${i + 1}`;
  return (
    <section className="card pad" aria-label={`Group ${g.no}`} style={{ display: "flex", flexDirection: "column", gap: 12, minWidth: 0 }}>
      <div style={{ display: "flex", gap: 10, alignItems: "center" }}>
        <h2 style={{ margin: 0 }}>Group {g.no}</h2>
        <span className="muted small">
          {g.size} rows · lowest pair {g.minScore.toFixed(2)} · rows fetched live by key
        </span>
        {g.review && <span className="pill fair">to review</span>}
      </div>
      {!steward && (
        <div className="muted small">
          Keys: <span className="mono">{g.keys.map((k) => k.join("·")).join(", ")}</span>. Data Stewards see the rows.
        </div>
      )}
      {steward && m.keyColumns.length === 0 && <div className="muted small">The analysis has no key columns: the rows can't be fetched again.</div>}
      {steward && rows && (
        <>
          <div style={{ overflow: "auto" }}>
            <table className="list">
              <thead>
                <tr>
                  {rows.columns.map((c) => (
                    <th key={c} className={m.keyColumns.some((k) => k.toLowerCase() === c.toLowerCase()) ? "mono" : ""}>
                      {c}
                    </th>
                  ))}
                  <th />
                </tr>
              </thead>
              <tbody>
                {rows.rows.map((r, i) =>
                  r ? (
                    <tr key={i} className={i === rows.master ? "master" : ""}>
                      {r.map((v, k) => (
                        <td key={k} className="small">
                          {v == null ? <span className="faint">—</span> : visible(v)}
                        </td>
                      ))}
                      <td>{i === rows.master && <span className="pill good">master</span>}</td>
                    </tr>
                  ) : (
                    <tr key={i}>
                      <td colSpan={rows.columns.length + 1} className="faint small">
                        {label(i)}: no longer in the table
                      </td>
                    </tr>
                  ),
                )}
              </tbody>
            </table>
          </div>
          <div className="note">
            Suggested master: the most complete row{m.dateColumn ? `, the most recent by ${m.dateColumn}` : ""}. Data Quality only reads: it never merges or deletes.
            {rows.note ? ` ${rows.note}` : ""}
          </div>
          {review.length > 0 && (
            <div>
              <b className="small">Pairs to review in this group</b>
              <table className="list">
                <thead>
                  <tr>
                    <th>Pair</th>
                    <th>Rule</th>
                    <th className="num">Score</th>
                    <th>Differs in</th>
                  </tr>
                </thead>
                <tbody>
                  {review.slice(0, 20).map((p, i) => (
                    <tr key={i}>
                      <td className="mono small">
                        {label(p.a)} · {label(p.b)}
                      </td>
                      <td>{p.rule}</td>
                      <td className="num v fair">{p.score.toFixed(2)}</td>
                      <td className="small">{p.differs.join(", ") || "—"}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}
      {steward && !rows && m.keyColumns.length > 0 && <div className="empty small">Reading the rows…</div>}
    </section>
  );
}

/** For the History compare: labels of the match figures. */
export const MATCH_LABELS: Record<string, string> = {
  "match:rowsRead": "Rows read",
  "match:rowsInGroups": "Rows in groups",
  "match:groups": "Groups",
  "match:review": "Groups to review",
  "match:pairsCompared": "Pairs compared",
  "match:pairsMatched": "Pairs matched",
  "match:blocks": "Blocks",
  "match:largestBlock": "Largest block",
  "match:blocksTooLarge": "Blocks too large",
  "match:rowsTooLarge": "Rows in blocks too large",
  "match:rowsNotBlocked": "Rows without a blocking key",
  "match:sampleEvery": "Sample: every nth row",
};

export function useTableColumns(project: number, a: AnalysisView | null) {
  const [cols, setCols] = useState<Column[] | null>(null);
  useEffect(() => {
    setCols(null);
    if (!a || a.kind !== "match") return;
    api.columns(project, a.connectionId, a.containerKind, a.container ?? "", a.table).then(setCols).catch(() => setCols(null));
  }, [project, a?.id, a?.kind]); // eslint-disable-line react-hooks/exhaustive-deps
  return useMemo(() => cols, [cols]);
}
