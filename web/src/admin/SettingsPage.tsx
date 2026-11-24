import { useCallback, useEffect, useState } from "react";
import { api, fullDate, shortDate, type Backup, type SettingsView } from "../api";

/** Settings (limits and retentions) and backups of dq.db. */
export function SettingsPage() {
  const [view, setView] = useState<SettingsView | null>(null);
  const [values, setValues] = useState<Record<string, string>>({});
  const [backups, setBackups] = useState<Backup[] | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const take = (v: SettingsView) => {
    setView(v);
    setValues(Object.fromEntries(Object.entries(v.values).map(([k, x]) => [k, String(x)])));
  };
  const load = useCallback(() => {
    api.settings().then(take).catch((e) => setError(e.message));
    api.backups().then(setBackups).catch(() => setBackups([]));
  }, []);
  useEffect(load, [load]);

  const dirty = view ? view.definitions.some((d) => String(view.values[d.key]) !== values[d.key]) : false;

  const save = async () => {
    if (!view) return;
    setError(null);
    setMessage(null);
    const out: Record<string, string | number> = {};
    for (const d of view.definitions) {
      if (String(view.values[d.key]) === values[d.key]) continue;
      out[d.key] = typeof d.fallback === "number" ? Number(values[d.key]) : values[d.key];
    }
    try {
      take(await api.saveSettings(out));
      setMessage("Saved.");
      // the top bar shows the installation name
      window.dispatchEvent(new Event("dq-instance-changed"));
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  };

  const backUp = async () => {
    setBusy(true);
    setError(null);
    try {
      const b = await api.backUp();
      setMessage(`Backup ${b.file} made.`);
      setBackups(await api.backups());
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="page">
      <div className="page-head">
        <div>
          <h1>Settings</h1>
          <div className="muted small">The limits of runs are used from Data Quality 0.2.0 on (analyses).</div>
        </div>
        <div className="actions">
          <button className="btn primary" onClick={save} disabled={!dirty}>
            Save
          </button>
        </div>
      </div>
      {message && <div className="okbox">{message}</div>}
      {error && <div className="error">{error}</div>}
      <section className="card pad" style={{ maxWidth: 760 }}>
        <div className="form" style={{ gridTemplateColumns: "300px minmax(0, 1fr)" }}>
          {view?.definitions.map((d) => (
            <div key={d.key} style={{ display: "contents" }}>
              <label htmlFor={`s-${d.key}`}>{d.label}</label>
              {typeof d.fallback === "number" ? (
                <input
                  id={`s-${d.key}`}
                  type="number"
                  min={d.min}
                  max={d.max}
                  value={values[d.key] ?? ""}
                  onChange={(e) => setValues({ ...values, [d.key]: e.target.value })}
                  style={{ width: 120 }}
                />
              ) : (
                <input id={`s-${d.key}`} value={values[d.key] ?? ""} maxLength={d.max} onChange={(e) => setValues({ ...values, [d.key]: e.target.value })} />
              )}
            </div>
          ))}
        </div>
      </section>
      <section className="card" style={{ maxWidth: 760 }}>
        <div className="page-head" style={{ padding: "12px 14px" }}>
          <div>
            <h2>Backups</h2>
            <div className="note">
              A copy of dq.db each day at 02:30 UTC and at start, in the data folder's backups/. scripts/backup.sh copies the newest one out. Keep
              secret.key (or TALAXIA_DQ_SECRET_KEY) with them: the connections' passwords need it.
            </div>
          </div>
          <div className="actions">
            <button className="btn" onClick={backUp} disabled={busy}>
              {busy ? "Backing up…" : "Back up now"}
            </button>
          </div>
        </div>
        <table className="list">
          <thead>
            <tr>
              <th>File</th>
              <th className="num">Size</th>
              <th>Made</th>
            </tr>
          </thead>
          <tbody>
            {backups?.map((b) => (
              <tr key={b.file}>
                <td className="mono">{b.file}</td>
                <td className="num">{(b.size / 1024).toFixed(0)} KB</td>
                <td title={fullDate(b.madeAt)}>{shortDate(b.madeAt)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>
    </div>
  );
}
