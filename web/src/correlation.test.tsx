import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { useState } from "react";
import { describe, expect, test, vi } from "vitest";
import { correlationKey, type AnalysisView, type Column, type CorrelationItem, type RunDetail } from "./api";
import { CorrelationEditor, CorrelationResults, defaultItems } from "./analyses/Correlation";

const col = (name: string, kind: Column["kind"], primaryKey = false): Column => ({ name, type: kind, size: 10, scale: 2, nullable: true, jdbcType: 12, kind, primaryKey });
const COLS = [col("order_id", "NUMBER", true), col("status", "TEXT"), col("country", "TEXT"), col("amount", "NUMBER"), col("order_date", "DATE")];

describe("correlation analysis", () => {
  test("first correlations: a number and a date by the first text column, two text columns", () => {
    expect(defaultItems(COLS).map(correlationKey)).toEqual(["status × amount", "status × order_date", "status × country"]);
  });

  test("the editor: a nominal correlation needs two columns; the measure follows the kind", async () => {
    function Harness() {
      const [items, setItems] = useState<CorrelationItem[]>([{ kind: "NUMERIC", groupBy: ["country"], measure: "amount" }]);
      return (
        <>
          <CorrelationEditor cols={COLS} items={items} onChange={setItems} />
          <output data-testid="state">{JSON.stringify(items)}</output>
        </>
      );
    }
    render(<Harness />);
    await userEvent.selectOptions(screen.getByLabelText("Kind of correlation 1"), "DATE");
    expect(screen.getByTestId("state").textContent).toContain('"measure":"order_date"');
    await userEvent.selectOptions(screen.getByLabelText("Kind of correlation 1"), "NOMINAL");
    expect(screen.getByText("two columns or more")).toBeInTheDocument();
  });

  test("results: groups with min, average and max on one scale; the grid; the rows of a group", async () => {
    const items: CorrelationItem[] = [{ kind: "NUMERIC", groupBy: ["country"], measure: "amount" }, { kind: "NOMINAL", groupBy: ["status", "country"] }];
    const a: AnalysisView = {
      id: 3, name: "Orders correlations", folder: "", kind: "correlation", connectionId: 1, connectionName: "kit_postgres", containerKind: "schema", container: "public",
      table: "orders", version: 1, createdAt: "", createdBy: "", updatedAt: "", updatedBy: "", definition: { columns: [], frequencyValues: 20, correlation: { items } },
    };
    const k = "country × amount";
    const r = (column: string, indicator: string, value: string) => ({ column, indicator, value, ok: true });
    const detail: RunDetail = {
      run: { id: 9, analysisId: 3, version: 1, status: "SUCCEEDED", startedBy: "", queuedAt: "", connectionName: "kit_postgres", flavour: "PostgreSQL", rowCount: 30000,
        queriesTotal: 9, queriesDone: 9, queriesFailed: 0 },
      analysisName: a.name, definition: a.definition,
      results: [r(k, "corr:groups", "15"), r(k, "corr:rows", "30000"), r(k, "corr:measured", "30000"), r(k, "corr:min", "5.06"), r(k, "corr:avg", "462.8"), r(k, "corr:max", "5389.56")],
      values: {
        [k]: { "corr:top": [
          { value: "SE", isNull: false, hidden: false, count: 10143, extra: { parts: ["SE"], measured: 10143, min: "5.06", avg: "446.904962", max: "899.94" } },
          { value: "US", isNull: false, hidden: false, count: 178, extra: { parts: ["US"], measured: 178, min: "45.54", avg: "2640.756742", max: "5389.56" } },
        ] },
        "status × country": { "corr:grid": [{ value: "grid", isNull: false, hidden: false, count: 10,
          extra: { rows: ["shipped", "paid"], cols: ["SE", "NO"], rowTotals: [8, 2], colTotals: [6, 4], cells: [[6, 2], [0, 2]] } }] },
      },
      scores: {},
    };
    const drill = vi.fn();
    render(<CorrelationResults detail={detail} a={a} onDrill={drill} />);
    const card = screen.getByRole("region", { name: k });
    expect(within(card).getByText("2,640.76")).toBeInTheDocument();
    expect(within(card).getByText(/minimum 5.06 · average 462.80 · maximum 5,389.56/)).toBeInTheDocument();
    await userEvent.click(within(card).getAllByRole("button", { name: "Show rows" })[1]);
    expect(drill).toHaveBeenCalledWith({ column: k, kind: "group", parts: ["US"] }, `${k} · US`, 178);
    await userEvent.click(screen.getByRole("button", { name: /status × country/ }));
    expect(screen.getByText("75 %")).toBeInTheDocument();
  });
});
