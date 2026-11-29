import React from "react";
import { act, fireEvent, screen } from "@testing-library/react";
import { toJS } from "mobx";
import Flow from "@flowjs/flow.js";
import usePostBulkImport from "../../../models/bulkImport/usePostBulkImport";
import { useSiteSettings } from "../../../SiteSettingsContext";
import { BulkImportTableReview } from "../../../pages/BulkImport/BulkImportTableReview";
import { BulkImportSetLocation } from "../../../pages/BulkImport/BulkImportSetLocation";
import { isReadyToImport } from "../../../pages/BulkImport/bulkImportReady";
import {
  GROUP_KEY,
  mapServerIssues,
  displayColumnFor,
  displayRow,
} from "../../../pages/BulkImport/bulkImportGroups";
import { checkGroups } from "../../../pages/BulkImport/bulkImportGroupChecks";
import { renderWithProviders } from "../../../utils/utils";
import convertToTreeData from "../../../utils/converToTreeData";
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
// the real issue placement and grid formatter, counted
jest.mock("../../../pages/BulkImport/bulkImportGroups", () => {
  const actual = jest.requireActual(
    "../../../pages/BulkImport/bulkImportGroups",
  );
  return {
    ...actual,
    mapServerIssues: jest.fn(actual.mapServerIssues),
    displayRow: jest.fn(actual.displayRow),
  };
});
jest.mock("../../../SiteSettingsContext", () => ({
  useSiteSettings: jest.fn(),
}));
// typing a location into the input checks it, as a tree-select check does
jest.mock("antd/es/tree-select", () => {
  const TreeSelect = ({ onChange }) => (
    <input
      data-testid="tree-select"
      onChange={(e) =>
        onChange([e.target.value], null, {
          triggerValue: e.target.value,
          checked: true,
        })
      }
    />
  );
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

// parses through the real spreadsheet step: the state is what the upload produced
const parse = async (csv, rows, { uploaded = [] } = {}) => {
  const store = groupStore();
  store._uploadedImages = uploaded;
  await uploadCsv(csv, rows, store, { unmount: true });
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
    );
    // the parser itself keeps the slots (no repair by the test)
    expect(store.stateSnapshot.photoSlotsKept).toBe(true);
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
      { uploaded: ["a.jpg", "b.jpg"] },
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

  test("a first key Java does not trim (a non-breaking space) rebuilds the slots too", async () => {
    const store = await parse(
      `${BASE},${A0},${A1}\n,2020,Megaptera,novaeangliae,L1,a.jpg,b.jpg\n`,
      1,
      { uploaded: ["a.jpg", "b.jpg"] },
    );
    expect(store.keepsPhotoSlots).toBe(false);
    expect(store.updateCellValue(0, GROUP_KEY, "\u00a0")).toBe(true);
    expect(store.groups.keyOfRow).toEqual(["\u00a0"]);
    expect(store.keepsPhotoSlots).toBe(true);
    expect(store.spreadsheetData[0][A0]).toBe("a.jpg");
    expect(store.spreadsheetData[0][A1]).toBe("b.jpg");
  });

  test("upload refresh keeps a repeated-photo error", async () => {
    const store = await parse(
      `${BASE},${A0}\nG1,2020,Megaptera,novaeangliae,L1,a.jpg\nG1,,,,,a.jpg\n`,
      2,
      { uploaded: ["b.jpg"] },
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

  test("Apply to All places the server issues and builds the grid a fixed number of times, not once per row", async () => {
    const LOCALITY = "Encounter.verbatimLocality";
    const n = 20;
    const rows = Array.from(
      { length: n },
      (_, i) => `G${i},2020,Megaptera,novaeangliae,L1,a${i}.jpg,old\n`,
    ).join("");
    const store = await parse(`${BASE},${A0},${LOCALITY}\n${rows}`, n, {
      uploaded: Array.from({ length: n }, (_, i) => `a${i}.jpg`),
    });
    // one issue the edit makes stale, and one it leaves
    const stale = {
      rowNumber: 3,
      fieldName: LOCALITY,
      type: "INVALID_VALUE",
      groupKey: "G3",
    };
    const unrelated = {
      rowNumber: 1,
      fieldName: LOC,
      type: "INVALID_VALUE",
      groupKey: "G1",
    };
    store.setSubmissionErrors([stale, unrelated]);
    const revalidate = jest.spyOn(store, "revalidate");
    mapServerIssues.mockClear();
    displayRow.mockClear();
    store.applyToAllRows(LOCALITY, "Bay");
    expect(revalidate).toHaveBeenCalledTimes(1);
    expect(store.submissionErrors).toEqual([unrelated]);
    expect(store.rawData.every((r) => r[LOCALITY] === "Bay")).toBe(true);
    // the issue mapping once before the edits; the grid rebuilt at most twice
    expect(mapServerIssues.mock.calls.length).toBeLessThanOrEqual(2);
    expect(displayRow.mock.calls.length).toBeLessThanOrEqual(2 * n);
  });

  test("a location the user added survives going back to Review and editing a locality or a location", async () => {
    const LOCALITY = "Encounter.verbatimLocality";
    const locations = [
      { id: "L1" },
      { id: "L2", locationID: [{ id: "L2a" }] },
      { id: "L3" },
    ];
    useSiteSettings.mockReturnValue({
      data: groupSiteData({ locationData: { locationID: locations } }),
    });
    // the sheet's locations are L1, L3, L1
    const store = await parse(
      `${BASE},${A0},${LOCALITY}\n` +
        "G1,2020,Megaptera,novaeangliae,L1,a.jpg,Bay\n" +
        "G2,2020,Megaptera,novaeangliae,L3,b.jpg,Bay\n" +
        "G3,2020,Megaptera,novaeangliae,L1,c.jpg,Bay\n",
      3,
      { uploaded: ["a.jpg", "b.jpg", "c.jpg"] },
    );
    // the location tree, as the page publishes it
    act(() => {
      const tree = convertToTreeData(locations);
      store.setValidLocationIDs(["L1", "L2", "L2a", "L3"]);
      store.setLocationIDOptions(tree);
    });
    // the page keeps the review and location steps mounted together
    renderWithProviders(
      <>
        <BulkImportTableReview store={store} />
        <BulkImportSetLocation store={store} />
      </>,
    );
    const picker = await screen.findByTestId("tree-select");
    expect(toJS(store.locationID)).toEqual(["L1", "L3"]);
    fireEvent.change(picker, { target: { value: "L2" } });
    expect(toJS(store.locationID)).toEqual(["L1", "L3", "L2", "L2a"]);
    // back to Review: a locality edit, then the first row's L1 becomes L3 (the sheet
    // still uses L1 and L3, now listed L3 first), committed as the grid commits them
    act(() => {
      store.setActiveStep(2);
      store.updateCellValue(0, LOCALITY, "New Bay");
      store.updateCellValue(0, LOC, "L3");
      store.revalidate();
    });
    act(() => store.setActiveStep(3));
    const button = screen.getByText(/START_BULK_IMPORT/).closest("button");
    await act(async () => {
      fireEvent.click(button);
    });
    expect(submitMock).toHaveBeenCalledTimes(1);
    expect(submitMock.mock.calls[0][2][0][LOCALITY]).toBe("New Bay");
    expect(submitMock.mock.calls[0][2][0][LOC]).toBe("L3");
    expect(submitMock.mock.calls[0][4]).toEqual(["L1", "L3", "L2", "L2a"]);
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

  test("a mixed-prefix coordinate pair shows, writes and places errors as one pair", async () => {
    const SLAT = "Sighting.decimalLatitude";
    const ELON = "Encounter.decimalLongitude";
    const store = await parse(
      `${SLAT},${ELON},${YEAR},${GENUS},${EPITHET},${LOC}\n` +
        "10,20,2020,Megaptera,novaeangliae,L1\n",
      1,
    );
    expect(store.columnsDef).toContain(SLAT);
    expect(store.columnsDef).not.toContain(ELON);
    expect(store.spreadsheetData[0][SLAT]).toBe("10, 20");
    expect(store.displayFromRaw(0, SLAT)).toBe("10, 20");
    const lonIssue = {
      rowNumber: 0,
      fieldName: ELON,
      type: "INVALID_VALUE",
      details: "x",
    };
    store.setSubmissionErrors([lonIssue]);
    expect(store.serverCellErrors[0][SLAT].issues).toEqual([lonIssue]);

    expect(store.updateCellValue(0, SLAT, "11, 21")).toBe(true);
    expect(store.rawData[0][SLAT]).toBe("11");
    expect(store.rawData[0][ELON]).toBe("21");
    expect(store.rawData[0]).not.toHaveProperty("Sighting.decimalLongitude");
    // the edited pair's issue goes with the edit
    expect(store.submissionErrors).toEqual([]);
    store.revalidate();
    const { fieldNames, at } = await startImport(store, submitMock);
    expect(fieldNames).not.toContain("Sighting.decimalLongitude");
    expect(at(0, SLAT)).toBe("11");
    expect(at(0, ELON)).toBe("21");
  });

  test("a species edit shows every part it wrote, hidden ones too", async () => {
    const store = await parse(
      `${YEAR},${GENUS},${EPITHET},${LOC}\n2019,Megaptera,novaeangliae,L1\n`,
      1,
    );
    expect(store.columnsDef).not.toContain(EPITHET);
    expect(store.updateCellValue(0, GENUS, "Balaenoptera musculus")).toBe(true);
    expect(store.rawData[0][EPITHET]).toBe("musculus");
    expect(store.spreadsheetData[0][GENUS]).toBe("Balaenoptera musculus");
    expect(store.spreadsheetData[0][EPITHET]).toBe("musculus");
  });

  test("coordinate text that is not a pair stays shown as an error; only a clear empties the pair", async () => {
    const LAT = "Encounter.decimalLatitude";
    const LON = "Encounter.decimalLongitude";
    const store = await parse(
      `${YEAR},${GENUS},${EPITHET},${LOC},${LAT},${LON}\n` +
        "2019,Megaptera,novaeangliae,L1,12,34\n",
      1,
    );
    store.revalidate();
    expect(store.spreadsheetData[0][LAT]).toBe("12, 34");
    expect(isReadyToImport(store)).toBe(true);
    [",", "12", "12, abc"].forEach((text) => {
      expect(store.updateCellValue(0, LAT, text)).toBe(false);
      store.revalidate();
      expect(store.spreadsheetData[0][LAT]).toBe(text);
      expect(store.validationErrors[0][LAT]).toBe(
        "BULKIMPORT_ERROR_INVALID_INVALIDLATLONG",
      );
      expect(isReadyToImport(store)).toBe(false);
      expect(store.rawData[0][LAT]).toBe(12);
      expect(store.rawData[0][LON]).toBe(34);
    });
    // an explicit clear empties both parts
    expect(store.updateCellValue(0, LAT, "")).toBe(true);
    store.revalidate();
    expect(store.spreadsheetData[0][LAT]).toBe("");
    expect(store.rawData[0][LAT]).toBe("");
    expect(store.rawData[0][LON]).toBe("");
    expect(isReadyToImport(store)).toBe(true);
  });

  test.each([
    ["the coordinate first, then the key", ["coord", "key"]],
    ["the key first, then the coordinate", ["key", "coord"]],
  ])(
    "a Java-form coordinate on a row that joins a group is committed: %s",
    async (_name, order) => {
      const LAT = "Encounter.decimalLatitude";
      const LON = "Encounter.decimalLongitude";
      const store = await parse(
        `${BASE},${A0},${LAT},${LON}\n` +
          ",2020,Megaptera,novaeangliae,L1,a.jpg,12,34\n",
        1,
        { uploaded: ["a.jpg"] },
      );
      const steps = {
        coord: () => store.updateCellValue(0, LAT, "1e1, 34"),
        key: () => store.updateCellValue(0, GROUP_KEY, "G1"),
      };
      order.forEach((step) => steps[step]());
      store.revalidate();
      expect(store.spreadsheetData[0][LAT]).toBe("1e1, 34");
      expect(store.validationErrors[0]?.[LAT]).toBeUndefined();
      expect(isReadyToImport(store)).toBe(true);
      expect(store.rawData[0][LAT]).toBe("1e1");
      expect(store.rawData[0][LON]).toBe("34");
      const { at } = await startImport(store, submitMock);
      expect(at(0, LAT)).toBe("1e1");
      expect(at(0, LON)).toBe("34");
    },
  );

  test("committing a partly typed year adds no headers", async () => {
    const store = await parse(
      `${YEAR},${GENUS},${LOC}\n2019,Megaptera,L1\n`,
      1,
    );
    const columns = [...store.rawColumns];
    const keys = Object.keys(store.rawData[0]);
    ["2", "20", "202"].forEach((text) => {
      expect(store.updateCellValue(0, YEAR, text)).toBe(false);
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
      { uploaded: ["a.jpg", "b.jpg"] },
    );
    expect(store.validateSpreadsheet().errors).toEqual({});
    const raw = toJS(store.rawData);
    const { fieldNames, rows } = await startImport(store, submitMock);
    expect(fieldNames).toEqual(store.rawColumns.slice());
    expect(rows).toEqual(raw);
    expect(rows[0][GENUS]).toBe("Megaptera");
    expect(rows[0][EPITHET]).toBe("");
  });

  test("a millis string is trimmed at submit on an ungrouped row only", async () => {
    const MILLIS = "Encounter.dateInMilliseconds";
    const store = await parse(
      `${GROUP_KEY},${MILLIS},${GENUS},${EPITHET},${LOC},${A0}\n` +
        "G1,1700000000000,Megaptera,novaeangliae,L1,a.jpg\n" +
        ",1700000000000,Megaptera,novaeangliae,L1,b.jpg\n",
      2,
      { uploaded: ["a.jpg", "b.jpg"] },
    );
    store.rawData[0][MILLIS] = " 1700000000000";
    store.rawData[1][MILLIS] = " 1700000000000";
    const rows = store.submittableRows;
    expect(rows[0][MILLIS]).toBe(" 1700000000000");
    expect(rows[1][MILLIS]).toBe("1700000000000");
  });

  test("whitespace-only cell on a grouped row abstains", async () => {
    const store = await parse(
      `${BASE},${A0}\nG1,2020,Megaptera,novaeangliae,L1,a.jpg\nG1,,,,,b.jpg\n`,
      2,
      { uploaded: ["a.jpg", "b.jpg"] },
    );
    store.rawData[1][LOC] = "  ";
    store.revalidate();
    expect(store.validationErrors).toEqual({});
  });

  test("grouped continuation row passes per-cell species/coordinate/year rules", async () => {
    const store = await parse(
      `${BASE},Encounter.decimalLatitude,Encounter.decimalLongitude,${A0}\n` +
        "G1,2020,Megaptera,,L1,1.5,,a.jpg\n" +
        "G1,,,novaeangliae,,,2.5,b.jpg\n",
      2,
      { uploaded: ["a.jpg", "b.jpg"] },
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
      { uploaded: ["a.jpg", "b.jpg"] },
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
      { uploaded: ["a.jpg", "b.jpg", "c.jpg"] },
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
      { uploaded: ["a.jpg", "b.jpg"] },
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
      { uploaded: ["a.jpg", "b.jpg"] },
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

  test("a labeled keyword's whole suffix is matched against the site's labels", () => {
    const store = groupStore();
    store.setLabeledKeywordAllowedKeys(["fin-side"]);
    expect(store.isKnownColumn("Encounter.mediaAsset0.fin-side")).toBe(true);
    expect(store.isKnownColumn("Encounter.mediaAsset0.fin")).toBe(false);
  });

  test("a labeled keyword's whole suffix picks the values it is checked against", async () => {
    const DOTTED = `${A0}.fin.side`;
    const HYPHEN = `${A0}.fin-side`;
    const store = groupStore();
    store.setLabeledKeywordAllowedKeys(["fin.side", "fin-side", "fin"]);
    store.setLabeledKeywordAllowedPairs({
      "fin.side": ["left", "right"],
      "fin-side": ["up", "down"],
      fin: ["dorsal"],
    });
    store._uploadedImages = ["a.jpg", "b.jpg"];
    await uploadCsv(
      `${YEAR},${GENUS},${EPITHET},${LOC},${A0},${A0}.bbox,${DOTTED},${HYPHEN}\n` +
        '2020,Megaptera,novaeangliae,L1,a.jpg,"1,1,5,5",left,up\n' +
        '2020,Megaptera,novaeangliae,L1,b.jpg,"1,1,5,5",dorsal,left\n',
      2,
      store,
      { unmount: true },
    );
    expect(store.isBoxedSheet).toBe(true);
    const { errors, warnings } = store.validateSpreadsheet();
    expect(errors[0]).toBeUndefined();
    expect(warnings[0]).toBeUndefined();
    expect(errors[1][DOTTED]).toEqual({
      id: "BULKIMPORT_ERROR_INVALID_LABELEDKEYWORDINVALIDVALUE",
      values: { col: DOTTED, allowedValues: "left, right" },
    });
    expect(errors[1][HYPHEN].values.allowedValues).toBe("up, down");
  });

  test("a numeric location and keyword: setting and clearing a key changes neither the POST nor Next", async () => {
    const FIN = `${A0}.fin`;
    const store = groupStore();
    store.setValidLocationIDs(["1"]);
    store.setLocationIDOptions(convertToTreeData([{ id: "1" }]));
    store.setLabeledKeywordAllowedKeys(["fin"]);
    store.setLabeledKeywordAllowedPairs({ fin: ["0", "1"] });
    store._uploadedImages = ["a.jpg"];
    await uploadCsv(
      `${BASE},${A0},${A0}.bbox,${FIN}\n` +
        ',2020,Megaptera,novaeangliae,1,a.jpg,"1,1,5,5",1\n',
      1,
      store,
      { unmount: true },
    );
    // the CSV's 1 is read as a number on the ungrouped row
    expect(store.rawData[0][LOC]).toBe(1);
    // a fixed submission ID, so every submit argument can be compared
    store.setSubmissionId("s1");
    // all the arguments the page hands to submit: ID, fieldNames, rows, file name,
    // locationIDs and the skip flags
    const submitted = async () => {
      store.revalidate();
      expect(isReadyToImport(store)).toBe(true);
      await startImport(store, submitMock);
      return toJS(submitMock.mock.calls[submitMock.mock.calls.length - 1]);
    };
    const before = await submitted();
    const [id, fieldNames, rows, , locationIDs] = before;
    expect(id).toBe("s1");
    expect(fieldNames).toEqual(store.submittableColumns.slice());
    expect(locationIDs).toEqual(["1"]);
    expect(rows[0][LOC]).toBe(1);
    expect(rows[0][FIN]).toBe(1);

    expect(store.updateCellValue(0, GROUP_KEY, "G1")).toBe(true);
    expect(store.updateCellValue(0, GROUP_KEY, "")).toBe(true);
    expect(store.spreadsheetData[0][LOC]).toBe(1);
    const after = await submitted();
    expect(after).toEqual(before);

    // a keyword value 0 is checked too, as the text "0"
    const zero = groupStore();
    zero.setLabeledKeywordAllowedKeys(["fin"]);
    zero.setLabeledKeywordAllowedPairs({ fin: ["1"] });
    zero._uploadedImages = ["a.jpg"];
    await uploadCsv(
      `${BASE},${A0},${A0}.bbox,${FIN}\n` +
        ',2020,Megaptera,novaeangliae,L1,a.jpg,"1,1,5,5",0\n',
      1,
      zero,
      { unmount: true },
    );
    expect(zero.validationErrors[0][FIN].id).toBe(
      "BULKIMPORT_ERROR_INVALID_LABELEDKEYWORDINVALIDVALUE",
    );
  });

  test("an ordinary ungrouped sheet keeps the page's unknown-column warnings", async () => {
    const QUALITY = "Encounter.quality1";
    const store = await parse(
      `${YEAR},${GENUS},${EPITHET},${LOC},${A0},${QUALITY}\n` +
        "2020,Megaptera,novaeangliae,L1,a.jpg,0.5\n",
      1,
      { uploaded: ["a.jpg"] },
    );
    expect(store.validationWarnings[0][QUALITY]).toBe(
      "BULKIMPORT_ERROR_INVALID_UNKNOWNCOLUMN",
    );
    // a sheet that keeps photo slots: an ungrouped row's bare slots are known
    const kept = await parse(
      `${BASE},${A0},${A2}\n` +
        "G1,2020,Megaptera,novaeangliae,L1,a.jpg,\n" +
        ",2020,Megaptera,novaeangliae,L1,b.jpg,c.jpg\n",
      2,
      { uploaded: ["a.jpg", "b.jpg", "c.jpg"] },
    );
    expect(kept.keepsPhotoSlots).toBe(true);
    expect(kept.validationWarnings[1]?.[A2]).toBeUndefined();
  });

  test("ungrouped rows keep the page's column recognition; grouped rows the server's", async () => {
    const PHOTOGRAPHER = "Encounter.photographer0.fullName";
    const INFORM = "Encounter.informOther0.affiliation";
    const store = await parse(
      `${BASE},${PHOTOGRAPHER},${INFORM},${A0}\n` +
        ",2020,Megaptera,novaeangliae,L1,Ann,Org,a.jpg\n" +
        "G1,2020,Megaptera,novaeangliae,L1,Bea,,b.jpg\n",
      2,
      { uploaded: ["a.jpg", "b.jpg"] },
    );
    expect(store.validationWarnings[0]).toBeUndefined();
    expect(store.validationErrors[0]).toBeUndefined();
    // the server does not know these on a grouped row: a filled one is an error, a blank
    // one a warning
    expect(store.validationErrors[1][PHOTOGRAPHER].id).toBe(
      "BULKIMPORT_ERROR_GROUP_UNKNOWN_COLUMN",
    );
    expect(store.validationWarnings[1][INFORM]).toBe(
      "BULKIMPORT_ERROR_INVALID_UNKNOWNCOLUMN",
    );
  });

  test("grouped rows read numbers as Java does; ungrouped rows keep today's rule", async () => {
    const DEPTH = "Encounter.depth";
    const SIZE = "Sighting.groupSize";
    const store = await parse(
      `${BASE},${DEPTH},${SIZE},${A0}\n` +
        "G1,2020,Megaptera,novaeangliae,L1,,,a.jpg\n" +
        "G2,2020,Megaptera,novaeangliae,L1,abc,5.5,b.jpg\n" +
        ",2020,Megaptera,novaeangliae,L1,,,c.jpg\n",
      3,
      { uploaded: ["a.jpg", "b.jpg", "c.jpg"] },
    );
    // text cells (as an .xlsx text cell or an edit gives them)
    [0, 2].forEach((row) => {
      store.updateCellValue(row, DEPTH, "1e3");
      store.updateCellValue(row, SIZE, "+5");
    });
    store.revalidate();
    expect(store.validationErrors[0]).toBeUndefined();
    expect(store.validationErrors[1]).toEqual({
      [DEPTH]: "BULKIMPORT_ERROR_INVALID_INVALIDNUMBER",
      [SIZE]: "BULKIMPORT_ERROR_INVALID_INVALIDINTEGER",
    });
    expect(store.validationErrors[2]).toEqual({
      [DEPTH]: "BULKIMPORT_ERROR_INVALID_INVALIDNUMBER",
      [SIZE]: "BULKIMPORT_ERROR_INVALID_INVALIDINTEGER",
    });
  });

  test("grouped int and millis cells are read as Java reads them: no trimming", async () => {
    const SIZE = "Sighting.groupSize";
    const MILLIS = "Encounter.dateInMilliseconds";
    const store = await parse(
      `${GROUP_KEY},${MILLIS},${GENUS},${EPITHET},${LOC},${SIZE},${A0}\n` +
        "G1,1700000000000,Megaptera,novaeangliae,L1,,a.jpg\n" +
        ",1700000000000,Megaptera,novaeangliae,L1,,b.jpg\n",
      2,
      { uploaded: ["a.jpg", "b.jpg"] },
    );
    [0, 1].forEach((row) => {
      store.updateCellValue(row, SIZE, " 5 ");
      store.updateCellValue(row, MILLIS, " 1700000000000 ");
    });
    store.revalidate();
    // the grouped row is sent as it is, and Java's Integer/Long parsing rejects spaces
    expect(store.validationErrors[0]).toEqual({
      [SIZE]: "BULKIMPORT_ERROR_INVALID_INVALIDINTEGER",
      [MILLIS]: "BULKIMPORT_ERROR_INVALID_INVALIDDATEMILLISECONDS",
    });
    // an ungrouped row keeps today's rules (its millis cell is trimmed at submit)
    expect(store.validationErrors[1]?.[MILLIS]).toBeUndefined();
  });

  test("a grouped calendar part is read as Java reads it: no trimming", async () => {
    const store = await parse(
      `${BASE},${A0},Encounter.month\n` +
        "G1,2020,Megaptera,novaeangliae,L1,a.jpg,1\n" +
        ",2020,Megaptera,novaeangliae,L1,b.jpg,1\n",
      2,
      { uploaded: ["a.jpg", "b.jpg"] },
    );
    store.revalidate();
    expect(store.validationErrors).toEqual({});
    // as an .xlsx text cell gives it: the grouped row sends " 2020 ", which Java rejects
    store._rawData[0][YEAR] = " 2020 ";
    store._rawData[0]["Encounter.month"] = "1 ";
    store.revalidate();
    expect(store.validationErrors[0]).toEqual({
      [YEAR]: { id: INVALID_DATE, values: {} },
    });
    expect(isReadyToImport(store)).toBe(false);
    // a whole-number part with no spaces is fine
    store._rawData[0][YEAR] = "2020";
    store._rawData[0]["Encounter.month"] = 1;
    store.revalidate();
    expect(store.validationErrors).toEqual({});
  });

  test("a grouped hour must be 0-23 and minutes 0-59, as Java checks them", async () => {
    const HOUR = "Encounter.hour";
    const MINUTES = "Encounter.minutes";
    const store = await parse(
      `${BASE},${A0},${HOUR},${MINUTES}\n` +
        "G1,2020,Megaptera,novaeangliae,L1,a.jpg,23,59\n",
      1,
      { uploaded: ["a.jpg"] },
    );
    store.revalidate();
    expect(store.validationErrors).toEqual({});
    [
      [24, 0],
      [0, 60],
      [-1, 0],
    ].forEach(([hour, minutes]) => {
      store._rawData[0][HOUR] = hour;
      store._rawData[0][MINUTES] = minutes;
      store.revalidate();
      expect(store.validationErrors[0]).toEqual({
        [YEAR]: { id: INVALID_DATE, values: {} },
      });
      expect(isReadyToImport(store)).toBe(false);
    });
    store._rawData[0][HOUR] = 0;
    store._rawData[0][MINUTES] = 0;
    store.revalidate();
    expect(store.validationErrors).toEqual({});
  });

  test("grouped project pairs are paired by index number, not header text", async () => {
    const PREFIX = "Encounter.project00.projectIdPrefix";
    const NAME = "Encounter.project0.researchProjectName";
    const grouped = await parse(
      `${BASE},${PREFIX},${NAME},${A0}\n` +
        "G1,2020,Megaptera,novaeangliae,L1,P,Proj,a.jpg\n",
      1,
      { uploaded: ["a.jpg"] },
    );
    expect(grouped.validationErrors).toEqual({});
    // an ungrouped row keeps today's header-text pairing
    const ungrouped = await parse(
      `${BASE},${PREFIX},${NAME},${A0}\n` +
        ",2020,Megaptera,novaeangliae,L1,P,Proj,a.jpg\n",
      1,
      { uploaded: ["a.jpg"] },
    );
    expect(ungrouped.validationErrors[0][PREFIX]).toBe(
      "BULKIMPORT_ERROR_REQUIRE_NAME",
    );
  });

  test("the grouped species check reads underscores as spaces", async () => {
    const store = groupStore();
    store.setValidSpecies(["Delphinus delphis_capensis"]);
    store._uploadedImages = ["a.jpg", "b.jpg"];
    await uploadCsv(
      `${BASE},${A0}\nG1,2020,Delphinus,,L1,a.jpg\nG1,,,delphis capensis,,b.jpg\n`,
      2,
      store,
      { unmount: true },
    );
    store.revalidate();
    expect(store.validationErrors).toEqual({});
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
      { uploaded: ["c, d.jpg"] },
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
      { uploaded: ["c, d.jpg", "a.jpg", "b.jpg", "e.jpg"] },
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

describe("server issues on cells", () => {
  const SEX = "Encounter.sex";
  const COUNTRY = "Encounter.country";
  const CATALOG = "Encounter.catalogNumber";
  const MONTH = "Encounter.month";
  const BEHAVIOR = "Encounter.behavior";
  const GROUP_BEHAVIOR = "Sighting.groupBehavior";
  const UUID = "8f14e45f-ceea-467f-a0e5-a2c8b1f9d3a1";
  const OTHER_UUID = "1c9b0f2a-6d3e-4b8a-9f7c-2e5d4a3b1c0d";

  // four rows of group G1 with sex and country columns, every photo uploaded
  const fourRows = () =>
    parse(
      `${BASE},${SEX},${COUNTRY},${A0}\n` +
        "G1,2020,Megaptera,novaeangliae,L1,,,a.jpg\n" +
        "G1,,,,,,,b.jpg\nG1,,,,,,,c.jpg\nG1,,,,,,,d.jpg\n",
      4,
      { uploaded: ["a.jpg", "b.jpg", "c.jpg", "d.jpg"] },
    );

  // renders the review step as the page does and returns its Next button
  const renderReview = (store) => {
    const faked = jest.isMockFunction(setTimeout);
    if (!faked) jest.useFakeTimers();
    try {
      renderWithProviders(<BulkImportTableReview store={store} />);
      act(() => jest.advanceTimersByTime(500));
    } finally {
      if (!faked) jest.useRealTimers();
    }
    return nextButton();
  };

  test("submit 400 marks cells and disables Next", async () => {
    const store = await parse(
      `${BASE},${SEX},${A0}\nG,2020,Megaptera,novaeangliae,L1,male,a.jpg\n` +
        "G,,,,,male,b.jpg\n", // locally valid: only the server objects
      2,
      { uploaded: ["a.jpg", "b.jpg"] },
    );
    const issue = {
      rowNumber: 1,
      fieldName: SEX,
      type: "GROUP_CONFLICT",
      details: "d",
      groupKey: "G",
    };
    submitMock.mockRejectedValue({
      response: { status: 400, data: { errors: [issue] } },
    });
    await startImport(store, submitMock);
    expect(store.submissionErrors).toEqual([issue]);
    expect(store.validationErrors[1][SEX]).toEqual({
      id: "BULKIMPORT_SERVER_ERROR",
      values: { details: "d", groupKey: "G" },
      issues: [issue],
    });
    expect(store.validationErrors[0]).toBeUndefined();
    expect(renderReview(store)).toBeDisabled();
  });

  test("issueInvalidatedOnlyByItsOwnCellOrItsGroupConflict", async () => {
    const store = await fourRows();
    const c0 = {
      rowNumber: 0,
      fieldName: SEX,
      type: "GROUP_CONFLICT",
      details: "c",
      groupKey: "G1",
    };
    const c3 = { ...c0, rowNumber: 3 };
    const i3 = { ...c3, type: "INVALID_VALUE", details: "bad sex" };
    store.setSubmissionErrors([c0, c3, i3]);
    expect(store.updateCellValue(0, COUNTRY, "X")).toBe(true);
    expect(store.submissionErrors).toEqual([c0, c3, i3]);
    expect(store.updateCellValue(3, SEX, "male")).toBe(true);
    expect(store.submissionErrors).toEqual([]);
  });

  test("three successive edits drop the right issues", async () => {
    const store = await parse(
      `${YEAR},${GENUS},${EPITHET},${LOC},${SEX},${COUNTRY},${A0}\n` +
        "2020,Megaptera,novaeangliae,L1,,,x.jpg\n" +
        "2020,Megaptera,novaeangliae,L1,,,y.jpg\n" +
        "2020,Megaptera,novaeangliae,L1,,,a.jpg\n",
      3,
      { uploaded: ["x.jpg", "y.jpg", "a.jpg"] },
    );
    const A = { rowNumber: 0, fieldName: SEX, type: "INVALID_VALUE" };
    const B = { rowNumber: 1, fieldName: LOC, type: "INVALID_VALUE" };
    const C = { type: "INVALID_IMAGE", filename: "a.jpg", details: "bad" };
    store.setSubmissionErrors([A, B, C]);
    store.updateCellValue(1, LOC, "L2");
    expect(store.submissionErrors).toHaveLength(2);
    expect(store.submissionErrors[0]).toBe(A);
    expect(store.submissionErrors[1]).toBe(C);
    store.updateCellValue(0, SEX, "male");
    expect(store.submissionErrors).toHaveLength(1);
    expect(store.submissionErrors[0]).toBe(C);
    store.updateCellValue(0, COUNTRY, "X");
    expect(store.submissionErrors).toHaveLength(1);
    expect(store.submissionErrors[0]).toBe(C);
  });

  test("filling one member's missing required value clears the group's REQUIRED issues", async () => {
    const store = await parse(
      `${BASE},${A0}\nG1,2020,Megaptera,novaeangliae,,a.jpg\n` +
        "G1,,,,,b.jpg\nG1,,,,,c.jpg\n",
      3,
      { uploaded: ["a.jpg", "b.jpg", "c.jpg"] },
    );
    const issues = [0, 1, 2].map((rowNumber) => ({
      rowNumber,
      fieldName: LOC,
      type: "REQUIRED_VALUE",
      groupKey: "G1",
    }));
    store.setSubmissionErrors(issues);
    expect(store.updateCellValue(1, LOC, "L1")).toBe(true);
    expect(store.submissionErrors).toEqual([]);
  });

  test("correcting one of two groups sharing an ID clears both sides", async () => {
    const store = await parse(
      `${BASE},${CATALOG},${A0}\n` +
        `G1,2020,Megaptera,novaeangliae,L1,${UUID},a.jpg\n` +
        "G1,,,,,,b.jpg\n" +
        `G2,2020,Megaptera,novaeangliae,L1,${UUID.toUpperCase()},c.jpg\n`,
      3,
      { uploaded: ["a.jpg", "b.jpg", "c.jpg"] },
    );
    const g1 = {
      rowNumber: 0,
      fieldName: CATALOG,
      type: "GROUP_CONFLICT",
      groupKey: "G1",
    };
    const g2 = { ...g1, rowNumber: 2, groupKey: "G2" };
    store.setSubmissionErrors([g1, g2]);
    // the local check flags the shared ID too (and wins on the cell); the server's issue is
    // still placed there
    expect(store.serverCellErrors[0][CATALOG].issues).toEqual([g1]);
    expect(store.updateCellValue(2, CATALOG, OTHER_UUID)).toBe(true);
    expect(store.submissionErrors).toEqual([]);
  });

  describe("dates", () => {
    const NOW = new Date("2026-11-24T10:30:00Z");
    const yearIssue = {
      rowNumber: 0,
      fieldName: YEAR,
      type: "INVALID_VALUE",
      groupKey: "G1",
      details: "future",
    };
    const parseDates = (extraHeader = "", extraCells = ["", ""]) =>
      parse(
        `${BASE},${MONTH}${extraHeader},${A0}\n` +
          `G1,2026,Megaptera,novaeangliae,L1,${extraCells[0]},a.jpg\n` +
          `G1,,,,,12${extraCells[1]},b.jpg\n`,
        2,
        { uploaded: ["a.jpg", "b.jpg"] },
      );

    afterEach(() => jest.useRealTimers());

    test("month-only correction on another row clears the server's year diagnostic; Next enabled", async () => {
      const store = await parseDates();
      jest.useFakeTimers().setSystemTime(NOW);
      expect(new Date().getTime()).toBe(NOW.getTime()); // opts.now
      store.setSubmissionErrors([yearIssue]);
      // the local date check also flags this state, so the 400 is set as Submit would
      expect(store.serverCellErrors[0][YEAR].issues).toEqual([yearIssue]);
      const row0 = toJS(store.rawData[0]);
      expect(store.updateCellValue(1, YEAR, "2026-11")).toBe(true);
      store.revalidate();
      expect(store.submissionErrors).toEqual([]);
      expect(toJS(store.rawData[0])).toEqual(row0);
      expect(store.rawData[1][MONTH]).toBe(11);
      expect(store.validationErrors).toEqual({});
      expect(renderReview(store)).toBeEnabled();
    });

    test("date correction keeps an unrelated server issue", async () => {
      const store = await parseDates(`,${SEX}`, [",male", ","]);
      jest.useFakeTimers().setSystemTime(NOW);
      const sexIssue = {
        rowNumber: 0,
        fieldName: SEX,
        type: "INVALID_VALUE",
        groupKey: "G1",
        details: "x",
      };
      store.setSubmissionErrors([yearIssue, sexIssue]);
      expect(store.updateCellValue(1, YEAR, "2026-11")).toBe(true);
      store.revalidate();
      expect(store.submissionErrors).toEqual([sexIssue]);
      expect(store.validationErrors[0][SEX].issues).toEqual([sexIssue]);
      expect(store.validationErrors[0][YEAR]).toBeUndefined();
      expect(renderReview(store)).toBeDisabled();
    });
  });

  test("two-row taxonomy 400 clears after correcting either half", async () => {
    const store = await parse(
      `${BASE},${A0}\nG1,2020,Megaptera,,L1,a.jpg\nG1,,,novaeangliae,,b.jpg\n`,
      2,
      { uploaded: ["a.jpg", "b.jpg"] },
    );
    const issues = [
      { rowNumber: 0, fieldName: GENUS, type: "INVALID_VALUE", groupKey: "G1" },
      {
        rowNumber: 1,
        fieldName: EPITHET,
        type: "INVALID_VALUE",
        groupKey: "G1",
      },
    ];
    submitMock.mockRejectedValueOnce({
      response: { status: 400, data: { errors: issues } },
    });
    await startImport(store, submitMock);
    expect(store.submissionErrors).toEqual(issues);
    expect(store.validationErrors[0][GENUS].issues).toEqual([issues[0]]);
    expect(store.validationErrors[1][GENUS].issues).toEqual([issues[1]]);

    expect(store.updateCellValue(1, GENUS, SPECIES)).toBe(true);
    store.revalidate();
    expect(store.submissionErrors).toEqual([]);
    expect(renderReview(store)).toBeEnabled();
    const { at } = await startImport(store, submitMock);
    expect(at(1, EPITHET)).toBe("novaeangliae");
    expect(at(1, GENUS)).toBe("Megaptera");
    expect(at(0, GENUS)).toBe("Megaptera");
    expect(at(0, EPITHET)).toBe("");
  });

  test("editing a group key drops that group's conflicts", async () => {
    const store = await fourRows();
    const c0 = {
      rowNumber: 0,
      fieldName: SEX,
      type: "GROUP_CONFLICT",
      groupKey: "g1",
    };
    const c3 = { ...c0, rowNumber: 3, groupKey: "G1" };
    const other = { rowNumber: 1, fieldName: COUNTRY, type: "INVALID_VALUE" };
    store.setSubmissionErrors([c0, c3, other]);
    expect(store.updateCellValue(3, GROUP_KEY, "G2")).toBe(true);
    expect(store.submissionErrors).toEqual([other]);
  });

  test("editing a group key drops both groups' photo issues, read-only cells included", async () => {
    const store = await parse(
      `${BASE},${A0}\nG1,2020,Megaptera,novaeangliae,L1,a.jpg\n` +
        "G1,,,,,a.jpg\nG2,2020,Megaptera,novaeangliae,L1,b.jpg\n" +
        "G3,2020,Megaptera,novaeangliae,L1,c.jpg\n",
      4,
      { uploaded: ["a.jpg", "b.jpg", "c.jpg"] },
    );
    // the repeated photo sits on a read-only photo cell
    expect(store.isCellEditable(A0)).toBe(false);
    const repeated = {
      rowNumber: 1,
      fieldName: A0,
      type: "INVALID_DUPLICATE",
      groupKey: "G1",
    };
    const orphan = {
      rowNumber: 2,
      fieldName: "Encounter.keyword0",
      type: "INVALID_VALUE",
      groupKey: "g2",
    };
    const otherGroup = { ...repeated, rowNumber: 3, groupKey: "G3" };
    store.setSubmissionErrors([repeated, orphan, otherGroup]);
    // the local repeated-photo error shows first; the server issue is held on the cell
    expect(store.serverCellErrors[1][A0].issues).toEqual([repeated]);
    expect(store.updateCellValue(1, GROUP_KEY, "G2")).toBe(true);
    expect(store.submissionErrors).toEqual([otherGroup]);
  });

  test("a key edit to the same folded key keeps every other issue", async () => {
    const store = await fourRows();
    const onKeyCell = {
      rowNumber: 0,
      fieldName: GROUP_KEY,
      type: "INVALID_VALUE",
      groupKey: "G1",
    };
    const conflict = {
      rowNumber: 1,
      fieldName: SEX,
      type: "GROUP_CONFLICT",
      groupKey: "G1",
    };
    const unavailable = {
      rowNumber: 2,
      fieldName: COUNTRY,
      type: "ID_UNAVAILABLE",
      groupKey: "G1",
    };
    store.setSubmissionErrors([onKeyCell, conflict, unavailable]);
    expect(store.updateCellValue(0, GROUP_KEY, "g1")).toBe(true);
    expect(store.submissionErrors).toEqual([conflict, unavailable]);
  });

  test("moving a row keeps the groups' independent issues", async () => {
    const store = await parse(
      `${BASE},${SEX},${COUNTRY},${A0},Encounter.keyword0\n` +
        "G1,2020,Megaptera,novaeangliae,L1,,,a.jpg,\n" +
        "G1,,,,,,,b.jpg,\n" +
        "G2,2020,Megaptera,novaeangliae,L1,,,c.jpg,k\n" +
        "G2,,,,,,,d.jpg,\n",
      4,
      { uploaded: ["a.jpg", "b.jpg", "c.jpg", "d.jpg"] },
    );
    const issue = (rowNumber, fieldName, type, groupKey) => ({
      rowNumber,
      fieldName,
      type,
      groupKey,
    });
    const movedRow = issue(1, SEX, "INVALID_VALUE", "G1");
    const oldConflict = issue(0, SEX, "GROUP_CONFLICT", "G1");
    const oldOther = issue(0, COUNTRY, "INVALID_VALUE", "G1");
    const newRequired = issue(2, LOC, "REQUIRED_VALUE", "g2");
    const newPhoto = issue(2, "Encounter.keyword0", "INVALID_VALUE", "G2");
    const newUnavailable = issue(3, COUNTRY, "ID_UNAVAILABLE", "G2");
    store.setSubmissionErrors([
      movedRow,
      oldConflict,
      oldOther,
      newRequired,
      newPhoto,
      newUnavailable,
    ]);
    expect(store.updateCellValue(1, GROUP_KEY, "G2")).toBe(true);
    expect(store.submissionErrors).toEqual([oldOther, newUnavailable]);
  });

  test("fixing a submitter's email clears the conflict reported on its name", async () => {
    const EMAIL1 = "Encounter.submitter1.emailAddress";
    const NAME1 = "Encounter.submitter1.fullName";
    const NAME0 = "Encounter.submitter0.fullName";
    const store = await parse(
      `${BASE},Encounter.submitter0.emailAddress,${NAME0},${EMAIL1},${NAME1},${A0}\n` +
        "G1,2020,Megaptera,novaeangliae,L1,a@x.org,Ann,a@x.org,Bea,a.jpg\n" +
        "G1,,,,,a@x.org,Ann,a@x.org,Bea,b.jpg\n",
      2,
      { uploaded: ["a.jpg", "b.jpg"] },
    );
    const nameConflict = {
      rowNumber: 1,
      fieldName: NAME1,
      type: "GROUP_CONFLICT",
      groupKey: "G1",
    };
    // the same family at another index goes too; another family stays
    const otherSlot = {
      rowNumber: 1,
      fieldName: NAME0,
      type: "INVALID_VALUE",
      groupKey: "G1",
    };
    const otherFamily = {
      rowNumber: 1,
      fieldName: "Encounter.photographer0.emailAddress",
      type: "INVALID_VALUE",
      groupKey: "G1",
    };
    const otherGroup = { ...nameConflict, rowNumber: 5, groupKey: "G9" };
    store.setSubmissionErrors([
      nameConflict,
      otherSlot,
      otherFamily,
      otherGroup,
    ]);
    expect(store.updateCellValue(0, EMAIL1, "b@x.org")).toBe(true);
    expect(store.submissionErrors).toEqual([otherFamily, otherGroup]);
  });

  test("fixing one submitter's email clears a shared-email conflict reported on another submitter", async () => {
    const EMAIL0 = "Encounter.submitter0.emailAddress";
    const NAME1 = "Encounter.submitter1.fullName";
    const store = await parse(
      `${BASE},${EMAIL0},Encounter.submitter0.fullName,Encounter.submitter1.emailAddress,${NAME1},${A0}\n` +
        "G1,2020,Megaptera,novaeangliae,L1,a@x.org,Ann,a@x.org,Bea,a.jpg\n" +
        "G1,,,,,a@x.org,Ann,a@x.org,Bea,b.jpg\n",
      2,
      { uploaded: ["a.jpg", "b.jpg"] },
    );
    const sharedEmail = {
      rowNumber: 0,
      fieldName: NAME1,
      type: "GROUP_CONFLICT",
      groupKey: "G1",
      details: "shared email",
    };
    store.setSubmissionErrors([sharedEmail]);
    store.revalidate();
    expect(store.validationErrors[0][NAME1]).toBeDefined();
    [0, 1].forEach((row) =>
      expect(store.updateCellValue(row, EMAIL0, "b@x.org")).toBe(true),
    );
    store.revalidate();
    expect(store.submissionErrors).toEqual([]);
    expect(store.validationErrors).toEqual({});
  });

  test("a successful upload under a rejected filename clears its issue", async () => {
    const store = await fourRows();
    const rejected = { type: "INVALID_IMAGE", filename: "a.jpg", details: "x" };
    const other = { type: "INVALID_IMAGE", filename: "b.jpg", details: "x" };
    const row = {
      rowNumber: 0,
      fieldName: SEX,
      type: "INVALID_VALUE",
      groupKey: "G1",
    };
    store.setSubmissionErrors([rejected, other, row]);
    store.initializeFlow({});
    const flow = Flow.mock.results[Flow.mock.results.length - 1].value;
    const [, onSuccess] = flow.on.mock.calls.find(
      ([event]) => event === "fileSuccess",
    );
    act(() => onSuccess({ name: "a.jpg" }));
    expect(store.submissionErrors).toEqual([other, row]);
  });

  test("fixing behavior clears the sibling groupBehavior conflict; Next enabled", async () => {
    const store = await parse(
      `${BASE},${BEHAVIOR},${GROUP_BEHAVIOR},${A0}\n` +
        "G1,2020,Megaptera,novaeangliae,L1,feeding,,a.jpg\n" +
        "G1,,,,,,resting,b.jpg\n",
      2,
      { uploaded: ["a.jpg", "b.jpg"] },
    );
    const issues = [
      {
        rowNumber: 0,
        fieldName: BEHAVIOR,
        type: "GROUP_CONFLICT",
        groupKey: "G1",
      },
      {
        rowNumber: 1,
        fieldName: GROUP_BEHAVIOR,
        type: "GROUP_CONFLICT",
        groupKey: "G1",
      },
    ];
    store.setSubmissionErrors(issues);
    // the local conflict wins on the cells; the server's issues are placed beneath it
    expect(store.serverCellErrors[1][GROUP_BEHAVIOR].issues).toEqual([
      issues[1],
    ]);
    expect(store.updateCellValue(0, BEHAVIOR, "resting")).toBe(true);
    store.revalidate();
    expect(store.submissionErrors).toEqual([]);
    expect(store.validationErrors).toEqual({});
    expect(renderReview(store)).toBeEnabled();
  });

  test("ID_UNAVAILABLE stays on other cells holding the UUID", async () => {
    const store = await parse(
      `${BASE},${CATALOG},${A0}\n` +
        `G1,2020,Megaptera,novaeangliae,L1,${UUID},a.jpg\n` +
        `G1,,,,,${UUID},b.jpg\n`,
      2,
      { uploaded: ["a.jpg", "b.jpg"] },
    );
    const issues = [0, 1].map((rowNumber) => ({
      rowNumber,
      fieldName: CATALOG,
      type: "ID_UNAVAILABLE",
      groupKey: "G1",
    }));
    store.setSubmissionErrors(issues);
    expect(store.updateCellValue(0, CATALOG, "")).toBe(true);
    store.revalidate();
    expect(store.submissionErrors).toEqual([issues[1]]);
    expect(store.submissionErrors[0]).toBe(issues[1]);
    expect(store.validationErrors[1][CATALOG].issues).toEqual([issues[1]]);
    expect(renderReview(store)).toBeDisabled();
  });

  test("editing one reference to a bad file keeps the issue on the others", async () => {
    const store = await parse(
      `${YEAR},${GENUS},${EPITHET},${LOC},${A0}\n` +
        `2020,Megaptera,novaeangliae,L1,"a.jpg, c.jpg"\n` +
        "2020,Megaptera,novaeangliae,L1,a.jpg\n",
      2,
      { uploaded: ["a.jpg", "b.jpg", "c.jpg"] },
    );
    expect(store.keepsPhotoSlots).toBe(false);
    const issue = { type: "INVALID_IMAGE", filename: "a.jpg", details: "bad" };
    store.setSubmissionErrors([issue]);
    expect(store.validationErrors[0][A0].issues).toEqual([issue]);
    expect(store.validationErrors[1][A0].issues).toEqual([issue]);
    expect(store.updateCellValue(0, A0, "b.jpg")).toBe(true);
    store.revalidate();
    expect(store.submissionErrors).toEqual([issue]);
    expect(store.validationErrors[0]).toBeUndefined();
    expect(store.validationErrors[1][A0].issues).toEqual([issue]);
    expect(renderReview(store)).toBeDisabled();
  });

  test("removing the last reference to a bad file removes its issue", async () => {
    const store = await parse(
      `${YEAR},${GENUS},${EPITHET},${LOC},${A0}\n` +
        "2020,Megaptera,novaeangliae,L1,a.jpg\n" +
        "2020,Megaptera,novaeangliae,L1,a.jpg\n",
      2,
      { uploaded: ["a.jpg", "b.jpg"] },
    );
    const issue = { type: "INVALID_IMAGE", filename: "a.jpg", details: "bad" };
    store.setSubmissionErrors([issue]);
    expect(store.updateCellValue(0, A0, "b.jpg")).toBe(true);
    store.revalidate();
    expect(store.submissionErrors).toEqual([issue]);
    expect(store.validationErrors[0]).toBeUndefined();
    expect(store.validationErrors[1][A0].issues).toEqual([issue]);
    expect(store.unplacedServerIssues).toEqual([]);
    expect(store.updateCellValue(1, A0, "b.jpg")).toBe(true);
    store.revalidate();
    expect(store.submissionErrors).toEqual([]);
    expect(store.validationErrors).toEqual({});
    expect(store.unplacedServerIssues).toEqual([]);
    expect(renderReview(store)).toBeEnabled();
  });

  test("a bad file's issue follows the committed raw photo lists, not the display", async () => {
    const store = await parse(
      `${YEAR},${GENUS},${EPITHET},${LOC},${A0}\n` +
        "2020,Megaptera,novaeangliae,L1,a.jpg\n",
      1,
      { uploaded: ["a.jpg", "b.jpg"] },
    );
    const issue = { type: "INVALID_IMAGE", filename: "a.jpg", details: "bad" };
    store.setSubmissionErrors([issue]);
    // the edited row's raw cells named the file and no row names it after the edit, so
    // the issue goes
    expect(store.updateCellValue(0, A0, "b.jpg")).toBe(true);
    expect(store.submissionErrors).toEqual([]);
    expect(store.unplacedServerIssues).toEqual([]);
  });

  test("independent errors on two photo cells stay independent", async () => {
    const store = await parse(
      `${BASE},${A0},${A1}\nG1,2020,Megaptera,novaeangliae,L1,a.jpg,\n` +
        "G1,,,,,b.jpg,\nG1,,,,,c.jpg,\n",
      3,
      { uploaded: ["a.jpg", "b.jpg", "c.jpg"] },
    );
    const image = { type: "INVALID_IMAGE", filename: "a.jpg", details: "bad" };
    const required = {
      rowNumber: 2,
      fieldName: A1,
      type: "REQUIRED_VALUE",
      groupKey: "G1",
    };
    store.setSubmissionErrors([image, required]);
    store.revalidate();
    expect(store.validationErrors[0][A0].issues).toEqual([image]);
    expect(store.validationErrors[2][A1].issues).toEqual([required]);
    const uploaded = [...store.uploadedImages];
    store.resetSpreadsheet();
    expect(store.submissionErrors).toEqual([]);
    expect(store.validationErrors).toEqual({});
    expect([...store.uploadedImages]).toEqual(uploaded);
  });

  test("review lists only unplaced issues", async () => {
    const store = await fourRows();
    const placed = {
      rowNumber: 0,
      fieldName: SEX,
      type: "INVALID_VALUE",
      details: "placed",
    };
    const unknownField = {
      rowNumber: 1,
      fieldName: "Encounter.notAColumn",
      type: "INVALID_VALUE",
    };
    const noCell = { type: "INVALID_IMAGE", filename: "zzz.jpg" };
    store.setSubmissionErrors([placed, unknownField, noCell]);
    expect(store.unplacedServerIssues).toEqual([unknownField, noCell]);
    renderReview(store);
    const items = Array.from(
      document.querySelectorAll(".alert-danger li"),
      (li) => li.textContent,
    );
    expect(items).toHaveLength(2);
    expect(items.some((t) => t.includes("zzz.jpg"))).toBe(true);
    expect(items.some((t) => t.includes("Encounter.notAColumn"))).toBe(true);
    expect(items.some((t) => t.includes(SEX))).toBe(false);
  });
});
