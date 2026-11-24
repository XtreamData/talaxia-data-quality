import { useCallback, useEffect, useRef, useState } from "react";
import { api, ROLE_LABEL, type Me, type MyProject } from "./api";
import { AboutDialog } from "./AboutDialog";
import { AdminPages } from "./admin/AdminPages";
import { ConnectionPage } from "./ConnectionPage";
import { ConnectionsPage } from "./ConnectionsPage";
import { DbIcon, HomeIcon, Logo } from "./icons";
import { PasswordDialog } from "./PasswordDialog";
import { ProjectHome } from "./ProjectHome";
import { go, href, lastProject, rememberProject, useRoute } from "./route";

/** The frame: the top bar with the user menu, the Explorer (or the Administration menu), the page. */
export function Shell({ me, onMeChanged, onSignedOut }: { me: Me; onMeChanged: (m: Me) => void; onSignedOut: () => void }) {
  const route = useRoute();
  const [projects, setProjects] = useState<MyProject[] | null>(null);
  const [instance, setInstance] = useState({ name: "", studioLink: "" });
  const [menu, setMenu] = useState(false);
  const [dialog, setDialog] = useState<"password" | "about" | null>(null);
  const [connectionCount, setConnectionCount] = useState<number | null>(null);
  const menuRef = useRef<HTMLDivElement>(null);

  const loadProjects = useCallback(() => {
    api.projects().then(setProjects).catch(() => setProjects([]));
  }, []);
  useEffect(loadProjects, [loadProjects]);
  useEffect(() => {
    const load = () => api.instance().then(setInstance).catch(() => undefined);
    load();
    document.title = "Talaxia Data Quality";
    window.addEventListener("dq-instance-changed", load);
    return () => window.removeEventListener("dq-instance-changed", load);
  }, []);
  useEffect(() => {
    if (!menu) return;
    const close = (e: MouseEvent) => {
      if (menuRef.current && !menuRef.current.contains(e.target as Node)) setMenu(false);
    };
    document.addEventListener("mousedown", close);
    return () => document.removeEventListener("mousedown", close);
  }, [menu]);

  const projectId = "project" in route ? route.project : null;
  const project = projects?.find((p) => p.id === projectId) ?? null;

  // the start: the project last opened, else the first; an administrator with none goes to Administration
  useEffect(() => {
    if (route.page !== "start" || projects === null) return;
    const last = lastProject();
    const p = projects.find((x) => x.id === last) ?? projects[0];
    if (p) go({ page: "home", project: p.id });
    else if (me.admin) go({ page: "admin", tab: "projects" });
  }, [route, projects, me.admin]);

  useEffect(() => {
    if (projectId !== null) rememberProject(projectId);
  }, [projectId]);

  const steward = project ? project.role !== "VIEWER" : false;
  useEffect(() => {
    setConnectionCount(null);
    if (project && steward) api.connections(project.id).then((c) => setConnectionCount(c.length)).catch(() => undefined);
  }, [project, steward, route]);

  const signOut = async () => {
    try {
      await api.logout();
    } finally {
      onSignedOut();
    }
  };

  let page;
  if (route.page === "admin") {
    page = <AdminPages tab={route.tab} me={me} onProjectsChanged={loadProjects} onMeChanged={onMeChanged} />;
  } else if (projects === null) {
    page = null;
  } else if (route.page === "start" || !project) {
    page = (
      <div className="page">
        <div className="card empty">
          {projects.length === 0 ? (
            <>
              <h2>You are not in a project yet</h2>
              <p>{me.admin ? "Create one in Administration › Projects." : "An administrator adds you to a project, as a Data Steward or a Viewer."}</p>
              {me.admin && (
                <a className="btn primary" href={href({ page: "admin", tab: "projects" })}>
                  Projects…
                </a>
              )}
            </>
          ) : (
            <p>There is no such project, or you are not a member of it.</p>
          )}
        </div>
      </div>
    );
  } else if (route.page === "home") {
    page = <ProjectHome project={project} />;
  } else if (route.page === "connections") {
    page = <ConnectionsPage project={project} onChanged={(n) => setConnectionCount(n)} />;
  } else {
    page = <ConnectionPage project={project} connectionId={route.connection} />;
  }

  return (
    <div className="app">
      <header className="topbar">
        <a className="brand" href="#/">
          <Logo />
          <b>Talaxia</b>
          <span className="prod">Data Quality</span>
          {instance.name && <span className="inst">{instance.name}</span>}
        </a>
        <div className="user-menu" ref={menuRef}>
          <button className="user-button" aria-haspopup="menu" aria-expanded={menu} onClick={() => setMenu(!menu)}>
            <span className="avatar" aria-hidden="true">
              {me.displayName.slice(0, 1).toUpperCase()}
            </span>
            <span>{me.displayName}</span>
            {me.admin ? <span className="pill admin">Administrator</span> : project && <span className={`pill ${steward ? "steward" : ""}`}>{ROLE_LABEL[project.role]}</span>}
          </button>
          {menu && (
            <div className="menu" role="menu" onClick={() => setMenu(false)}>
              {me.admin && (
                <a role="menuitem" href={href({ page: "admin", tab: "users" })}>
                  Administration
                </a>
              )}
              {instance.studioLink && (
                <a role="menuitem" href={instance.studioLink} target="_blank" rel="noreferrer">
                  Talaxia Web Studio ↗
                </a>
              )}
              <button role="menuitem" onClick={() => setDialog("password")}>
                Change password
              </button>
              <button role="menuitem" onClick={() => setDialog("about")}>
                About Data Quality
              </button>
              <hr />
              <button role="menuitem" onClick={signOut}>
                Sign out
              </button>
            </div>
          )}
        </div>
      </header>
      <div className="work">
        {route.page === "admin" ? (
          <nav className="adminnav" aria-label="Administration">
            <div className="h">Administration</div>
            {(["users", "projects", "settings", "audit"] as const).map((t) => (
              <a key={t} href={href({ page: "admin", tab: t })} className={route.tab === t ? "on" : ""} aria-current={route.tab === t ? "page" : undefined}>
                {{ users: "Users", projects: "Projects", settings: "Settings", audit: "Audit log" }[t]}
              </a>
            ))}
            <a href="#/" style={{ marginTop: 12 }} className="small">
              ← Back to the projects
            </a>
          </nav>
        ) : (
          <aside className="explorer" aria-label="Explorer">
            <div className="picker">
              <label htmlFor="proj">Project</label>
              <select
                id="proj"
                value={project?.id ?? ""}
                onChange={(e) => go({ page: "home", project: Number(e.target.value) })}
                disabled={!projects || projects.length === 0}
              >
                {!project && <option value="">{projects && projects.length ? "Choose a project" : "No project"}</option>}
                {projects?.map((p) => (
                  <option key={p.id} value={p.id}>
                    {p.name}
                  </option>
                ))}
              </select>
            </div>
            {project && (
              <>
                <div className="pane-head">
                  <span>Explorer</span>
                </div>
                <nav>
                  <ul className="tree">
                    <li>
                      <a href={href({ page: "home", project: project.id })} className={route.page === "home" ? "sel" : ""}>
                        <HomeIcon />
                        Home
                      </a>
                    </li>
                    {steward && (
                      <li>
                        <a
                          href={href({ page: "connections", project: project.id })}
                          className={route.page === "connections" || route.page === "connection" ? "sel" : ""}
                        >
                          <DbIcon />
                          Connections
                          {connectionCount !== null && <span className="count">{connectionCount}</span>}
                        </a>
                      </li>
                    )}
                  </ul>
                </nav>
              </>
            )}
          </aside>
        )}
        <main className="main">{page}</main>
      </div>
      {dialog === "password" && <PasswordDialog onClose={() => setDialog(null)} />}
      {dialog === "about" && <AboutDialog onClose={() => setDialog(null)} />}
    </div>
  );
}
