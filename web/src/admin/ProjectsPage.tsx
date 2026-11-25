import { useCallback, useEffect, useState } from "react";
import { api, fullDate, ROLE_LABEL, shortDate, type Member, type ProjectRow, type Role, type UserView } from "../api";
import { Dialog } from "../Dialog";

/** Data Quality's projects (not linked to studio or Ops Center projects) and who works in them, as Data Steward or Viewer. */
export function ProjectsPage({ onChanged }: { onChanged: () => void }) {
  const [projects, setProjects] = useState<ProjectRow[] | null>(null);
  const [selected, setSelected] = useState<number | null>(null);
  const [dialog, setDialog] = useState<"new" | "edit" | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [showArchived, setShowArchived] = useState(false);

  const load = useCallback(() => {
    api
      .adminProjects()
      .then((p) => {
        setProjects(p);
        setSelected((s) => s ?? p.find((x) => !x.archived)?.id ?? null);
      })
      .catch((e) => setError(e.message));
  }, []);
  useEffect(load, [load]);

  const shown = (projects ?? []).filter((p) => showArchived || !p.archived);
  const current = projects?.find((p) => p.id === selected) ?? null;
  const changed = () => {
    load();
    onChanged();
  };

  return (
    <div className="page">
      <div className="page-head">
        <div>
          <h1>Projects</h1>
          <div className="muted small">Data Quality's own projects and who works in them. Not linked to studio or Ops Center projects.</div>
        </div>
        <div className="actions">
          <label className="check small">
            <input type="checkbox" checked={showArchived} onChange={(e) => setShowArchived(e.target.checked)} />
            Show archived
          </label>
          <button className="btn primary" onClick={() => setDialog("new")}>
            New project…
          </button>
        </div>
      </div>
      {error && <div className="error">{error}</div>}
      <div className="two">
        <section className="card" style={{ overflow: "auto" }}>
          {projects && shown.length === 0 ? (
            <div className="empty">No project yet. Create the first one.</div>
          ) : (
            <table className="list">
              <thead>
                <tr>
                  <th>Project</th>
                  <th className="num">Members</th>
                  <th className="num">Connections</th>
                  <th>Created</th>
                </tr>
              </thead>
              <tbody>
                {shown.map((p) => (
                  <tr key={p.id} className={`click ${p.id === selected ? "sel" : ""}`} onClick={() => setSelected(p.id)}>
                    <td>
                      <b>{p.name}</b> {p.archived && <span className="pill">archived</span>}
                    </td>
                    <td className="num">{p.members}</td>
                    <td className="num">{p.connections}</td>
                    <td title={fullDate(p.createdAt)}>
                      {shortDate(p.createdAt)} <span className="faint small">by {p.createdBy}</span>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </section>
        {current && <MembersPanel key={current.id} project={current} onEdit={() => setDialog("edit")} onChanged={changed} />}
      </div>
      {dialog && (
        <ProjectDialog
          project={dialog === "edit" ? current ?? undefined : undefined}
          onClose={() => setDialog(null)}
          onSaved={(id) => {
            setDialog(null);
            setSelected(id);
            changed();
          }}
        />
      )}
    </div>
  );
}

function MembersPanel({ project, onEdit, onChanged }: { project: ProjectRow; onEdit: () => void; onChanged: () => void }) {
  const [members, setMembers] = useState<Member[] | null>(null);
  const [users, setUsers] = useState<UserView[]>([]);
  const [adding, setAdding] = useState(false);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    api.members(project.id).then(setMembers).catch((e) => setError(e.message));
    api.users().then(setUsers).catch(() => undefined);
  }, [project.id]);

  const run = async (p: Promise<Member[]>) => {
    setError(null);
    try {
      setMembers(await p);
      onChanged();
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  };

  return (
    <section className="card">
      <div className="page-head" style={{ padding: "12px 14px" }}>
        <h2>{project.name}</h2>
        <span className="faint small">
          {members?.length ?? project.members} member{(members?.length ?? project.members) === 1 ? "" : "s"}
        </span>
        <div className="actions">
          <button className="btn small" onClick={onEdit}>
            Edit…
          </button>
          <button className="btn small" onClick={() => setAdding(true)}>
            Add member…
          </button>
        </div>
      </div>
      {project.description && <p className="muted small" style={{ margin: "0 14px 10px" }}>{project.description}</p>}
      {error && <div className="error" style={{ margin: "0 14px 10px" }}>{error}</div>}
      {members && members.length === 0 ? (
        <div className="empty">No member yet: add the project's Data Stewards and Viewers.</div>
      ) : (
        <table className="list">
          <thead>
            <tr>
              <th>User</th>
              <th>Role</th>
              <th></th>
            </tr>
          </thead>
          <tbody>
            {members?.map((m) => (
              <tr key={m.userId}>
                <td>
                  <b>{m.displayName}</b> <span className="faint small">{m.username}</span>
                  {!m.enabled && <span className="pill"> disabled</span>}
                </td>
                <td>
                  <select aria-label={`Role of ${m.displayName}`} value={m.role} onChange={(e) => run(api.setMember(project.id, m.userId, e.target.value as Role))}>
                    <option value="STEWARD">Data Steward</option>
                    <option value="VIEWER">Viewer</option>
                  </select>
                </td>
                <td style={{ textAlign: "right" }}>
                  <button className="btn small ghost" onClick={() => run(api.removeMember(project.id, m.userId))}>
                    Remove
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <div className="note" style={{ padding: "10px 14px" }}>
        {ROLE_LABEL.STEWARD}s manage connections and analyses and see the rows behind a figure. Viewers see results only. Administrators
        work in every project.
      </div>
      {adding && (
        <AddMember
          users={users.filter((u) => !members?.some((m) => m.userId === u.id))}
          onClose={() => setAdding(false)}
          onAdd={async (userId, role) => {
            await run(api.setMember(project.id, userId, role));
            setAdding(false);
          }}
        />
      )}
    </section>
  );
}

function AddMember({ users, onClose, onAdd }: { users: UserView[]; onClose: () => void; onAdd: (userId: number, role: Role) => void }) {
  const [userId, setUserId] = useState<number | "">("");
  const [role, setRole] = useState<Role>("VIEWER");
  return (
    <Dialog
      title="Add member"
      width={480}
      onClose={onClose}
      foot={
        <>
          <span className="grow" />
          <button className="btn" onClick={onClose}>
            Cancel
          </button>
          <button className="btn primary" disabled={userId === ""} onClick={() => userId !== "" && onAdd(userId, role)}>
            Add
          </button>
        </>
      }
    >
      <div className="form">
        <label htmlFor="m-user">User</label>
        <select id="m-user" value={userId} onChange={(e) => setUserId(e.target.value ? Number(e.target.value) : "")}>
          <option value="">Choose a user…</option>
          {users.map((u) => (
            <option key={u.id} value={u.id}>
              {u.displayName} ({u.username}){u.enabled ? "" : ", disabled"}
            </option>
          ))}
        </select>
        <label htmlFor="m-role">Role</label>
        <select id="m-role" value={role} onChange={(e) => setRole(e.target.value as Role)}>
          <option value="STEWARD">Data Steward</option>
          <option value="VIEWER">Viewer</option>
        </select>
      </div>
      {users.length === 0 && <div className="note">Every user is a member already. New users are made in Users.</div>}
    </Dialog>
  );
}

function ProjectDialog({ project, onClose, onSaved }: { project?: ProjectRow; onClose: () => void; onSaved: (id: number) => void }) {
  const [name, setName] = useState(project?.name ?? "");
  const [description, setDescription] = useState(project?.description ?? "");
  const [archived, setArchived] = useState(project?.archived ?? false);
  const [error, setError] = useState<string | null>(null);
  const save = async () => {
    setError(null);
    try {
      const p = project
        ? await api.updateProject(project.id, { name: name.trim(), description: description.trim(), archived })
        : await api.createProject(name.trim(), description.trim());
      onSaved(p.id);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  };
  return (
    <Dialog
      title={project ? "Edit project" : "New project"}
      width={520}
      onClose={onClose}
      foot={
        <>
          <span className="grow" />
          <button className="btn" onClick={onClose}>
            Cancel
          </button>
          <button className="btn primary" onClick={save} disabled={!name.trim()}>
            {project ? "Save" : "Create project"}
          </button>
        </>
      }
    >
      <div className="form">
        <label htmlFor="p-name">Name</label>
        <input id="p-name" value={name} onChange={(e) => setName(e.target.value)} />
        <label htmlFor="p-desc">Description</label>
        <textarea id="p-desc" rows={3} value={description} onChange={(e) => setDescription(e.target.value)} />
        {project && (
          <>
            <span />
            <label className="check">
              <input type="checkbox" checked={archived} onChange={(e) => setArchived(e.target.checked)} />
              Archived: hidden from its members, kept for administrators
            </label>
          </>
        )}
      </div>
      {error && <div className="error">{error}</div>}
    </Dialog>
  );
}
