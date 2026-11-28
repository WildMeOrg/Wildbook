import React from "react";
import { act, screen } from "@testing-library/react";
import { toJS } from "mobx";
import usePostBulkImport from "../../../models/bulkImport/usePostBulkImport";
import { useSiteSettings } from "../../../SiteSettingsContext";
import { BulkImportTableReview } from "../../../pages/BulkImport/BulkImportTableReview";
import { BulkImportSetLocation } from "../../../pages/BulkImport/BulkImportSetLocation";
import { isReadyToImport } from "../../../pages/BulkImport/bulkImportReady";
import {
  GROUP_KEY,
  mapServerIssues,
  displayColumnFor,
} from "../../../pages/BulkImport/bulkImportGroups";
import { checkGroups } from "../../../pages/BulkImport/bulkImportGroupChecks";
import { renderWithProviders } from "../../../utils/utils";
import { startImport, uploadCsv } from "../../../__fixtures__/bulkImportUpload";
import {
  groupSiteData,
  groupStore,
  SPECIES,
} from "../../../__fixtures__/bulkImportGroupSettings";

jest.mock("@flowjs/flow.js", () =>
  jest.fn().mockImplementation(() => ({
    opts: { query: {} },
    assignBrowse: jest.fn(),
    on: jest.fn(),
    files: [],
  })),
);
jest.mock("../../../models/bulkImport/usePostBulkImport");
jest.mock("../../../SiteSettingsContext", () => ({
  useSiteSettings: jest.fn(),
}));
jest.mock("antd/es/tree-select", () => {
  const TreeSelect = () => <div data-testid="tree-select" />;
  TreeSelect.displayName = "TreeSelect";
  return TreeSelect;
});

const A0 = "Encounter.mediaAsset0";
const A1 = "Encounter.mediaAsset1";
const A2 = "Encounter.mediaAsset2";
const YEAR = "Encounter.year";
const GENUS = "Encounter.genus";
const EPITHET = "Encounter.specificEpithet";
const LOC = "Encounter.locationID";
const INVALID_DATE = "BULKIMPORT_ERROR_INVALID_DATEFORMAT";
// the columns every valid group needs once
const BASE = `${GROUP_KEY},${YEAR},${GENUS},${EPITHET},${LOC}`;

const submitMock = jest.fn();

// parses through the real spreadsheet step; kept: the sheet keeps separate photo slots, as
// the parser does for a sheet with a grouped row
const parse = async (csv, rows, { kept = false, uploaded = [] } = {}) => {
  const store = groupStore();
  store._uploadedImages = uploaded;
  await uploadCsv(csv, rows, store, { unmount: true });
  if (kept) store.rebuildPhotoSlotsFromRaw();
  store.revalidate();
  return store;
};

const nextButton = () => document.getElementById("table-review-next-button");

// every test parses through the real spreadsheet step, slow on a loaded build
jest.setTimeout(30000);

beforeEach(() => {
  submitMock.mockReset();
  submitMock.mockResolvedValue({ status: 200, data: { bulkImportId: "b1" } });
  usePostBulkImport.mockReturnValue({ submit: submitMock, isLoading: false });
  useSiteSettings.mockReturnValue({ data: groupSiteData() });
  localStorage.clear();
});

describe("photo slots", () => {
  test("grouped sheet keeps separate photo slots", async () => {
    const store = await parse(
      `${BASE},${A0},${A1}\n` +
        `G1,2020,Megaptera,novaeangliae,L1,a.jpg,b.jpg\n` +
        `G1,,,,,c.jpg,\n`,
      2,
      { kept: true },
    );
    expect(store.keepsPhotoSlots).toBe(true);
    expect(store.photoColumns).toEqual([A0, A1]);
    expect(store.photoNames("a, b.jpg")).toEqual(["a, b.jpg"]);
    expect(store.spreadsheetData[0][A0]).toBe("a.jpg");
    expect(store.spreadsheetData[0][A1]).toBe("b.jpg");
  });

  test("all-blank keys keep today's display", async () => {
    const store = await parse(
      `${BASE},${A0},${A1}\n,2020,Megaptera,novaeangliae,L1,a.jpg,b.jpg\n`,
      1,
    );
    expect(store._photoSlotsKept).toBe(false);
    expect(store.keepsPhotoSlots).toBe(false);
    expect(store.photoColumns).toEqual([A0]);
    expect(store.spreadsheetData[0][A0]).toBe("a.jpg, b.jpg");
  });

  test("unboxed grouped sheet validates every photo slot", async () => {
    const store = await parse(
      `${BASE},${A0},${A1},${A2}\nG1,2020,Megaptera,novaeangliae,L1,a.jpg,b.jpg,c.jpg\n`,
      1,
      { kept: true, uploaded: ["a.jpg", "b.jpg"] },
    );
    expect(store.isBoxedSheet).toBe(false);
    expect(store.validationErrors).toEqual({ 0: { [A2]: "MISSINGc.jpg" } });
  });

  test("firstKeyEditRebuildsSlotsFromRaw", async () => {
    const store = await parse(
      `${BASE},${A0},${A2},Encounter.keyword1\n` +
        `,2020,Megaptera,novaeangliae,L1,a.jpg,"c, d.jpg",k\n`,
      1,
      { uploaded: ["a.jpg", "c, d.jpg"] },
    );
    expect(store.keepsPhotoSlots).toBe(false);
    expect(store.spreadsheetData[0][A0]).toBe("a.jpg, c, d.jpg");
    const rawBefore = toJS(store.rawData[0]);

    expect(store.updateCellValue(0, GROUP_KEY, "G")).toBe(true);
    store.revalidate();

    expect(store.keepsPhotoSlots).toBe(true);
    expect(store.columnsDef).toEqual(
      expect.arrayContaining([A0, A2, "Encounter.keyword1"]),
    );
    expect(store.columnsDef).not.toContain(A1);
    expect(store.spreadsheetData[0][A0]).toBe("a.jpg");
    expect(store.spreadsheetData[0][A2]).toBe("c, d.jpg");
    expect(toJS(store.rawData[0])).toEqual({ ...rawBefore, [GROUP_KEY]: "G" });
    expect(store.validationErrors).toEqual({});

    const resumed = groupStore();
    resumed.hydrate(JSON.parse(JSON.stringify(store.stateSnapshot)));
    expect(resumed.keepsPhotoSlots).toBe(true);
    expect(resumed.columnsDef).toEqual(store.columnsDef);

    const { fieldNames, rows } = await startImport(store, submitMock);
    expect(fieldNames).toEqual(
      expect.arrayContaining([A0, A2, "Encounter.keyword1", GROUP_KEY]),
    );
    expect(fieldNames).not.toContain(A1);
    expect(rows[0][A0]).toBe("a.jpg");
    expect(rows[0][A2]).toBe("c, d.jpg");
    expect(rows[0]).not.toHaveProperty(A1);
    expect(rows[0]["Encounter.keyword1"]).toBe("k");
  });

  test("upload refresh keeps a repeated-photo error", async () => {
    const store = await parse(
      `${BASE},${A0}\nG1,2020,Megaptera,novaeangliae,L1,a.jpg\nG1,,,,,a.jpg\n`,
      2,
      { kept: true, uploaded: ["b.jpg"] },
    );
    jest.useFakeTimers();
    try {
      renderWithProviders(<BulkImportTableReview store={store} />);
      act(() => jest.advanceTimersByTime(500));
      expect(store.validationErrors[1][A0].id).toBe(
        "BULKIMPORT_ERROR_GROUP_REPEATED_PHOTO",
      );
      act(() => {
        store._uploadedImages.push("a.jpg");
      });
      act(() => jest.advanceTimersByTime(2000));
      expect(store.validationErrors[1][A0].id).toBe(
        "BULKIMPORT_ERROR_GROUP_REPEATED_PHOTO",
      );
      expect(store.validationErrors[0]).toBeUndefined();
      expect(nextButton()).toBeDisabled();
    } finally {
      jest.useRealTimers();
    }
  });
});

describe("display and commit", () => {
  test("displayFromRaw matches the parser's display", async () => {
    const store = await parse(
      "Encounter.year,Encounter.month,Encounter.day,Encounter.hour,Encounter.minutes," +
        `Encounter.decimalLatitude,Encounter.decimalLongitude,${GENUS},${EPITHET},${A0},${A1}\n` +
        "2020,3,4,5,6,1.5,2.5,Megaptera,novaeangliae,a.jpg,b.jpg\n" +
        "2021,,,,,-3,,Megaptera,,c.jpg,\n" +
        "2019,12,,,,,,,,,d.jpg\n",
      3,
    );
    expect(store.spreadsheetData[0][YEAR]).toBe("2020-03-04T05:06");
    expect(store.spreadsheetData[1]["Encounter.decimalLatitude"]).toBe("-3, ");
    [0, 1, 2].forEach((r) =>
      [YEAR, "Encounter.decimalLatitude", GENUS, A0].forEach((col) =>
        expect(store.displayFromRaw(r, col)).toBe(
          String(store.spreadsheetData[r][col] ?? ""),
        ),
      ),
    );
  });

  test("unchangedBlurWritesNothing", async () => {
    const store = await parse(
      `Encounter.verbatimLocality,${GENUS},${EPITHET}\nBay,Megaptera,novaeangliae\n`,
      1,
    );
    const before = JSON.stringify(store.rawData);
    ["Encounter.verbatimLocality", GENUS].forEach((col) =>
      expect(store.updateCellValue(0, col, store.displayFromRaw(0, col))).toBe(
        false,
      ),
    );
    expect(JSON.stringify(store.rawData)).toBe(before);
  });

  test("read-only cell never writes", async () => {
    const store = await parse(
      `Encounter.dateInMilliseconds,${GENUS}\n1700000000000,Megaptera\n`,
      1,
    );
    store.setColumnsDef([YEAR, ...store.columnsDef]);
    expect(store.isReadOnlyColumn(YEAR)).toBe(true);
    expect(store.isCellEditable(YEAR)).toBe(false);
    expect(store.updateCellValue(0, YEAR, "2020")).toBe(false);
    expect(store.rawData[0]).not.toHaveProperty(YEAR);
    expect(store.spreadsheetData[0]).not.toHaveProperty(YEAR);
  });

  test("editing species writes both raw parts", async () => {
    const store = await parse(
      `${GENUS},${EPITHET}\nTursiops,truncatus\nTursiops,truncatus\n`,
      2,
    );
    expect(store.updateCellValue(1, GENUS, "Megaptera novaeangliae")).toBe(
      true,
    );
    expect(store.rawData[1][GENUS]).toBe("Megaptera");
    expect(store.rawData[1][EPITHET]).toBe("novaeangliae");
    expect(store.spreadsheetData[1][GENUS]).toBe("Megaptera novaeangliae");
    expect(store.rawData[0][GENUS]).toBe("Tursiops");
  });

  test("clearing a date clears its components", async () => {
    const store = await parse(
      `Encounter.year,Encounter.month,${GENUS}\n2020,3,Megaptera\n`,
      1,
    );
    expect(store.dateDisplayMap).toEqual({ [YEAR]: "Encounter" });
    const columns = [...store.rawColumns];
    expect(store.updateCellValue(0, YEAR, "")).toBe(true);
    expect(store.rawData[0][YEAR]).toBe("");
    expect(store.rawData[0]["Encounter.month"]).toBe("");
    expect(store.rawData[0]).not.toHaveProperty("Encounter.day");
    expect(store.rawColumns).toEqual(columns);
  });

  test("clearing the separately shown Sighting date", async () => {
    const store = await parse(
      `Encounter.year,Encounter.month,Sighting.year,Sighting.month,${GENUS}\n` +
        "2020,3,2019,7,Megaptera\n",
      1,
    );
    expect(store.dateDisplayMap).toEqual({
      [YEAR]: "Encounter",
      "Sighting.year": "Sighting",
    });
    expect(store.updateCellValue(0, "Sighting.year", "")).toBe(true);
    expect(store.rawData[0]["Sighting.year"]).toBe("");
    expect(store.rawData[0]["Sighting.month"]).toBe("");
    expect(store.rawData[0][YEAR]).toBe(2020);
    expect(store.rawData[0]["Encounter.month"]).toBe(3);
  });

  test("applyToAllRows writes components and revalidates once", async () => {
    const store = await parse(
      `${GENUS},${EPITHET}\nTursiops,truncatus\nOrcinus,orca\n`,
      2,
    );
    const revalidate = jest.spyOn(store, "revalidate");
    store.applyToAllRows(GENUS, SPECIES);
    expect(revalidate).toHaveBeenCalledTimes(1);
    [0, 1].forEach((r) => {
      expect(store.rawData[r][GENUS]).toBe("Megaptera");
      expect(store.rawData[r][EPITHET]).toBe("novaeangliae");
      expect(store.spreadsheetData[r][GENUS]).toBe(SPECIES);
    });
  });

  test("edits survive save, resume and submit", async () => {
    const store = await parse(`${YEAR},${GENUS},${LOC}\n2020,Tursiops,L1\n`, 1);
    expect(store.rawColumns).not.toContain(EPITHET);
    store.updateCellValue(0, GENUS, SPECIES);
    const resumed = groupStore();
    resumed.hydrate(JSON.parse(JSON.stringify(store.stateSnapshot)));
    expect(resumed.rawData[0][GENUS]).toBe("Megaptera");
    expect(resumed.rawData[0][EPITHET]).toBe("novaeangliae");
    expect(resumed.rawColumns).toEqual([YEAR, GENUS, LOC]);
    expect(resumed.submittableColumns).toEqual([YEAR, GENUS, LOC, EPITHET]);
    resumed.revalidate();
    const { fieldNames, at } = await startImport(resumed, submitMock);
    expect(fieldNames).toEqual([YEAR, GENUS, LOC, EPITHET]);
    expect(at(0, GENUS)).toBe("Megaptera");
    expect(at(0, EPITHET)).toBe("novaeangliae");
  });

  test("typing a year char by char adds no headers", async () => {
    const store = await parse(
      `${YEAR},${GENUS},${LOC}\n2019,Megaptera,L1\n`,
      1,
    );
    const columns = [...store.rawColumns];
    const keys = Object.keys(store.rawData[0]);
    ["2", "20", "202", "2020"].forEach((text) => {
      store.setDisplayValue(0, YEAR, text);
      expect(store.spreadsheetData[0][YEAR]).toBe(text);
      expect(store.rawColumns).toEqual(columns);
      expect(store.rawData[0][YEAR]).toBe(2019);
    });
    expect(store.updateCellValue(0, YEAR, "2020")).toBe(true);
    expect(store.rawData[0][YEAR]).toBe(2020);
    expect(Object.keys(store.rawData[0])).toEqual(keys);
    expect(store.rawColumns).toEqual(columns);
    expect(store.submittableColumns).toEqual(columns);
  });
});

describe("grouped validation", () => {
  test("untouched rows keep their raw cells at submit", async () => {
    const store = await parse(
      `${BASE},${A0}\nG1,2020,Megaptera,,L1,a.jpg\nG1,,,novaeangliae,,b.jpg\n`,
      2,
      { kept: true, uploaded: ["a.jpg", "b.jpg"] },
    );
    expect(store.validateSpreadsheet().errors).toEqual({});
    const raw = toJS(store.rawData);
    const { fieldNames, rows } = await startImport(store, submitMock);
    expect(fieldNames).toEqual(store.rawColumns.slice());
    expect(rows).toEqual(raw);
    expect(rows[0][GENUS]).toBe("Megaptera");
    expect(rows[0][EPITHET]).toBe("");
  });

  test("whitespace-only cell on a grouped row abstains", async () => {
    const store = await parse(
      `${BASE},${A0}\nG1,2020,Megaptera,novaeangliae,L1,a.jpg\nG1,,,,,b.jpg\n`,
      2,
      { kept: true, uploaded: ["a.jpg", "b.jpg"] },
    );
    store.rawData[1][LOC] = "  ";
    store.setSpreadsheetData(
      store.spreadsheetData.map((row, i) =>
        i === 1 ? { ...row, [LOC]: "  " } : row,
      ),
    );
    store.revalidate();
    expect(store.validationErrors).toEqual({});
  });

  test("grouped continuation row passes per-cell species/coordinate/year rules", async () => {
    const store = await parse(
      `${BASE},Encounter.decimalLatitude,Encounter.decimalLongitude,${A0}\n` +
        "G1,2020,Megaptera,,L1,1.5,,a.jpg\n" +
        "G1,,,novaeangliae,,,2.5,b.jpg\n",
      2,
      { kept: true, uploaded: ["a.jpg", "b.jpg"] },
    );
    expect(store.spreadsheetData[0]["Encounter.decimalLatitude"]).toBe("1.5, ");
    expect(store.spreadsheetData[1][GENUS]).toBe("novaeangliae");
    expect(store.validateSpreadsheet().errors).toEqual({});
  });

  test("a grouped row without the required column gets the group's error", async () => {
    const store = await parse(
      `${GROUP_KEY},${YEAR},${GENUS},${EPITHET},${LOC},${A0}\n` +
        "G1,2020,Megaptera,novaeangliae,,a.jpg\nG1,,,,,b.jpg\n",
      2,
      { kept: true, uploaded: ["a.jpg", "b.jpg"] },
    );
    const { errors } = store.validateSpreadsheet();
    [0, 1].forEach((r) =>
      expect(errors[r][LOC].id).toBe("BULKIMPORT_ERROR_INVALID_REQUIREDFIELD"),
    );
  });

  test("an unknown column on a grouped row is an error, a blank one a warning", async () => {
    const store = await parse(
      `${BASE},${A0},Encounter.foo\nG1,2020,Megaptera,novaeangliae,L1,a.jpg,x\n` +
        "G1,,,,,b.jpg,\n,2020,Megaptera,novaeangliae,L1,c.jpg,y\n",
      3,
      { kept: true, uploaded: ["a.jpg", "b.jpg", "c.jpg"] },
    );
    const { errors, warnings } = store.validateSpreadsheet();
    expect(errors[0]["Encounter.foo"].id).toBe(
      "BULKIMPORT_ERROR_GROUP_UNKNOWN_COLUMN",
    );
    expect(warnings[0]?.["Encounter.foo"]).toBeUndefined();
    expect(warnings[1]["Encounter.foo"]).toBe(
      "BULKIMPORT_ERROR_INVALID_UNKNOWNCOLUMN",
    );
    expect(warnings[2]["Encounter.foo"]).toBe(
      "BULKIMPORT_ERROR_INVALID_UNKNOWNCOLUMN",
    );
    expect(errors[2]?.["Encounter.foo"]).toBeUndefined();
  });

  test("invalid date text beside a valid sibling year keeps an error", async () => {
    const store = await parse(
      `${BASE},${A0}\nG1,,Megaptera,novaeangliae,L1,a.jpg\nG1,2020,,,,b.jpg\n`,
      2,
      { kept: true, uploaded: ["a.jpg", "b.jpg"] },
    );
    expect(store.validationErrors).toEqual({});
    const raw = JSON.stringify(store.rawData);
    expect(store.updateCellValue(0, YEAR, "notadate")).toBe(false);
    expect(store.spreadsheetData[0][YEAR]).toBe("notadate");
    expect(JSON.stringify(store.rawData)).toBe(raw);
    store.revalidate();
    expect(store.validationErrors[0][YEAR]).toBe(INVALID_DATE);
    expect(isReadyToImport(store)).toBe(false);
  });

  test("invalid date text survives later revalidation", async () => {
    const store = await parse(
      `${BASE},Encounter.sex,${A0}\nG1,,Megaptera,novaeangliae,L1,,a.jpg\nG1,2020,,,,,b.jpg\n`,
      2,
      { kept: true, uploaded: ["a.jpg", "b.jpg"] },
    );
    store.updateCellValue(0, YEAR, "notadate");
    store.revalidate();
    jest.useFakeTimers();
    try {
      renderWithProviders(<BulkImportTableReview store={store} />);
      act(() => jest.advanceTimersByTime(500));
      // what a select change does
      act(() => {
        store.updateCellValue(1, "Encounter.sex", "male");
        store.revalidate();
      });
      expect(store.validationErrors[0][YEAR]).toBe(INVALID_DATE);
      act(() => {
        store._uploadedImages.push("c.jpg");
      });
      act(() => jest.advanceTimersByTime(2000));
      expect(store.validationErrors[0][YEAR]).toBe(INVALID_DATE);
      expect(nextButton()).toBeDisabled();
    } finally {
      jest.useRealTimers();
    }
    renderWithProviders(<BulkImportSetLocation store={store} />);
    const start = screen.getByText(/START_BULK_IMPORT/).closest("button");
    expect(start).toBeDisabled();
    await act(async () => start.click());
    expect(submitMock).not.toHaveBeenCalled();
  });

  test("ungrouped sheet unchanged", async () => {
    const store = await parse(
      `${YEAR},${GENUS},${LOC}\n2020,Megaptera,L1\n`,
      1,
    );
    expect(store.validationErrors).toEqual({
      0: { [GENUS]: "BULKIMPORT_ERROR_INVALID_INVALIDSPECIES" },
    });
  });

  test("known indexed columns are not unknown", () => {
    const store = groupStore();
    [
      "Encounter.quality0",
      "MarkedIndividual.name0.label",
      "MarkedIndividual.name0.value",
      "MicrosatelliteMarkersAnalysis.alleles0",
      "Encounter.mediaAsset199",
      "Encounter.keyword3",
      "Encounter.groupKey",
      "Encounter.id",
      "Encounter.catalogNumber",
    ].forEach((col) => expect(store.isKnownColumn(col)).toBe(true));
    [
      "Encounter.mediaAsset200",
      "Encounter.foo",
      "Encounter.mediaAsset0.bbox",
    ].forEach((col) => expect(store.isKnownColumn(col)).toBe(false));
  });
});

describe("one photo conversion", () => {
  test("ungrouped comma-list cell posts two files", async () => {
    const store = await parse(
      `${YEAR},${GENUS},${EPITHET},${LOC},${A0},${A1}\n` +
        `2020,Megaptera,novaeangliae,L1,"a.jpg, b.jpg",\n`,
      1,
      { uploaded: ["a.jpg", "b.jpg"] },
    );
    expect(store.validationErrors).toEqual({});
    const { fieldNames, at } = await startImport(store, submitMock);
    expect(fieldNames).toEqual(expect.arrayContaining([A0, A1]));
    expect(at(0, A0)).toBe("a.jpg");
    expect(at(0, A1)).toBe("b.jpg");
  });

  test("grouped filename with a comma posts verbatim", async () => {
    const store = await parse(
      `${BASE},${A0}\nG1,2020,Megaptera,novaeangliae,L1,"c, d.jpg"\n`,
      1,
      { kept: true, uploaded: ["c, d.jpg"] },
    );
    expect(store.validationErrors).toEqual({});
    const { fieldNames, rows } = await startImport(store, submitMock);
    expect(rows[0][A0]).toBe("c, d.jpg");
    expect(rows[0]).not.toHaveProperty(A1);
    expect(fieldNames).not.toContain(A1);
  });

  test("mixed sheet: one photo conversion for validation, POST and errors", async () => {
    const store = await parse(
      `${BASE},${A0},${A1},${A2}\n` +
        `G1,2020,Megaptera,novaeangliae,L1,"c, d.jpg",,\n` +
        `,2020,Megaptera,novaeangliae,L1,"a.jpg, b.jpg",,\n` +
        ",2020,Megaptera,novaeangliae,L1,,,e.jpg\n",
      3,
      { kept: true, uploaded: ["c, d.jpg", "a.jpg", "b.jpg", "e.jpg"] },
    );
    expect(store.validationErrors).toEqual({});
    expect(store.photoListOf(1)).toEqual([
      { name: "a.jpg", displayCol: A0, postedField: A0 },
      { name: "b.jpg", displayCol: A0, postedField: A1 },
    ]);

    const issues = [
      { rowNumber: 2, fieldName: A0, type: "INVALID_VALUE", details: "x" },
      { rowNumber: 1, fieldName: A1, type: "INVALID_VALUE", details: "y" },
    ];
    submitMock.mockRejectedValue({
      response: { status: 400, data: { errors: issues } },
    });
    const { rows } = await startImport(store, submitMock);
    expect(rows[0][A0]).toBe("c, d.jpg");
    expect(rows[0]).not.toHaveProperty(A1);
    expect(rows[1][A0]).toBe("a.jpg");
    expect(rows[1][A1]).toBe("b.jpg");
    expect(rows[2][A0]).toBe("e.jpg");
    expect(rows[2]).not.toHaveProperty(A2);

    expect(store.submissionErrors).toEqual(issues);
    const { cells, unplaced } = mapServerIssues(
      store.submissionErrors,
      store.serverIssueContext,
    );
    expect(unplaced).toEqual([]);
    expect(Object.keys(cells).sort()).toEqual(["1", "2"]);
    expect(Object.keys(cells[2])).toEqual([A2]);
    expect(Object.keys(cells[1])).toEqual([A0]);
  });

  test("checkGroups puts photo errors on the store's photo cell", () => {
    const rows = [
      { [GROUP_KEY]: "G", [A0]: "a.jpg" },
      { [GROUP_KEY]: "G", [A0]: "a.jpg" },
    ];
    const errors = checkGroups(rows, {
      columnsDef: [A0],
      keepsPhotoSlots: true,
      photoDisplayColumnFor: (row, field) =>
        row === 1 && field === A0 ? "Shown.here" : null,
    });
    expect(errors[1]).toEqual({
      "Shown.here": {
        id: "BULKIMPORT_ERROR_GROUP_REPEATED_PHOTO",
        values: { key: "G", row: 1 },
      },
    });
  });

  test("a photo field goes where the row's photo list says, even if a column has its name", () => {
    const ctx = {
      columnsDef: [A0, A2],
      keepsPhotoSlots: true,
      photoDisplayColumnFor: () => A2,
    };
    expect(displayColumnFor(A0, ctx, 0)).toBe(A2);
    expect(displayColumnFor(GENUS, { ...ctx, columnsDef: [GENUS] }, 0)).toBe(
      GENUS,
    );
  });
});
