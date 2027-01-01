import React from "react";
import { act, fireEvent, waitFor } from "@testing-library/react";
import BulkImport from "../../../pages/BulkImport/BulkImport";
import usePostBulkImport from "../../../models/bulkImport/usePostBulkImport";
import useGetBulkImportTask from "../../../models/bulkImport/useGetBulkImportTask";
import { useSiteSettings } from "../../../SiteSettingsContext";
import { renderWithProviders } from "../../../utils/utils";
import { tableHeaderMapping } from "../../../pages/BulkImport/BulkImportConstants";
import { startImport, uploadCsv } from "../../../__fixtures__/bulkImportUpload";
import {
  groupSiteData,
  groupStore,
} from "../../../__fixtures__/bulkImportGroupSettings";

// the page builds its own store: hand it the one the test prepared (every other caller,
// e.g. the fixtures, gets a new real store)
const mockPageStore = { current: null };
jest.mock("../../../pages/BulkImport/BulkImportStore", () => {
  const actual = jest.requireActual(
    "../../../pages/BulkImport/BulkImportStore",
  );
  const Real = actual.default;
  return {
    __esModule: true,
    ...actual,
    default: jest.fn(() => mockPageStore.current ?? new Real()),
  };
});
jest.mock("@flowjs/flow.js", () =>
  jest.fn().mockImplementation(() => ({
    opts: { query: {} },
    assignBrowse: jest.fn(),
    on: jest.fn(),
    files: [],
  })),
);
jest.mock("../../../models/bulkImport/usePostBulkImport");
jest.mock("../../../models/bulkImport/useGetBulkImportTask");
jest.mock("../../../SiteSettingsContext", () => ({
  useSiteSettings: jest.fn(),
}));
jest.mock("antd/es/tree-select", () => {
  const TreeSelect = () => <div data-testid="tree-select" />;
  TreeSelect.displayName = "TreeSelect";
  return TreeSelect;
});
jest.mock("../../../pages/BulkImport/BulkImportImageUpload", () => ({
  BulkImportImageUpload: () => <div data-testid="image-upload" />,
}));
jest.mock("../../../pages/BulkImport/BulkImportUploadProgress", () => ({
  BulkImportUploadProgress: () => <div data-testid="upload-progress" />,
}));
jest.mock("../../../pages/BulkImport/BulkImportContinueModal", () => ({
  BulkImportContinueModal: () => <div data-testid="continue-modal" />,
}));

const LOCALITY = "Encounter.verbatimLocality";
const submitMock = jest.fn();

jest.setTimeout(30000);

beforeEach(() => {
  localStorage.clear();
  submitMock.mockReset();
  submitMock.mockResolvedValue({ status: 200, data: { bulkImportId: "b1" } });
  usePostBulkImport.mockReturnValue({ submit: submitMock, isLoading: false });
  useGetBulkImportTask.mockReturnValue({ task: null });
  useSiteSettings.mockReturnValue({ data: groupSiteData() });
});

test("an edit typed and blurred is saved by the page's autosave with its raw cell", async () => {
  const store = groupStore();
  await uploadCsv(
    `Encounter.year,Encounter.genus,Encounter.specificEpithet,Encounter.locationID,${LOCALITY}\n` +
      "2020,Megaptera,novaeangliae,L1,Old Bay\n",
    1,
    store,
    { unmount: true },
  );
  store.setSubmissionId("s1");
  store.setActiveStep(2);
  mockPageStore.current = store;
  const view = renderWithProviders(<BulkImport />);
  mockPageStore.current = null;

  const headers = Array.from(document.querySelectorAll("thead th")).map(
    (th) => th.textContent,
  );
  const index = headers.indexOf(tableHeaderMapping[LOCALITY] || LOCALITY);
  expect(index).toBeGreaterThan(-1);
  const cells = document.querySelectorAll("tbody tr")[0].querySelectorAll("td");
  const input = cells[index].querySelector("input");
  expect(input.value).toBe("Old Bay");

  fireEvent.focus(input);
  fireEvent.change(input, { target: { value: "New Bay" } });
  // a draft saved while typing holds no display value its raw cell lacks
  const whileTyping = JSON.parse(localStorage.getItem("BulkImportStore"));
  expect(whileTyping?.spreadsheetData?.[0]?.[LOCALITY] ?? "Old Bay").toBe(
    "Old Bay",
  );
  act(() => {
    fireEvent.blur(input);
  });
  await waitFor(() =>
    expect(
      JSON.parse(localStorage.getItem("BulkImportStore")).rawData[0][LOCALITY],
    ).toBe("New Bay"),
  );
  const saved = JSON.parse(localStorage.getItem("BulkImportStore"));
  view.unmount();

  const resumed = groupStore();
  resumed.hydrate(saved);
  resumed.revalidate();
  expect(resumed.spreadsheetData[0][LOCALITY]).toBe("New Bay");
  const { at } = await startImport(resumed, submitMock);
  expect(at(0, LOCALITY)).toBe("New Bay");
});

test("the page's autosave saves a sheet only once its parse is complete", async () => {
  const store = groupStore();
  store.setSubmissionId("s1");
  store._uploadedImages = ["a.jpg"];
  store.setActiveStep(1);
  const saved = [];
  const setItem = jest.spyOn(Storage.prototype, "setItem");
  setItem.mockImplementation(function (key, value) {
    if (key === "BulkImportStore") saved.push(JSON.parse(value));
  });
  mockPageStore.current = store;
  const view = renderWithProviders(<BulkImport />);
  mockPageStore.current = null;
  try {
    // twelve rows: the parser reads them in three chunks
    const rows = Array.from(
      { length: 12 },
      (_, i) => `2020,Megaptera,novaeangliae,L1,Bay ${i},a.jpg\n`,
    ).join("");
    await waitFor(() =>
      expect(
        document.querySelector("[data-testid='spreadsheet-input']"),
      ).not.toBeNull(),
    );
    fireEvent.change(
      document.querySelector("[data-testid='spreadsheet-input']"),
      {
        target: {
          files: [
            new File(
              [
                `Encounter.year,Encounter.genus,Encounter.specificEpithet,Encounter.locationID,${LOCALITY},Encounter.mediaAsset0\n` +
                  rows,
              ],
              "sheet.csv",
              { type: "text/csv" },
            ),
          ],
        },
      },
    );
    await waitFor(
      () =>
        expect(saved.some((snapshot) => snapshot.rawData.length === 12)).toBe(
          true,
        ),
      { timeout: 10000 },
    );
    saved.forEach((snapshot) =>
      expect([
        snapshot.spreadsheetUploadProgress,
        snapshot.rawData.length,
      ]).toEqual(snapshot.rawData.length === 0 ? [0, 0] : [100, 12]),
    );
  } finally {
    setItem.mockRestore();
    view.unmount();
  }
});
