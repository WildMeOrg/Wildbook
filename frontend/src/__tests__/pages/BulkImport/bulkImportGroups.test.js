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
import {
  checkGroups,
  mergedGroupRaw,
} from "../../../pages/BulkImport/bulkImportGroupChecks";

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

const { cases: equalityCases } = JSON.parse(
  fs.readFileSync(
    path.resolve(
      __dirname,
      "../../../../../src/test/resources/bulk-import/group-equality-cases.json",
    ),
    "utf8",
  ),
);
const ofKind = (kind) => equalityCases.filter((c) => c.kind === kind);
const fixtureTypes = {
  "Sighting.fieldSurveyCode": "int",
  "Sighting.numCalves": "int",
  "Encounter.decimalLatitude": "double",
  "Encounter.latitude": "double",
  "Sighting.decimalLatitude": "double",
  "Survey.id": "string",
};

// the shared Java/Jest fixture; compoundGroup cases need checkGroups (tested below)
describe("equality matches the shared Java/Jest fixture", () => {
  test("the fixture has scalar, compound and allele cases", () => {
    expect(ofKind("scalar").length).toBeGreaterThan(0);
    expect(ofKind("compound").length).toBeGreaterThan(0);
    expect(ofKind("alleleToken").length).toBeGreaterThan(0);
  });

  test.each(ofKind("alleleToken").map((c) => [c.name, c]))(
    "alleleToken %s",
    (_, c) => {
      expect(javaIntToken(c.token) !== "invalid").toBe(c.valid);
    },
  );

  test.each(ofKind("scalar").map((c) => [c.name, c]))("scalar %s", (_, c) => {
    expect(sameValue(c.fieldA, c.a, c.fieldB, c.b, fixtureTypes)).toBe(c.equal);
  });

  test.each(ofKind("compound").map((c) => [c.name, c]))(
    "compound %s",
    (_, c) => {
      expect(sameCompoundSet(c.rowA, c.rowB, fixtureTypes)).toBe(c.equal);
    },
  );
});

const dateCol = (f) =>
  /^Sighting\.(year|month|day|hour|minutes)$/.test(f) ? "Encounter.year" : null;

test("hiddenFieldIssueShownOnDisplayedColumn", () => {
  const ctx = {
    rows: [{}, {}, {}],
    columnsDef: [
      "Encounter.genus",
      "Encounter.decimalLatitude",
      "Encounter.year",
    ],
    keepsPhotoSlots: true,
    dateDisplayColumnFor: dateCol,
    photoColumns: [],
    photoNames: () => [],
  };
  const { cells } = mapServerIssues(
    [
      {
        rowNumber: 2,
        fieldName: "Encounter.specificEpithet",
        type: "INVALID_VALUE",
        details: "x",
      },
      {
        rowNumber: 1,
        fieldName: "Encounter.decimalLongitude",
        type: "INVALID_VALUE",
        details: "y",
      },
      {
        rowNumber: 0,
        fieldName: "Sighting.month",
        type: "INVALID_VALUE",
        details: "z",
      },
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
  const issue = {
    rowNumber: 1,
    fieldName: "Encounter.decimalLongitude",
    type: "INVALID_VALUE",
    details: "q",
  };
  const placed = mapServerIssues([issue], {
    ...base,
    columnsDef: ["Sighting.decimalLatitude"],
  });
  expect(placed.cells[1]["Sighting.decimalLatitude"]).toBeDefined();
  const none = mapServerIssues([issue], {
    ...base,
    columnsDef: ["Encounter.genus"],
  });
  expect(none.unplaced).toEqual([issue]);
  expect(none.cells).toEqual({});
});

test("filename-only issue marks every referencing cell", () => {
  const rows = [
    { "Encounter.mediaAsset0": "a.jpg" },
    { "Encounter.mediaAsset0": "b.jpg", "Encounter.mediaAsset1": "a.jpg" },
  ];
  const { cells, unplaced } = mapServerIssues(
    [
      {
        type: "INVALID_IMAGE",
        filename: "a.jpg",
        details: "a.jpg is not a valid file",
      },
    ],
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
  expect(storedForm("Encounter.measurement0.samplingProtocol", "01", {})).toBe(
    "01",
  );
  const len = { "Encounter.length": "double" };
  expect(
    sameValue("Encounter.length", "3.0", "Encounter.length", "3", len),
  ).toBe(true);
  const ms = { "Encounter.dateInMilliseconds": "long" };
  const f = "Encounter.dateInMilliseconds";
  expect(sameValue(f, "0100", f, "100", ms)).toBe(true);
  expect(sameValue(f, "0100", f, "100", {})).toBe(false);
});

test("coordinate spellings are exact and compare numerically without types", () => {
  expect(storedForm("Encounter.latitude", "45.10", {})).toBe(
    storedForm("Encounter.latitude", "45.1", {}),
  );
  expect(storedForm("Sighting.decimalLongitude", "7.0", {})).toBe("7");
  const { cells } = mapServerIssues(
    [
      {
        rowNumber: 0,
        fieldName: "Encounter.longitude",
        type: "INVALID_VALUE",
        details: "w",
      },
    ],
    {
      rows: [{}],
      columnsDef: ["Encounter.decimalLatitude"],
      keepsPhotoSlots: true,
      dateDisplayColumnFor: () => null,
      photoColumns: [],
      photoNames: () => [],
    },
  );
  expect(cells[0]["Encounter.decimalLatitude"]).toBeDefined();
});

test("non-decimal numeric forms defer to the server", () => {
  const types = { "Encounter.length": "double" };
  const f = "Encounter.length";
  expect(sameValue(f, "1d", f, "1", types)).toBe(true);
  expect(sameValue(f, "0x10", f, "16", types)).toBe(true);
  expect(sameValue(f, "abc", f, "abd", types)).toBe(true);
  expect(
    sameValue(
      "Encounter.researcherComments",
      "1d",
      "Encounter.researcherComments",
      "1",
      types,
    ),
  ).toBe(false);
  expect(storedForm(f, "0x10", types)).toBe("0x10");
  expect(storedForm(f, "1e1", types)).toBe("10");
});

// ---- Task 2: group checks on merged raw components (mirror of the server's C3-C8) ----

// literal copies of BulkValidator.FIELD_ALIASES / SAME_TARGET_FIELDS / DATE_MILLIS_FIELDS /
// DATE_CALENDAR_FIELDS (the page receives them from site settings)
const TABLES = {
  aliases: [
    ["Encounter.id", "Encounter.catalogNumber"],
    ["Encounter.sightingID", "Sighting.sightingID"],
    ["Encounter.individualID", "MarkedIndividual.individualID"],
    [
      "Encounter.decimalLatitude",
      "Encounter.latitude",
      "Sighting.decimalLatitude",
    ],
    [
      "Encounter.decimalLongitude",
      "Encounter.longitude",
      "Sighting.decimalLongitude",
    ],
    [
      "Encounter.dateInMilliseconds",
      "Sighting.dateInMilliseconds",
      "Sighting.millis",
    ],
    ["Encounter.year", "Sighting.year"],
    ["Encounter.month", "Sighting.month"],
    ["Encounter.day", "Sighting.day"],
    ["Encounter.hour", "Sighting.hour"],
    ["Encounter.minutes", "Sighting.minutes"],
    ["MarkedIndividual.nickName", "MarkedIndividual.nickname"],
    ["Sighting.fieldSurveyCode", "Survey.id"],
    ["Sighting.seaSurfaceTemp", "Sighting.seaSurfaceTemperature"],
    ["Survey.vessel", "SurveyTrack.vesselID"],
    [
      "TissueSample.sampleID",
      "MicrosatelliteMarkersAnalysis.analysisID",
      "SexAnalysis.processingLabTaskID",
    ],
  ],
  sameTarget: [
    ["Encounter.behavior", "Sighting.groupBehavior"],
    ["Sighting.comments", "Survey.comments"],
  ],
  millis: [
    "Encounter.dateInMilliseconds",
    "Sighting.dateInMilliseconds",
    "Sighting.millis",
  ],
  calendar: [
    "Encounter.year",
    "Encounter.month",
    "Encounter.day",
    "Encounter.hour",
    "Encounter.minutes",
    "Sighting.year",
    "Sighting.month",
    "Sighting.day",
    "Sighting.hour",
    "Sighting.minutes",
  ],
};
// as the page builds it from bulkImportMinimalFields plus the millis/calendar tables
const TYPES = {
  "Encounter.otherCatalogNumbers": "string",
  "Encounter.researcherComments": "string",
  "Sighting.fieldSurveyCode": "int",
  "Sighting.individualCount": "int",
  "Encounter.depth": "double",
  "Encounter.measurement0": "double",
  "Encounter.length": "double",
  "Encounter.measurement.length": "double",
  ...Object.fromEntries(TABLES.millis.map((f) => [f, "long"])),
  ...Object.fromEntries(TABLES.calendar.map((f) => [f, "int"])),
};
// columns the grid shows through another column
const HIDDEN = new Set([
  "Encounter.specificEpithet",
  "Encounter.decimalLongitude",
  "Encounter.longitude",
  "Encounter.latitude",
  "Sighting.decimalLatitude",
  "Sighting.decimalLongitude",
  ...TABLES.calendar.filter((f) => f !== "Encounter.year"),
]);
const SHOWN = [
  "Encounter.mediaAsset0",
  "Encounter.genus",
  "Encounter.decimalLatitude",
  "Encounter.year",
];
const emittedIds = new Set();
const groupOpts = (rows, extra = {}) => ({
  columnsDef: [
    ...new Set([
      ...SHOWN,
      ...(extra.requiredColumns || []),
      ...rows.flatMap((r) => Object.keys(r)).filter((c) => !HIDDEN.has(c)),
    ]),
  ],
  keepsPhotoSlots: true,
  exactSlotMode: false,
  dateDisplayColumnFor: (f) =>
    /^(Encounter|Sighting)\.(year|month|day|hour|minutes)$/.test(f)
      ? "Encounter.year"
      : null,
  types: TYPES,
  photoColumns: ["Encounter.mediaAsset0"],
  photoNames: (v) => (v ? [String(v)] : []),
  measurementNames: ["length"],
  knownColumn: () => true,
  labeledKeywordLabels: [],
  tables: TABLES,
  validSpecies: ["Megaptera novaeangliae"],
  requiredColumns: [],
  now: new Date("2026-11-24T10:30:00Z"),
  ...extra,
});
const check = (rows, extra) => {
  const errs = checkGroups(rows, groupOpts(rows, extra));
  Object.values(errs).forEach((byCol) =>
    Object.values(byCol).forEach((e) => emittedIds.add(e.id)),
  );
  return errs;
};
// errors as {row: {column: id}}
const ids = (errs) =>
  Object.fromEntries(
    Object.entries(errs).map(([r, byCol]) => [
      r,
      Object.fromEntries(Object.entries(byCol).map(([c, e]) => [c, e.id])),
    ]),
  );
// grouped rows of group "G", each with its own photo
const grouped = (...cells) =>
  cells.map((c, i) => ({
    [GROUP_KEY]: "G",
    "Encounter.mediaAsset0": `p${i}.jpg`,
    ...c,
  }));
const CONFLICT = "BULKIMPORT_ERROR_GROUP_CONFLICT";
const REMARKS = "BULKIMPORT_ERROR_GROUP_REMARKS_CONFLICT";
const INCOMPLETE = "BULKIMPORT_ERROR_GROUP_INCOMPLETE";
const NOT_IMPORTED = "BULKIMPORT_ERROR_GROUP_NOT_IMPORTED";
const ORPHAN = "BULKIMPORT_ERROR_GROUP_ORPHAN_PHOTO_FIELD";
const DATEFORMAT = "BULKIMPORT_ERROR_INVALID_DATEFORMAT";

test("scalar conflict marks every supplying cell", () => {
  const errs = check(
    grouped({ "Encounter.sex": "male" }, { "Encounter.sex": "female" }),
  );
  expect(ids(errs)).toEqual({
    0: { "Encounter.sex": CONFLICT },
    1: { "Encounter.sex": CONFLICT },
  });
  expect(errs[0]["Encounter.sex"].values).toEqual({
    key: "G",
    values: '"male", "female"',
  });
});

test("blank cells abstain; numeric forms agree for numeric fields", () => {
  expect(
    check(
      grouped(
        {
          "Encounter.decimalLatitude": "45.1",
          "Encounter.decimalLongitude": "-122",
        },
        { "Encounter.decimalLatitude": "45.10" },
        { "Encounter.decimalLatitude": "" },
      ),
    ),
  ).toEqual({});
});

test("numeric-looking text compares as text", () => {
  expect(
    ids(
      check(
        grouped(
          { "Encounter.otherCatalogNumbers": "001" },
          { "Encounter.otherCatalogNumbers": "1" },
        ),
      ),
    ),
  ).toEqual({
    0: { "Encounter.otherCatalogNumbers": CONFLICT },
    1: { "Encounter.otherCatalogNumbers": CONFLICT },
  });
});

test("two different per-photo keywords are not a conflict", () => {
  expect(
    check(
      grouped({ "Encounter.keyword0": "a" }, { "Encounter.keyword0": "b" }),
    ),
  ).toEqual({});
});

test("alias family compared", () => {
  const rows = grouped(
    { "Encounter.decimalLatitude": "1", "Encounter.decimalLongitude": "5" },
    { "Sighting.decimalLatitude": "2" },
  );
  expect(ids(check(rows))).toEqual({
    0: { "Encounter.decimalLatitude": CONFLICT },
    1: { "Encounter.decimalLatitude": CONFLICT },
  });
});

test("same-target pair compared", () => {
  expect(
    ids(
      check(
        grouped(
          { "Encounter.behavior": "a" },
          { "Sighting.groupBehavior": "b" },
        ),
      ),
    ),
  ).toEqual({
    0: { "Encounter.behavior": CONFLICT },
    1: { "Sighting.groupBehavior": CONFLICT },
  });
});

test("remarks conflict has its own message", () => {
  const errs = check(
    grouped(
      { "Encounter.researcherComments": "x", "Sighting.comments": "c1" },
      { "Encounter.researcherComments": "y", "Survey.comments": "c2" },
    ),
  );
  expect(ids(errs)).toEqual({
    0: {
      "Encounter.researcherComments": REMARKS,
      "Sighting.comments": REMARKS,
    },
    1: { "Encounter.researcherComments": REMARKS, "Survey.comments": REMARKS },
  });
  expect(errs[0]["Encounter.researcherComments"].values.key).toBe("G");
});

test("millis with month in a group is rejected", () => {
  expect(
    ids(
      check(
        grouped(
          { "Encounter.dateInMilliseconds": "1000" },
          { "Sighting.month": "3" },
        ),
      ),
    ),
  ).toEqual({
    0: { "Encounter.dateInMilliseconds": "BULKIMPORT_ERROR_GROUP_DATE_MIX" },
    1: { "Encounter.year": "BULKIMPORT_ERROR_GROUP_DATE_MIX" },
  });
});

test("compound set: identical repeat fine; project on row0 and measurement on row1 conflict", () => {
  const project = {
    "Encounter.project0.projectIdPrefix": "P",
    "Encounter.project0.researchProjectName": "A",
  };
  expect(check(grouped(project, { ...project }))).toEqual({});
  const errs = check(grouped(project, { "Encounter.measurement0": "3" }));
  expect(ids(errs)).toEqual({
    0: {
      "Encounter.project0.projectIdPrefix": CONFLICT,
      "Encounter.project0.researchProjectName": CONFLICT,
    },
    1: { "Encounter.measurement0": CONFLICT },
  });
  expect(errs[1]["Encounter.measurement0"].values.values).toBe(
    "Encounter.measurement0, Encounter.project0.projectIdPrefix, Encounter.project0.researchProjectName",
  );
});

test("shared compoundGroup cases blame every supplying row", () => {
  const { cases } = JSON.parse(
    fs.readFileSync(
      path.resolve(
        __dirname,
        "../../../../../src/test/resources/bulk-import/group-equality-cases.json",
      ),
      "utf8",
    ),
  );
  const groupCases = cases.filter((c) => c.kind === "compoundGroup");
  expect(groupCases.length).toBeGreaterThanOrEqual(2);
  for (const c of groupCases) {
    const rows = c.rows.map((r, i) => ({
      ...r,
      [GROUP_KEY]: "G",
      "Encounter.mediaAsset0": `p${i}.jpg`,
    }));
    const errs = check(rows);
    const blamed = [];
    Object.entries(errs).forEach(([r, byCol]) =>
      Object.entries(byCol).forEach(([col, e]) => {
        if (e.id === CONFLICT) blamed.push([Number(r), col]);
      }),
    );
    const key = (list) => list.map(([r, col]) => `${r}|${col}`).sort();
    expect([c.name, key(blamed)]).toEqual([c.name, key(c.blamed)]);
  }
});

test("two spellings of one measurement in one row", () => {
  // the server visits a row's columns in name order, so the later column is measurement0
  expect(
    ids(
      check(
        grouped({ "Encounter.measurement0": "3", "Encounter.length": "3" }),
      ),
    ),
  ).toEqual({
    0: {
      "Encounter.measurement0": "BULKIMPORT_ERROR_GROUP_MEASUREMENT_DUPLICATE",
    },
  });
  expect(
    ids(
      check(
        grouped({ "Encounter.measurement0": "3" }, { "Encounter.length": "3" }),
      ),
    ),
  ).toEqual({
    0: { "Encounter.measurement0": CONFLICT },
    1: { "Encounter.length": CONFLICT },
  });
});

test("unknown populated column on a grouped row is an error", () => {
  const knownColumn = (c) => c !== "Encounter.mystery";
  expect(
    ids(check(grouped({ "Encounter.mystery": "x" }), { knownColumn })),
  ).toEqual({
    0: { "Encounter.mystery": "BULKIMPORT_ERROR_GROUP_UNKNOWN_COLUMN" },
  });
  expect(
    check(grouped({ "Encounter.mystery": "  " }), { knownColumn }),
  ).toEqual({});
});

test("orphan rule follows exactSlotMode, not keepsPhotoSlots", () => {
  const rows = [
    {
      [GROUP_KEY]: "G",
      "Encounter.mediaAsset0": "a",
      "Encounter.mediaAsset2": "c",
      "Encounter.keyword1": "k",
    },
  ];
  expect(check(rows, { exactSlotMode: false, keepsPhotoSlots: true })).toEqual(
    {},
  );
  expect(ids(check(rows, { exactSlotMode: true }))).toEqual({
    0: { "Encounter.keyword1": ORPHAN },
  });
});

test("alleles: integer tokens, trailing empty token", () => {
  const genotype = (alleles0) =>
    grouped({
      "TissueSample.sampleID": "S1",
      "MicrosatelliteMarkersAnalysis.alleleNames": "A,B",
      "MicrosatelliteMarkersAnalysis.alleles0": alleles0,
      "MicrosatelliteMarkersAnalysis.alleles1": "3,+7",
    });
  expect(check(genotype("1, 2"))).toEqual({});
  const allThree = {
    0: {
      "MicrosatelliteMarkersAnalysis.alleleNames": INCOMPLETE,
      "MicrosatelliteMarkersAnalysis.alleles0": INCOMPLETE,
      "MicrosatelliteMarkersAnalysis.alleles1": INCOMPLETE,
    },
  };
  expect(ids(check(genotype("1,2,")))).toEqual(allThree);
  expect(ids(check(genotype("1,x")))).toEqual(allThree);
  expect(ids(check(genotype("1,2147483648")))).toEqual(allThree);
});

test("same name label with two values conflicts", () => {
  const errs = check(
    grouped({
      "Encounter.individualID": "I1",
      "MarkedIndividual.name0.label": "alias",
      "MarkedIndividual.name0.value": "A",
      "MarkedIndividual.name1.label": "alias",
      "MarkedIndividual.name1.value": "B",
    }),
  );
  expect(ids(errs)).toEqual({
    0: { "MarkedIndividual.name1.value": CONFLICT },
  });
});

test("unboxed labeled keyword on a grouped row is rejected", () => {
  const rows = [
    {
      [GROUP_KEY]: "G",
      "Encounter.mediaAsset0": "a.jpg",
      "Encounter.mediaAsset0.colour": "red",
    },
  ];
  const labeledKeywordLabels = ["colour"];
  expect(
    ids(check(rows, { labeledKeywordLabels, exactSlotMode: false })),
  ).toEqual({ 0: { "Encounter.mediaAsset0.colour": NOT_IMPORTED } });
  expect(check(rows, { labeledKeywordLabels, exactSlotMode: true })).toEqual(
    {},
  );
});

test("individual prerequisites", () => {
  expect(
    ids(
      check(
        grouped({
          "MarkedIndividual.name0.label": "alias",
          "MarkedIndividual.name0.value": "A",
        }),
      ),
    ),
  ).toEqual({
    0: {
      "MarkedIndividual.name0.label": INCOMPLETE,
      "MarkedIndividual.name0.value": INCOMPLETE,
    },
  });
  const nick = check(grouped({ "MarkedIndividual.nickname": "Bob" }));
  expect(ids(nick)).toEqual({ 0: { "MarkedIndividual.nickname": INCOMPLETE } });
  expect(nick[0]["MarkedIndividual.nickname"].values).toEqual({
    key: "G",
    field: "Encounter.individualID",
  });
  const role = check(grouped({ "Membership.role": "lead" }));
  expect(ids(role)).toEqual({ 0: { "Membership.role": INCOMPLETE } });
  expect(role[0]["Membership.role"].values.field).toBe(
    "SocialUnit.socialUnitName",
  );
  expect(ids(check(grouped({ "SocialUnit.socialUnitName": "pod" })))).toEqual({
    0: { "SocialUnit.socialUnitName": INCOMPLETE },
  });
  expect(
    check(
      grouped(
        {
          "MarkedIndividual.name0.label": "alias",
          "MarkedIndividual.name0.value": "A",
          "MarkedIndividual.nickname": "Bob",
          "SocialUnit.socialUnitName": "pod",
          "Membership.role": "lead",
        },
        { "Encounter.individualID": "I1" },
      ),
    ),
  ).toEqual({});
});

test("text compares verbatim", () => {
  expect(
    ids(
      check(
        grouped(
          { "Encounter.researcherComments": "a " },
          { "Encounter.researcherComments": "a" },
        ),
      ),
    ),
  ).toEqual({
    0: { "Encounter.researcherComments": REMARKS },
    1: { "Encounter.researcherComments": REMARKS },
  });
});

test("orphan per-photo metadata", () => {
  expect(
    ids(
      check(
        grouped({ "Encounter.mediaAsset1": "", "Encounter.keyword1": "k" }),
      ),
    ),
  ).toEqual({ 0: { "Encounter.keyword1": ORPHAN } });
});

test("date boundary judged at UTC+14", () => {
  const date = (month, day) =>
    grouped({
      "Encounter.year": "2026",
      "Encounter.month": month,
      ...(day === undefined ? {} : { "Encounter.day": day }),
    });
  expect(check(date("11", "25"))).toEqual({});
  expect(ids(check(date("11", "26")))).toEqual({
    0: { "Encounter.year": DATEFORMAT },
  });
  expect(ids(check(date("12")))).toEqual({
    0: { "Encounter.year": DATEFORMAT },
  });
  expect(check(date("11"))).toEqual({});
});

test("incomplete name and protocol reported", () => {
  const errs = check(
    grouped({
      "Encounter.individualID": "I1",
      "MarkedIndividual.name0.label": "alias",
      "Encounter.measurement0.samplingProtocol": "tape",
      "Encounter.submitter0.fullName": "Ann",
      "Encounter.project0.ownerUsername": "ann",
    }),
  );
  expect(ids(errs)).toEqual({
    0: {
      "MarkedIndividual.name0.label": INCOMPLETE,
      "Encounter.measurement0.samplingProtocol": INCOMPLETE,
      "Encounter.submitter0.fullName": INCOMPLETE,
      "Encounter.project0.ownerUsername": INCOMPLETE,
    },
  });
  expect(errs[0]["MarkedIndividual.name0.label"].values.field).toBe(
    "MarkedIndividual.name0.value",
  );
  expect(errs[0]["Encounter.measurement0.samplingProtocol"].values.field).toBe(
    "Encounter.measurement0",
  );
  expect(errs[0]["Encounter.submitter0.fullName"].values.field).toBe(
    "Encounter.submitter0.emailAddress",
  );
  expect(errs[0]["Encounter.project0.ownerUsername"].values.field).toBe(
    "Encounter.project0.projectIdPrefix and Encounter.project0.researchProjectName",
  );
});

test("grouped ID canonical, lowercase-equal; abbreviated rejected; shared with ungrouped row", () => {
  const UUID = "3f2504e0-4f89-11d3-9a0c-0305e82c3301";
  expect(
    check(
      grouped(
        { "Encounter.id": UUID.toUpperCase() },
        { "Encounter.catalogNumber": UUID },
      ),
    ),
  ).toEqual({});
  expect(ids(check(grouped({ "Encounter.id": "3f2504e0" })))).toEqual({
    0: { "Encounter.id": "BULKIMPORT_ERROR_GROUP_ID_FORMAT" },
  });
  const SHARED = "BULKIMPORT_ERROR_GROUP_ID_SHARED";
  expect(
    ids(
      check([
        {
          [GROUP_KEY]: "G",
          "Encounter.mediaAsset0": "a.jpg",
          "Encounter.id": UUID,
        },
        {
          "Encounter.mediaAsset0": "b.jpg",
          "Encounter.id": UUID.toUpperCase(),
        },
      ]),
    ),
  ).toEqual({ 0: { "Encounter.id": SHARED }, 1: { "Encounter.id": SHARED } });
  expect(
    ids(
      check([
        {
          [GROUP_KEY]: "G",
          "Encounter.mediaAsset0": "a.jpg",
          "Encounter.id": UUID,
        },
        {
          [GROUP_KEY]: "H",
          "Encounter.mediaAsset0": "b.jpg",
          "Encounter.catalogNumber": UUID,
        },
      ]),
    ),
  ).toEqual({
    0: { "Encounter.id": SHARED },
    1: { "Encounter.catalogNumber": SHARED },
  });
});

test("grouped row without photo; repeated photo; cap 200; missing upload in slot 2 left to photo validation", () => {
  expect(ids(check([{ [GROUP_KEY]: "G", "Encounter.sex": "male" }]))).toEqual({
    0: { "Encounter.mediaAsset0": "BULKIMPORT_ERROR_GROUP_ROW_NO_PHOTO" },
  });

  const repeated = check([
    { [GROUP_KEY]: "G", "Encounter.mediaAsset0": "a.jpg" },
    { [GROUP_KEY]: "g", "Encounter.mediaAsset0": "a.jpg" },
  ]);
  expect(ids(repeated)).toEqual({
    1: { "Encounter.mediaAsset0": "BULKIMPORT_ERROR_GROUP_REPEATED_PHOTO" },
  });
  expect(repeated[1]["Encounter.mediaAsset0"].values).toEqual({
    key: "g",
    row: 1,
  });
  // filenames compare verbatim
  expect(
    check([
      { [GROUP_KEY]: "G", "Encounter.mediaAsset0": "a.jpg" },
      { [GROUP_KEY]: "G", "Encounter.mediaAsset0": "a.jpg " },
    ]),
  ).toEqual({});

  const many = { [GROUP_KEY]: "G" };
  for (let i = 0; i <= 200; i++) many[`Encounter.mediaAsset${i}`] = `f${i}.jpg`;
  expect(ids(check([many]))).toEqual({
    0: { "Encounter.mediaAsset200": "BULKIMPORT_ERROR_GROUP_TOO_MANY_PHOTOS" },
  });

  expect(
    check([
      {
        [GROUP_KEY]: "G",
        "Encounter.mediaAsset0": "a.jpg",
        "Encounter.mediaAsset2": "not-uploaded.jpg",
      },
    ]),
  ).toEqual({});
});

test("species split across rows is valid when the pair is valid", () => {
  expect(
    check(
      grouped(
        { "Encounter.genus": "Megaptera" },
        { "Encounter.specificEpithet": "novaeangliae" },
      ),
    ),
  ).toEqual({});
  const SPECIES = "BULKIMPORT_ERROR_INVALID_INVALIDSPECIES";
  expect(
    ids(
      check(
        grouped(
          { "Encounter.genus": "Megaptera" },
          { "Encounter.specificEpithet": "nonesuch" },
          { "Encounter.sex": "male" },
        ),
      ),
    ),
  ).toEqual({
    0: { "Encounter.genus": SPECIES },
    1: { "Encounter.genus": SPECIES },
  });
});

test("coordinates split across rows are valid", () => {
  expect(
    check(
      grouped(
        { "Encounter.decimalLatitude": "45" },
        { "Encounter.decimalLongitude": "-122" },
      ),
    ),
  ).toEqual({});
  const LATLONG = "BULKIMPORT_ERROR_INVALID_INVALIDLATLONG";
  expect(
    ids(check(grouped({ "Encounter.decimalLatitude": "45" }, {}))),
  ).toEqual({
    0: { "Encounter.decimalLatitude": LATLONG },
  });
  expect(
    ids(
      check(
        grouped(
          { "Encounter.decimalLatitude": "95" },
          { "Sighting.decimalLongitude": "0" },
        ),
      ),
    ),
  ).toEqual({
    0: { "Encounter.decimalLatitude": LATLONG },
    1: { "Encounter.decimalLatitude": LATLONG },
  });
});

test("an error on a field the grid does not show lands on the row's group-key cell", () => {
  const LATLONG = "BULKIMPORT_ERROR_INVALID_INVALIDLATLONG";
  const rows = grouped({ "Encounter.decimalLongitude": "-122" });
  // only longitude: the grid shows no coordinate column for it
  const columnsDef = [GROUP_KEY, "Encounter.mediaAsset0", "Encounter.year"];
  const errs = check(rows, { columnsDef });
  expect(errs).toEqual({
    0: {
      [GROUP_KEY]: {
        id: LATLONG,
        values: expect.anything(),
        field: "Encounter.decimalLongitude",
      },
    },
  });
  // a shown field keeps its own cell and carries no field name
  const shown = check(rows, {
    columnsDef: [...columnsDef, "Encounter.decimalLatitude"],
  });
  expect(shown[0]["Encounter.decimalLatitude"].id).toBe(LATLONG);
  expect(shown[0]["Encounter.decimalLatitude"].field).toBeUndefined();
});

test("date split across rows validates merged", () => {
  expect(
    ids(
      check(
        grouped(
          { "Encounter.year": "2020" },
          { "Encounter.month": "2", "Encounter.day": "30" },
        ),
      ),
    ),
  ).toEqual({
    0: { "Encounter.year": DATEFORMAT },
    1: { "Encounter.year": DATEFORMAT },
  });
  expect(
    check(
      grouped(
        { "Encounter.year": "2020" },
        { "Sighting.month": "2", "Sighting.day": "29" },
      ),
    ),
  ).toEqual({});
});

test("required once per group", () => {
  const requiredColumns = ["Encounter.locationID"];
  expect(
    check(grouped({}, { "Encounter.locationID": "Bay" }), { requiredColumns }),
  ).toEqual({});
  const REQUIRED = "BULKIMPORT_ERROR_INVALID_REQUIREDFIELD";
  expect(ids(check(grouped({}, {}), { requiredColumns }))).toEqual({
    0: { "Encounter.locationID": REQUIRED },
    1: { "Encounter.locationID": REQUIRED },
  });
  expect(
    check(grouped({}, { "Sighting.millis": "1000" }), {
      requiredColumns: ["Encounter.year"],
    }),
  ).toEqual({});
  expect(
    ids(check(grouped({}, {}), { requiredColumns: ["Encounter.year"] })),
  ).toEqual({
    0: { "Encounter.year": REQUIRED },
    1: { "Encounter.year": REQUIRED },
  });
});

test("ungrouped rows produce no group errors", () => {
  expect(
    check(
      [
        {
          "Encounter.sex": "male",
          "Encounter.mystery": "x",
          "Encounter.keyword3": "k",
        },
        { "Encounter.sex": "female", "Encounter.project": "old" },
        { [GROUP_KEY]: "  ", "Encounter.mediaAsset0": "a.jpg" },
        { "Encounter.mediaAsset0": "a.jpg", "Encounter.decimalLatitude": "45" },
      ],
      {
        knownColumn: (c) => c !== "Encounter.mystery",
        requiredColumns: ["Encounter.locationID"],
      },
    ),
  ).toEqual({});
});

test("mergedGroupRaw keeps one agreed value per alias family", () => {
  const rows = [
    {
      "Sighting.year": "2020",
      "Encounter.sex": "male",
      "Encounter.mediaAsset0": "a",
    },
    {
      "Encounter.year": "2020",
      "Encounter.sex": "female",
      "Encounter.genus": " ",
    },
  ];
  expect(mergedGroupRaw(rows, [0, 1], TABLES, TYPES)).toEqual({
    "Encounter.year": "2020",
  });
});

test("every emitted message id resolves", () => {
  const en = require("../../../locale/en.json");
  expect(emittedIds.size).toBeGreaterThanOrEqual(17);
  for (const id of emittedIds)
    expect([id, typeof en[id]]).toEqual([id, "string"]);
});

test("two valid longs past 2^53 compare exactly", () => {
  const f = "Encounter.dateInMilliseconds";
  const ms = { [f]: "long" };
  expect(sameValue(f, "-9007199254740992", f, "-9007199254740993", ms)).toBe(
    false,
  );
  expect(sameValue(f, "9007199254740993", f, "+9007199254740993", ms)).toBe(
    true,
  );
  expect(sameValue(f, "0100", f, "100", ms)).toBe(true);
});
