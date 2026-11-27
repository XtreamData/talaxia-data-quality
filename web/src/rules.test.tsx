import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { useState } from "react";
import { afterEach, describe, expect, test, vi } from "vitest";
import { api, type RuleLibrary, type RuleView, type RunDetail } from "./api";
import { RuleChooser, RulesResults } from "./analyses/RulesAnalysis";
import { ruleLine } from "./analyses/RulesPage";
import { href, parse } from "./route";

const rule = (ref: string, name: string, criticality: number, condition: string | null, extra: Partial<RuleView> = {}): RuleView => ({
  ref, id: Number(ref.slice(2)), installation: ref.startsWith("i:"), name, folder: "", criticality, condition, usedBy: [], ...extra,
});
const LIB: RuleLibrary = {
  installation: [rule("i:1", "Known status", 4, "status IN ('active', 'inactive', 'blocked')")],
  project: [
    rule("p:2", "Born before 2027", 3, "birth_date < '2027-01-01'"),
    rule("p:3", "Customer is active", 5, "b.status = 'active'", {
      join: { containerKind: "schema", container: "public", table: "customers", columnsA: ["customer_id"], columnsB: ["customer_id"] },
    }),
  ],
};

afterEach(() => vi.restoreAllMocks());

describe("business rules", () => {
  test("the rules page has its own address", () => {
    expect(parse("#/p/4/rules/i%3A1")).toEqual({ page: "rules", project: 4, rule: "i:1" });
    expect(href({ page: "rules", project: 4, rule: "p:3" })).toBe("#/p/4/rules/p%3A3");
    expect(parse("#/p/4/rules")).toEqual({ page: "rules", project: 4 });
  });

  test("a rule in one line: its condition and the table it joins", () => {
    expect(ruleLine(LIB.project[1])).toBe("b.status = 'active' · joins public.customers on customer_id = customer_id");
    expect(ruleLine({ condition: null, join: { connectionId: 7, containerKind: "catalog", container: "samples", table: "customers", columnsA: ["customer_id"], columnsB: ["id"] } }))
      .toBe("joins samples.customers on customer_id = id (another connection: a matching row exists)");
  });

  test("choosing rules from both libraries", async () => {
    function Harness() {
      const [refs, setRefs] = useState<string[]>(["i:1"]);
      return (
        <>
          <RuleChooser project={4} lib={LIB} refs={refs} onChange={setRefs} />
          <output data-testid="state">{refs.join(",")}</output>
        </>
      );
    }
    render(<Harness />);
    expect(screen.getByText("1 checked")).toBeInTheDocument();
    await userEvent.click(screen.getByLabelText("Check Customer is active"));
    expect(screen.getByTestId("state").textContent).toBe("i:1,p:3");
    await userEvent.click(screen.getByLabelText("Check Known status"));
    expect(screen.getByTestId("state").textContent).toBe("p:3");
    await userEvent.type(screen.getByPlaceholderText("Search rules"), "born");
    expect(screen.queryByText("Known status")).not.toBeInTheDocument();
    expect(screen.getByText("Born before 2027")).toBeInTheDocument();
  });

  test("results: the score of rows meeting all rules, the worst rule first, failing rows", async () => {
    vi.spyOn(api, "rules").mockResolvedValue(LIB);
    const r = (column: string, indicator: string, value: string) => ({ column, indicator, value, ok: true, sql: `-- ${column} ${indicator}` });
    const detail: RunDetail = {
      run: { id: 9, analysisId: 3, version: 1, status: "SUCCEEDED", startedBy: "", queuedAt: "", connectionName: "kit_postgres", flavour: "PostgreSQL", rowCount: 10000,
        queriesTotal: 3, queriesDone: 3, queriesFailed: 0 },
      analysisName: "Customer rules",
      definition: { columns: [], frequencyValues: 20, rules: { refs: ["i:1", "p:2"] } },
      results: [
        r("", "rowCount", "10000"), r("", "rules:allMet", "9069"),
        r("i:1", "rule:rows", "10000"), r("i:1", "rule:met", "9912"), r("i:1", "rule:failed", "88"),
        r("p:2", "rule:rows", "10000"), r("p:2", "rule:met", "9436"), r("p:2", "rule:failed", "564"),
      ],
      values: {},
      scores: { "": 90.69, "i:1": 99.12, "p:2": 94.36 },
    };
    const drill = vi.fn();
    render(<RulesResults detail={detail} project={4} onDrill={drill} />);
    expect(await screen.findByText("Known status")).toBeInTheDocument();
    expect(screen.getByText("90.69 %")).toBeInTheDocument();
    expect(screen.getByText("931")).toBeInTheDocument();
    const rows = within(screen.getByRole("region", { name: "Rules" })).getAllByRole("row");
    expect(rows[1]).toHaveTextContent("Born before 2027");
    expect(rows[1]).toHaveTextContent("564");
    expect(rows[2]).toHaveTextContent("4 · high");
    await userEvent.click(within(rows[1]).getByText("Show failing rows"));
    expect(drill).toHaveBeenCalledWith({ column: "p:2", kind: "failed" }, "Rows failing Born before 2027", 564);
    await userEvent.click(screen.getByText("Show rows"));
    expect(drill).toHaveBeenLastCalledWith({ column: "", kind: "failed" }, "Rows failing any rule", 931);
  });
});
