import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { useState } from "react";
import { describe, expect, test } from "vitest";
import { duration, num, type ColumnDef, type IndicatorCatalog, type RunDetail } from "./api";
import { IndicatorGrid, defaultIndicators, queryCount } from "./analyses/IndicatorGrid";
import { ResultsView } from "./analyses/Results";

const ALL = ["TEXT", "NUMBER", "DATE", "OTHER"] as const;
const ind = (id: string, group: string, label: string, kinds: readonly string[], extra: Partial<{ available: boolean; reason: string; from: string[] }> = {}) => ({
  id, group, label, description: label, kinds: [...kinds] as ("TEXT" | "NUMBER" | "DATE" | "OTHER")[], available: extra.available ?? true, reason: extra.reason, from: extra.from ?? [],
});
const CATALOG: IndicatorCatalog = {
  flavour: "PostgreSQL",
  frequencyValues: 20,
  regexInDatabase: true,
  defaults: { TEXT: ["nullCount", "blankCount", "minLength", "frequencyTable"], NUMBER: ["nullCount", "minimum", "maximum", "median"], DATE: ["nullCount"], OTHER: ["nullCount"] },
  groups: [
    { id: "simple", label: "Simple statistics", description: "Nulls", indicators: [ind("nullCount", "simple", "Null count", ALL), ind("blankCount", "simple", "Blank count", ["TEXT"]), ind("defaultValueCount", "simple", "Default value count", ALL)] },
    { id: "text", label: "Text statistics", description: "Lengths", indicators: [ind("minLength", "text", "Minimal length", ["TEXT"]), ind("maxLength", "text", "Maximal length", ["TEXT"])] },
    { id: "summary", label: "Summary statistics", description: "Numbers", indicators: [ind("minimum", "summary", "Minimum", ["NUMBER", "DATE"]), ind("maximum", "summary", "Maximum", ["NUMBER", "DATE"]),
      ind("median", "summary", "Median", ["NUMBER"], { available: false, reason: "too slow here" }), ind("range", "summary", "Range", ["NUMBER"], { from: ["maximum", "minimum"] })] },
    { id: "frequency", label: "Value frequency", description: "Values", indicators: [ind("frequencyTable", "frequency", "Frequency table", ALL)] },
  ],
};

describe("indicators", () => {
  test("defaults by kind, without what the flavour can't run, with the default value count when there is a default", () => {
    expect(defaultIndicators(CATALOG, "NUMBER", false)).toEqual(["nullCount", "minimum", "maximum"]);
    expect(defaultIndicators(CATALOG, "TEXT", true)).toEqual(["nullCount", "defaultValueCount", "blankCount", "minLength", "frequencyTable"]);
  });

  test("queries: the row count, one per indicator, the parts of a worked-out one once", () => {
    const cols: ColumnDef[] = [{ name: "a", type: "INT", kind: "NUMBER", indicators: ["minimum", "maximum", "range"] }];
    expect(queryCount(cols, CATALOG)).toBe(3);
  });

  test("the grid: a group's box chooses its defaults, the panel lists the group's indicators, greyed with the reason", async () => {
    function Harness() {
      const [cols, setCols] = useState<ColumnDef[]>([
        { name: "email", type: "VARCHAR", size: 120, kind: "TEXT", nullable: true, indicators: [] },
        { name: "spend", type: "NUMERIC", kind: "NUMBER", nullable: true, indicators: [] },
      ]);
      return (
        <>
          <IndicatorGrid columns={cols} catalog={CATALOG} onChange={setCols} />
          <output data-testid="state">{JSON.stringify(cols.map((c) => c.indicators))}</output>
        </>
      );
    }
    render(<Harness />);
    await userEvent.click(screen.getByLabelText("Text statistics for email"));
    expect(screen.getByTestId("state").textContent).toBe('[["minLength"],[]]');
    // text statistics are not for numbers
    expect(screen.queryByLabelText("Text statistics for spend")).toBeNull();
    await userEvent.click(screen.getByLabelText("Summary statistics for spend"));
    const panel = screen.getByRole("complementary", { name: "Summary statistics for spend" });
    expect(within(panel).getByLabelText(/Median/)).toBeDisabled();
    expect(within(panel).getByText(/not on this database/)).toBeInTheDocument();
    expect(screen.getByTestId("state").textContent).toBe('[["minLength"],["minimum","maximum"]]');
  });
});

describe("results", () => {
  test("a column's tiles, its top values with NULL and values not kept, the scores", async () => {
    const detail: RunDetail = {
      analysisName: "Customers profile",
      run: { id: 3, analysisId: 1, version: 2, status: "SUCCEEDED", startedBy: "maria", queuedAt: "2026-11-25T07:00:00Z", startedAt: "2026-11-25T07:00:00Z",
        endedAt: "2026-11-25T07:00:02Z", millis: 2100, connectionName: "crm", flavour: "PostgreSQL", rowCount: 10000, score: 93.2, queriesTotal: 6, queriesDone: 6, queriesFailed: 0 },
      definition: { frequencyValues: 20, columns: [
        { name: "email", type: "varchar", size: 120, kind: "TEXT", indicators: ["nullCount", "blankCount", "frequencyTable"] },
        { name: "status", type: "varchar", kind: "TEXT", countsOnly: true, indicators: ["frequencyTable"] },
      ] },
      results: [
        { column: "", indicator: "rowCount", value: "10000", ok: true, sql: "SELECT COUNT(*) FROM customers" },
        { column: "email", indicator: "nullCount", value: "212", ok: true, sql: "SELECT COUNT(*) FROM customers WHERE email IS NULL" },
        { column: "email", indicator: "blankCount", value: "38", ok: true },
        { column: "email", indicator: "frequencyTable", value: "2", ok: true },
        { column: "status", indicator: "frequencyTable", value: "1", ok: false, error: "relation does not exist" },
      ],
      values: { email: { frequencyTable: [{ isNull: true, hidden: false, count: 212 }, { value: "a@x.se", isNull: false, hidden: false, count: 3 }] },
        status: { frequencyTable: [{ isNull: false, hidden: true, count: 8862 }] } },
      scores: { email: 97.5, "": 97.5 },
    };
    render(<ResultsView detail={detail} table="public.customers" labels={{ nullCount: "Null count", frequencyTable: "Frequency table" }} />);
    // the table's columns in their order, with type and score; the first shown
    const list = screen.getByRole("navigation", { name: "Columns of public.customers" });
    expect(within(list).getAllByRole("button").map((b) => b.textContent)).toEqual(["emailvarchar(120)97.5 %", "statusvarchar—"]);
    expect(screen.queryByRole("region", { name: "Column status" })).toBeNull();
    const email = screen.getByRole("region", { name: "Column email" });
    // the null tile and the (null) bar
    expect(within(email).getAllByText("212")).toHaveLength(2);
    expect(within(email).getByText("2.1 %")).toBeInTheDocument();
    expect(within(email).getByText("(null)")).toBeInTheDocument();
    expect(within(email).getByText("Score 97.5 %")).toBeInTheDocument();
    await userEvent.click(within(list).getByRole("button", { name: /status/ }));
    expect(screen.queryByRole("region", { name: "Column email" })).toBeNull();
    const status = screen.getByRole("region", { name: "Column status" });
    expect(within(status).getByText("(not kept)")).toBeInTheDocument();
    expect(within(status).getByText(/relation does not exist/)).toBeInTheDocument();
    // the weakest column's name opens it
    expect(screen.getByText("Weakest column").nextSibling?.textContent).toBe("email");
    await userEvent.click(screen.getByRole("button", { name: "email" }));
    expect(screen.getByRole("region", { name: "Column email" })).toBeInTheDocument();
  });

  test("numbers and times as people read them", () => {
    expect(num("48900.00")).toBe("48,900.00");
    expect(num("7.166667", 1)).toBe("7.2");
    expect(num(null)).toBe("—");
    expect(duration(840)).toBe("840 ms");
    expect(duration(161000)).toBe("2 min 41 s");
  });
});

describe("history", () => {
  test("two runs compared: changed figures, pattern names, scores", async () => {
    const { compare } = await import("./analyses/AnalysisPage");
    const run = (id: number, nulls: string, nomatch: string, score: number): RunDetail => ({
      analysisName: "a",
      run: { id, analysisId: 1, version: 1, status: "SUCCEEDED", startedBy: "x", queuedAt: "2026-11-25T07:00:00Z", connectionName: "c", flavour: "PostgreSQL",
        queriesTotal: 3, queriesDone: 3, queriesFailed: 0 },
      definition: { frequencyValues: 20, columns: [{ name: "email", type: "varchar", kind: "TEXT", indicators: ["nullCount"], patterns: ["sys:internet/Email Address"] }] },
      results: [
        { column: "", indicator: "rowCount", value: "10000", ok: true },
        { column: "email", indicator: "nullCount", value: nulls, ok: true },
        { column: "email", indicator: "nomatch:sys:internet/Email Address", value: nomatch, ok: true },
        { column: "email", indicator: "frequencyTable", value: "20", ok: true },
      ],
      values: {},
      scores: { email: score, "": score },
    });
    const patterns = new Map([["sys:internet/Email Address", { ref: "sys:internet/Email Address", name: "Email Address" } as never]]);
    const c = compare(run(1, "205", "421", 93.3), run(2, "212", "432", 92.9), { nullCount: "Null count", rowCount: "Row count" }, patterns);
    const changed = c.filter((x) => (x.before ?? "") !== (x.after ?? ""));
    expect(changed.map((x) => `${x.column || "(table)"} ${x.label} ${x.before} → ${x.after}`)).toEqual([
      "(table) Score 93.3 → 92.9",
      "email Null count 205 → 212",
      "email Not matching Email Address 421 → 432",
      "email Score 93.3 → 92.9",
    ]);
    // frequency tables are left out
    expect(c.some((x) => x.indicator === "frequencyTable")).toBe(false);
  });
});
