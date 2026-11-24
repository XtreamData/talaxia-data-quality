import { useCallback, useEffect, useState } from "react";
import { api, fullDate, shortDate, type AuditEvent } from "../api";

/** key: value · key: value; a change as "from → to". */
export function details(d?: Record<string, unknown>): string {
  if (!d) return "";
  const show = (v: unknown): string => {
    if (v && typeof v === "object" && "from" in v && "to" in v) {
      const c = v as { from: unknown; to: unknown };
      return `${show(c.from ?? "—")} → ${show(c.to ?? "—")}`;
    }
    if (v === "") return "(empty)";
    return typeof v === "object" && v !== null ? JSON.stringify(v) : String(v);
  };
  return Object.entries(d).map(([k, v]) => `${k}: ${show(v)}`).join(" · ");
}

/** Who did what, when, from where; newest first, 100 at a time. */
export function AuditPage() {
  const [events, setEvents] = useState<AuditEvent[]>([]);
  const [q, setQ] = useState("");
  const [more, setMore] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async (query: string, before?: number) => {
    try {
      const page = await api.audit(query, before);
      setEvents((e) => (before ? [...e, ...page] : page));
      setMore(page.length === 100);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  }, []);
  useEffect(() => {
    const t = setTimeout(() => load(q), 250);
    return () => clearTimeout(t);
  }, [q, load]);

  return (
    <div className="page">
      <div className="page-head">
        <div>
          <h1>Audit log</h1>
          <div className="muted small">Sign-ins, users, projects and roles, settings, connections and backups. Passwords never go in.</div>
        </div>
        <div className="actions">
          <input type="search" placeholder="Search user, action or target" aria-label="Search the audit log" value={q} onChange={(e) => setQ(e.target.value)} style={{ width: 280 }} />
        </div>
      </div>
      {error && <div className="error">{error}</div>}
      <div className="card" style={{ overflow: "auto" }}>
        <table className="list">
          <thead>
            <tr>
              <th>When</th>
              <th>User</th>
              <th>Action</th>
              <th>Target</th>
              <th>Details</th>
              <th>From</th>
            </tr>
          </thead>
          <tbody>
            {events.map((e) => (
              <tr key={e.id}>
                <td title={fullDate(e.at)}>{shortDate(e.at)}</td>
                <td>{e.username ?? <span className="faint">system</span>}</td>
                <td>
                  <span className="mono">{e.action}</span> {!e.ok && <span className="status err">failed</span>}
                </td>
                <td>
                  {e.targetType && <span className="faint small">{e.targetType} </span>}
                  {e.targetName ?? e.targetId ?? ""}
                </td>
                <td className="wrap small" style={{ maxWidth: 520, overflowWrap: "anywhere" }}>
                  {details(e.details)}
                </td>
                <td className="mono small">{e.ip ?? ""}</td>
              </tr>
            ))}
          </tbody>
        </table>
        {events.length === 0 && <div className="empty">Nothing here.</div>}
      </div>
      {more && (
        <button className="btn" style={{ alignSelf: "flex-start" }} onClick={() => load(q, events[events.length - 1]?.id)}>
          Older events
        </button>
      )}
    </div>
  );
}
