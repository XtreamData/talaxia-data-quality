import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, test, vi } from "vitest";
import { api, type AnalysisView, type Column, type Match, type RunDetail } from "./api";
import { defaultMatch, MatchingTab, MatchResults } from "./analyses/Match";

const MATCH: Match = {
  keyColumns: ["contact_id"],
  dateColumn: "updated_at",
  blocking: [{ column: "postal_code", function: "exact" }],
  rules: [{ name: "person", threshold: 0.88, confident: 0.95, columns: [
    { column: "first_name", function: "jaroWinkler", weight: 1, nulls: "NONE" },
    { column: "email", function: "levenshtein", weight: 1, nulls: "ANY" },
  ] }],
};
const A: AnalysisView = {
  id: 9, name: "Contacts duplicates", folder: "", kind: "match", connectionId: 1, connectionName: "kit_postgres", containerKind: "schema", container: "public",
  table: "contacts", version: 1, createdAt: "", createdBy: "maria", updatedAt: "", updatedBy: "maria", definition: { columns: [], frequencyValues: 20, match: MATCH },
};
const col = (name: string, kind: Column["kind"], primaryKey = false): Column => ({ name, type: kind === "TEXT" ? "varchar" : "int4", size: 40, scale: 0, nullable: true, jdbcType: 12, kind, primaryKey });
const COLS = [col("contact_id", "NUMBER", true), col("first_name", "TEXT"), col("last_name", "TEXT"), col("email", "TEXT"), col("postal_code", "TEXT"), col("updated_at", "DATE")];
const FUNCTIONS = {
  note: "",
  libraries: {
    "Apache Commons Text": [{ id: "jaroWinkler", label: "Jaro-Winkler", library: "Apache Commons Text", description: "", rule: true, blocking: false, needsN: false },
      { id: "levenshtein", label: "Levenshtein", library: "Apache Commons Text", description: "", rule: true, blocking: false, needsN: false }],
    "Data Quality": [{ id: "exact", label: "Exact", library: "Data Quality", description: "", rule: true, blocking: true, needsN: false },
      { id: "first", label: "First n characters", library: "Data Quality", description: "", rule: false, blocking: true, needsN: true }],
  },
};

afterEach(() => vi.restoreAllMocks());

describe("match analysis", () => {
  test("a first matching: block on a name by Double Metaphone, one rule of the compared columns", () => {
    const m = defaultMatch(COLS, ["first_name", "last_name", "email"], ["contact_id"], "updated_at");
    expect(m.blocking).toEqual([{ column: "last_name", function: "doubleMetaphone" }]);
    expect(m.rules[0].columns.map((c) => c.function)).toEqual(["jaroWinkler", "jaroWinkler", "levenshtein"]);
  });

  test("the Matching tab: changes are tried before they are saved", async () => {
    vi.spyOn(api, "matchFunctions").mockResolvedValue(FUNCTIONS);
    vi.spyOn(api, "blockSizes").mockResolvedValue({ rowsSampled: 3000, blocks: 1239, largest: 11, notBlocked: 0, blockLimit: 1000, sizes: [{ value: "1", count: 394, isNull: false, hidden: false }], largestBlocks: [] });
    const tryMatch = vi.spyOn(api, "tryMatch").mockResolvedValue({
      rows: 1000, pairsCompared: 387, matched: 37, review: 5, groups: 37, columns: ["contact_id", "first_name", "email"],
      pairs: [{ a: { contact_id: "1", first_name: "Aino", email: "a@web.de" }, b: { contact_id: "2", first_name: "Aino", email: "a@acme.com" }, score: 0.93, rule: "person", matched: true, confident: false, similarities: [[1, 0.5]] }],
    });
    const save = vi.fn().mockResolvedValue(true);
    render(<MatchingTab a={A} project={1} steward cols={COLS} onSave={save} />);
    await waitFor(() => expect(screen.getByText(/1,239 blocks/)).toBeInTheDocument());
    await userEvent.selectOptions(screen.getByLabelText("Function of email"), "jaroWinkler");
    expect(screen.getByText(/Unsaved changes/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Try it" }));
    expect(tryMatch.mock.calls[0][1].match?.rules[0].columns[1].function).toBe("jaroWinkler");
    const pairs = screen.getByRole("region", { name: "Try it" });
    expect(within(pairs).getByText("0.93")).toBeInTheDocument();
    expect(within(pairs).getByText("Review")).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Save" }));
    expect(save.mock.calls[0][0].match.rules[0].columns[1].function).toBe("jaroWinkler");
  });

  test("results: figures, groups to review, a group's rows with its master", async () => {
    vi.spyOn(api, "groups").mockResolvedValue({ total: 2, review: 1, groups: [
      { no: 1, size: 3, review: true, minScore: 0.93, keys: [["50315"], ["51017"], ["51831"]], pairs: [{ a: 0, b: 1, score: 0.93, rule: 0, confident: false }] },
      { no: 2, size: 2, review: false, minScore: 1, keys: [["50001"], ["50002"]], pairs: [] }] });
    vi.spyOn(api, "groupRows").mockResolvedValue({ sql: "", columns: ["contact_id", "email"], master: 1, note: undefined,
      rows: [["50315", "sofia20@yahoo.com"], ["51017", "sofia20@web.de"], ["51831", "sofia20@web.de"]],
      pairs: [{ a: 0, b: 1, score: 0.93, rule: "person", confident: false, differs: ["email"] }] });
    const r = (indicator: string, value: string) => ({ column: "", indicator, value, ok: true });
    const detail: RunDetail = {
      run: { id: 22, analysisId: 9, version: 1, status: "SUCCEEDED", startedBy: "maria", queuedAt: "", connectionName: "kit_postgres", flavour: "PostgreSQL", rowCount: 3000,
        queriesTotal: 2, queriesDone: 2, queriesFailed: 0 },
      analysisName: "Contacts duplicates", definition: A.definition,
      results: [r("match:rowsRead", "3000"), r("match:rowsInGroups", "707"), r("match:groups", "350"), r("match:review", "31"), r("match:blocksTooLarge", "0")],
      values: { "": { "match:groupSizes": [{ value: "2", count: 343, isNull: false, hidden: false }] } },
      scores: { "": 76.43 },
    };
    render(<MatchResults detail={detail} a={A} project={1} steward active={false} />);
    expect(screen.getByText("76.4 %")).toBeInTheDocument();
    expect(screen.getByText("707")).toBeInTheDocument();
    await waitFor(() => expect(screen.getByText("50315, 51017, 51831")).toBeInTheDocument());
    const group = await screen.findByRole("region", { name: "Group 1" });
    await waitFor(() => expect(within(group).getByText("master")).toBeInTheDocument());
    expect(within(group).getByText("sofia20@yahoo.com")).toBeInTheDocument();
    expect(within(group).getByText("Pairs to review in this group")).toBeInTheDocument();
  });
});
