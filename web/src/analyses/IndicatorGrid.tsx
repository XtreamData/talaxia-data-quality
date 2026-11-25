import { useEffect, useRef, useState } from "react";
import type { ColumnDef, IndicatorCatalog, IndicatorDef, IndicatorGroup, Kind, PatternLibrary, PatternView } from "../api";

const KIND_LABEL: Record<Kind, string> = { TEXT: "text", NUMBER: "number", DATE: "date", OTHER: "other" };

/** The group's indicators that a column of this kind can have and the flavour can run. */
export function applicable(g: IndicatorGroup, kind: Kind): IndicatorDef[] {
  return g.indicators.filter((i) => i.kinds.includes(kind));
}

/** A column's indicators when it is first chosen: the defaults for its kind (Default value count when it has a default). */
export function defaultIndicators(catalog: IndicatorCatalog, kind: Kind, hasDefault: boolean): string[] {
  const available = new Set(catalog.groups.flatMap((g) => g.indicators.filter((i) => i.available && i.kinds.includes(kind)).map((i) => i.id)));
  const ids = (catalog.defaults[kind] ?? []).filter((id) => available.has(id));
  if (hasDefault && available.has("defaultValueCount")) ids.splice(1, 0, "defaultValueCount");
  return ids;
}

/** How many queries the run makes: the row count, and one per indicator (worked-out ones use their parts). */
export function queryCount(columns: ColumnDef[], catalog: IndicatorCatalog | null): number {
  if (!catalog) return 0;
  const byId = new Map(catalog.groups.flatMap((g) => g.indicators).map((i) => [i.id, i]));
  let n = 1;
  for (const c of columns) {
    const ids = new Set<string>();
    for (const id of c.indicators) {
      const i = byId.get(id);
      if (!i) continue;
      if (i.from.length) i.from.forEach((f) => ids.add(f));
      else ids.add(id);
    }
    n += ids.size + (c.patterns?.length ?? 0);
  }
  return n;
}

/** Every pattern the project can use, by reference. */
export function patternIndex(lib: PatternLibrary | null | undefined): Map<string, PatternView> {
  return new Map([...(lib?.system ?? []), ...(lib?.project ?? [])].map((p) => [p.ref, p]));
}

function Check({ state, disabled, onChange, label }: { state: "all" | "some" | "none"; disabled?: boolean; onChange: () => void; label: string }) {
  const ref = useRef<HTMLInputElement>(null);
  useEffect(() => {
    if (ref.current) ref.current.indeterminate = state === "some";
  }, [state]);
  return <input ref={ref} type="checkbox" aria-label={label} checked={state === "all"} disabled={disabled} onChange={onChange} />;
}

/**
 * Columns down, indicator groups across: a box per column and group (ticked: all, dash: some, empty: none; "—": not for
 * the column's type). A click on a cell opens the group's indicators for that column on the right.
 */
export function IndicatorGrid({
  columns,
  catalog,
  onChange,
  readOnly,
  library,
}: {
  columns: ColumnDef[];
  catalog: IndicatorCatalog;
  onChange: (columns: ColumnDef[]) => void;
  readOnly?: boolean;
  library?: PatternLibrary | null;
}) {
  const patterns = patternIndex(library);
  const [sel, setSel] = useState<{ column: number; group: string }>({ column: 0, group: catalog.groups[0]?.id ?? "simple" });
  const column = columns[sel.column] ?? columns[0];
  const group = catalog.groups.find((g) => g.id === sel.group) ?? catalog.groups[0];

  const set = (index: number, patch: Partial<ColumnDef>) => onChange(columns.map((c, k) => (k === index ? { ...c, ...patch } : c)));

  const state = (c: ColumnDef, g: IndicatorGroup): "all" | "some" | "none" | "na" => {
    const ids = applicable(g, c.kind).filter((i) => i.available && !(i.id === "defaultValueCount" && !c.defaultValue));
    if (!ids.length) return "na";
    const n = ids.filter((i) => c.indicators.includes(i.id)).length;
    return n === 0 ? "none" : n === ids.length ? "all" : "some";
  };

  const toggleGroup = (index: number, g: IndicatorGroup) => {
    const c = columns[index];
    const ids = applicable(g, c.kind).filter((i) => i.available).map((i) => i.id);
    const chosen = c.indicators.filter((id) => ids.includes(id));
    if (chosen.length) {
      set(index, { indicators: c.indicators.filter((id) => !ids.includes(id)) });
    } else {
      const defaults = defaultIndicators(catalog, c.kind, !!c.defaultValue).filter((id) => ids.includes(id));
      const add = (defaults.length ? defaults : ids).filter((id) => id !== "defaultValueCount" || !!c.defaultValue);
      set(index, { indicators: [...c.indicators, ...add] });
    }
  };

  const toggle = (id: string) => {
    if (!column) return;
    const has = column.indicators.includes(id);
    set(sel.column, { indicators: has ? column.indicators.filter((x) => x !== id) : [...column.indicators, id] });
  };

  const useForAll = () => {
    if (!column || !group) return;
    const ids = applicable(group, column.kind).map((i) => i.id);
    const mine = column.indicators.filter((id) => ids.includes(id));
    onChange(
      columns.map((c) => {
        if (c.kind !== column.kind) return c;
        const keep = c.indicators.filter((id) => !ids.includes(id));
        const add = mine.filter((id) => id !== "defaultValueCount" || !!c.defaultValue);
        return { ...c, indicators: [...keep, ...add] };
      }),
    );
  };

  const groupIndicators = column && group ? applicable(group, column.kind) : [];
  const chosenInGroup = groupIndicators.filter((i) => column?.indicators.includes(i.id)).length;

  return (
    <div className="grid-wrap">
      <div className="igrid-scroll">
        <table className="igrid">
          <thead>
            <tr>
              <th>Column</th>
              {catalog.groups.map((g) => (
                <th key={g.id} className={g.id === sel.group ? "on" : ""} title={g.description}>
                  <button className="link" onClick={() => setSel({ ...sel, group: g.id })}>
                    {g.label}
                  </button>
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {columns.map((c, k) => (
              <tr key={c.name} className={k === sel.column ? "sel" : ""}>
                <td className="colname" onClick={() => setSel({ ...sel, column: k })}>
                  <b className="mono">{c.name}</b>
                  <div className="faint small">
                    {c.type}
                    {c.size && c.kind === "TEXT" ? `(${c.size})` : ""} · {c.nullable === false ? "not null" : "nullable"}
                  </div>
                </td>
                {catalog.groups.map((g) => {
                  const on = k === sel.column && g.id === sel.group;
                  if (g.id === "matching") {
                    const n = c.patterns?.length ?? 0;
                    return (
                      <td key={g.id} className={`cell ${on ? "on" : ""}`} onClick={() => setSel({ column: k, group: g.id })}>
                        {c.kind !== "TEXT" ? (
                          <span className="faint" title="Patterns are for text columns">
                            —
                          </span>
                        ) : n ? (
                          <span className="pcount" title={(c.patterns ?? []).map((r) => patterns.get(r)?.name ?? r).join(", ")}>
                            {n}
                          </span>
                        ) : (
                          <button className="link small" aria-label={`Patterns for ${c.name}`}>
                            add
                          </button>
                        )}
                      </td>
                    );
                  }
                  const s = state(c, g);
                  return (
                    <td key={g.id} className={`cell ${on ? "on" : ""}`} onClick={() => setSel({ column: k, group: g.id })}>
                      {s === "na" ? (
                        <span className="faint" title={`Not for ${KIND_LABEL[c.kind]} columns`}>
                          —
                        </span>
                      ) : (
                        <Check
                          state={s}
                          disabled={readOnly}
                          label={`${g.label} for ${c.name}`}
                          onChange={() => {
                            setSel({ column: k, group: g.id });
                            toggleGroup(k, g);
                          }}
                        />
                      )}
                    </td>
                  );
                })}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {column && group && group.id === "matching" && (
        <aside className="ipanel" aria-label={`${group.label} for ${column.name}`}>
          <h3>
            {group.label} · <span className="mono">{column.name}</span>
          </h3>
          {column.kind !== "TEXT" ? (
            <p className="muted small">Patterns are for text columns.</p>
          ) : (
            <PatternPicker
              chosen={column.patterns ?? []}
              library={library}
              readOnly={readOnly}
              regexInDatabase={catalog.regexInDatabase}
              onChange={(refs) => set(sel.column, { patterns: refs })}
            />
          )}
        </aside>
      )}
      {column && group && group.id !== "matching" && (
        <aside className="ipanel" aria-label={`${group.label} for ${column.name}`}>
          <h3>
            {group.label} · <span className="mono">{column.name}</span>
          </h3>
          <p className="muted small" style={{ margin: "4px 0 10px" }}>
            {group.description}. {groupIndicators.length ? `${chosenInGroup} of ${groupIndicators.length} chosen.` : `Not for ${KIND_LABEL[column.kind]} columns.`}
          </p>
          {group.id === "simple" && (
            <label className="field">
              <span>Default value</span>
              <input
                value={column.defaultValue ?? ""}
                disabled={readOnly}
                placeholder="none"
                onChange={(e) => {
                  const v = e.target.value;
                  set(sel.column, {
                    defaultValue: v === "" ? null : v,
                    indicators: v === "" ? column.indicators.filter((x) => x !== "defaultValueCount") : column.indicators,
                  });
                }}
              />
            </label>
          )}
          <div className="ilist">
            {groupIndicators.map((i) => {
              const needsDefault = i.id === "defaultValueCount" && !column.defaultValue;
              const off = !i.available || needsDefault;
              return (
                <label key={i.id} className={`check ${off ? "off" : ""}`} title={!i.available ? i.reason : needsDefault ? "Enter the column's default value above." : i.description}>
                  <input type="checkbox" checked={column.indicators.includes(i.id)} disabled={readOnly || off} onChange={() => toggle(i.id)} />
                  {i.label}
                  {!i.available && <span className="faint small"> · not on this database</span>}
                </label>
              );
            })}
          </div>
          {group.id === "frequency" && (
            <label className="check" style={{ marginTop: 10 }} title="Frequency tables keep the counts and no values: for personal data.">
              <input type="checkbox" checked={!!column.countsOnly} disabled={readOnly} onChange={() => set(sel.column, { countsOnly: !column.countsOnly })} />
              Counts only (keep no values)
            </label>
          )}
          {!readOnly && groupIndicators.length > 0 && columns.filter((c) => c.kind === column.kind).length > 1 && (
            <button className="btn small" style={{ marginTop: 14 }} onClick={useForAll}>
              Use for all {KIND_LABEL[column.kind]} columns
            </button>
          )}
        </aside>
      )}
    </div>
  );
}

/** A column's patterns: the ones chosen, and the library to add from (system patterns by folder, the project's). */
function PatternPicker({ chosen, library, readOnly, regexInDatabase, onChange }: {
  chosen: string[];
  library?: PatternLibrary | null;
  readOnly?: boolean;
  regexInDatabase: boolean;
  onChange: (refs: string[]) => void;
}) {
  const index = patternIndex(library);
  const folders = new Map<string, PatternView[]>();
  for (const p of library?.system ?? []) folders.set(p.folder, [...(folders.get(p.folder) ?? []), p]);
  return (
    <>
      <p className="muted small" style={{ margin: "4px 0 10px" }}>
        Values that are not null nor blank are checked; the share that matches shows in the results.{" "}
        {regexInDatabase ? "Regular expressions run in the database." : "This database has no regular expressions: Data Quality checks the distinct values itself."}
      </p>
      <div className="ilist">
        {chosen.length === 0 && <span className="faint small">No pattern yet.</span>}
        {chosen.map((ref) => {
          const p = index.get(ref);
          return (
            <div key={ref} className="pchosen">
              <span className={`pill ${p?.system ? "" : "steward"}`}>{p?.name ?? ref}</span>
              <span className="faint small">{p ? (p.kind === "SQL" ? "SQL LIKE" : "regex") : "not in the library"}</span>
              {!readOnly && (
                <button className="x" style={{ fontSize: 14 }} aria-label={`Remove ${p?.name ?? ref}`} onClick={() => onChange(chosen.filter((r) => r !== ref))}>
                  ×
                </button>
              )}
            </div>
          );
        })}
      </div>
      {!readOnly && library && (
        <label className="field" style={{ marginTop: 12 }}>
          <span>Add a pattern</span>
          <select
            value=""
            onChange={(e) => {
              if (e.target.value) onChange([...chosen, e.target.value]);
            }}
          >
            <option value="">Choose…</option>
            {library.project.length > 0 && (
              <optgroup label="The project's patterns">
                {library.project.filter((p) => !chosen.includes(p.ref)).map((p) => (
                  <option key={p.ref} value={p.ref}>
                    {p.name}
                  </option>
                ))}
              </optgroup>
            )}
            {[...folders.entries()].map(([f, ps]) => (
              <optgroup key={f} label={`System · ${f}`}>
                {ps.filter((p) => !chosen.includes(p.ref)).map((p) => (
                  <option key={p.ref} value={p.ref}>
                    {p.name}
                  </option>
                ))}
              </optgroup>
            ))}
          </select>
        </label>
      )}
    </>
  );
}
