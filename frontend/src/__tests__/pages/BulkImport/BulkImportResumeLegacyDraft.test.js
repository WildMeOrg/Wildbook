import React from "react";
import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
} from "@testing-library/react";
import BulkImportContinueModal from "../../../pages/BulkImport/BulkImportContinueModal";
import { BulkImportSpreadsheet } from "../../../pages/BulkImport/BulkImportSpreadsheet";
import BulkImportStore from "../../../pages/BulkImport/BulkImportStore";
import ThemeContext from "../../../ThemeColorProvider";
import { renderWithProviders } from "../../../utils/utils";
import usePostBulkImport from "../../../models/bulkImport/usePostBulkImport";
import { isPhotoSlotColumn } from "../../../pages/BulkImport/bulkImportSlots";
import { startImport } from "../../../__fixtures__/bulkImportUpload";
import {
  groupSiteData,
  groupStore,
} from "../../../__fixtures__/bulkImportGroupSettings";
import BulkImport from "../../../pages/BulkImport/BulkImport";
import useGetBulkImportTask from "../../../models/bulkImport/useGetBulkImportTask";
import { useSiteSettings } from "../../../SiteSettingsContext";
import { isReadyToImport } from "../../../pages/BulkImport/bulkImportReady";

jest.mock("../../../models/bulkImport/usePostBulkImport");
jest.mock("../../../models/bulkImport/useGetBulkImportTask");
jest.mock("../../../SiteSettingsContext", () => ({
  useSiteSettings: jest.fn(),
}));
jest.mock("../../../pages/BulkImport/BulkImportImageUpload", () => ({
  BulkImportImageUpload: () => <div data-testid="image-upload" />,
}));
jest.mock("../../../pages/BulkImport/BulkImportUploadProgress", () => ({
  BulkImportUploadProgress: () => <div data-testid="upload-progress" />,
}));
jest.mock("antd/es/tree-select", () => {
  const TreeSelect = () => <div data-testid="tree-select" />;
  TreeSelect.displayName = "TreeSelect";
  return TreeSelect;
});

jest.mock("@flowjs/flow.js", () =>
  jest.fn().mockImplementation(() => ({
    opts: { query: {} },
    assignBrowse: jest.fn(),
    on: jest.fn(),
    files: [],
  })),
);

const A0 = "Encounter.mediaAsset0";
const A2 = "Encounter.mediaAsset2";
const theme = {
  primaryColors: { primary50: "#fff", primary100: "#fff", primary500: "#000" },
  wildMeColors: { cyan700: "#0ff" },
  defaultColors: { white: "#fff" },
};
const base = {
  submissionId: "abc-123",
  spreadsheetFileName: "old.csv",
  spreadsheetUploadProgress: 100,
  uploadedImages: ["a.jpg", "c.jpg"],
  columnsDef: [A0, `${A0}.bbox`],
  rawColumns: [A0, A2, `${A0}.bbox`],
  spreadsheetData: [{ [A0]: "a.jpg, c.jpg", [`${A0}.bbox`]: "1,1,5,5" }],
  rawData: [{ [A0]: "a.jpg", [A2]: "c.jpg", [`${A0}.bbox`]: "1,1,5,5" }],
  lastSavedAt: 1620000000000,
};

afterEach(() => localStorage.clear());

test("a draft with images saved while its sheet parsed continues at the spreadsheet upload", () => {
  useGetBulkImportTask.mockReturnValue({ task: null });
  useSiteSettings.mockReturnValue({ data: groupSiteData() });
  const fetchBefore = global.fetch;
  global.fetch = jest.fn(() => Promise.resolve({ ok: false }));
  try {
    // the draft an image upload saved while a sheet was at 42%
    const parsing = groupStore();
    parsing.setSubmissionId("abc-123");
    parsing._uploadedImages = ["a.jpg", "b.jpg"];
    parsing.setSpreadsheetFileName("b.csv");
    parsing.setSpreadsheetUploadProgress(42);
    localStorage.setItem(
      "BulkImportStore",
      JSON.stringify(parsing.stateSnapshot),
    );

    renderWithProviders(
      <ThemeContext.Provider value={theme}>
        <BulkImport />
      </ThemeContext.Provider>,
    );
    fireEvent.click(screen.getByText("CONTINUE"));
    expect(screen.getByTestId("image-upload")).not.toBeVisible();
    const browse = screen.getByText("BROWSE").closest("button");
    expect(browse).toBeVisible();
    expect(browse).toBeEnabled();
  } finally {
    global.fetch = fetchBefore;
  }
});

[
  ["untouched", base],
  [
    "edited",
    { ...base, rawData: [{ ...base.rawData[0], [A0]: "a.jpg, c.jpg" }] },
  ],
].forEach(([name, draft]) => {
  test(`${name} legacy boxed draft: images kept, spreadsheet must be uploaded again`, () => {
    localStorage.setItem("BulkImportStore", JSON.stringify(draft));
    const store = new BulkImportStore();
    store.fetchAndApplyUploaded = jest.fn();
    store.setIndexableFields(["Encounter.mediaAsset#.bbox"]);
    render(
      <ThemeContext.Provider value={theme}>
        <BulkImportContinueModal store={store} setRenderMode1={jest.fn()} />
      </ThemeContext.Provider>,
    );
    fireEvent.click(screen.getByText("CONTINUE"));

    expect(store.submissionId).toBe("abc-123");
    expect(store.uploadedImages).toEqual(["a.jpg", "c.jpg"]);
    expect(store.spreadsheetData).toEqual([]);
    expect(store.rawData).toEqual([]);
    expect(store.rawColumns).toEqual([]);
    expect(store.columnsDef).toEqual([]);
    expect(store.spreadsheetUploadProgress).toBe(0);
    expect(store.spreadsheetFileName).toBe("");

    renderWithProviders(
      <ThemeContext.Provider value={theme}>
        <BulkImportSpreadsheet store={store} />
      </ThemeContext.Provider>,
    );
    expect(screen.getByTestId("spreadsheet-input")).toBeInTheDocument();
    expect(document.getElementById("next-button")).toBeDisabled();
  });
});

test("a draft whose rows no longer line up says why on the upload step", () => {
  const row = { "Encounter.sex": "male" };
  localStorage.setItem(
    "BulkImportStore",
    JSON.stringify({
      ...base,
      columnsDef: ["Encounter.sex"],
      rawColumns: ["Encounter.sex"],
      rawData: [row, row, row],
      spreadsheetData: [row, row],
    }),
  );
  const store = new BulkImportStore();
  store.fetchAndApplyUploaded = jest.fn();
  store.setIndexableFields([]);
  renderWithProviders(
    <ThemeContext.Provider value={theme}>
      <BulkImportContinueModal store={store} setRenderMode1={jest.fn()} />
      <BulkImportSpreadsheet store={store} />
    </ThemeContext.Provider>,
  );
  const notice = () => screen.queryByText(/BULK_IMPORT_DRAFT_SHEET_DROPPED/);
  expect(notice()).not.toBeInTheDocument();
  fireEvent.click(screen.getByText("CONTINUE"));
  expect(store.activeStep).toBe(1);
  expect(notice()).toBeInTheDocument();

  // a new sheet replaces the lost one
  act(() =>
    store.setParsedSheet({
      rawData: [row],
      rawColumns: ["Encounter.sex"],
      columnsDef: ["Encounter.sex"],
      photoSlotsKept: false,
    }),
  );
  expect(notice()).not.toBeInTheDocument();
});

test("resume waits for site settings, so a current boxed draft keeps its slots", () => {
  const current = {
    ...base,
    columnsDef: [A0, `${A0}.bbox`, A2],
    spreadsheetData: [
      { [A0]: "a.jpg", [`${A0}.bbox`]: "1,1,5,5", [A2]: "c.jpg" },
    ],
  };
  localStorage.setItem("BulkImportStore", JSON.stringify(current));
  const store = new BulkImportStore();
  store.fetchAndApplyUploaded = jest.fn();
  render(
    <ThemeContext.Provider value={theme}>
      <BulkImportContinueModal store={store} setRenderMode1={jest.fn()} />
    </ThemeContext.Provider>,
  );
  const resume = screen.getByText("CONTINUE").closest("button");
  expect(resume).toBeDisabled();
  act(() => store.setIndexableFields(["Encounter.mediaAsset#.bbox"]));
  expect(resume).not.toBeDisabled();
  fireEvent.click(resume);
  expect(store.isBoxedSheet).toBe(true);
  expect(store.photoColumns).toEqual([A0, A2]);
  expect(store.spreadsheetData[0][A2]).toBe("c.jpg");
});

// a draft saved as valid is checked again on Continue: its location was removed from the
// site's settings since, and the step bar's Set Location is reachable without the review
// table mounting
test("a resumed draft whose location left the settings cannot go straight to Set Location", () => {
  const { BulkImportUploadProgress } = jest.requireActual(
    "../../../pages/BulkImport/BulkImportUploadProgress",
  );
  const columns = [
    "Encounter.year",
    "Encounter.genus",
    "Encounter.specificEpithet",
    "Encounter.locationID",
    A0,
  ];
  const saved = groupStore();
  saved.setSubmissionId("abc-123");
  saved._uploadedImages = ["a.jpg"];
  saved.setSpreadsheetFileName("s.csv");
  saved.setParsedSheet({
    rawData: [
      {
        "Encounter.year": 2020,
        "Encounter.genus": "Megaptera",
        "Encounter.specificEpithet": "novaeangliae",
        "Encounter.locationID": "L1",
        [A0]: "a.jpg",
      },
    ],
    rawLiteral: {},
    rawColumns: columns,
    columnsDef: columns,
    photoSlotsKept: false,
  });
  saved.revalidate();
  expect(isReadyToImport(saved)).toBe(true);
  localStorage.setItem("BulkImportStore", JSON.stringify(saved.stateSnapshot));

  // today's settings no longer have L1
  const store = groupStore();
  store.setValidLocationIDs(["L2"]);
  store.fetchAndApplyUploaded = jest.fn();
  renderWithProviders(
    <ThemeContext.Provider value={theme}>
      <BulkImportContinueModal store={store} setRenderMode1={jest.fn()} />
      <BulkImportUploadProgress store={store} />
    </ThemeContext.Provider>,
  );
  fireEvent.click(screen.getByText("CONTINUE"));
  expect(store.activeStep).toBe(0);
  expect(store.rawData).toHaveLength(1);
  fireEvent.click(screen.getByTestId("step-set-location"));
  expect(store.activeStep).toBe(0);
  expect(isReadyToImport(store)).toBe(false);
});

// ungrouped drafts saved before raw cells were written at edit: the old editor wrote the
// grid's combined text into the raw row, and the old submit split it again
describe("old edited ungrouped drafts", () => {
  const A1 = "Encounter.mediaAsset1";
  const YEAR = "Encounter.year";
  const GENUS = "Encounter.genus";
  const EPITHET = "Encounter.specificEpithet";
  const LOC = "Encounter.locationID";
  const LAT = "Encounter.decimalLatitude";
  const LON = "Encounter.decimalLongitude";
  const submitMock = jest.fn();

  beforeEach(() => {
    submitMock.mockReset();
    submitMock.mockResolvedValue({ status: 200, data: { bulkImportId: "b" } });
    usePostBulkImport.mockReturnValue({ submit: submitMock, isLoading: false });
  });

  // a pre-feature snapshot (no draftFormat) of one row, as localStorage holds it
  const snapshot = ({ rawColumns, columnsDef, raw, grid, uploaded }) =>
    JSON.stringify({
      submissionId: "abc-123",
      spreadsheetFileName: "old.csv",
      spreadsheetUploadProgress: 100,
      uploadedImages: uploaded,
      rawColumns: [YEAR, GENUS, LOC, ...rawColumns],
      columnsDef: [YEAR, GENUS, LOC, ...columnsDef],
      rawData: [{ [YEAR]: 2020, [GENUS]: "Megaptera", [LOC]: "L1", ...raw }],
      spreadsheetData: [
        {
          [YEAR]: "2020",
          [GENUS]: "Megaptera novaeangliae",
          [LOC]: "L1",
          ...grid,
        },
      ],
      lastSavedAt: 1620000000000,
    });

  const resume = (json) => {
    localStorage.setItem("BulkImportStore", json);
    const store = groupStore();
    store.fetchAndApplyUploaded = jest.fn();
    render(
      <ThemeContext.Provider value={theme}>
        <BulkImportContinueModal store={store} setRenderMode1={jest.fn()} />
      </ThemeContext.Provider>,
    );
    fireEvent.click(screen.getByText("CONTINUE"));
    act(() => store.revalidate());
    return store;
  };

  test("old edited ungrouped draft posts split components", async () => {
    const store = resume(
      snapshot({
        rawColumns: [EPITHET, A0, LAT, LON],
        columnsDef: [A0, LAT],
        // the user edited the species and the coordinates (was "44, -120")
        raw: {
          [GENUS]: "Megaptera novaeangliae",
          [EPITHET]: "",
          [A0]: "a.jpg",
          [LAT]: "45, -122",
          [LON]: -120,
        },
        grid: { [A0]: "a.jpg", [LAT]: "45, -122" },
        uploaded: ["a.jpg"],
      }),
    );
    expect(store.stateSnapshot.draftFormat).toBe(2);
    const { rows } = await startImport(store, submitMock);
    expect(rows[0][GENUS]).toBe("Megaptera");
    expect(rows[0][EPITHET]).toBe("novaeangliae");
    expect(rows[0][LAT]).toBe("45");
    expect(rows[0][LON]).toBe("-122");
  });

  test("old edited ungrouped draft: a cleared coordinate cell posts neither part", async () => {
    const store = resume(
      snapshot({
        rawColumns: [EPITHET, A0, LAT, LON],
        columnsDef: [A0, LAT],
        // the user cleared the coordinates (was "44, -120"): the old editor blanked the
        // raw latitude and kept the raw longitude
        raw: {
          [EPITHET]: "novaeangliae",
          [A0]: "a.jpg",
          [LAT]: "",
          [LON]: -120,
        },
        grid: { [A0]: "a.jpg", [LAT]: "" },
        uploaded: ["a.jpg"],
      }),
    );
    expect(store.spreadsheetData[0][LAT]).toBe("");
    expect(store.rawData[0][LON]).toBe("");
    const { rows } = await startImport(store, submitMock);
    expect(rows[0][LAT]).toBe("");
    expect(rows[0][LON]).toBe("");
  });

  // the draft the resumed store saves, resumed again (format 2)
  const resumeAgain = (store) => {
    store.saveState();
    cleanup();
    return resume(localStorage.getItem("BulkImportStore"));
  };

  [
    // the old editor wrote the text into the raw latitude
    ["a lone comma", ",", { [LAT]: ",", [LON]: -120 }],
    ["a lone latitude", "12", { [LAT]: "12", [LON]: 34 }],
  ].forEach(([name, text, raw]) => {
    test(`old edited ungrouped draft: ${name} in a coordinate cell stays shown, with its error`, () => {
      const draft = snapshot({
        rawColumns: [EPITHET, A0, LAT, LON],
        columnsDef: [A0, LAT],
        raw: { [EPITHET]: "novaeangliae", [A0]: "a.jpg", ...raw },
        grid: { [A0]: "a.jpg", [LAT]: text },
        uploaded: ["a.jpg"],
      });
      let store = resume(draft);
      [1, 2].forEach(() => {
        expect(store.spreadsheetData[0][LAT]).toBe(text);
        expect(store.validationErrors[0][LAT]).toBe(
          "BULKIMPORT_ERROR_INVALID_INVALIDLATLONG",
        );
        expect(isReadyToImport(store)).toBe(false);
        // the raw parts are not split or completed from the text
        expect(store.rawData[0][LAT]).toBe(raw[LAT]);
        expect(store.rawData[0][LON]).toBe(raw[LON]);
        store = resumeAgain(store);
      });
    });
  });

  test("old edited ungrouped draft: a cleared date stays cleared though its source prefix holds a year", () => {
    const SYEAR = "Sighting.year";
    localStorage.setItem(
      "BulkImportStore",
      JSON.stringify({
        submissionId: "abc-123",
        spreadsheetFileName: "old.csv",
        spreadsheetUploadProgress: 100,
        uploadedImages: ["a.jpg"],
        rawColumns: [SYEAR, GENUS, EPITHET, LOC, A0],
        columnsDef: [YEAR, GENUS, LOC, A0],
        // the user cleared the date: the old editor kept the raw Sighting.year
        rawData: [
          {
            [SYEAR]: 2020,
            [GENUS]: "Megaptera",
            [EPITHET]: "novaeangliae",
            [LOC]: "L1",
            [A0]: "a.jpg",
          },
        ],
        spreadsheetData: [
          {
            [YEAR]: "",
            [GENUS]: "Megaptera novaeangliae",
            [LOC]: "L1",
            [A0]: "a.jpg",
          },
        ],
        lastSavedAt: 1620000000000,
      }),
    );
    let store = resume(localStorage.getItem("BulkImportStore"));
    expect(store.dateDisplaySource).toBe("Sighting");
    [1, 2].forEach(() => {
      expect(store.spreadsheetData[0][YEAR]).toBe("");
      expect(store.rawData[0][SYEAR]).toBe("");
      // the date is required: the cleared cell asks for one
      expect(store.validationErrors[0][YEAR]).toBe(
        "BULKIMPORT_ERROR_INVALID_REQUIREDFIELD",
      );
      expect(isReadyToImport(store)).toBe(false);
      store = resumeAgain(store);
    });
  });

  test("old mixed-prefix draft: a blank coordinate cell over a hidden longitude asks for the spreadsheet again", () => {
    const SLAT = "Sighting.decimalLatitude";
    const store = resume(
      snapshot({
        rawColumns: [EPITHET, A0, SLAT, LON],
        columnsDef: [A0, SLAT],
        // the grid shows a blank coordinate, but the raw row still holds the longitude
        // the old editor never showed beside it
        raw: {
          [EPITHET]: "novaeangliae",
          [A0]: "a.jpg",
          [SLAT]: "",
          [LON]: -120,
        },
        grid: { [A0]: "a.jpg", [SLAT]: "" },
        uploaded: ["a.jpg"],
      }),
    );
    expect(store.spreadsheetData).toEqual([]);
    expect(store.rawData).toEqual([]);
    expect(store.activeStep).toBe(1);
    expect(store.uploadedImages).toEqual(["a.jpg"]);
  });

  test("old mixed-prefix draft with a blank coordinate and no hidden longitude resumes", () => {
    const SLAT = "Sighting.decimalLatitude";
    const store = resume(
      snapshot({
        rawColumns: [EPITHET, A0, SLAT, LON],
        columnsDef: [A0, SLAT],
        raw: {
          [EPITHET]: "novaeangliae",
          [A0]: "a.jpg",
          [SLAT]: "",
          [LON]: "",
        },
        grid: { [A0]: "a.jpg", [SLAT]: "" },
        uploaded: ["a.jpg"],
      }),
    );
    expect(store.spreadsheetData.length).toBe(1);
  });

  test("old unboxed draft: replaced photo posts only the new file", async () => {
    const store = resume(
      snapshot({
        rawColumns: [EPITHET, A0, A1],
        columnsDef: [A0],
        raw: { [EPITHET]: "novaeangliae", [A0]: "c.jpg", [A1]: "b.jpg" },
        grid: { [A0]: "c.jpg" },
        uploaded: ["a.jpg", "b.jpg", "c.jpg"],
      }),
    );
    const { rows } = await startImport(store, submitMock);
    expect(rows[0][A0]).toBe("c.jpg");
    expect(Object.values(rows[0])).not.toContain("b.jpg");
  });

  test("old unboxed draft: cleared photo cell posts no photo", () => {
    const store = resume(
      snapshot({
        rawColumns: [EPITHET, A0, A1],
        columnsDef: [A0],
        raw: { [EPITHET]: "novaeangliae", [A0]: "a.jpg", [A1]: "b.jpg" },
        grid: { [A0]: "" },
        uploaded: ["a.jpg", "b.jpg"],
      }),
    );
    const posted = store.submittableRows[0];
    expect(
      Object.keys(posted).filter(
        (col) => isPhotoSlotColumn(col) && String(posted[col]).trim() !== "",
      ),
    ).toEqual([]);
    // the grid shows the cleared cell, as the user left it
    expect(store.spreadsheetData[0][A0]).toBe("");
  });
});
