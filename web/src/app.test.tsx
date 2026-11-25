import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import { App } from "./App";
import { bodyOf, ConnectionDialog, draftOf, knownUrl } from "./ConnectionDialog";
import { parse } from "./route";
import { details } from "./admin/AuditPage";
import type { Catalog } from "./api";

const CATALOG: Catalog = {
  databases: [
    { id: "postgresql", label: "PostgreSQL", flavour: "PostgreSQL", port: 5432, urlTemplate: "jdbc:postgresql://{host}:{port}/{database}",
      driver: "org.postgresql:postgresql:42.7.11", driverClass: "org.postgresql.Driver", databaseLabel: "Database" },
    { id: "oracle", label: "Oracle", flavour: "Oracle", port: 1521, urlTemplate: "jdbc:oracle:thin:@//{host}:{port}/{database}",
      driver: "com.oracle.database.jdbc:ojdbc8:19.3.0.0", driverClass: "oracle.jdbc.OracleDriver", databaseLabel: "Service name" },
  ],
  presets: [
    { id: "jtds", label: "Microsoft SQL Server (jTDS)", url: "jdbc:jtds:sqlserver://<host>:1433/<database>", driver: "net.sourceforge.jtds:jtds:1.3.1",
      driverClass: "net.sourceforge.jtds.jdbc.Driver", flavour: "Microsoft SQL Server" },
  ],
  flavours: [
    { id: "PostgreSQL", label: "PostgreSQL", regex: true },
    { id: "Oracle", label: "Oracle", regex: true },
    { id: "Microsoft SQL Server", label: "Microsoft SQL Server", regex: false },
    { id: "SQL", label: "Generic SQL", regex: false },
  ],
};

type Handler = (method: string, body: unknown) => { status: number; body?: unknown };
let routes: Record<string, Handler> = {};

beforeEach(() => {
  routes = {};
  vi.stubGlobal(
    "fetch",
    vi.fn(async (input: string, init?: RequestInit) => {
      const path = input.split("?")[0];
      const h = routes[path];
      const r = h ? h(init?.method ?? "GET", init?.body ? JSON.parse(init.body as string) : undefined) : { status: 404, body: { detail: "nothing" } };
      return new Response(r.body === undefined ? null : JSON.stringify(r.body), { status: r.status, headers: { "Content-Type": "application/json" } });
    }),
  );
});
afterEach(() => {
  vi.unstubAllGlobals();
  window.location.hash = "";
});

describe("routes", () => {
  test("pages from the hash", () => {
    expect(parse("#/p/12")).toEqual({ page: "home", project: 12 });
    expect(parse("#/p/12/connections")).toEqual({ page: "connections", project: 12 });
    expect(parse("#/p/12/connections/3")).toEqual({ page: "connection", project: 12, connection: 3 });
    expect(parse("#/admin/audit")).toEqual({ page: "admin", tab: "audit" });
    expect(parse("#/p/12/analyses/5")).toEqual({ page: "analysis", project: 12, analysis: 5, tab: "results" });
    expect(parse("#/p/12/analyses/5/indicators")).toEqual({ page: "analysis", project: 12, analysis: 5, tab: "indicators" });
    expect(parse("#/p/12/analyses/5/runs/9")).toEqual({ page: "analysis", project: 12, analysis: 5, tab: "results", run: 9 });
    expect(parse("#/admin/nothing")).toEqual({ page: "admin", tab: "users" });
    expect(parse("")).toEqual({ page: "start" });
  });
});

describe("the audit log's details", () => {
  test("readable pairs, changes as from → to", () => {
    expect(details({ instanceName: { from: "", to: "Acme production" }, queriesPerAnalysis: { from: 4, to: 6 } })).toBe(
      "instanceName: (empty) → Acme production · queriesPerAnalysis: 4 → 6",
    );
    expect(details({ role: "STEWARD", user: "maria.lind" })).toBe("role: STEWARD · user: maria.lind");
    expect(details(undefined)).toBe("");
  });
});

describe("the connection dialog's values", () => {
  test("a known database's URL, as the server makes it", () => {
    const d = { ...draftOf(), host: "crm-db", database: "crm" };
    expect(knownUrl(CATALOG, d)).toBe("jdbc:postgresql://crm-db:5432/crm");
    expect(knownUrl(CATALOG, { ...d, databaseType: "oracle", port: "1522", database: "" })).toBe("jdbc:oracle:thin:@//crm-db:1522/<service name>");
  });

  test("the body: only the form's own fields, and the password only when it is changed", () => {
    const known = bodyOf({ ...draftOf(), name: " crm ", host: "h", port: "5433", database: "d", url: "jdbc:x" }, undefined);
    expect(known).toMatchObject({ name: "crm", form: "KNOWN", host: "h", port: 5433, database: "d" });
    expect(known.url).toBeUndefined();
    expect("password" in known && known.password === undefined).toBe(true);
    const jdbc = bodyOf({ ...draftOf(), form: "JDBC", name: "w", url: "jdbc:db2://h/D", driver: "a:b:1", driverClass: "x.Y", flavour: "DB2" }, "");
    expect(jdbc).toMatchObject({ form: "JDBC", url: "jdbc:db2://h/D", driver: "a:b:1", flavour: "DB2", password: "" });
    expect(jdbc.host).toBeUndefined();
  });

  test("a flavour without regular expressions says pattern matching runs in Data Quality", async () => {
    routes["/api/catalog"] = () => ({ status: 200, body: CATALOG });
    routes["/api/drivers"] = () => ({ status: 200, body: { studio: { ok: false, message: "TALAXIA_DQ_TOKEN is not set" }, drivers: [] } });
    render(<ConnectionDialog projectId={1} onClose={() => undefined} onSaved={() => undefined} />);
    await screen.findByRole("option", { name: "PostgreSQL" });
    expect(screen.getByTestId("coverage")).toHaveTextContent("the database matches the regular expressions");
    expect(screen.getByText("Still needed: a name.")).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText("Name"), "sales_mssql");
    await userEvent.click(screen.getByRole("button", { name: "Generic JDBC" }));
    await userEvent.selectOptions(screen.getByLabelText("Start from"), "jtds");
    expect(screen.getByLabelText("JDBC URL")).toHaveValue("jdbc:jtds:sqlserver://<host>:1433/<database>");
    expect(screen.getByTestId("coverage")).toHaveTextContent("Pattern matching runs in Data Quality");
    // the placeholders must go before saving; the studio's problem is said
    expect(screen.getByText("Still needed: the parts of the URL in angle brackets.")).toBeInTheDocument();
    expect(screen.getByText("TALAXIA_DQ_TOKEN is not set")).toBeInTheDocument();
  });
});

describe("the app", () => {
  test("signing in opens the project last used, or the first", async () => {
    let signedIn = false;
    routes["/api/auth/me"] = () => (signedIn ? { status: 200, body: { id: 2, username: "sam", displayName: "Sam", admin: false } } : { status: 401 });
    routes["/api/instance"] = () => ({ status: 200, body: { name: "Acme production", studioLink: "" } });
    routes["/api/auth/csrf"] = () => ({ status: 200, body: {} });
    routes["/api/auth/login"] = (_m, b) => {
      const ok = (b as { password: string }).password === "password-123";
      signedIn = ok;
      return ok ? { status: 200, body: { id: 2, username: "sam", displayName: "Sam", admin: false } } : { status: 401, body: { detail: "Wrong user name or password, or the account is disabled." } };
    };
    routes["/api/projects"] = () => ({ status: 200, body: [{ id: 7, name: "Customer 360", role: "STEWARD" }] });
    routes["/api/projects/7"] = () => ({
      status: 200,
      body: { id: 7, name: "Customer 360", archived: false, role: "STEWARD", connections: 0, members: [{ userId: 2, username: "sam", displayName: "Sam", enabled: true, role: "STEWARD", addedAt: "2026-11-24T10:00:00Z", addedBy: "admin" }] },
    });
    routes["/api/projects/7/connections"] = () => ({ status: 200, body: [] });
    routes["/api/projects/7/analyses"] = () => ({ status: 200, body: { analyses: [], runs: { total: 0, succeeded: 0, failed: 0, running: 0 } } });

    render(<App />);
    expect(await screen.findByText("Acme production")).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText("User name"), "sam");
    await userEvent.type(screen.getByLabelText("Password"), "wrong-pass");
    await userEvent.click(screen.getByRole("button", { name: "Sign in" }));
    expect(await screen.findByText("Wrong user name or password, or the account is disabled.")).toBeInTheDocument();

    await userEvent.clear(screen.getByLabelText("Password"));
    await userEvent.type(screen.getByLabelText("Password"), "password-123");
    await userEvent.click(screen.getByRole("button", { name: "Sign in" }));
    await waitFor(() => expect(window.location.hash).toBe("#/p/7"));
    expect(await screen.findByRole("heading", { name: "Customer 360" })).toBeInTheDocument();
    expect(within(screen.getByRole("complementary", { name: "Explorer" })).getByRole("link", { name: /Connections/ })).toBeInTheDocument();
    expect(screen.getAllByText("Data Steward").length).toBeGreaterThan(0);
    // no connection yet: New analysis waits for one
    expect(screen.getByText(/First add a connection in/)).toBeInTheDocument();
  });

  test("a Viewer sees no Connections in the Explorer", async () => {
    window.location.hash = "#/p/7";
    routes["/api/auth/me"] = () => ({ status: 200, body: { id: 3, username: "vic", displayName: "Vic", admin: false } });
    routes["/api/instance"] = () => ({ status: 200, body: { name: "", studioLink: "" } });
    routes["/api/projects"] = () => ({ status: 200, body: [{ id: 7, name: "Customer 360", role: "VIEWER" }] });
    routes["/api/projects/7"] = () => ({ status: 200, body: { id: 7, name: "Customer 360", archived: false, role: "VIEWER", connections: 2, members: [] } });
    routes["/api/projects/7/analyses"] = () => ({ status: 200, body: { analyses: [], runs: { total: 0, succeeded: 0, failed: 0, running: 0 } } });
    render(<App />);
    expect(await screen.findByRole("heading", { name: "Customer 360" })).toBeInTheDocument();
    expect(screen.queryByRole("link", { name: /Connections/ })).toBeNull();
    expect(screen.getByText("A Data Steward creates them; their results show here.")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "New analysis…" })).toBeNull();
  });
});
