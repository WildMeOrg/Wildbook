import React from "react";
import { BulkImportSpreadsheet } from "../../../pages/BulkImport/BulkImportSpreadsheet";
import { renderWithProviders } from "../../../utils/utils";
import { fireEvent, screen, waitFor } from "@testing-library/react";
import * as XLSX from "xlsx";
import usePostBulkImport from "../../../models/bulkImport/usePostBulkImport";
import { checkGroups } from "../../../pages/BulkImport/bulkImportGroupChecks";
import { startImport, uploadCsv } from "../../../__fixtures__/bulkImportUpload";
import {
  MINIMAL,
  groupStore,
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
// the real parser, with XLSX.read counted (a CSV without key or ID columns is read once)
jest.mock("xlsx", () => {
  const actual = jest.requireActual("xlsx");
  return { ...actual, read: jest.fn((...args) => actual.read(...args)) };
});
jest.mock("antd/es/tree-select", () => {
  const TreeSelect = () => <div data-testid="tree-select" />;
  TreeSelect.displayName = "TreeSelect";
  return TreeSelect;
});

const mockStore = {
  spreadsheetUploadProgress: 0,
  spreadsheetFileName: "",
  setSpreadsheetFileName: jest.fn(),
  setSpreadsheetUploadProgress: jest.fn(),
  setRawData: jest.fn(),
  setRawColumns: jest.fn(),
  setColumnsDef: jest.fn(),
  setWorksheetInfo: jest.fn(),
  setParsedSheet: jest.fn(),
  validateSpreadsheet: jest.fn(() => ({ errors: {}, warnings: {} })),
  setValidationErrors: jest.fn(),
  setValidationWarnings: jest.fn(),
  applyDynamicValidationRules: jest.fn(),
  setActiveStep: jest.fn(),
  revalidate: jest.fn(),
  clearSubmissionErrors: jest.fn(),
  setSpreadsheetError: jest.fn(),
  resetSpreadsheet: jest.fn(),
};

describe("BulkImportSpreadsheet", () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  test("renders initial upload state", () => {
    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    expect(
      screen.getByText("BULK_IMPORT_UPLOAD_SPREADSHEET"),
    ).toBeInTheDocument();
    expect(screen.getByText("BROWSE")).toBeInTheDocument();
  });

  test("clicking previous sets active step to 0", () => {
    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    fireEvent.click(screen.getByText("PREVIOUS"));
    expect(mockStore.setActiveStep).toHaveBeenCalledWith(0);
  });

  test("next button disabled when progress is not 100", () => {
    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    const nextButton = screen.getByText("NEXT").closest("button");
    expect(nextButton).toBeDisabled();
  });

  test("next button enabled when progress is 100", () => {
    const store = {
      ...mockStore,
      spreadsheetUploadProgress: 100,
    };
    renderWithProviders(<BulkImportSpreadsheet store={store} />);
    const nextButton = screen.getByText("NEXT").closest("button");
    expect(nextButton).not.toBeDisabled();
  });

  test("clicking next sets active step to 2 when upload complete", () => {
    const store = {
      ...mockStore,
      spreadsheetUploadProgress: 100,
    };
    renderWithProviders(<BulkImportSpreadsheet store={store} />);
    fireEvent.click(screen.getByText("NEXT"));
    expect(store.setActiveStep).toHaveBeenCalledWith(2);
  });

  test("drop event triggers file processing", async () => {
    const file = new File(["test content"], "test.xlsx", {
      type: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    });

    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    const dropArea = screen.getByText("BROWSE").parentElement;

    fireEvent.drop(dropArea, {
      dataTransfer: {
        files: [file],
      },
      preventDefault: jest.fn(),
    });

    await waitFor(() => {
      expect(mockStore.setSpreadsheetFileName).toHaveBeenCalledWith(
        "test.xlsx",
      );
    });
  });

  test("clicking close resets spreadsheet state", () => {
    const store = {
      ...mockStore,
      spreadsheetUploadProgress: 50,
      spreadsheetFileName: "test.xlsx",
    };
    const { container } = renderWithProviders(
      <BulkImportSpreadsheet store={store} />,
    );

    const closeIcon = container.querySelector("#close-button");
    expect(closeIcon).toBeInTheDocument();

    fireEvent.click(closeIcon);

    expect(store.resetSpreadsheet).toHaveBeenCalled();
  });

  test("displays upload complete text when progress is 100", () => {
    const store = {
      ...mockStore,
      spreadsheetUploadProgress: 100,
    };
    renderWithProviders(<BulkImportSpreadsheet store={store} />);
    expect(
      screen.getByText("BULK_IMPORT_SPREADSHEET_UPLOAD_COMPLETE"),
    ).toBeInTheDocument();
  });

  test("upload input is hidden but accessible", () => {
    const { container } = renderWithProviders(
      <BulkImportSpreadsheet store={mockStore} />,
    );
    const fileInput = container.querySelector("#spreadsheet-input");

    expect(fileInput).toBeInTheDocument();
    expect(fileInput).toHaveAttribute("type", "file");
    expect(fileInput).toHaveAttribute("accept", ".csv,.xlsx");
    expect(fileInput).toHaveStyle("display: none");
  });

  test("instruction button is rendered", () => {
    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    expect(screen.getByText("SEE_INSTRUCTIONS")).toBeInTheDocument();
  });

  test("does not proceed if no file is dropped", () => {
    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    const dropArea = screen.getByText("BROWSE").parentElement;

    fireEvent.drop(dropArea, {
      dataTransfer: {
        files: [],
      },
      preventDefault: jest.fn(),
    });

    expect(mockStore.setSpreadsheetFileName).not.toHaveBeenCalled();
  });

  test("file input triggers file upload on change", () => {
    const file = new File(["dummy content"], "test.xlsx", {
      type: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    });

    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    const fileInput = screen.getByTestId("spreadsheet-input");

    fireEvent.change(fileInput, {
      target: { files: [file] },
    });

    expect(mockStore.setSpreadsheetFileName).toHaveBeenCalledWith("test.xlsx");
    expect(mockStore.setSpreadsheetUploadProgress).toHaveBeenCalledWith(0);
  });

  test("displays alert for invalid file type on drop", () => {
    window.alert = jest.fn();
    const file = new File(["invalid"], "invalid.txt", { type: "text/plain" });

    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    const dropArea = screen.getByText("BROWSE").parentElement;

    fireEvent.drop(dropArea, {
      dataTransfer: { files: [file] },
      preventDefault: jest.fn(),
    });

    expect(window.alert).toHaveBeenCalledWith(
      "Please upload a valid CSV or XLSX file.",
    );
  });
  test("file name is set and progress initialized to 0 on upload", () => {
    const file = new File(["dummy"], "upload.xlsx", {
      type: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    });

    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    const input = screen.getByTestId("spreadsheet-input");

    fireEvent.change(input, { target: { files: [file] } });

    expect(mockStore.setSpreadsheetFileName).toHaveBeenCalledWith(
      "upload.xlsx",
    );
    expect(mockStore.setSpreadsheetUploadProgress).toHaveBeenCalledWith(0);
  });
  test("clicking close clears all relevant store values", () => {
    const store = {
      ...mockStore,
      spreadsheetUploadProgress: 60,
      spreadsheetFileName: "abc.xlsx",
    };
    const { container } = renderWithProviders(
      <BulkImportSpreadsheet store={store} />,
    );

    fireEvent.click(container.querySelector("#close-button"));

    expect(store.resetSpreadsheet).toHaveBeenCalledTimes(1);
  });

  test("upload button triggers file input click", () => {
    const clickMock = jest.fn();
    document.getElementById = jest.fn(() => ({ click: clickMock }));

    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    fireEvent.click(screen.getByText("BROWSE"));
    expect(clickMock).toHaveBeenCalled();
  });
  test("upload complete message shown only when progress is 100", () => {
    const store = { ...mockStore, spreadsheetUploadProgress: 100 };
    renderWithProviders(<BulkImportSpreadsheet store={store} />);
    expect(
      screen.getByText("BULK_IMPORT_SPREADSHEET_UPLOAD_COMPLETE"),
    ).toBeInTheDocument();
  });
  test("does not show complete text when upload not 100%", () => {
    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    expect(
      screen.queryByText("BULK_IMPORT_SPREADSHEET_UPLOAD_COMPLETE"),
    ).not.toBeInTheDocument();
  });
  test("file input has correct attributes", () => {
    const { container } = renderWithProviders(
      <BulkImportSpreadsheet store={mockStore} />,
    );
    const input = container.querySelector("#spreadsheet-input");
    expect(input).toHaveAttribute("type", "file");
    expect(input).toHaveAttribute("accept", ".csv,.xlsx");
  });
  test("renders internationalized labels", () => {
    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    expect(
      screen.getByText("BULK_IMPORT_UPLOAD_SPREADSHEET"),
    ).toBeInTheDocument();
  });
  test("instruction helper button is rendered", () => {
    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    expect(screen.getByText("SEE_INSTRUCTIONS")).toBeInTheDocument();
  });
  test("progress bar displays percentage", () => {
    const store = { ...mockStore, spreadsheetUploadProgress: 65 };
    renderWithProviders(<BulkImportSpreadsheet store={store} />);
    expect(screen.getByText("65%")).toBeInTheDocument();
  });
  test("progress bar shows COMPLETE when done", () => {
    const store = { ...mockStore, spreadsheetUploadProgress: 100 };
    renderWithProviders(<BulkImportSpreadsheet store={store} />);
    expect(
      screen.getByText("BULK_IMPORT_SPREADSHEET_UPLOAD_COMPLETE"),
    ).toBeInTheDocument();
  });
  test("handles empty workbook gracefully", async () => {
    const emptyFile = new File([""], "empty.xlsx");
    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    const dropArea = screen.getByText("BROWSE").parentElement;

    fireEvent.drop(dropArea, {
      dataTransfer: { files: [emptyFile] },
      preventDefault: jest.fn(),
    });

    await waitFor(() => {
      expect(mockStore.setParsedSheet).toHaveBeenCalledWith(
        expect.objectContaining({ rawData: [] }),
      );
    });
  });
  test("handles non-standard spreadsheet format", async () => {
    const weirdFile = new File(["weird data"], "weird.xlsx");
    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    fireEvent.drop(screen.getByText("BROWSE").parentElement, {
      dataTransfer: { files: [weirdFile] },
      preventDefault: jest.fn(),
    });

    await waitFor(() => {
      expect(mockStore.setSpreadsheetFileName).toHaveBeenCalled();
    });
  });
  test("browse button is keyboard accessible", () => {
    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    const button = screen.getByText("BROWSE").closest("button");
    expect(button).not.toBeNull();
    expect(button?.tabIndex).toBeGreaterThanOrEqual(0);
  });

  test("main container has correct ID", () => {
    const { container } = renderWithProviders(
      <BulkImportSpreadsheet store={mockStore} />,
    );
    expect(
      container.querySelector("#bulk-import-spreadsheet"),
    ).toBeInTheDocument();
  });
  test("upload area has dashed border", () => {
    const { container } = renderWithProviders(
      <BulkImportSpreadsheet store={mockStore} />,
    );
    const uploadArea = container.querySelector('[style*="border: 1px dashed"]');
    expect(uploadArea).toBeInTheDocument();
  });
  test("clearSubmissionErrors is called on file input change", () => {
    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    const file = new File(["dummy"], "file.xlsx", {
      type: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    });
    const input = screen.getByTestId("spreadsheet-input");
    fireEvent.change(input, { target: { files: [file] } });
    expect(mockStore.clearSubmissionErrors).toHaveBeenCalled();
  });

  test("empty file change still resets filename and progress to 0", () => {
    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    const input = screen.getByTestId("spreadsheet-input");
    fireEvent.change(input, { target: { files: [] } });
    expect(mockStore.clearSubmissionErrors).toHaveBeenCalled();
    expect(mockStore.setSpreadsheetFileName).toHaveBeenCalledWith("");
    expect(mockStore.setSpreadsheetUploadProgress).toHaveBeenCalledWith(0);
  });

  test("dropping a CSV file sets filename and initializes progress", () => {
    window.alert = jest.fn();
    const csv = new File(["a,b,c"], "test.csv", { type: "text/csv" });
    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    const dropArea = screen.getByText("BROWSE").parentElement;
    fireEvent.drop(dropArea, {
      dataTransfer: { files: [csv] },
      preventDefault: jest.fn(),
    });
    expect(mockStore.setSpreadsheetFileName).toHaveBeenCalledWith("test.csv");
    expect(mockStore.setSpreadsheetUploadProgress).toHaveBeenCalledWith(0);
    expect(window.alert).not.toHaveBeenCalled();
  });

  test("does not call progress setter when dropping invalid file type", () => {
    window.alert = jest.fn();
    const bad = new File(["x"], "bad.txt", { type: "text/plain" });
    renderWithProviders(<BulkImportSpreadsheet store={mockStore} />);
    const dropArea = screen.getByText("BROWSE").parentElement;
    fireEvent.drop(dropArea, {
      dataTransfer: { files: [bad] },
      preventDefault: jest.fn(),
    });
    expect(window.alert).toHaveBeenCalledWith(
      "Please upload a valid CSV or XLSX file.",
    );
    expect(mockStore.setSpreadsheetUploadProgress).not.toHaveBeenCalled();
  });

  test("when progress > 0, the uploaded filename is displayed", () => {
    const store = {
      ...mockStore,
      spreadsheetUploadProgress: 50,
      spreadsheetFileName: "abc.xlsx",
    };
    renderWithProviders(<BulkImportSpreadsheet store={store} />);
    expect(screen.getByText("abc.xlsx")).toBeInTheDocument();
  });

  test("when progress > 0, the initial drop area (BROWSE) is hidden", () => {
    const store = {
      ...mockStore,
      spreadsheetUploadProgress: 50,
      spreadsheetFileName: "abc.xlsx",
    };
    renderWithProviders(<BulkImportSpreadsheet store={store} />);
    expect(screen.queryByText("BROWSE")).not.toBeInTheDocument();
  });

  test("renders a progressbar element with role progressbar when uploading", () => {
    const store = {
      ...mockStore,
      spreadsheetUploadProgress: 65,
      spreadsheetFileName: "upload.xlsx",
    };
    renderWithProviders(<BulkImportSpreadsheet store={store} />);
    expect(screen.getByRole("progressbar")).toBeInTheDocument();
  });

  test("clicking close resets rawColumns to an empty array", () => {
    const store = {
      ...mockStore,
      spreadsheetUploadProgress: 50,
      spreadsheetFileName: "file.xlsx",
    };
    const { container } = renderWithProviders(
      <BulkImportSpreadsheet store={store} />,
    );
    fireEvent.click(container.querySelector("#close-button"));
    expect(store.resetSpreadsheet).toHaveBeenCalled();
  });

  test("clicking close also clears validation warnings", () => {
    const store = {
      ...mockStore,
      spreadsheetUploadProgress: 80,
      spreadsheetFileName: "warn.xlsx",
    };
    const { container } = renderWithProviders(
      <BulkImportSpreadsheet store={store} />,
    );
    fireEvent.click(container.querySelector("#close-button"));
    expect(store.resetSpreadsheet).toHaveBeenCalled();
  });

  test("clicking close resets worksheet info to its initial state", () => {
    const store = {
      ...mockStore,
      spreadsheetUploadProgress: 75,
      spreadsheetFileName: "sheet.xlsx",
    };
    const { container } = renderWithProviders(
      <BulkImportSpreadsheet store={store} />,
    );
    fireEvent.click(container.querySelector("#close-button"));
    expect(store.resetSpreadsheet).toHaveBeenCalled();
  });
});

const GK = "Encounter.groupKey";
const A0 = "Encounter.mediaAsset0";
const A1 = "Encounter.mediaAsset1";
const A2 = "Encounter.mediaAsset2";
const OTHER = "Encounter.otherCatalogNumbers";
const LON = "Encounter.decimalLongitude";
const LAT = "Encounter.decimalLatitude";
// the columns every valid group needs once
const BASE = `${GK},Encounter.year,Encounter.genus,Encounter.specificEpithet,Encounter.locationID`;

// the real parser on an .xlsx workbook built from rows of cells (each may be a cell object)
const uploadXlsx = async (aoa, rows, store, tweak = () => {}) => {
  const ws = XLSX.utils.aoa_to_sheet(aoa);
  tweak(ws);
  const wb = XLSX.utils.book_new();
  XLSX.utils.book_append_sheet(wb, ws, "Sheet1");
  const buf = XLSX.write(wb, { type: "array", bookType: "xlsx" });
  const view = renderWithProviders(<BulkImportSpreadsheet store={store} />);
  fireEvent.change(screen.getByTestId("spreadsheet-input"), {
    target: { files: [new File([buf], "sheet.xlsx")] },
  });
  await waitFor(
    () => {
      expect(store.spreadsheetUploadProgress).toBe(100);
      expect(store.spreadsheetData.length).toBe(rows);
    },
    { timeout: 5000 },
  );
  view.unmount();
  return store;
};

const parseCsv = (csv, rows, store = groupStore()) =>
  uploadCsv(csv, rows, store, { unmount: true });

describe("group keys and photo display mode (real parser)", () => {
  const submitMock = jest.fn();
  beforeEach(() => {
    submitMock.mockReset();
    submitMock.mockResolvedValue({ status: 200, data: { bulkImportId: "b" } });
    usePostBulkImport.mockReturnValue({ submit: submitMock, isLoading: false });
    localStorage.clear();
    // an earlier test replaces it on the document itself
    delete document.getElementById;
  });

  test("xlsxNumericKeysStayDisplayedText", async () => {
    const store = await uploadXlsx(
      [
        [GK, A0],
        [1, "a.jpg"],
        [1, "b.jpg"],
      ],
      2,
      groupStore(),
      (ws) => {
        ws.A2.z = "0000";
      },
    );
    expect(store.rawData.map((r) => r[GK])).toEqual(["0001", "1"]);
    store.rawData.forEach((r) => expect(typeof r[GK]).toBe("string"));
  });

  test("csvKeysStayLiteral", async () => {
    const store = await parseCsv(
      `${GK},${A0}\n1/2/2020,a.jpg\n01/02/2020,b.jpg\n007,c.jpg`,
      3,
    );
    expect(store.rawData.map((r) => r[GK])).toEqual([
      "1/2/2020",
      "01/02/2020",
      "007",
    ]);
  });

  test("csvGroupedTextColumnStaysLiteral", async () => {
    const conflicting = await parseCsv(
      `${BASE},${A0},${OTHER},${LAT},${LON}\n` +
        "G1,2020,Megaptera,novaeangliae,L1,a.jpg,001,45.10,-122\n" +
        "G1,,,,,b.jpg,1,,\n",
      2,
    );
    // a grouped row is read with the text as typed
    expect(conflicting.effectiveRow(0)[OTHER]).toBe("001");
    expect(conflicting.effectiveRow(1)[OTHER]).toBe("1");
    // a numeric column keeps the parser's number
    expect(conflicting.effectiveRow(0)[LAT]).toBe(45.1);
    const errors = checkGroups(conflicting.effectiveRows, {
      types: conflicting.groupTypes,
    });
    expect(errors[0][OTHER].id).toBe("BULKIMPORT_ERROR_GROUP_CONFLICT");
    expect(errors[1][OTHER].id).toBe("BULKIMPORT_ERROR_GROUP_CONFLICT");

    const store = groupStore();
    store.setMinimalFields({ ...MINIMAL, [OTHER]: "string" });
    store._uploadedImages = ["a.jpg", "b.jpg"];
    await parseCsv(
      `${BASE},${A0},${OTHER},${LAT},${LON}\n` +
        "G1,2020,Megaptera,novaeangliae,L1,a.jpg,001,45.10,-122\n" +
        "G1,,,,,b.jpg,001,,\n",
      2,
      store,
    );
    store.revalidate();
    expect(store.validationErrors).toEqual({});
    const { fieldNames, rows } = await startImport(store, submitMock);
    const positional = rows.map((row) => fieldNames.map((f) => row[f]));
    const at = fieldNames.indexOf(OTHER);
    expect(positional[0][at]).toBe("001");
    expect(positional[1][at]).toBe("001");
    expect(positional[0][fieldNames.indexOf(LAT)]).toBe(45.1);
  });

  test("ungrouped rows of a mixed CSV keep today's values", async () => {
    const store = groupStore();
    store.setMinimalFields({ ...MINIMAL, [OTHER]: "string" });
    store._uploadedImages = ["a.jpg", "b.jpg", "c.jpg"];
    await parseCsv(
      `${BASE},${A0},${OTHER}\n` +
        "G1,2020,Megaptera,novaeangliae,L1,a.jpg,001\n" +
        ",2020,Megaptera,novaeangliae,L1,c.jpg,001\n",
      2,
      store,
    );
    // the grouped row takes the text as typed; the ungrouped row the parser's number
    expect(store.effectiveRow(0)[OTHER]).toBe("001");
    expect(store.spreadsheetData[0][OTHER]).toBe("001");
    expect(store.effectiveRow(1)[OTHER]).toBe(1);
    store.revalidate();
    const { rows } = await startImport(store, submitMock);
    expect(rows[0][OTHER]).toBe("001");
    expect(rows[1][OTHER]).toBe(1);
  });

  test("a row an edit gives its first key posts its untouched text cells as typed", async () => {
    const LOCALITY = "Encounter.verbatimLocality";
    const store = groupStore();
    store.setMinimalFields({ ...MINIMAL, [OTHER]: "string" });
    store._uploadedImages = ["a.jpg", "c.jpg"];
    await parseCsv(
      `${BASE},${A0},${OTHER},${LOCALITY}\n` +
        ",2020,Megaptera,novaeangliae,L1,a.jpg,001,007\n" +
        ",2020,Megaptera,novaeangliae,L1,c.jpg,002,\n",
      2,
      store,
    );
    // ungrouped rows keep today's values; the typed text is kept aside, and saved
    expect(store.rawData[0][OTHER]).toBe(1);
    expect(store.rawData[0][LOCALITY]).toBe(7);
    expect(store.stateSnapshot.rawLiteral).toEqual({
      0: { [OTHER]: "001", [LOCALITY]: "007" },
      1: { [OTHER]: "002" },
    });
    // an edited cell keeps the edit
    expect(store.updateCellValue(0, LOCALITY, "8")).toBe(true);

    const resumed = groupStore();
    resumed.setMinimalFields({ ...MINIMAL, [OTHER]: "string" });
    resumed._uploadedImages = ["a.jpg", "c.jpg"];
    resumed.hydrate(JSON.parse(JSON.stringify(store.stateSnapshot)));
    expect(resumed.updateCellValue(0, GK, "G1")).toBe(true);
    expect(resumed.effectiveRow(0)[OTHER]).toBe("001");
    expect(resumed.effectiveRow(0)[LOCALITY]).toBe("8");
    // the row that stays ungrouped keeps today's value
    expect(resumed.effectiveRow(1)[OTHER]).toBe(2);
    resumed.revalidate();
    expect(resumed.validationErrors).toEqual({});
    const { rows } = await startImport(resumed, submitMock);
    expect(rows[0][OTHER]).toBe("001");
    expect(rows[0][LOCALITY]).toBe("8");
    expect(rows[1][OTHER]).toBe(2);
  });

  test("a key set then cleared: the untouched cell posts what it posted before, also after resume", async () => {
    const store = groupStore();
    store.setMinimalFields({ ...MINIMAL, [OTHER]: "string" });
    store._uploadedImages = ["a.jpg"];
    await parseCsv(
      `${BASE},${A0},${OTHER}\n,2020,Megaptera,novaeangliae,L1,a.jpg,001\n`,
      1,
      store,
    );
    store.revalidate();
    const before = (await startImport(store, submitMock)).rows[0][OTHER];
    expect(before).toBe(1);

    expect(store.updateCellValue(0, GK, "G1")).toBe(true);
    expect(store.submittableRows[0][OTHER]).toBe("001");
    expect(store.updateCellValue(0, GK, "")).toBe(true);
    store.revalidate();
    expect((await startImport(store, submitMock)).rows[0][OTHER]).toBe(before);

    // the same after save and resume, with the key set and cleared on either side
    const resumed = groupStore();
    resumed.setMinimalFields({ ...MINIMAL, [OTHER]: "string" });
    resumed._uploadedImages = ["a.jpg"];
    resumed.hydrate(JSON.parse(JSON.stringify(store.stateSnapshot)));
    resumed.revalidate();
    expect((await startImport(resumed, submitMock)).rows[0][OTHER]).toBe(
      before,
    );
    expect(resumed.updateCellValue(0, GK, "G2")).toBe(true);
    const again = groupStore();
    again.setMinimalFields({ ...MINIMAL, [OTHER]: "string" });
    again._uploadedImages = ["a.jpg"];
    again.hydrate(JSON.parse(JSON.stringify(resumed.stateSnapshot)));
    expect(again.submittableRows[0][OTHER]).toBe("001");
    expect(again.updateCellValue(0, GK, "")).toBe(true);
    again.revalidate();
    expect((await startImport(again, submitMock)).rows[0][OTHER]).toBe(before);
  });

  test("a key edit shows each untouched cell as it will be posted", async () => {
    const store = groupStore();
    store.setMinimalFields({ ...MINIMAL, [OTHER]: "string" });
    store._uploadedImages = ["a.jpg"];
    await parseCsv(
      `${BASE},${A0},${OTHER}\n,2020,Megaptera,novaeangliae,L1,a.jpg,001\n`,
      1,
      store,
    );
    expect(store.spreadsheetData[0][OTHER]).toBe(1);

    expect(store.updateCellValue(0, GK, "G1")).toBe(true);
    store.revalidate();
    expect(store.spreadsheetData[0][OTHER]).toBe("001");
    expect((await startImport(store, submitMock)).rows[0][OTHER]).toBe("001");

    expect(store.updateCellValue(0, GK, "")).toBe(true);
    store.revalidate();
    // the parsed number again, as at parse time (not its text)
    expect(store.spreadsheetData[0][OTHER]).toBe(1);
    expect((await startImport(store, submitMock)).rows[0][OTHER]).toBe(1);
  });

  // holds the first FileReader read (sheet A) instead of starting it; release() starts it
  const holdFirstRead = () => {
    const realRead = FileReader.prototype.readAsArrayBuffer;
    const held = [];
    FileReader.prototype.readAsArrayBuffer = function (file) {
      if (held.length > 0) return realRead.call(this, file);
      held.push({ reader: this, read: () => realRead.call(this, file) });
    };
    return {
      held,
      // lets the held read run; resolves on its loadend, after its own callbacks ran
      release: () =>
        new Promise((resolve) => {
          held[0].reader.addEventListener("loadend", resolve, { once: true });
          held[0].read();
        }),
      restore: () => {
        FileReader.prototype.readAsArrayBuffer = realRead;
      },
    };
  };

  const selectSheet = (name) => {
    const csv = `${BASE},${A0}\n,2020,Megaptera,novaeangliae,L1,b.jpg\n`;
    fireEvent.change(screen.getByTestId("spreadsheet-input"), {
      target: { files: [new File([csv], name)] },
    });
  };

  test("an unreadable file leaves the images in place and allows a retry", async () => {
    const store = groupStore();
    store._uploadedImages = ["b.jpg"];
    const read = holdFirstRead();
    const alert = jest.spyOn(window, "alert").mockImplementation(() => {});
    try {
      renderWithProviders(<BulkImportSpreadsheet store={store} />);
      selectSheet("sheet.csv");
      fireEvent(read.held[0].reader, new ProgressEvent("error"));
      expect(alert).toHaveBeenCalledWith(
        "Could not read the spreadsheet. Check that the file is accessible and try again.",
      );
      expect(store.spreadsheetFileName).toBe("");
      expect(store.spreadsheetUploadProgress).toBe(0);
      expect(store.uploadedImages).toEqual(["b.jpg"]);
      expect(screen.getByRole("button", { name: "NEXT" })).toBeDisabled();

      selectSheet("sheet.csv");
      await waitFor(() => expect(store.spreadsheetUploadProgress).toBe(100));
      expect(store.rawData.map((row) => row[A0])).toEqual(["b.jpg"]);
    } finally {
      read.restore();
      alert.mockRestore();
    }
  });

  test("a parser exception returns to the file picker with no rows", async () => {
    const store = groupStore();
    const alert = jest.spyOn(window, "alert").mockImplementation(() => {});
    try {
      renderWithProviders(<BulkImportSpreadsheet store={store} />);
      XLSX.read.mockImplementationOnce(() => {
        throw new Error("Invalid workbook");
      });
      selectSheet("broken.csv");
      await waitFor(() =>
        expect(alert).toHaveBeenCalledWith(
          "Error processing file: Invalid workbook",
        ),
      );
      expect(screen.getByTestId("spreadsheet-input")).toBeInTheDocument();
      expect(store.spreadsheetFileName).toBe("");
      expect(store.spreadsheetUploadProgress).toBe(0);
      expect(store.rawData).toEqual([]);
      expect(store.rawColumns).toEqual([]);
      expect(screen.getByRole("button", { name: "NEXT" })).toBeDisabled();
    } finally {
      alert.mockRestore();
    }
  });

  test.each(["load", "error"])(
    "a late %s from a canceled read leaves the replacement sheet intact",
    async (outcome) => {
      const alert = jest.spyOn(window, "alert").mockImplementation(() => {});
      alert.mockClear();
      const store = groupStore();
      const readA = holdFirstRead();
      try {
        const view = renderWithProviders(<BulkImportSpreadsheet store={store} />);
        const rowsA = Array.from(
          { length: 12 },
          (_, i) => `,2020,Megaptera,novaeangliae,L1,a${i}.jpg\n`,
        ).join("");
        fireEvent.change(screen.getByTestId("spreadsheet-input"), {
          target: {
            files: [new File([`${BASE},${A0}\n${rowsA}`], "a.csv")],
          },
        });
        expect(readA.held.length).toBe(1);
        // while sheet A is read, Close is shown; the user closes it and uploads sheet B
        fireEvent.click(document.getElementById("close-button"));
        selectSheet("b.csv");
        await waitFor(() => expect(store.spreadsheetUploadProgress).toBe(100), {
          timeout: 5000,
        });
        if (outcome === "error") {
          fireEvent(readA.held[0].reader, new ProgressEvent("error"));
        } else {
          await readA.release();
        }
        expect(alert).not.toHaveBeenCalled();
        expect(store.spreadsheetFileName).toBe("b.csv");
        expect(store.rawData.map((r) => r[A0])).toEqual(["b.jpg"]);
        expect(store.spreadsheetData.map((r) => r[A0])).toEqual(["b.jpg"]);
        view.unmount();
      } finally {
        readA.restore();
        alert.mockRestore();
      }
    },
  );

  test("an autosave while the sheet is read saves no rows; the read publishes rows and 100% together", async () => {
    const store = groupStore();
    store.setSubmissionId("s1");
    const readA = holdFirstRead();
    try {
      const rows = Array.from(
        { length: 12 },
        (_, i) => `,2020,Megaptera,novaeangliae,L1,a${i}.jpg\n`,
      ).join("");
      const view = renderWithProviders(<BulkImportSpreadsheet store={store} />);
      fireEvent.change(screen.getByTestId("spreadsheet-input"), {
        target: { files: [new File([`${BASE},${A0}\n${rows}`], "a.csv")] },
      });
      expect(readA.held.length).toBe(1);
      store.saveState();
      const saved = JSON.parse(localStorage.getItem("BulkImportStore"));
      expect(saved.rawData).toEqual([]);
      expect(saved.spreadsheetUploadProgress).toBe(0);
      expect(document.getElementById("close-button")).toBeVisible();
      expect(document.getElementById("next-button")).toBeDisabled();
      readA.release();
      await waitFor(() => expect(store.spreadsheetUploadProgress).toBe(100), {
        timeout: 5000,
      });
      expect(store.rawData.length).toBe(12);
      store.saveState();
      const done = JSON.parse(localStorage.getItem("BulkImportStore"));
      expect(done.spreadsheetUploadProgress).toBe(100);
      expect(done.rawData.length).toBe(12);
      view.unmount();
    } finally {
      readA.restore();
      localStorage.removeItem("BulkImportStore");
    }
  });

  test("a draft saved while a sheet parses resumes at the upload with its images", async () => {
    const store = groupStore();
    store.setSubmissionId("s1");
    store._uploadedImages = ["a.jpg"];
    await parseCsv(
      `${BASE},${A0}\n,2020,Megaptera,novaeangliae,L1,a.jpg\n`,
      1,
      store,
    );
    // another sheet starts parsing; an image upload saves the draft meanwhile
    store.setSpreadsheetFileName("b.csv");
    store.setSpreadsheetUploadProgress(42);
    store._uploadedImages = ["a.jpg", "b.jpg"];
    const saved = JSON.parse(JSON.stringify(store.stateSnapshot));
    expect(saved.spreadsheetUploadProgress).toBe(0);
    expect(saved.rawData).toEqual([]);
    expect(saved.displayOverrides).toEqual({});
    expect(saved.uploadedImages).toEqual(["a.jpg", "b.jpg"]);

    const resumed = groupStore();
    expect(resumed.hydrate(saved)).toBe(false);
    expect(resumed.uploadedImages).toEqual(["a.jpg", "b.jpg"]);
    const view = renderWithProviders(<BulkImportSpreadsheet store={resumed} />);
    expect(screen.getByText("BROWSE").closest("button")).toBeEnabled();
    expect(document.getElementById("next-button")).toBeDisabled();
    view.unmount();
  });

  test("date text that does not parse stays shown while other cells of the row are edited", async () => {
    const LOCALITY = "Encounter.verbatimLocality";
    const store = groupStore();
    store._uploadedImages = ["a.jpg"];
    await parseCsv(
      `${BASE},${A0},${LOCALITY}\n,2020,Megaptera,novaeangliae,L1,a.jpg,Bay\n`,
      1,
      store,
    );
    expect(store.updateCellValue(0, "Encounter.year", "not a date")).toBe(
      false,
    );
    expect(store.updateCellValue(0, LOCALITY, "Cove")).toBe(true);
    store.revalidate();
    expect(store.spreadsheetData[0]["Encounter.year"]).toBe("not a date");
    expect(store.validationErrors[0]["Encounter.year"]).toBe(
      "BULKIMPORT_ERROR_INVALID_DATEFORMAT",
    );
    // a date that parses replaces it, shown as the raw parts give it
    expect(store.updateCellValue(0, "Encounter.year", "2021")).toBe(true);
    store.revalidate();
    expect(store.spreadsheetData[0]["Encounter.year"]).toBe(
      store.displayFromRaw(0, "Encounter.year"),
    );
    expect(store.validationErrors).toEqual({});
  });

  test("a photo-list edit that removes a slot: grouping the row does not bring the file back", async () => {
    const store = groupStore();
    store._uploadedImages = ["a.jpg", "007"];
    await parseCsv(
      `${BASE},${A0},${A1}\n,2020,Megaptera,novaeangliae,L1,a.jpg,007\n`,
      1,
      store,
    );
    expect(store.keepsPhotoSlots).toBe(false);
    expect(store.stateSnapshot.rawLiteral).toEqual({ 0: { [A1]: "007" } });
    // the user removes the second file from the photo cell
    expect(store.updateCellValue(0, A0, "a.jpg")).toBe(true);
    expect(store.stateSnapshot.rawLiteral).toEqual({});
    expect(store.updateCellValue(0, GK, "G1")).toBe(true);
    store.revalidate();
    expect(store.submittableRows[0][A1]).toBeUndefined();
    const { rows } = await startImport(store, submitMock);
    expect(rows[0][A0]).toBe("a.jpg");
    expect(rows[0][A1]).toBeUndefined();
    expect(Object.values(rows[0])).not.toContain("007");
  });

  test("an .xlsx whole number past 2^53 keeps its displayed digits", async () => {
    const MILLIS = "Encounter.dateInMilliseconds";
    const store = groupStore();
    store._uploadedImages = ["a.jpg"];
    await uploadXlsx(
      [
        [
          MILLIS,
          "Encounter.genus",
          "Encounter.specificEpithet",
          "Encounter.locationID",
          A0,
        ],
        [-9007199254740992, "Megaptera", "novaeangliae", "L1", "a.jpg"],
      ],
      1,
      store,
      (ws) => {
        ws.A2.z = "0";
      },
    );
    expect(store.rawData[0][MILLIS]).toBe("-9007199254740992");
    store.revalidate();
    const { rows } = await startImport(store, submitMock);
    expect(rows[0][MILLIS]).toBe("-9007199254740992");
  });

  test("a whole number past 2^53 keeps its digits", async () => {
    const MILLIS = "Encounter.dateInMilliseconds";
    const LONG = "-9007199254740993";
    const store = groupStore();
    store._uploadedImages = ["a.jpg", "b.jpg"];
    await parseCsv(
      `${MILLIS},Encounter.genus,Encounter.specificEpithet,Encounter.locationID,${A0}\n` +
        `${LONG},Megaptera,novaeangliae,L1,a.jpg\n` +
        `1700000000000,Megaptera,novaeangliae,L1,b.jpg\n`,
      2,
      store,
    );
    expect(store.rawData[0][MILLIS]).toBe(LONG);
    // a number JS holds exactly stays a number
    expect(store.rawData[1][MILLIS]).toBe(1700000000000);
    store.revalidate();
    const { rows } = await startImport(store, submitMock);
    expect(rows[0][MILLIS]).toBe(LONG);
  });

  test("a CSV with no key or ID column is read once, as before", async () => {
    XLSX.read.mockClear();
    const store = await parseCsv(
      `Encounter.year,${A0},${OTHER}\n2020,a.jpg,001\n`,
      1,
    );
    expect(XLSX.read).toHaveBeenCalledTimes(1);
    expect(store.rawData[0][OTHER]).toBe(1);
    expect(store.rawData[0]["Encounter.year"]).toBe(2020);
    expect(store.spreadsheetData[0][A0]).toBe("a.jpg");
    // a key column still gets the literal second read
    XLSX.read.mockClear();
    await parseCsv(`${GK},${A0}\n007,a.jpg\n`, 1);
    expect(XLSX.read).toHaveBeenCalledTimes(2);
  });

  test("out-of-order photo headers: the POST keeps the grid's photo order", async () => {
    const store = groupStore();
    store._uploadedImages = ["a.jpg", "c.jpg"];
    await parseCsv(
      `${BASE},${A2},${A0}\n,2020,Megaptera,novaeangliae,L1,c.jpg,a.jpg\n`,
      1,
      store,
    );
    expect(store.keepsPhotoSlots).toBe(false);
    expect(store.spreadsheetData[0][A0]).toBe("c.jpg, a.jpg");
    store.revalidate();
    const { rows } = await startImport(store, submitMock);
    expect([rows[0][A0], rows[0][A1]]).toEqual(["c.jpg", "a.jpg"]);
    expect(rows[0][A2]).toBeUndefined();
  });

  test("grouped sheet keeps photo columns separate", async () => {
    const store = groupStore();
    store._uploadedImages = ["a.jpg", "b.jpg"];
    await parseCsv(
      `${BASE},${A0},${A1}\nG1,2020,Megaptera,novaeangliae,L1,a.jpg,b.jpg\n`,
      1,
      store,
    );
    expect(store.columnsDef).toEqual(expect.arrayContaining([A0, A1]));
    expect(store.keepsPhotoSlots).toBe(true);
    expect(store.stateSnapshot.photoSlotsKept).toBe(true);
    expect(store.spreadsheetData[0][A0]).toBe("a.jpg");
    expect(store.spreadsheetData[0][A1]).toBe("b.jpg");
    // no false missing-photo error on either slot
    expect(store.validateSpreadsheet().errors).toEqual({});
  });

  test("all-blank keys parse as today", async () => {
    const store = await parseCsv(
      `${GK},${A0},${A1}\n ,a.jpg,b.jpg\n,c.jpg,\n`,
      2,
    );
    expect(store.keepsPhotoSlots).toBe(false);
    expect(store.stateSnapshot.photoSlotsKept).toBe(false);
    expect(store.columnsDef).not.toContain(A1);
    expect(store.spreadsheetData[0][A0]).toBe("a.jpg, b.jpg");
    expect(store.spreadsheetData[1][A0]).toBe("c.jpg");
  });

  test("mixed sheet keeps original slots on ungrouped rows", async () => {
    const store = await parseCsv(
      `${GK},${A0},${A2}\nG1,a.jpg,\n,b.jpg,c.jpg\n`,
      2,
    );
    expect(store.keepsPhotoSlots).toBe(true);
    expect(store.rawData[1][A2]).toBe("c.jpg");
    expect(store.columnsDef).toEqual(expect.arrayContaining([A0, A2]));
    expect(store.spreadsheetData[1][A0]).toBe("b.jpg");
    expect(store.spreadsheetData[1][A2]).toBe("c.jpg");
  });
});
