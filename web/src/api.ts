// Data Quality's API (/api, its own server). Session cookie sign-in; CSRF uses the cookie-to-header pattern
// (XSRF-TOKEN cookie -> X-XSRF-TOKEN header), as in the studio.

export interface Me {
  id: number;
  username: string;
  displayName: string;
  email?: string;
  admin: boolean;
}

/** ADMIN acts as a Data Steward in every project. */
export type Standing = "ADMIN" | "STEWARD" | "VIEWER";
export type Role = "STEWARD" | "VIEWER";
export const ROLE_LABEL: Record<Standing, string> = { ADMIN: "Administrator", STEWARD: "Data Steward", VIEWER: "Viewer" };

export interface MyProject {
  id: number;
  name: string;
  description?: string;
  role: Standing;
}
export interface Member {
  userId: number;
  username: string;
  displayName: string;
  enabled: boolean;
  role: Role;
  addedAt: string;
  addedBy: string;
}
export interface ProjectDetail {
  id: number;
  name: string;
  description?: string;
  archived: boolean;
  role: Standing;
  members: Member[];
  connections: number;
}

export type Form = "KNOWN" | "JDBC";
export interface Flavour {
  id: string;
  label: string;
  /** the database matches regular expressions; else Data Quality checks distinct values itself */
  regex: boolean;
}
export interface KnownDatabase {
  id: string;
  label: string;
  flavour: string;
  port: number;
  urlTemplate: string;
  driver: string;
  driverClass: string;
  databaseLabel: string;
}
export interface Preset {
  id: string;
  label: string;
  url: string;
  driver: string;
  driverClass: string;
  flavour: string;
}
export interface Catalog {
  databases: KnownDatabase[];
  presets: Preset[];
  flavours: Flavour[];
}
export interface DriverRow {
  coordinate: string;
  /** uploaded to the studio (Ops Center, Configuration > JDBC Drivers) */
  uploaded: boolean;
  /** already fetched into Data Quality */
  cached: boolean;
}
export interface Drivers {
  studio: { ok: boolean; message?: string };
  drivers: DriverRow[];
}

export interface ConnectionView {
  id: number;
  name: string;
  form: Form;
  databaseType?: string;
  host?: string;
  port?: number;
  database?: string;
  schema?: string;
  url: string;
  driver: string;
  driverClass: string;
  flavour: string;
  flavourLabel: string;
  regex: boolean;
  username?: string;
  hasPassword: boolean;
  label?: string;
  createdAt: string;
  createdBy: string;
  updatedAt: string;
  updatedBy: string;
  testedAt?: string;
  testOk?: boolean;
  testMessage?: string;
  /** analyses using it */
  usedBy: number;
}
/** What the dialog sends; for a change, password undefined keeps the stored one and "" removes it. */
export interface ConnectionBody {
  name: string;
  form: Form;
  databaseType?: string;
  host?: string;
  port?: number;
  database?: string;
  schema?: string;
  url?: string;
  driver?: string;
  driverClass?: string;
  flavour?: string;
  username?: string;
  password?: string;
  label?: string;
}
export interface TestResult {
  ok: boolean;
  message: string;
  product?: string;
  productVersion?: string;
  driverName?: string;
  driverVersion?: string;
  millis: number;
  /** true: the user can change tables (a warning); null: the database does not say */
  canWrite?: boolean | null;
}
export interface Containers {
  kind: "schema" | "catalog";
  names: string[];
  current?: string;
}
export interface Table {
  name: string;
  type: string;
  remarks?: string;
}
export type Kind = "TEXT" | "NUMBER" | "DATE" | "OTHER";
export interface Column {
  name: string;
  type: string;
  size: number;
  scale: number;
  nullable: boolean;
  remarks?: string;
  jdbcType: number;
  /** what the column holds: picks its indicators */
  kind: Kind;
  /** the column's default when the database gives a plain value */
  defaultValue?: string;
  /** part of the table's primary key */
  primaryKey?: boolean;
}

// ---------------------------------------------------------------------------------------------- analyses (DQ 0.2.0)

export interface IndicatorDef {
  id: string;
  group: string;
  label: string;
  description: string;
  kinds: Kind[];
  /** false: the connection's SQL flavour can't run it (reason says why) */
  available: boolean;
  reason?: string;
  /** worked out from these (inter-quartile range, range) */
  from: string[];
}
export interface IndicatorGroup {
  id: string;
  label: string;
  description: string;
  indicators: IndicatorDef[];
}
export interface IndicatorCatalog {
  flavour: string;
  groups: IndicatorGroup[];
  defaults: Record<Kind, string[]>;
  frequencyValues: number;
  /** regular expressions run in the database; false: Data Quality checks the column's distinct values itself */
  regexInDatabase: boolean;
}
export type PatternKind = "REGEX" | "SQL";
export interface PatternUse {
  analysisId: number;
  analysisName: string;
  column: string;
}
export interface PatternView {
  /** sys:<folder>/<name> or p:<id> */
  ref: string;
  name: string;
  folder: string;
  kind: PatternKind;
  description?: string;
  purpose?: string;
  /** language → expression; "SQL" is the generic one */
  expressions: Record<string, string>;
  system: boolean;
  id?: number;
  copiedFrom?: string;
  updatedAt?: string;
  updatedBy?: string;
  usedBy: PatternUse[];
}
export interface PatternLibrary {
  system: PatternView[];
  project: PatternView[];
}
export interface PatternBody {
  name: string;
  folder: string;
  kind: PatternKind;
  description?: string;
  expressions: Record<string, string>;
  copiedFrom?: string;
}
export type DrillKind = "null" | "blank" | "default" | "duplicate" | "unique" | "value" | "nomatch" | "notFound" | "nullKey" | "conflict" | "group" | "failed";
export interface DrillRequest {
  column: string;
  kind: DrillKind;
  indicator?: string;
  value?: string | null;
  isNull?: boolean;
  pattern?: string;
  allColumns?: boolean;
  /** a correlation group: one value per group column (null for a null) */
  parts?: (string | null)[];
}
export interface DrillRows {
  sql: string;
  columns: string[];
  rows: (string | null)[][];
  more: boolean;
  note?: string;
}
export interface ColumnDef {
  name: string;
  type: string;
  size?: number;
  scale?: number;
  nullable?: boolean;
  kind: Kind;
  defaultValue?: string | null;
  countsOnly?: boolean;
  indicators: string[];
  /** pattern references (sys:… or p:…), checked on the column */
  patterns?: string[];
}
export type AnalysisKind = "column" | "redundancy" | "dependency" | "match" | "correlation" | "rules";
/** A business rule's join: a second table, same connection or (connectionId set) another, paired on key columns. */
export interface RuleJoin {
  connectionId?: number | null;
  containerKind: ContainerKind;
  container?: string | null;
  table: string;
  columnsA: string[];
  columnsB: string[];
}
export interface RuleUse {
  analysisId: number;
  analysisName: string;
  projectId: number;
}
export interface RuleView {
  /** i:<id> (installation) or p:<id> (project) */
  ref: string;
  id: number;
  installation: boolean;
  name: string;
  folder: string;
  description?: string | null;
  criticality: number;
  condition?: string | null;
  join?: RuleJoin | null;
  copiedFrom?: string | null;
  updatedAt?: string;
  updatedBy?: string;
  usedBy: RuleUse[];
}
export interface RuleLibrary {
  installation: RuleView[];
  project: RuleView[];
}
export interface RuleBody {
  name: string;
  folder: string;
  description?: string | null;
  criticality: number;
  condition?: string | null;
  join?: RuleJoin | null;
  copiedFrom?: string | null;
}
export interface RuleTried {
  rows: number;
  met: number;
  failed: number;
  sql: string;
  columns: string[];
  failing: (string | null)[][];
}
export type Directions = "AB" | "BA" | "BOTH";
/** Table A is the analysis's table; table B may be on another connection; key columns paired in order. */
export interface Redundancy {
  connectionId: number;
  containerKind: ContainerKind;
  container?: string | null;
  table: string;
  columnsA: string[];
  columnsB: string[];
  directions: Directions;
}
export interface Pair {
  determinant: string;
  dependent: string;
}
export interface Dependency {
  pairs: Pair[];
  /** a null is a value; else rows with a null are skipped */
  includeNulls?: boolean;
}
export interface BlockingKey {
  column: string;
  function: string;
  /** first or last n characters */
  n?: number | null;
}
export type Nulls = "NONE" | "NULLS" | "ANY";
export interface RuleColumn {
  column: string;
  function: string;
  weight: number;
  nulls: Nulls;
}
export interface Rule {
  name: string;
  columns: RuleColumn[];
  threshold: number;
  confident: number;
}
export interface Match {
  keyColumns: string[];
  blocking: BlockingKey[];
  rules: Rule[];
  dateColumn?: string | null;
  sampleEvery?: number | null;
}
export interface MatchFunction {
  id: string;
  label: string;
  library: string;
  description: string;
  rule: boolean;
  blocking: boolean;
  needsN: boolean;
}
export interface MatchFunctions {
  libraries: Record<string, MatchFunction[]>;
}
export interface BlockSizes {
  rowsSampled: number;
  blocks: number;
  largest: number;
  notBlocked: number;
  blockLimit: number;
  sizes: FrequencyValue[];
  largestBlocks: FrequencyValue[];
}
export interface TryPair {
  a: Record<string, string | null>;
  b: Record<string, string | null>;
  score: number;
  rule: string;
  matched: boolean;
  confident: boolean;
  /** per rule, per column */
  similarities: number[][];
}
export interface TryResult {
  rows: number;
  pairsCompared: number;
  matched: number;
  review: number;
  groups: number;
  columns: string[];
  pairs: TryPair[];
}
export interface GroupPair {
  a: number;
  b: number;
  score: number;
  rule: number;
  confident: boolean;
}
export interface GroupRow {
  no: number;
  size: number;
  review: boolean;
  minScore: number;
  keys: (string | null)[][];
  pairs: GroupPair[];
}
export interface GroupPage {
  total: number;
  review: number;
  groups: GroupRow[];
}
export interface GroupRows {
  sql: string;
  columns: string[];
  rows: ((string | null)[] | null)[];
  master: number;
  pairs: { a: number; b: number; score: number; rule: string; confident: boolean; differs: string[] }[];
  note?: string;
}
export type CorrelationKind = "NOMINAL" | "NUMERIC" | "DATE";
export interface CorrelationItem {
  kind: CorrelationKind;
  groupBy: string[];
  /** the number (NUMERIC) or date (DATE) column */
  measure?: string | null;
  countsOnly?: boolean;
}
/** How results name a correlation: the group columns, then the measure, joined by ×. */
export const correlationKey = (i: CorrelationItem) => [...i.groupBy, ...(i.measure ? [i.measure] : [])].join(" \u00d7 ");
/** How results name a dependency. */
export const pairKey = (p: Pair) => `${p.determinant} \u2192 ${p.dependent}`;
export interface Definition {
  columns: ColumnDef[];
  rowFilter?: string | null;
  frequencyValues: number;
  redundancy?: Redundancy | null;
  dependency?: Dependency | null;
  match?: Match | null;
  correlation?: { items: CorrelationItem[] } | null;
  rules?: { refs: string[] } | null;
}
export type ContainerKind = "schema" | "catalog" | "none";
export interface AnalysisBody {
  name: string;
  folder: string;
  kind?: AnalysisKind;
  redundancy?: Redundancy;
  dependency?: Dependency;
  match?: Match;
  correlation?: { items: CorrelationItem[] };
  rules?: { refs: string[] };
  connectionId: number;
  containerKind: ContainerKind;
  container?: string | null;
  table: string;
  columns: ColumnDef[];
  rowFilter?: string | null;
  frequencyValues?: number;
}
export type RunStatus = "QUEUED" | "RUNNING" | "SUCCEEDED" | "FAILED" | "STOPPED";
export interface RunView {
  id: number;
  analysisId: number;
  version: number;
  status: RunStatus;
  startedBy: string;
  queuedAt: string;
  startedAt?: string;
  endedAt?: string;
  millis?: number;
  connectionName: string;
  flavour: string;
  product?: string;
  rowFilter?: string;
  rowCount?: number;
  /** percent of checked values that pass */
  score?: number;
  queriesTotal: number;
  queriesDone: number;
  queriesFailed: number;
  message?: string;
  stoppedBy?: string;
}
export interface AnalysisRow {
  id: number;
  name: string;
  folder: string;
  kind: AnalysisKind;
  connectionId: number;
  connectionName: string;
  connectionLabel?: string;
  flavourLabel?: string;
  containerKind: ContainerKind;
  container?: string;
  table: string;
  columns: number;
  version: number;
  updatedAt: string;
  updatedBy: string;
  lastRun?: RunView;
  /** the last 14 runs, oldest first */
  recent: RunStatus[];
}
export interface AnalysisList {
  analyses: AnalysisRow[];
  runs: { total: number; succeeded: number; failed: number; running: number };
}
export interface AnalysisView {
  id: number;
  name: string;
  folder: string;
  kind: AnalysisKind;
  connectionId: number;
  connectionName: string;
  connectionLabel?: string;
  flavour?: string;
  flavourLabel?: string;
  containerKind: ContainerKind;
  container?: string;
  table: string;
  definition: Definition;
  version: number;
  createdAt: string;
  createdBy: string;
  updatedAt: string;
  updatedBy: string;
  activeRun?: RunView;
}
export interface Result {
  /** "" for the table (row count) */
  column: string;
  indicator: string;
  value?: string | null;
  ok: boolean;
  error?: string;
  sql?: string;
  millis?: number;
}
export interface FrequencyValue {
  value?: string | null;
  isNull: boolean;
  /** Counts only: the value is not kept */
  hidden: boolean;
  count: number;
  /** more about the value: a correlation group's parts and statistics, a grid */
  extra?: Record<string, unknown> | null;
}
export interface RunDetail {
  run: RunView;
  analysisName: string;
  definition: Definition;
  results: Result[];
  values: Record<string, Record<string, FrequencyValue[]>>;
  /** per column, "" for the table */
  scores: Record<string, number>;
}

export interface UserView {
  id: number;
  username: string;
  displayName: string;
  email?: string;
  admin: boolean;
  enabled: boolean;
  createdAt: string;
  lastSignIn?: string;
}
export interface ProjectRow {
  id: number;
  name: string;
  description?: string;
  archived: boolean;
  createdAt: string;
  createdBy: string;
  members: number;
  stewards: number;
  connections: number;
}
export interface SettingDef {
  key: string;
  label: string;
  fallback: string | number;
  min: number;
  max: number;
}
export interface SettingsView {
  values: Record<string, string | number>;
  definitions: SettingDef[];
}
export interface AuditEvent {
  id: number;
  at: string;
  username?: string;
  action: string;
  ok: boolean;
  projectId?: number;
  targetType?: string;
  targetId?: string;
  targetName?: string;
  details?: Record<string, unknown>;
  ip?: string;
}
export interface Backup {
  file: string;
  size: number;
  madeAt: string;
}
export interface PartVersion {
  version: string;
  commit?: string;
  tag?: string;
  builtAt?: string;
  java?: string;
}

export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

function readCookie(name: string): string | null {
  const m = document.cookie.match(new RegExp("(?:^|; )" + name + "=([^;]*)"));
  return m ? decodeURIComponent(m[1]) : null;
}

async function request<T>(method: string, path: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = { Accept: "application/json" };
  if (body !== undefined) headers["Content-Type"] = "application/json";
  if (method !== "GET") {
    const token = readCookie("XSRF-TOKEN");
    if (token) headers["X-XSRF-TOKEN"] = token;
  }
  const res = await fetch(path, { method, headers, credentials: "same-origin", body: body === undefined ? undefined : JSON.stringify(body) });
  if (!res.ok) {
    let message = `The server answered ${res.status}.`;
    try {
      const p = await res.json();
      if (p && typeof p.detail === "string" && p.detail) message = p.detail;
    } catch {
      // no body
    }
    if (res.status === 401 && path !== "/api/auth/login" && path !== "/api/auth/me") window.dispatchEvent(new Event("dq-signed-out"));
    throw new ApiError(res.status, message);
  }
  if (res.status === 204) return undefined as T;
  const text = await res.text();
  return (text ? JSON.parse(text) : undefined) as T;
}

const enc = encodeURIComponent;

export const api = {
  csrf: () => request<unknown>("GET", "/api/auth/csrf"),
  login: async (username: string, password: string) => {
    await api.csrf();
    return request<Me>("POST", "/api/auth/login", { username, password });
  },
  logout: () => request<void>("POST", "/api/auth/logout"),
  me: () => request<Me>("GET", "/api/auth/me"),
  changePassword: (currentPassword: string, newPassword: string) => request<void>("POST", "/api/auth/password", { currentPassword, newPassword }),
  instance: () => request<{ name: string; studioLink: string }>("GET", "/api/instance"),
  version: () => request<PartVersion>("GET", "/api/version"),

  projects: () => request<MyProject[]>("GET", "/api/projects"),
  project: (id: number) => request<ProjectDetail>("GET", `/api/projects/${id}`),

  catalog: () => request<Catalog>("GET", "/api/catalog"),
  drivers: () => request<Drivers>("GET", "/api/drivers"),
  connections: (p: number) => request<ConnectionView[]>("GET", `/api/projects/${p}/connections`),
  connection: (p: number, id: number) => request<ConnectionView>("GET", `/api/projects/${p}/connections/${id}`),
  createConnection: (p: number, b: ConnectionBody) => request<ConnectionView>("POST", `/api/projects/${p}/connections`, b),
  updateConnection: (p: number, id: number, b: ConnectionBody) => request<ConnectionView>("PUT", `/api/projects/${p}/connections/${id}`, b),
  deleteConnection: (p: number, id: number) => request<void>("DELETE", `/api/projects/${p}/connections/${id}`),
  testUnsaved: (p: number, b: ConnectionBody & { id?: number }) => request<TestResult>("POST", `/api/projects/${p}/connections/test`, b),
  testConnection: (p: number, id: number) => request<TestResult>("POST", `/api/projects/${p}/connections/${id}/test`),
  containers: (p: number, id: number) => request<Containers>("GET", `/api/projects/${p}/connections/${id}/containers`),
  tables: (p: number, id: number, kind: string, container: string) =>
    request<Table[]>("GET", `/api/projects/${p}/connections/${id}/tables?kind=${enc(kind)}&container=${enc(container)}`),
  columns: (p: number, id: number, kind: string, container: string, table: string) =>
    request<Column[]>("GET", `/api/projects/${p}/connections/${id}/columns?kind=${enc(kind)}&container=${enc(container)}&table=${enc(table)}`),

  indicators: (flavour: string) => request<IndicatorCatalog>("GET", `/api/indicators?flavour=${enc(flavour)}`),
  analyses: (p: number) => request<AnalysisList>("GET", `/api/projects/${p}/analyses`),
  analysis: (p: number, id: number) => request<AnalysisView>("GET", `/api/projects/${p}/analyses/${id}`),
  createAnalysis: (p: number, b: AnalysisBody) => request<AnalysisView>("POST", `/api/projects/${p}/analyses`, b),
  updateAnalysis: (p: number, id: number, b: AnalysisBody) => request<AnalysisView>("PUT", `/api/projects/${p}/analyses/${id}`, b),
  moveAnalysis: (p: number, id: number, b: { name?: string; folder?: string }) => request<AnalysisView>("POST", `/api/projects/${p}/analyses/${id}/move`, b),
  duplicateAnalysis: (p: number, id: number) => request<AnalysisView>("POST", `/api/projects/${p}/analyses/${id}/duplicate`),
  deleteAnalysis: (p: number, id: number) => request<void>("DELETE", `/api/projects/${p}/analyses/${id}`),
  runAnalysis: (p: number, id: number) => request<RunView>("POST", `/api/projects/${p}/analyses/${id}/runs`),
  runs: (p: number, id: number) => request<RunView[]>("GET", `/api/projects/${p}/analyses/${id}/runs`),
  run: (p: number, runId: number) => request<RunDetail>("GET", `/api/projects/${p}/runs/${runId}`),
  stopRun: (p: number, runId: number) => request<RunView>("POST", `/api/projects/${p}/runs/${runId}/stop`),

  matchFunctions: () => request<MatchFunctions>("GET", "/api/match/functions"),
  blockSizes: (p: number, b: AnalysisBody) => request<BlockSizes>("POST", `/api/projects/${p}/match/blocks`, b),
  tryMatch: (p: number, b: AnalysisBody) => request<TryResult>("POST", `/api/projects/${p}/match/try`, b),
  groups: (p: number, runId: number, q: { review?: boolean; key?: string; offset?: number; limit?: number }) =>
    request<GroupPage>(
      "GET",
      `/api/projects/${p}/runs/${runId}/groups?review=${!!q.review}&offset=${q.offset ?? 0}&limit=${q.limit ?? 50}${q.key ? "&key=" + enc(q.key) : ""}`,
    ),
  groupRows: (p: number, runId: number, no: number) => request<GroupRows>("POST", `/api/projects/${p}/runs/${runId}/groups/${no}/rows`),
  rows: (p: number, runId: number, b: DrillRequest) => request<DrillRows>("POST", `/api/projects/${p}/runs/${runId}/rows`, b),
  rules: (p: number) => request<RuleLibrary>("GET", `/api/projects/${p}/rules`),
  createRule: (p: number, b: RuleBody) => request<RuleView>("POST", `/api/projects/${p}/rules`, b),
  updateRule: (p: number, id: number, b: RuleBody) => request<RuleView>("PUT", `/api/projects/${p}/rules/${id}`, b),
  deleteRule: (p: number, id: number) => request<void>("DELETE", `/api/projects/${p}/rules/${id}`),
  copyRule: (p: number, ref: string) => request<RuleView>("POST", `/api/projects/${p}/rules/copy`, { ref }),
  tryRule: (p: number, t: { rule: RuleBody; connectionId: number; containerKind: ContainerKind; container?: string | null; table: string; rowFilter?: string | null }) =>
    request<RuleTried>("POST", `/api/projects/${p}/rules/try`, t),
  createInstallationRule: (b: RuleBody) => request<RuleView>("POST", "/api/admin/rules", b),
  updateInstallationRule: (id: number, b: RuleBody) => request<RuleView>("PUT", `/api/admin/rules/${id}`, b),
  deleteInstallationRule: (id: number) => request<void>("DELETE", `/api/admin/rules/${id}`),
  patterns: (p: number) => request<PatternLibrary>("GET", `/api/projects/${p}/patterns`),
  createPattern: (p: number, b: PatternBody) => request<PatternView>("POST", `/api/projects/${p}/patterns`, b),
  updatePattern: (p: number, id: number, b: PatternBody) => request<PatternView>("PUT", `/api/projects/${p}/patterns/${id}`, b),
  deletePattern: (p: number, id: number) => request<void>("DELETE", `/api/projects/${p}/patterns/${id}`),
  testPattern: (kind: PatternKind, expression: string, values: string[]) =>
    request<{ value: string; matches: boolean }[]>("POST", "/api/patterns/test", { kind, expression, values }),

  users: () => request<UserView[]>("GET", "/api/admin/users"),
  createUser: (u: { username: string; displayName: string; email?: string; password: string; admin: boolean }) =>
    request<UserView>("POST", "/api/admin/users", u),
  updateUser: (id: number, u: { displayName: string; email?: string; admin: boolean; enabled: boolean }) =>
    request<UserView>("PUT", `/api/admin/users/${id}`, u),
  resetPassword: (id: number, password: string) => request<void>("POST", `/api/admin/users/${id}/password`, { password }),
  adminProjects: () => request<ProjectRow[]>("GET", "/api/admin/projects"),
  createProject: (name: string, description: string) => request<ProjectRow>("POST", "/api/admin/projects", { name, description }),
  updateProject: (id: number, b: { name: string; description?: string; archived: boolean }) => request<ProjectRow>("PUT", `/api/admin/projects/${id}`, b),
  members: (id: number) => request<Member[]>("GET", `/api/admin/projects/${id}/members`),
  setMember: (id: number, userId: number, role: Role) => request<Member[]>("PUT", `/api/admin/projects/${id}/members/${userId}`, { role }),
  removeMember: (id: number, userId: number) => request<Member[]>("DELETE", `/api/admin/projects/${id}/members/${userId}`),
  settings: () => request<SettingsView>("GET", "/api/admin/settings"),
  saveSettings: (v: Record<string, string | number>) => request<SettingsView>("PUT", "/api/admin/settings", v),
  backups: () => request<Backup[]>("GET", "/api/admin/backups"),
  backUp: () => request<Backup>("POST", "/api/admin/backups"),
  audit: (q: string, before?: number) =>
    request<AuditEvent[]>("GET", `/api/admin/audit?limit=100${q ? `&q=${enc(q)}` : ""}${before ? `&before=${before}` : ""}`),
};

export async function webVersion(): Promise<PartVersion> {
  try {
    const res = await fetch("/version.json", { cache: "no-store" });
    if (res.ok) return (await res.json()) as PartVersion;
  } catch {
    // development
  }
  return { version: "dev" };
}

/** A short date ("24 Nov 18:20", or "Today 18:20"); the full date is the title. */
export function shortDate(iso?: string | null): string {
  if (!iso) return "—";
  const d = new Date(iso);
  const now = new Date();
  const time = d.toLocaleTimeString("en-GB", { hour: "2-digit", minute: "2-digit" });
  if (d.toDateString() === now.toDateString()) return `Today ${time}`;
  const opts: Intl.DateTimeFormatOptions = { day: "numeric", month: "short" };
  if (d.getFullYear() !== now.getFullYear()) opts.year = "numeric";
  return `${d.toLocaleDateString("en-GB", opts)} ${time}`;
}

export function fullDate(iso?: string | null): string {
  return iso ? new Date(iso).toLocaleString("en-GB") : "";
}

/** 1,234 · 12.5 · 1,234.56: grouped digits, as many decimals as the value has (at most 2 unless asked). */
export function num(v?: string | number | null, decimals?: number): string {
  if (v === null || v === undefined || v === "") return "—";
  const n = typeof v === "number" ? v : Number(v);
  if (!Number.isFinite(n)) return String(v);
  const s = String(v);
  const has = s.includes(".") ? s.split(".")[1].length : 0;
  const d = decimals ?? Math.min(has, 2);
  return n.toLocaleString("en-GB", { minimumFractionDigits: d, maximumFractionDigits: d });
}

export function pct(v?: number | null, decimals = 1): string {
  if (v === null || v === undefined || !Number.isFinite(v)) return "—";
  return `${v.toFixed(decimals)} %`;
}

/** 2 min 41 s · 840 ms */
export function duration(ms?: number | null): string {
  if (ms === null || ms === undefined) return "—";
  if (ms < 1000) return `${ms} ms`;
  const s = Math.round(ms / 100) / 10;
  if (s < 60) return `${s < 10 ? s.toFixed(1) : Math.round(s)} s`;
  const m = Math.floor(s / 60);
  return `${m} min ${Math.round(s - m * 60)} s`;
}
