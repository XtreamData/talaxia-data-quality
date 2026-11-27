import { useCallback, useEffect, useRef, useState } from "react";
import { api, ROLE_LABEL, type AnalysisRow, type Me, type MyProject } from "./api";
import { AnalysisPage } from "./analyses/AnalysisPage";
import { kindIcon, kindLabel, NewAnalysisFlow } from "./analyses/Relations";
import { PatternsPage } from "./analyses/PatternsPage";
import { RulesPage } from "./analyses/RulesPage";
import { AboutDialog } from "./AboutDialog";
import { AdminPages } from "./admin/AdminPages";
import { ConnectionPage } from "./ConnectionPage";
import { ConnectionsPage } from "./ConnectionsPage";
import { ChartIcon, DbIcon, FolderIcon, HomeIcon, Logo } from "./icons";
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
  const [analyses, setAnalyses] = useState<AnalysisRow[] | null>(null);
  const [newAnalysis, setNewAnalysis] = useState(false);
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

  const loadAnalyses = useCallback(() => {
    if (!project) return;
    api.analyses(project.id).then((l) => setAnalyses(l.analyses)).catch(() => setAnalyses([]));
  }, [project]);
  useEffect(() => {
    setAnalyses(null);
    loadAnalyses();
  }, [loadAnalyses]);
  useEffect(() => {
    window.addEventListener("dq-analyses-changed", loadAnalyses);
    return () => window.removeEventListener("dq-analyses-changed", loadAnalyses);
  }, [loadAnalyses]);
  const folders = folderList(analyses ?? []);
  const [patternCounts, setPatternCounts] = useState<{ system: number; project: number } | null>(null);
  useEffect(() => {
    if (!project) return;
    const load = () => api.patterns(project.id).then((l) => setPatternCounts({ system: l.system.length, project: l.project.length })).catch(() => undefined);
    load();
    window.addEventListener("hashchange", load);
    return () => window.removeEventListener("hashchange", load);
  }, [project]);

  const [ruleCounts, setRuleCounts] = useState<{ installation: number; project: number } | null>(null);
  useEffect(() => {
    if (!project) return;
    const load = () => api.rules(project.id).then((l) => setRuleCounts({ installation: l.installation.length, project: l.project.length })).catch(() => undefined);
    load();
    window.addEventListener("dq-rules-changed", load);
    return () => window.removeEventListener("dq-rules-changed", load);
  }, [project]);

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
    page = <ProjectHome project={project} onNewAnalysis={() => setNewAnalysis(true)} />;
  } else if (route.page === "analysis") {
    page = <AnalysisPage project={project} analysisId={route.analysis} tab={route.tab} runId={route.run} folders={folders} />;
  } else if (route.page === "connections") {
    page = <ConnectionsPage project={project} onChanged={(n) => setConnectionCount(n)} />;
  } else if (route.page === "patterns") {
    page = <PatternsPage project={project} selected={route.pattern} />;
  } else if (route.page === "rules") {
    page = <RulesPage project={project} admin={me.admin} selected={route.rule} />;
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
                  {steward && (
                    <button className="btn small" onClick={() => setNewAnalysis(true)}>
                      New analysis…
                    </button>
                  )}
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
                    <li>
                      <a href={href({ page: "home", project: project.id })} className="">
                        <FolderIcon />
                        Analyses
                        {analyses && <span className="count">{analyses.length}</span>}
                      </a>
                    </li>
                    {analyses && <Tree rows={analyses} project={project.id} current={route.page === "analysis" ? route.analysis : null} />}
                    <li>
                      <span className="tree-folder">
                        <FolderIcon />
                        Libraries
                      </span>
                    </li>
                    <li>
                      <a href={href({ page: "patterns", project: project.id })} style={{ paddingLeft: 24 }}
                        className={route.page === "patterns" && !route.pattern ? "sel" : ""}>
                        <FolderIcon />
                        Patterns
                        {patternCounts && <span className="count">{patternCounts.system + patternCounts.project}</span>}
                      </a>
                    </li>
                    <li>
                      <a href={href({ page: "patterns", project: project.id, pattern: "sys:internet/Email Address" })} style={{ paddingLeft: 40 }}
                        className={route.page === "patterns" && route.pattern?.startsWith("sys:") ? "sel" : ""}>
                        🔒 System patterns
                        {patternCounts && <span className="count">{patternCounts.system}</span>}
                      </a>
                    </li>
                    <li>
                      <a href={href({ page: "patterns", project: project.id })} style={{ paddingLeft: 40 }}
                        className={route.page === "patterns" && route.pattern?.startsWith("p:") ? "sel" : ""}>
                        <span className="mono" style={{ color: "var(--ops)" }}>{"</>"}</span>
                        <span className="ellipsis">{project.name} patterns</span>
                        {patternCounts && <span className="count">{patternCounts.project}</span>}
                      </a>
                    </li>
                    <li>
                      <a href={href({ page: "rules", project: project.id })} style={{ paddingLeft: 24 }} className={route.page === "rules" ? "sel" : ""}>
                        <FolderIcon />
                        Business rules
                        {ruleCounts && <span className="count">{ruleCounts.installation + ruleCounts.project}</span>}
                      </a>
                    </li>
                  </ul>
                </nav>
              </>
            )}
          </aside>
        )}
        <main className="main">{page}</main>
      </div>
      {newAnalysis && project && (
        <NewAnalysisFlow
          project={project.id}
          folders={folders}
          folder={route.page === "analysis" ? analyses?.find((a) => a.id === route.analysis)?.folder : undefined}
          onClose={() => setNewAnalysis(false)}
          onCreated={(a, ran) => {
            setNewAnalysis(false);
            loadAnalyses();
            go({ page: "analysis", project: project.id, analysis: a.id, tab: a.kind === "match" && !ran ? "matching" : "results" });
          }}
        />
      )}
      {dialog === "password" && <PasswordDialog onClose={() => setDialog(null)} />}
      {dialog === "about" && <AboutDialog onClose={() => setDialog(null)} />}
    </div>
  );
}

/** Every folder the project's analyses are in, with the folders above them. */
function folderList(rows: AnalysisRow[]): string[] {
  const out = new Set<string>();
  for (const r of rows) {
    const parts = r.folder ? r.folder.split("/") : [];
    for (let k = 1; k <= parts.length; k++) out.add(parts.slice(0, k).join("/"));
  }
  return [...out].sort((a, b) => a.localeCompare(b));
}

/** The analyses under the Analyses folder: subfolders first, then the analyses, by name. */
function Tree({ rows, project, current }: { rows: AnalysisRow[]; project: number; current: number | null }) {
  const items: { key: string; depth: number; folder?: string; row?: AnalysisRow }[] = [];
  const walk = (path: string, depth: number) => {
    const prefix = path ? path + "/" : "";
    const sub = new Set<string>();
    for (const r of rows) {
      if (r.folder !== path && r.folder.startsWith(prefix)) sub.add(r.folder.slice(prefix.length).split("/")[0]);
    }
    for (const f of [...sub].sort((a, b) => a.localeCompare(b))) {
      items.push({ key: `f:${prefix}${f}`, depth, folder: f });
      walk(prefix + f, depth + 1);
    }
    for (const r of rows.filter((x) => x.folder === path).sort((a, b) => a.name.localeCompare(b.name))) items.push({ key: `a:${r.id}`, depth, row: r });
  };
  walk("", 1);
  return (
    <>
      {items.map((i) =>
        i.row ? (
          <li key={i.key}>
            <a
              href={href({ page: "analysis", project, analysis: i.row.id, tab: "results" })}
              className={current === i.row.id ? "sel" : ""}
              style={{ paddingLeft: 8 + i.depth * 16 }}
              title={`${kindLabel(i.row.kind)} · ${i.row.connectionName} · ${i.row.table}`}
            >
              {!i.row.kind || i.row.kind === "column" ? <ChartIcon /> : <span className="kind-glyph" aria-hidden="true">{kindIcon(i.row.kind)}</span>}
              <span className="ellipsis">{i.row.name}</span>
            </a>
          </li>
        ) : (
          <li key={i.key}>
            <span className="tree-folder" style={{ paddingLeft: 8 + i.depth * 16 }}>
              <FolderIcon />
              {i.folder}
            </span>
          </li>
        ),
      )}
    </>
  );
}
