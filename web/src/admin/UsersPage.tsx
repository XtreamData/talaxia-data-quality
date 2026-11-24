import { useCallback, useEffect, useState } from "react";
import { api, fullDate, shortDate, type Me, type UserView } from "../api";
import { Dialog } from "../Dialog";

/** Data Quality's own accounts: new user, change, enable or disable, reset the password. */
export function UsersPage({ me }: { me: Me }) {
  const [users, setUsers] = useState<UserView[] | null>(null);
  const [q, setQ] = useState("");
  const [edit, setEdit] = useState<UserView | "new" | null>(null);
  const [reset, setReset] = useState<UserView | null>(null);
  const [error, setError] = useState<string | null>(null);
  const load = useCallback(() => {
    api.users().then(setUsers).catch((e) => setError(e.message));
  }, []);
  useEffect(load, [load]);

  const shown = (users ?? []).filter((u) => {
    const s = q.trim().toLowerCase();
    return !s || u.username.toLowerCase().includes(s) || u.displayName.toLowerCase().includes(s) || (u.email ?? "").toLowerCase().includes(s);
  });

  return (
    <div className="page">
      <div className="page-head">
        <div>
          <h1>Users</h1>
          <div className="muted small">Data Quality's own accounts. Roles in projects are given in Projects.</div>
        </div>
        <div className="actions">
          <input type="search" placeholder="Search users" aria-label="Search users" value={q} onChange={(e) => setQ(e.target.value)} style={{ width: 240 }} />
          <button className="btn primary" onClick={() => setEdit("new")}>
            New user…
          </button>
        </div>
      </div>
      {error && <div className="error">{error}</div>}
      <div className="card" style={{ overflow: "auto" }}>
        <table className="list">
          <thead>
            <tr>
              <th>User</th>
              <th>E-mail</th>
              <th>Administrator</th>
              <th>Status</th>
              <th>Last sign-in</th>
              <th>Created</th>
              <th></th>
            </tr>
          </thead>
          <tbody>
            {shown.map((u) => (
              <tr key={u.id}>
                <td>
                  <b>{u.displayName}</b> <span className="faint small">{u.username}</span>
                  {u.username === me.username && <span className="pill"> you</span>}
                </td>
                <td>{u.email ?? ""}</td>
                <td>{u.admin ? <span className="pill admin">Administrator</span> : ""}</td>
                <td>{u.enabled ? <span className="status ok">Enabled</span> : <span className="status none">Disabled</span>}</td>
                <td title={fullDate(u.lastSignIn)}>{shortDate(u.lastSignIn)}</td>
                <td title={fullDate(u.createdAt)}>{shortDate(u.createdAt)}</td>
                <td style={{ textAlign: "right" }}>
                  <button className="btn small" onClick={() => setEdit(u)}>
                    Edit…
                  </button>{" "}
                  <button className="btn small" onClick={() => setReset(u)}>
                    Reset password…
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {edit && <UserDialog user={edit === "new" ? undefined : edit} self={edit !== "new" && edit.username === me.username} onClose={() => setEdit(null)} onSaved={() => { setEdit(null); load(); }} />}
      {reset && <ResetDialog user={reset} onClose={() => setReset(null)} />}
    </div>
  );
}

function UserDialog({ user, self, onClose, onSaved }: { user?: UserView; self: boolean; onClose: () => void; onSaved: () => void }) {
  const [username, setUsername] = useState(user?.username ?? "");
  const [displayName, setDisplayName] = useState(user?.displayName ?? "");
  const [email, setEmail] = useState(user?.email ?? "");
  const [admin, setAdmin] = useState(user?.admin ?? false);
  const [enabled, setEnabled] = useState(user?.enabled ?? true);
  const [password, setPassword] = useState("");
  const [error, setError] = useState<string | null>(null);

  const save = async () => {
    setError(null);
    try {
      if (user) await api.updateUser(user.id, { displayName, email, admin, enabled });
      else await api.createUser({ username: username.trim(), displayName: displayName.trim(), email: email.trim() || undefined, password, admin });
      onSaved();
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  };

  return (
    <Dialog
      title={user ? "Edit user" : "New user"}
      sub={user?.username}
      width={540}
      onClose={onClose}
      foot={
        <>
          <span className="grow" />
          <button className="btn" onClick={onClose}>
            Cancel
          </button>
          <button className="btn primary" onClick={save} disabled={user ? false : !username.trim() || password.length < 10}>
            {user ? "Save" : "Create user"}
          </button>
        </>
      }
    >
      <div className="form">
        {!user && (
          <>
            <label htmlFor="u-name">User name</label>
            <input id="u-name" value={username} onChange={(e) => setUsername(e.target.value)} />
          </>
        )}
        <label htmlFor="u-display">Display name</label>
        <input id="u-display" value={displayName} onChange={(e) => setDisplayName(e.target.value)} placeholder={username} />
        <label htmlFor="u-email">E-mail</label>
        <input id="u-email" value={email} onChange={(e) => setEmail(e.target.value)} />
        {!user && (
          <>
            <label htmlFor="u-pw">Password</label>
            <input id="u-pw" type="password" autoComplete="new-password" value={password} onChange={(e) => setPassword(e.target.value)} />
            <span />
            <span className="note">At least 10 characters. The user changes it after signing in.</span>
          </>
        )}
        <span />
        <label className="check">
          <input type="checkbox" checked={admin} disabled={self} onChange={(e) => setAdmin(e.target.checked)} />
          Administrator: users, projects, settings, and every project
        </label>
        {user && (
          <>
            <span />
            <label className="check">
              <input type="checkbox" checked={enabled} disabled={self} onChange={(e) => setEnabled(e.target.checked)} />
              Enabled (a disabled user is signed out at once)
            </label>
          </>
        )}
      </div>
      {error && <div className="error">{error}</div>}
    </Dialog>
  );
}

function ResetDialog({ user, onClose }: { user: UserView; onClose: () => void }) {
  const [password, setPassword] = useState("");
  const [done, setDone] = useState(false);
  const [error, setError] = useState<string | null>(null);
  return (
    <Dialog
      title="Reset password"
      sub={user.username}
      width={480}
      onClose={onClose}
      foot={
        <>
          <span className="grow" />
          <button className="btn" onClick={onClose}>
            {done ? "Close" : "Cancel"}
          </button>
          {!done && (
            <button
              className="btn primary"
              disabled={password.length < 10}
              onClick={async () => {
                try {
                  await api.resetPassword(user.id, password);
                  setDone(true);
                } catch (e) {
                  setError(e instanceof Error ? e.message : String(e));
                }
              }}
            >
              Set password
            </button>
          )}
        </>
      }
    >
      {done ? (
        <div className="okbox">The new password is set. Give it to {user.displayName}, who changes it after signing in.</div>
      ) : (
        <div className="form">
          <label htmlFor="r-pw">New password</label>
          <input id="r-pw" type="password" autoComplete="new-password" value={password} onChange={(e) => setPassword(e.target.value)} />
          <span />
          <span className="note">At least 10 characters.</span>
        </div>
      )}
      {error && <div className="error">{error}</div>}
    </Dialog>
  );
}
