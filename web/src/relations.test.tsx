import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, test, vi } from "vitest";
import { pairKey, type AnalysisView, type Result, type RunDetail, type RunView } from "./api";
import { DependencyResults, NewAnalysisFlow, RedundancyResults } from "./analyses/Relations";

const RUN: RunView = {
  id: 7, analysisId: 3, version: 1, status: "SUCCEEDED", startedBy: "maria", queuedAt: "2026-11-25T12:00:00Z", startedAt: "2026-11-25T12:00:00Z",
  endedAt: "2026-11-25T12:00:01Z", millis: 1400, connectionName: "local-pg", flavour: "PostgreSQL", rowCount: 30000, score: 99.43,
  queriesTotal: 4, queriesDone: 4, queriesFailed: 0,
};
const r = (column: string, indicator: string, value: string): Result => ({ column, indicator, value, ok: true, sql: `SELECT ${indicator}` });

const ANALYSIS: AnalysisView = {
  id: 3, name: "Orders to customers", folder: "", kind: "redundancy", connectionId: 1, connectionName: "local-pg", containerKind: "schema",
  container: "public", table: "orders", version: 1, createdAt: "", createdBy: "maria", updatedAt: "", updatedBy: "maria",
  definition: {
    columns: [], frequencyValues: 20,
    redundancy: { connectionId: 1, containerKind: "schema", container: "public", table: "customers", columnsA: ["customer_id"], columnsB: ["id"], directions: "BOTH" },
  },
};

describe("new analysis", () => {
  test("the kind comes first: all six kinds", async () => {
    render(<NewAnalysisFlow project={1} folders={[]} onClose={() => undefined} onCreated={() => undefined} />);
    const kinds = screen.getByRole("radiogroup", { name: "Kind of analysis" });
    expect(within(kinds).getAllByRole("radio")).toHaveLength(6);
    expect(within(kinds).getByRole("radio", { name: /Business rules/ })).toBeEnabled();
    expect(within(kinds).getByRole("radio", { name: /Match analysis/ })).toBeEnabled();
    expect(within(kinds).getByRole("radio", { name: /Correlation/ })).toBeEnabled();
    await userEvent.click(within(kinds).getByRole("radio", { name: /Redundancy/ }));
    expect(within(kinds).getByRole("radio", { name: /Redundancy/ })).toHaveAttribute("aria-checked", "true");
    expect(screen.getByText("Columns of A paired with columns of B, in order")).toBeInTheDocument();
  });
});

describe("redundancy results", () => {
  const detail: RunDetail = {
    run: RUN, analysisName: "Orders to customers", definition: ANALYSIS.definition,
    results: [
      r("", "rowCount", "30000"), r("", "red:bRows", "10000"),
      r("", "red:ab:rows", "30000"), r("", "red:ab:found", "29830"), r("", "red:ab:notFound", "150"), r("", "red:ab:nullKey", "20"),
      r("", "red:ba:rows", "10000"), r("", "red:ba:found", "9600"), r("", "red:ba:notFound", "400"), r("", "red:ba:nullKey", "0"),
    ],
    values: {}, scores: { "": 99.4333, ab: 99.4333, ba: 96 },
  };

  test("both directions, the score from A in B, the rows behind not found", async () => {
    const drill = vi.fn();
    render(<RedundancyResults detail={detail} a={ANALYSIS} onDrill={drill} />);
    expect(screen.getByText("99.4 %")).toBeInTheDocument();
    const ab = screen.getByRole("region", { name: "A in B" });
    expect(within(ab).getByText("29,830")).toBeInTheDocument();
    expect(within(ab).getByText("150")).toBeInTheDocument();
    const ba = screen.getByRole("region", { name: "B in A" });
    expect(within(ba).getByText("Informational: not part of the score.")).toBeInTheDocument();
    await userEvent.click(within(ab).getAllByRole("button", { name: "Show rows" })[0]);
    expect(drill).toHaveBeenCalledWith({ column: "ab", kind: "notFound" }, "A in B · not found", 150);
  });
});

describe("dependency results", () => {
  const pair = { determinant: "postal_code", dependent: "city" };
  const k = pairKey(pair);
  const a: AnalysisView = { ...ANALYSIS, kind: "dependency", table: "customers", definition: { columns: [], frequencyValues: 20, dependency: { pairs: [pair] } } };
  const detail: RunDetail = {
    run: { ...RUN, rowCount: 10000 }, analysisName: "Address dependencies", definition: a.definition,
    results: [
      r("", "rowCount", "10000"), r(k, "fd:skipped", "112"), r(k, "fd:determinants", "2410"), r(k, "fd:pairs", "2450"), r(k, "fd:strength", "98.367347"),
      r(k, "fd:conflicts", "40"), r(k, "fd:conflictRows", "1317"), r(k, "fd:largest", "2"),
    ],
    values: {
      [k]: {
        "fd:largest": [{ value: "2511", isNull: false, hidden: false, count: 349 }, { value: "1012", isNull: false, hidden: false, count: 415 }],
        "fd:split:0": [{ value: "Den Haag", isNull: false, hidden: false, count: 288 }, { value: "'s-Gravenhage", isNull: false, hidden: false, count: 61 }],
        "fd:split:1": [{ value: "Amsterdam", isNull: false, hidden: false, count: 412 }, { value: "Amsterdm", isNull: false, hidden: false, count: 3 }],
      },
    },
    scores: { "": 98.367347, [k]: 98.367347 },
  };

  test("strength, conflicts with their dependent values, the rows of one conflict", async () => {
    const drill = vi.fn();
    render(<DependencyResults detail={detail} a={a} onDrill={drill} />);
    expect(screen.getByText("2,410 postal_code values ÷ 2,450 pairs")).toBeInTheDocument();
    expect(screen.getByText("'s-Gravenhage")).toBeInTheDocument();
    expect(screen.getByText("(61)")).toBeInTheDocument();
    const row = screen.getByText("2511").closest("tr") as HTMLElement;
    await userEvent.click(within(row).getByRole("button", { name: "Show rows" }));
    expect(drill).toHaveBeenCalledWith({ column: k, kind: "conflict", value: "2511" }, "postal_code 2511", 349);
  });
});
