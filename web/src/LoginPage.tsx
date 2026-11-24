import { useEffect, useState, type FormEvent } from "react";
import { api, type Me } from "./api";
import { Logo } from "./icons";

export function LoginPage({ onSignedIn }: { onSignedIn: (me: Me) => void }) {
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [instance, setInstance] = useState("");

  useEffect(() => {
    api
      .instance()
      .then((i) => setInstance(i.name))
      .catch(() => undefined);
  }, []);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      onSignedIn(await api.login(username.trim(), password));
    } catch (x) {
      setError(x instanceof Error ? x.message : String(x));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="login">
      <form className="login-card" onSubmit={submit} data-own-sign-in>
        <div className="brand">
          <Logo />
          <b>Talaxia</b>
          <span className="prod">Data Quality</span>
          {instance && <span className="inst">{instance}</span>}
        </div>
        <label htmlFor="u">User name</label>
        <input id="u" autoComplete="username" value={username} onChange={(e) => setUsername(e.target.value)} autoFocus />
        <label htmlFor="pw">Password</label>
        <input id="pw" type="password" autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} />
        {error && <div className="error">{error}</div>}
        <button className="btn primary" disabled={busy || !username.trim() || !password}>
          {busy ? "Signing in…" : "Sign in"}
        </button>
        <p className="note">Data Quality has its own accounts: an administrator makes yours in Administration.</p>
      </form>
    </div>
  );
}
