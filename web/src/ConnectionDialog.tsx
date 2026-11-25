import { useEffect, useMemo, useState } from "react";
import { api, type Catalog, type ConnectionBody, type ConnectionView, type Drivers, type Form, type TestResult } from "./api";
import { Dialog } from "./Dialog";

/** What the dialog holds while it is edited. */
export interface Draft {
  name: string;
  form: Form;
  databaseType: string;
  host: string;
  port: string;
  database: string;
  schema: string;
  url: string;
  driver: string;
  driverClass: string;
  flavour: string;
  username: string;
  label: string;
}

export function draftOf(c?: ConnectionView): Draft {
  return {
    name: c?.name ?? "",
    form: c?.form ?? "KNOWN",
    databaseType: c?.databaseType ?? "postgresql",
    host: c?.host ?? "",
    port: c?.port ? String(c.port) : "",
    database: c?.database ?? "",
    schema: c?.schema ?? "",
    url: c?.form === "JDBC" ? c.url : "",
    driver: c?.form === "JDBC" ? c.driver : "",
    driverClass: c?.form === "JDBC" ? c.driverClass : "",
    flavour: c?.form === "JDBC" ? c.flavour : "SQL",
    username: c?.username ?? "",
    label: c?.label ?? "",
  };
}

/** The body the server takes; password undefined keeps the stored one. */
export function bodyOf(d: Draft, password: string | undefined): ConnectionBody {
  const common = { name: d.name.trim(), form: d.form, schema: d.schema.trim() || undefined, username: d.username.trim() || undefined, label: d.label.trim() || undefined, password };
  if (d.form === "KNOWN") {
    return { ...common, databaseType: d.databaseType, host: d.host.trim(), port: d.port.trim() ? Number(d.port) : undefined, database: d.database.trim() };
  }
  return { ...common, url: d.url.trim(), driver: d.driver.trim(), driverClass: d.driverClass.trim(), flavour: d.flavour };
}

/** The URL a known database gets, as the server makes it. */
export function knownUrl(catalog: Catalog, d: Draft): string {
  const db = catalog.databases.find((x) => x.id === d.databaseType);
  if (!db) return "";
  return db.urlTemplate
    .replace("{host}", d.host.trim() || "<host>")
    .replace("{port}", d.port.trim() || String(db.port))
    .replace("{database}", d.database.trim() || `<${db.databaseLabel.toLowerCase()}>`);
}

/** New connection, or Edit connection: Known database or Generic JDBC, Test connection, Save. */
export function ConnectionDialog({ projectId, existing, onClose, onSaved }: {
  projectId: number;
  existing?: ConnectionView;
  onClose: () => void;
  onSaved: (c: ConnectionView) => void;
}) {
  const [catalog, setCatalog] = useState<Catalog | null>(null);
  const [drivers, setDrivers] = useState<Drivers | null>(null);
  const [d, setD] = useState<Draft>(() => draftOf(existing));
  // a new connection types its password; a saved one keeps it until Change
  const [changePassword, setChangePassword] = useState(!existing);
  const [password, setPassword] = useState("");
  const [test, setTest] = useState<TestResult | null>(null);
  const [testing, setTesting] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    api.catalog().then(setCatalog).catch((e) => setError(e.message));
    api.drivers().then(setDrivers).catch(() => undefined);
  }, []);

  const set = (patch: Partial<Draft>) => {
    setD((x) => ({ ...x, ...patch }));
    setTest(null);
  };
  const db = catalog?.databases.find((x) => x.id === d.databaseType);
  const flavour = catalog?.flavours.find((f) => f.id === (d.form === "KNOWN" ? db?.flavour : d.flavour));
  const pw = changePassword ? password : undefined;

  const missing = useMemo(() => {
    if (!d.name.trim()) return "a name";
    if (d.form === "KNOWN") {
      if (!d.host.trim()) return "the host";
      if (!d.database.trim()) return `the ${db?.databaseLabel.toLowerCase() ?? "database"}`;
    } else {
      if (!d.url.trim().startsWith("jdbc:")) return "the JDBC URL";
      if (/<[a-z][a-z :]*>/i.test(d.url)) return "the parts of the URL in angle brackets";
      if (!d.driver.trim()) return "the driver";
      if (!d.driverClass.trim()) return "the driver class";
    }
    return null;
  }, [d, db]);

  const runTest = async () => {
    setTesting(true);
    setTest(null);
    setError(null);
    try {
      setTest(await api.testUnsaved(projectId, { ...bodyOf(d, pw), id: existing?.id }));
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setTesting(false);
    }
  };

  const save = async () => {
    setSaving(true);
    setError(null);
    try {
      const b = bodyOf(d, pw);
      onSaved(existing ? await api.updateConnection(projectId, existing.id, b) : await api.createConnection(projectId, b));
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
      setSaving(false);
    }
  };

  const startFrom = (id: string) => {
    const p = catalog?.presets.find((x) => x.id === id);
    if (p) set({ url: p.url, driver: p.driver, driverClass: p.driverClass, flavour: p.flavour });
  };

  return (
    <Dialog
      title={existing ? "Edit connection" : "New connection"}
      sub={existing?.name}
      width={720}
      onClose={onClose}
      foot={
        <>
          <span className="grow note">{missing ? `Still needed: ${missing}.` : ""}</span>
          <button className="btn" onClick={onClose}>
            Cancel
          </button>
          <button className="btn primary" onClick={save} disabled={!!missing || saving}>
            {saving ? "Saving…" : "Save"}
          </button>
        </>
      }
    >
      <div className="seg" role="group" aria-label="Connection form">
        <button className={d.form === "KNOWN" ? "on" : ""} aria-pressed={d.form === "KNOWN"} onClick={() => set({ form: "KNOWN" })}>
          Known database
        </button>
        <button className={d.form === "JDBC" ? "on" : ""} aria-pressed={d.form === "JDBC"} onClick={() => set({ form: "JDBC" })}>
          Generic JDBC
        </button>
      </div>
      <div className="form">
        <label htmlFor="c-name">Name</label>
        <input id="c-name" value={d.name} onChange={(e) => set({ name: e.target.value })} placeholder="crm_postgres" />
        {d.form === "KNOWN" ? (
          <>
            <label htmlFor="c-type">Database</label>
            <select id="c-type" value={d.databaseType} onChange={(e) => set({ databaseType: e.target.value, port: "" })}>
              {catalog?.databases.map((x) => (
                <option key={x.id} value={x.id}>
                  {x.label}
                </option>
              ))}
            </select>
            <label htmlFor="c-host">Host</label>
            <div className="row">
              <input id="c-host" value={d.host} onChange={(e) => set({ host: e.target.value })} style={{ flex: 1 }} placeholder="db.example.local" />
              <label htmlFor="c-port" className="muted">
                Port
              </label>
              <input id="c-port" value={d.port} onChange={(e) => set({ port: e.target.value.replace(/\D/g, "") })} placeholder={db ? String(db.port) : ""} style={{ width: 90 }} />
            </div>
            <label htmlFor="c-db">{db?.databaseLabel ?? "Database"}</label>
            <input id="c-db" value={d.database} onChange={(e) => set({ database: e.target.value })} />
            <span />
            <span className="note mono">{catalog ? knownUrl(catalog, d) : ""}</span>
          </>
        ) : (
          <>
            <label htmlFor="c-start">Start from</label>
            <select id="c-start" value="" onChange={(e) => startFrom(e.target.value)}>
              <option value="">Choose a database to fill in the fields…</option>
              {catalog?.presets.map((p) => (
                <option key={p.id} value={p.id}>
                  {p.label}
                </option>
              ))}
            </select>
            <label htmlFor="c-url">JDBC URL</label>
            <input id="c-url" className="mono" value={d.url} onChange={(e) => set({ url: e.target.value })} placeholder="jdbc:…" />
            <label htmlFor="c-drv">Driver</label>
            <div className="row">
              <input id="c-drv" className="mono" list="c-drivers" value={d.driver} onChange={(e) => set({ driver: e.target.value })} placeholder="group:artifact:version" style={{ flex: 1 }} />
              <datalist id="c-drivers">
                {drivers?.drivers.map((x) => (
                  <option key={x.coordinate} value={x.coordinate}>
                    {x.uploaded ? "uploaded in the Ops Center" : x.cached ? "already here" : "from the studio"}
                  </option>
                ))}
              </datalist>
            </div>
            {drivers && !drivers.studio.ok && (
              <>
                <span />
                <div className="warnbox">{drivers.studio.message}</div>
              </>
            )}
            <label htmlFor="c-cls">Driver class</label>
            <input id="c-cls" className="mono" value={d.driverClass} onChange={(e) => set({ driverClass: e.target.value })} placeholder="org.example.Driver" />
            <label htmlFor="c-fl">SQL flavour</label>
            <select id="c-fl" value={d.flavour} onChange={(e) => set({ flavour: e.target.value })}>
              {catalog?.flavours.map((f) => (
                <option key={f.id} value={f.id}>
                  {f.label}
                </option>
              ))}
            </select>
          </>
        )}
        {flavour && (
          <>
            <span />
            <div className="cover" data-testid="coverage">
              <b>{flavour.label}: the indicators run in the database, in {flavour.id === "SQL" ? "generic SQL" : `${flavour.label} SQL, or the generic SQL where it has none`}.</b>
              <span className="muted">
                {flavour.regex
                  ? "Pattern matching too: the database matches the regular expressions."
                  : "Pattern matching runs in Data Quality, on the column's distinct values: this flavour has no regular expressions in the indicator library."}
              </span>
            </div>
          </>
        )}
        <label htmlFor="c-schema">Schema</label>
        <input id="c-schema" value={d.schema} onChange={(e) => set({ schema: e.target.value })} placeholder="the user's default" />
        <label htmlFor="c-user">User</label>
        <input id="c-user" value={d.username} onChange={(e) => set({ username: e.target.value })} />
        <label htmlFor="c-pw">Password</label>
        {changePassword ? (
          <input id="c-pw" type="password" autoComplete="new-password" value={password} onChange={(e) => { setPassword(e.target.value); setTest(null); }}
            placeholder={existing ? "empty: no password" : ""} />
        ) : (
          <div className="row">
            <input id="c-pw" type="password" value={existing?.hasPassword ? "••••••••••" : ""} placeholder="no password" disabled style={{ flex: 1 }} />
            <button className="btn small" onClick={() => setChangePassword(true)}>
              Change
            </button>
          </div>
        )}
        <label htmlFor="c-label">Label</label>
        <input id="c-label" value={d.label} onChange={(e) => set({ label: e.target.value })} placeholder="PROD, QA, DEV…" style={{ maxWidth: 200 }} />
      </div>
      <div className="row" style={{ display: "flex", gap: 10, alignItems: "center", flexWrap: "wrap" }}>
        <button className="btn" onClick={runTest} disabled={!!missing || testing}>
          {testing ? "Testing…" : "Test connection"}
        </button>
        {test && test.ok && (
          <span className="okbox">
            ✓ Connected · {test.product} {test.productVersion} · {test.millis} ms
          </span>
        )}
        {test && !test.ok && <span className="error">{test.message}</span>}
      </div>
      {test?.ok && test.canWrite && <div className="warnbox">This user can change tables. Profiling only reads: a read-only user is safer.</div>}
      {error && <div className="error">{error}</div>}
    </Dialog>
  );
}
