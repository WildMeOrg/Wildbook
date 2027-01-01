import React from "react";
import { render, screen, fireEvent } from "@testing-library/react";
import BulkImportContinueModal from "../../../pages/BulkImport/BulkImportContinueModal";
import ThemeContext from "../../../ThemeColorProvider";
import BulkImportStore from "../../../pages/BulkImport/BulkImportStore";
import { needsSpreadsheetReupload } from "../../../pages/BulkImport/bulkImportSlots";

jest.mock("@flowjs/flow.js", () =>
  jest.fn().mockImplementation(() => ({
    opts: { query: {} },
    assignBrowse: jest.fn(),
    on: jest.fn(),
    files: [],
  })),
);

jest.mock("react-intl", () => ({
  FormattedMessage: ({ defaultMessage }) => <span>{defaultMessage}</span>,
}));

describe("BulkImportContinueModal", () => {
  const draftData = {
    submissionId: "abc-123",
    spreadsheetFileName: "my-report.xlsx",
    uploadedImages: [0, 1, 2, 3],
    lastSavedAt: 1620000000000,
  };

  let storeMock;
  let setRenderModeMock;

  beforeEach(() => {
    jest
      .spyOn(Storage.prototype, "getItem")
      .mockReturnValue(JSON.stringify(draftData));
    jest.spyOn(Storage.prototype, "removeItem");
    jest
      .spyOn(Date.prototype, "toLocaleString")
      .mockReturnValue("2021-05-03, 10:00 AM");
    delete window.location;
    window.location = { reload: jest.fn() };

    storeMock = {
      hydrate: jest.fn(),
      uploadedImages: [],
      setActiveStep: jest.fn(),
      fetchAndApplyUploaded: jest.fn(),
      resetToDefaults: jest.fn(),
      resetSpreadsheet: jest.fn(),
      rawData: [],
      revalidate: jest.fn(),
    };
    setRenderModeMock = jest.fn();
  });

  afterEach(() => {
    jest.restoreAllMocks();
  });

  const renderModal = () =>
    render(
      <ThemeContext.Provider
        value={{
          primaryColors: { primary100: "#fff", primary500: "#000" },
          wildMeColors: { cyan700: "#0ff" },
          defaultColors: { white: "#fff" },
        }}
      >
        <BulkImportContinueModal
          store={storeMock}
          setRenderMode1={setRenderModeMock}
        />
      </ThemeContext.Provider>,
    );

  test("renders modal with draft summary", () => {
    renderModal();
    expect(screen.getByText("Resume Bulk Import")).toBeInTheDocument();
    expect(screen.getByText("my-report.xlsx")).toBeInTheDocument();
    expect(screen.getByText("4")).toBeInTheDocument();
    expect(screen.getByText("Images uploaded")).toBeInTheDocument();
    expect(
      screen.getByText("2021-05-03, 10:00 AM", { exact: false }),
    ).toBeInTheDocument();
  });

  test('clicking "Resume" continues the draft correctly', () => {
    renderModal();
    fireEvent.click(screen.getByText("Resume"));
    expect(setRenderModeMock).toHaveBeenCalledWith("list");
    expect(storeMock.hydrate).toHaveBeenCalledWith(draftData);
    expect(storeMock.setActiveStep).toHaveBeenCalledWith(0);
    expect(storeMock.fetchAndApplyUploaded).toHaveBeenCalled();
  });

  test("a draft whose spreadsheet was cleared resumes on the spreadsheet step", () => {
    storeMock.hydrate.mockReturnValue(true);
    renderModal();
    fireEvent.click(screen.getByText("Resume"));
    expect(storeMock.hydrate).toHaveBeenCalledWith(draftData);
    expect(storeMock.setActiveStep).toHaveBeenCalledWith(1);
    expect(storeMock.setActiveStep).not.toHaveBeenCalledWith(0);
    expect(storeMock.fetchAndApplyUploaded).toHaveBeenCalled();
  });

  test('clicking "Start New Import" clears draft and reloads', () => {
    renderModal();
    fireEvent.click(screen.getByText("Start New Import"));
    expect(storeMock.resetToDefaults).toHaveBeenCalled();
    expect(localStorage.removeItem).toHaveBeenCalledWith("BulkImportStore");
    expect(window.location.reload).toHaveBeenCalled();
  });

  describe("boxed draft saved before photo slots were kept", () => {
    const A0 = "Encounter.mediaAsset0";
    const A2 = "Encounter.mediaAsset2";
    const legacy = {
      ...draftData,
      columnsDef: [A0, `${A0}.bbox`],
      rawColumns: [A0, A2, `${A0}.bbox`],
      spreadsheetData: [{ [A0]: "a.jpg, c.jpg" }],
      rawData: [{ [A0]: "a.jpg", [A2]: "c.jpg" }],
    };
    const edited = {
      ...legacy,
      rawData: [{ [A0]: "a.jpg, c.jpg", [A2]: "c.jpg" }],
    };
    const REUPLOAD = /must be uploaded again/;

    [
      ["untouched", legacy],
      ["edited", edited],
    ].forEach(([name, draft]) => {
      test(`${name}: asks for a re-upload and drops the saved spreadsheet`, () => {
        Storage.prototype.getItem.mockReturnValue(JSON.stringify(draft));
        renderModal();
        expect(screen.getByText(REUPLOAD)).toBeInTheDocument();
        fireEvent.click(screen.getByText("Resume"));
        expect(storeMock.hydrate).toHaveBeenCalledWith(draft);
        expect(storeMock.resetSpreadsheet).toHaveBeenCalledTimes(1);
        expect(storeMock.hydrate.mock.invocationCallOrder[0]).toBeLessThan(
          storeMock.resetSpreadsheet.mock.invocationCallOrder[0],
        );
      });
    });

    test("an ordinary draft resumes as before", () => {
      renderModal();
      expect(screen.queryByText(REUPLOAD)).not.toBeInTheDocument();
      fireEvent.click(screen.getByText("Resume"));
      expect(storeMock.hydrate).toHaveBeenCalled();
      expect(storeMock.resetSpreadsheet).not.toHaveBeenCalled();
    });
  });

  describe("drafts saved before group keys were read as text", () => {
    const GK = "Encounter.groupKey";
    const GROUPKEY_REUPLOAD = /has group keys and must be uploaded again/;
    const BOX_REUPLOAD = /has box columns/;
    const useDraft = (draft) =>
      Storage.prototype.getItem.mockReturnValue(JSON.stringify(draft));

    test("legacy draft with a groupKey column must re-upload", () => {
      // every key blank: the column alone decides (its keys may have been coerced)
      const draft = {
        submissionId: "x",
        uploadedImages: ["a.jpg"],
        rawColumns: [GK],
        rawData: [{ [GK]: "" }],
        spreadsheetData: [{ [GK]: "" }],
      };
      expect(needsSpreadsheetReupload(draft)).toBe(true);
      useDraft(draft);
      renderModal();
      expect(screen.getByText(GROUPKEY_REUPLOAD)).toBeInTheDocument();
      expect(screen.queryByText(BOX_REUPLOAD)).not.toBeInTheDocument();
      fireEvent.click(screen.getByText("Resume"));
      expect(storeMock.hydrate).toHaveBeenCalledWith(draft);
      expect(storeMock.resetSpreadsheet).toHaveBeenCalledTimes(1);
      expect(storeMock.hydrate.mock.invocationCallOrder[0]).toBeLessThan(
        storeMock.resetSpreadsheet.mock.invocationCallOrder[0],
      );
    });

    test("legacy groupKey draft keeps its uploaded images (real store)", () => {
      useDraft({
        submissionId: "x",
        uploadedImages: ["a.jpg", "b.jpg"],
        spreadsheetFileName: "old.csv",
        spreadsheetUploadProgress: 100,
        rawColumns: [GK],
        columnsDef: [GK],
        rawData: [{ [GK]: "" }],
        spreadsheetData: [{ [GK]: "" }],
      });
      const store = new BulkImportStore();
      store.setIndexableFields([]);
      store.fetchAndApplyUploaded = jest.fn();
      render(
        <ThemeContext.Provider
          value={{
            primaryColors: { primary100: "#fff", primary500: "#000" },
            wildMeColors: { cyan700: "#0ff" },
            defaultColors: { white: "#fff" },
          }}
        >
          <BulkImportContinueModal store={store} setRenderMode1={jest.fn()} />
        </ThemeContext.Provider>,
      );
      fireEvent.click(screen.getByText("Resume"));
      expect(store.submissionId).toBe("x");
      expect(store.uploadedImages).toEqual(["a.jpg", "b.jpg"]);
      expect(store.rawData).toEqual([]);
      expect(store.spreadsheetData).toEqual([]);
      expect(store.rawColumns).toEqual([]);
    });

    test("legacy catalogNumber-only draft resumes", () => {
      const draft = {
        submissionId: "x",
        rawColumns: ["Encounter.catalogNumber"],
        rawData: [{ "Encounter.catalogNumber": 7 }],
        spreadsheetData: [{ "Encounter.catalogNumber": 7 }],
      };
      expect(needsSpreadsheetReupload(draft)).toBe(false);
      useDraft(draft);
      renderModal();
      expect(screen.queryByText(GROUPKEY_REUPLOAD)).not.toBeInTheDocument();
      fireEvent.click(screen.getByText("Resume"));
      expect(storeMock.hydrate).toHaveBeenCalledWith(draft);
      expect(storeMock.resetSpreadsheet).not.toHaveBeenCalled();
    });

    test("current-format draft resumes as is", () => {
      const draft = {
        submissionId: "x",
        draftFormat: 2,
        rawColumns: [GK, "Encounter.mediaAsset0"],
        rawData: [{ [GK]: "G1", "Encounter.mediaAsset0": "a.jpg" }],
        spreadsheetData: [{ [GK]: "G1", "Encounter.mediaAsset0": "a.jpg" }],
      };
      expect(needsSpreadsheetReupload(draft)).toBe(false);
      useDraft(draft);
      renderModal();
      expect(screen.queryByText(GROUPKEY_REUPLOAD)).not.toBeInTheDocument();
      fireEvent.click(screen.getByText("Resume"));
      expect(storeMock.resetSpreadsheet).not.toHaveBeenCalled();
    });

    test("old draft with misaligned rows must re-upload", () => {
      const row = { "Encounter.sex": "male" };
      const draft = {
        submissionId: "x",
        rawColumns: ["Encounter.sex"],
        rawData: [row, row, row],
        spreadsheetData: [row, row],
      };
      expect(needsSpreadsheetReupload(draft)).toBe(true);
      // a current-format draft is never misaligned by the old parser
      expect(needsSpreadsheetReupload({ ...draft, draftFormat: 2 })).toBe(
        false,
      );
      // no group-key text for a sheet without a groupKey column
      useDraft(draft);
      renderModal();
      expect(screen.queryByText(GROUPKEY_REUPLOAD)).not.toBeInTheDocument();
      fireEvent.click(screen.getByText("Resume"));
      expect(storeMock.resetSpreadsheet).toHaveBeenCalledTimes(1);
    });
  });
});
