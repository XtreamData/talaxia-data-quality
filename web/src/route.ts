import { useEffect, useState } from "react";

// Pages are addressed by the hash, so a page can be reloaded or bookmarked:
//   #/p/12                    a project's home
//   #/p/12/connections        its connections
//   #/p/12/connections/3      one connection
//   #/p/12/patterns[/ref]     the pattern library (a pattern: sys:folder/name or p:id)
//   #/p/12/rules[/ref]        the business rule libraries (a rule: i:id or p:id)
//   #/p/12/analyses/5         an analysis (its results), #/p/12/analyses/5/indicators (a tab), #/p/12/analyses/5/runs/9 (a run)
//   #/admin/users | projects | settings | audit

export type Route =
  | { page: "start" }
  | { page: "home"; project: number }
  | { page: "connections"; project: number }
  | { page: "connection"; project: number; connection: number }
  | { page: "analysis"; project: number; analysis: number; tab: AnalysisTab; run?: number }
  | { page: "patterns"; project: number; pattern?: string }
  | { page: "rules"; project: number; rule?: string }
  | { page: "admin"; tab: AdminTab };
export type AdminTab = "users" | "projects" | "settings" | "audit";
export type AnalysisTab = "results" | "matching" | "source" | "indicators" | "options" | "history";
const ANALYSIS_TABS: AnalysisTab[] = ["results", "matching", "source", "indicators", "options", "history"];

export function parse(hash: string): Route {
  const parts = hash.replace(/^#\/?/, "").split("/").filter(Boolean);
  if (parts[0] === "p" && /^\d+$/.test(parts[1] ?? "")) {
    const project = Number(parts[1]);
    if (parts[2] === "connections" && /^\d+$/.test(parts[3] ?? "")) return { page: "connection", project, connection: Number(parts[3]) };
    if (parts[2] === "connections") return { page: "connections", project };
    if (parts[2] === "patterns") return parts[3] ? { page: "patterns", project, pattern: decodeURIComponent(parts.slice(3).join("/")) } : { page: "patterns", project };
    if (parts[2] === "rules") return parts[3] ? { page: "rules", project, rule: decodeURIComponent(parts[3]) } : { page: "rules", project };
    if (parts[2] === "analyses" && /^\d+$/.test(parts[3] ?? "")) {
      const analysis = Number(parts[3]);
      if (parts[4] === "runs" && /^\d+$/.test(parts[5] ?? "")) return { page: "analysis", project, analysis, tab: "results", run: Number(parts[5]) };
      const tab = ANALYSIS_TABS.find((t) => t === parts[4]) ?? "results";
      return { page: "analysis", project, analysis, tab };
    }
    return { page: "home", project };
  }
  if (parts[0] === "admin") {
    const tab = (["users", "projects", "settings", "audit"] as AdminTab[]).find((t) => t === parts[1]) ?? "users";
    return { page: "admin", tab };
  }
  return { page: "start" };
}

export function href(r: Route): string {
  switch (r.page) {
    case "home":
      return `#/p/${r.project}`;
    case "connections":
      return `#/p/${r.project}/connections`;
    case "connection":
      return `#/p/${r.project}/connections/${r.connection}`;
    case "analysis":
      if (r.run) return `#/p/${r.project}/analyses/${r.analysis}/runs/${r.run}`;
      return `#/p/${r.project}/analyses/${r.analysis}${r.tab === "results" ? "" : "/" + r.tab}`;
    case "patterns":
      return `#/p/${r.project}/patterns${r.pattern ? "/" + encodeURIComponent(r.pattern) : ""}`;
    case "rules":
      return `#/p/${r.project}/rules${r.rule ? "/" + encodeURIComponent(r.rule) : ""}`;
    case "admin":
      return `#/admin/${r.tab}`;
    default:
      return "#/";
  }
}

export function go(r: Route) {
  window.location.hash = href(r);
}

export function useRoute(): Route {
  const [route, setRoute] = useState(() => parse(window.location.hash));
  useEffect(() => {
    const on = () => setRoute(parse(window.location.hash));
    window.addEventListener("hashchange", on);
    return () => window.removeEventListener("hashchange", on);
  }, []);
  return route;
}

/** The project last opened (per browser), to open it again. */
export function lastProject(): number | null {
  try {
    const v = window.localStorage.getItem("dq.project");
    return v && /^\d+$/.test(v) ? Number(v) : null;
  } catch {
    return null;
  }
}

export function rememberProject(id: number) {
  try {
    window.localStorage.setItem("dq.project", String(id));
  } catch {
    // private window: not remembered
  }
}
