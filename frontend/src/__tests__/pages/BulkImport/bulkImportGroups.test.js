import fs from "fs";
import path from "path";
import {
  GROUP_KEY,
  foldGroupKey,
  buildGroups,
  isPerPhotoColumn,
  sameValue,
  storedForm,
  sameCompoundSet,
  javaIntToken,
  mapServerIssues,
} from "../../../pages/BulkImport/bulkImportGroups";

test("foldGroupKey folds ASCII only", () => {
  expect(foldGroupKey("A1")).toBe("a1");
  expect(foldGroupKey("001")).toBe("001");
  expect(foldGroupKey("ÉA")).toBe("Éa");
  expect(foldGroupKey("\u{10570}")).toBe("\u{10570}");
});

test("buildGroups joins A1/a1, keeps 001 and 1 apart, a lone key is a group, blanks ungrouped", () => {
  const g = buildGroups([
    { [GROUP_KEY]: " A1 " },
    { [GROUP_KEY]: "a1" },
    { [GROUP_KEY]: "001" },
    { [GROUP_KEY]: "1" },
    { [GROUP_KEY]: "  " },
  ]);
  expect(g.membersByKey.get("a1")).toEqual([0, 1]);
  expect(g.membersByKey.get("1")).toEqual([3]);
  expect(g.membersByKey.size).toBe(3);
  expect(g.keyOfRow[4]).toBeNull();
});

test("isPerPhotoColumn", () => {
  expect(isPerPhotoColumn("Encounter.keyword2")).toBe(true);
  expect(isPerPhotoColumn("Encounter.quality0")).toBe(true);
  expect(isPerPhotoColumn("Encounter.mediaAsset1.bbox")).toBe(true);
  expect(isPerPhotoColumn("Encounter.sex")).toBe(false);
});

test("sameValue is field-specific", () => {
  const types = {
    "Sighting.individualCount": "int",
    "Encounter.otherCatalogNumbers": "string",
  };
  const same = (f, a, b) => sameValue(f, a, f, b, types);
  expect(same("Encounter.decimalLatitude", "45.1", "45.10")).toBe(true);
  expect(same("Sighting.individualCount", "3", "3.0")).toBe(true);
  expect(same("Encounter.otherCatalogNumbers", "001", "1")).toBe(false);
  expect(same("Encounter.researcherComments", "1", "1.0")).toBe(false);
  expect(
    same(
      "Encounter.id",
      "3F2504E0-4F89-11D3-9A0C-0305E82C3301",
      "3f2504e0-4f89-11d3-9a0c-0305e82c3301",
    ),
  ).toBe(true);
  expect(same("Encounter.mediaAsset0", "a.jpg", "a.jpg ")).toBe(false);
});

test("javaIntToken follows Integer.parseInt", () => {
  expect(
    ["+7", "-7", "2147483647", "-2147483648", " 07 "].map(javaIntToken),
  ).toEqual(["valid", "valid", "valid", "valid", "valid"]);
  expect(
    ["2147483648", "-2147483649", "1.5", "1e2", "x", ""].map(javaIntToken),
  ).toEqual(Array(6).fill("invalid"));
  expect(javaIntToken("７")).toBe("defer");
});

test("equality matches the shared Java/Jest fixture", () => {
  const { cases } = JSON.parse(
    fs.readFileSync(
      path.resolve(
        __dirname,
        "../../../../../src/test/resources/bulk-import/group-equality-cases.json",
      ),
      "utf8",
    ),
  );
  const types = {
    "Sighting.fieldSurveyCode": "int",
    "Sighting.numCalves": "int",
    "Encounter.decimalLatitude": "double",
    "Encounter.latitude": "double",
    "Sighting.decimalLatitude": "double",
    "Survey.id": "string",
  };
  for (const c of cases) {
    if (c.kind === "alleleToken") {
      expect([c.name, javaIntToken(c.token) !== "invalid"]).toEqual([
        c.name,
        c.valid,
      ]);
      continue;
    }
    if (c.kind === "compoundGroup") continue; // Task 2 (needs checkGroups)
    const got =
      c.kind === "scalar"
        ? sameValue(c.fieldA, c.a, c.fieldB, c.b, types)
        : sameCompoundSet(c.rowA, c.rowB, types);
    expect([c.name, got]).toEqual([c.name, c.equal]);
  }
});

const dateCol = (f) =>
  /^Sighting\.(year|month|day|hour|minutes)$/.test(f) ? "Encounter.year" : null;

test("hiddenFieldIssueShownOnDisplayedColumn", () => {
  const ctx = {
    rows: [{}, {}, {}],
    columnsDef: ["Encounter.genus", "Encounter.decimalLatitude", "Encounter.year"],
    keepsPhotoSlots: true,
    dateDisplayColumnFor: dateCol,
    photoColumns: [],
    photoNames: () => [],
  };
  const { cells } = mapServerIssues(
    [
      { rowNumber: 2, fieldName: "Encounter.specificEpithet", type: "INVALID_VALUE", details: "x" },
      { rowNumber: 1, fieldName: "Encounter.decimalLongitude", type: "INVALID_VALUE", details: "y" },
      { rowNumber: 0, fieldName: "Sighting.month", type: "INVALID_VALUE", details: "z" },
    ],
    ctx,
  );
  expect(cells[2]["Encounter.genus"].id).toBe("BULKIMPORT_SERVER_ERROR");
  expect(cells[1]["Encounter.decimalLatitude"].values.details).toBe("y");
  expect(cells[0]["Encounter.year"].issues[0].fieldName).toBe("Sighting.month");
});

test("mixed-prefix coordinate issue lands on the rendered column", () => {
  const base = {
    rows: [{}, {}],
    keepsPhotoSlots: true,
    dateDisplayColumnFor: () => null,
    photoColumns: [],
    photoNames: () => [],
  };
  const issue = { rowNumber: 1, fieldName: "Encounter.decimalLongitude", type: "INVALID_VALUE", details: "q" };
  const placed = mapServerIssues([issue], { ...base, columnsDef: ["Sighting.decimalLatitude"] });
  expect(placed.cells[1]["Sighting.decimalLatitude"]).toBeDefined();
  const none = mapServerIssues([issue], { ...base, columnsDef: ["Encounter.genus"] });
  expect(none.unplaced).toEqual([issue]);
  expect(none.cells).toEqual({});
});

test("filename-only issue marks every referencing cell", () => {
  const rows = [
    { "Encounter.mediaAsset0": "a.jpg" },
    { "Encounter.mediaAsset0": "b.jpg", "Encounter.mediaAsset1": "a.jpg" },
  ];
  const { cells, unplaced } = mapServerIssues(
    [{ type: "INVALID_IMAGE", filename: "a.jpg", details: "a.jpg is not a valid file" }],
    {
      rows,
      columnsDef: ["Encounter.mediaAsset0", "Encounter.mediaAsset1"],
      keepsPhotoSlots: true,
      dateDisplayColumnFor: () => null,
      photoColumns: ["Encounter.mediaAsset0", "Encounter.mediaAsset1"],
      photoNames: (v) => (v ? [String(v)] : []),
    },
  );
  expect(Object.keys(cells)).toEqual(["0", "1"]);
  expect(cells[1]["Encounter.mediaAsset1"]).toBeDefined();
  expect(unplaced).toEqual([]);
});

test("issue without row or known file is unplaced", () => {
  const issue = { type: "MALFORMED_ROW" };
  const { cells, unplaced } = mapServerIssues([issue], {
    rows: [{}],
    columnsDef: [],
    keepsPhotoSlots: true,
    dateDisplayColumnFor: () => null,
    photoColumns: [],
    photoNames: () => [],
  });
  expect(unplaced).toHaveLength(1);
  expect(unplaced[0]).toBe(issue);
  expect(cells).toEqual({});
});

test("storedForm is numeric only through types or coordinates", () => {
  expect(storedForm("Encounter.measurement0.samplingProtocol", "01", {})).toBe("01");
  const len = { "Encounter.length": "double" };
  expect(sameValue("Encounter.length", "3.0", "Encounter.length", "3", len)).toBe(true);
  const ms = { "Encounter.dateInMilliseconds": "long" };
  const f = "Encounter.dateInMilliseconds";
  expect(sameValue(f, "0100", f, "100", ms)).toBe(true);
  expect(sameValue(f, "0100", f, "100", {})).toBe(false);
});

test("coordinate spellings are exact and compare numerically without types", () => {
  expect(storedForm("Encounter.latitude", "45.10", {})).toBe(storedForm("Encounter.latitude", "45.1", {}));
  expect(storedForm("Sighting.decimalLongitude", "7.0", {})).toBe("7");
  const { cells } = mapServerIssues(
    [{ rowNumber: 0, fieldName: "Encounter.longitude", type: "INVALID_VALUE", details: "w" }],
    { rows: [{}], columnsDef: ["Encounter.decimalLatitude"], keepsPhotoSlots: true,
      dateDisplayColumnFor: () => null, photoColumns: [], photoNames: () => [] },
  );
  expect(cells[0]["Encounter.decimalLatitude"]).toBeDefined();
});

test("non-decimal numeric forms defer to the server", () => {
  const types = { "Encounter.length": "double" };
  const f = "Encounter.length";
  expect(sameValue(f, "1d", f, "1", types)).toBe(true);
  expect(sameValue(f, "0x10", f, "16", types)).toBe(true);
  expect(sameValue(f, "abc", f, "abd", types)).toBe(true);
  expect(sameValue("Encounter.researcherComments", "1d", "Encounter.researcherComments", "1", types)).toBe(false);
  expect(storedForm(f, "0x10", types)).toBe("0x10");
  expect(storedForm(f, "1e1", types)).toBe("10");
});
