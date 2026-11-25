import { useEffect, useState } from "react";

// Pages are addressed by the hash, so a page can be reloaded or bookmarked:
//   #/p/12                    a project's home
//   #/p/12/connections        its connections
//   #/p/12/connections/3      one connection
//   #/admin/users | projects | settings | audit

export type Route =
  | { page: "start" }
  | { page: "home"; project: number }
  | { page: "connections"; project: number }
  | { page: "connection"; project: number; connection: number }
  | { page: "admin"; tab: AdminTab };
export type AdminTab = "users" | "projects" | "settings" | "audit";

export function parse(hash: string): Route {
  const parts = hash.replace(/^#\/?/, "").split("/").filter(Boolean);
  if (parts[0] === "p" && /^\d+$/.test(parts[1] ?? "")) {
    const project = Number(parts[1]);
    if (parts[2] === "connections" && /^\d+$/.test(parts[3] ?? "")) return { page: "connection", project, connection: Number(parts[3]) };
    if (parts[2] === "connections") return { page: "connections", project };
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
