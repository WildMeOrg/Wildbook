import React from "react";
import { act, screen, fireEvent } from "@testing-library/react";
import { DataTable } from "../../../pages/BulkImport/EditableDataTable";
import { renderWithProviders } from "../../../utils/utils";
import { FormattedMessage } from "react-intl";

// the real component (the setup file mocks FormattedMessage to print its id)
const ActualFormattedMessage =
  jest.requireActual("react-intl").FormattedMessage;
const RealFormattedMessage = (props) => <ActualFormattedMessage {...props} />;
import { useSiteSettings } from "../../../SiteSettingsContext";
import { BulkImportTableReview } from "../../../pages/BulkImport/BulkImportTableReview";
import { tableHeaderMapping } from "../../../pages/BulkImport/BulkImportConstants";
import { isSlotColumn } from "../../../pages/BulkImport/bulkImportSlots";
import { uploadCsv } from "../../../__fixtures__/bulkImportUpload";
import { isReadyToImport } from "../../../pages/BulkImport/bulkImportReady";
import {
  groupSiteData,
  groupStore,
} from "../../../__fixtures__/bulkImportGroupSettings";

const mockStore = {
  spreadsheetData: [
    { name: "Alice", age: "30" },
    { name: "Bob", age: "25" },
  ],
  columnsDef: ["name", "age"],
  validationErrors: {},
  validationWarnings: {},
  updateCellValue: jest.fn(() => true),
  isCellEditable: jest.fn(() => true),
  setGroupTables: jest.fn(),
  invalidateValidation: jest.fn(),
  revalidate: jest.fn(),
  validateSpreadsheet: jest.fn(() => ({ errors: {}, warnings: {} })),
  setValidationErrors: jest.fn(),
  setValidationWarnings: jest.fn(),
  uploadedImages: [],
  errorPages: new Set(),
  setMinimalFields: jest.fn(),
  setValidLocationIDs: jest.fn(),
  setLocationIDOptions: jest.fn(),
  setValidSubmitterIDs: jest.fn(),
  setValidSpecies: jest.fn(),
  setValidCountryIDs: jest.fn(),
  setValidSex: jest.fn(),
  setValidLifeStages: jest.fn(),
  setValidLivingStatus: jest.fn(),
  setValidBehavior: jest.fn(),
  setValidStates: jest.fn(),
  setSynonymFields: jest.fn(),
  setLabeledKeywordAllowedKeys: jest.fn(),
  setLabeledKeywordAllowedPairs: jest.fn(),
  photoColumns: ["Encounter.mediaAsset0"],
  isBoxedSheet: false,
  setValidViewpoints: jest.fn(),
  setMatchableClasses: jest.fn(),
  getOptionsForSelectCell: jest.fn(() => [
    { value: "OptionA", label: "OptionA" },
    { value: "OptionB", label: "OptionB" },
  ]),
};

jest.mock("@flowjs/flow.js", () =>
  jest.fn().mockImplementation(() => ({
    opts: { query: {} },
    assignBrowse: jest.fn(),
    on: jest.fn(),
    files: [],
  })),
);

jest.mock("../../../SiteSettingsContext", () => ({
  useSiteSettings: jest.fn(),
}));

useSiteSettings.mockReturnValue({
  data: {
    bulkImportMinimalFields: {},
    locationData: { locationID: ["loc1", "loc2"] },
    users: [{ username: "user1" }],
    siteTaxonomies: [{ scientificName: "Panthera leo" }],
    country: ["US", "CA"],
    sex: ["male", "female"],
    lifeStage: ["adult", "juvenile"],
    livingStatus: ["alive", "dead"],
    behavior: ["walking", "resting"],
    labeledKeywordAllowedValues: {
      key1: ["val1", "val2"],
    },
  },
  isLoading: false,
  error: null,
});

describe("EditableDataTable", () => {
  test("renders the table with correct headers", () => {
    renderWithProviders(<DataTable store={mockStore} />);
    expect(screen.getByText("#")).toBeInTheDocument();
    expect(screen.getByText("name")).toBeInTheDocument();
    expect(screen.getByText("age")).toBeInTheDocument();
  });

  // the page publishes the site's option lists; a table render writes nothing to the store
  test("rendering the table twice publishes no settings", () => {
    const setters = [
      "setValidSubmitterIDs",
      "setValidSpecies",
      "setValidCountryIDs",
      "setValidStates",
      "setSynonymFields",
      "setValidSex",
      "setValidLifeStages",
      "setValidLivingStatus",
      "setValidBehavior",
      "setLabeledKeywordAllowedKeys",
      "setLabeledKeywordAllowedPairs",
      "setValidViewpoints",
      "setMatchableClasses",
    ];
    setters.forEach((name) => mockStore[name].mockClear());
    renderWithProviders(<DataTable store={mockStore} />);
    renderWithProviders(<DataTable store={mockStore} />);
    setters.forEach((name) => expect(mockStore[name]).not.toHaveBeenCalled());
  });

  // the sheet is validated once when the table mounts; settings changes are validated by
  // the page that publishes them, so no later timer validates again
  test("the table validates once on mount and not again later", () => {
    jest.useFakeTimers();
    try {
      mockStore.revalidate.mockClear();
      renderWithProviders(<DataTable store={mockStore} />);
      expect(mockStore.revalidate).toHaveBeenCalledTimes(1);
      act(() => jest.advanceTimersByTime(5000));
      expect(mockStore.revalidate).toHaveBeenCalledTimes(1);
    } finally {
      jest.useRealTimers();
    }
  });

  test("renders table rows and values", () => {
    renderWithProviders(<DataTable store={mockStore} />);
    expect(screen.getByDisplayValue("Alice")).toBeInTheDocument();
    expect(screen.getByDisplayValue("Bob")).toBeInTheDocument();
  });

  test("typing shows the text in the cell only; blurring a changed cell commits it", () => {
    mockStore.updateCellValue.mockClear();
    renderWithProviders(<DataTable store={mockStore} />);
    mockStore.revalidate.mockClear(); // the mount's upload check
    const input = screen.getByDisplayValue("Alice");
    fireEvent.focus(input);
    fireEvent.change(input, { target: { value: "Alicia" } });
    expect(input.value).toBe("Alicia");
    expect(mockStore.spreadsheetData[0].name).toBe("Alice");
    expect(mockStore.updateCellValue).not.toHaveBeenCalled();
    fireEvent.blur(input, { target: { value: "Alicia" } });
    expect(mockStore.updateCellValue).toHaveBeenCalledWith(0, "name", "Alicia");
    expect(mockStore.revalidate).toHaveBeenCalledTimes(1);
  });

  test("shows row number as first column", () => {
    renderWithProviders(<DataTable store={mockStore} />);
    const rows = screen.getAllByText("1");
    const hasRowNumber = rows.some((el) =>
      el.classList.contains("text-center"),
    );
    expect(hasRowNumber).toBe(true);
  });

  test("the row number column is shown once", () => {
    renderWithProviders(<DataTable store={mockStore} />);
    const headers = Array.from(document.querySelectorAll("thead th")).map(
      (th) => th.textContent,
    );
    expect(headers.filter((text) => text === "#")).toHaveLength(1);
  });

  test("renders pagination controls", () => {
    renderWithProviders(<DataTable store={mockStore} />);
    expect(screen.getByText("PREV")).toBeInTheDocument();
    expect(screen.getByText("NEXT")).toBeInTheDocument();
  });

  test("pagination buttons are clickable", () => {
    renderWithProviders(<DataTable store={mockStore} />);
    const nextBtn = screen.getByText("NEXT");
    fireEvent.click(nextBtn);
    expect(nextBtn).toBeEnabled();
  });

  test("applies .invalid-feedback when cell has error", () => {
    const errorStore = {
      ...mockStore,
      validationErrors: { 0: { name: "Required field" } },
      errorPages: new Set(["name"]),
    };
    renderWithProviders(<DataTable store={errorStore} />);
    expect(screen.getByText("Required field")).toBeInTheDocument();
  });

  test("a group error moved to the key cell names its hidden field", () => {
    const errorStore = {
      ...mockStore,
      validationErrors: {
        0: {
          name: {
            id: "BULKIMPORT_ERROR_INVALID_INVALIDLATLONG",
            values: {},
            field: "Encounter.decimalLongitude",
          },
        },
      },
    };
    renderWithProviders(<DataTable store={errorStore} />);
    const feedback = screen
      .getByDisplayValue("Alice")
      .parentElement.querySelector(".invalid-feedback");
    expect(feedback.textContent).toBe(
      "Encounter.decimalLongitude: BULKIMPORT_ERROR_INVALID_INVALIDLATLONG",
    );
  });

  test("displays warning if present in cell", () => {
    const warnStore = {
      ...mockStore,
      validationWarnings: { 1: { age: "Suspicious age" } },
    };
    renderWithProviders(<DataTable store={warnStore} />);
    expect(screen.getByText("Suspicious age")).toBeInTheDocument();
  });

  test("does not crash if spreadsheetData is empty", () => {
    const emptyStore = {
      ...mockStore,
      spreadsheetData: [],
      columnsDef: ["name"],
      setSynonymFields: jest.fn(),
    };
    renderWithProviders(<DataTable store={emptyStore} />);
    expect(screen.getByText("#")).toBeInTheDocument();
  });

  describe("boxed sheet", () => {
    const A0 = "Encounter.mediaAsset0";
    const A2 = "Encounter.mediaAsset2";
    const boxedStore = {
      ...mockStore,
      isBoxedSheet: true,
      // a boxed sheet's photo cell holds one exact filename
      photoNames: (val) => (String(val ?? "").trim() ? [String(val)] : []),
      isCellEditable: (col) => !isSlotColumn(col),
      columnsDef: [
        "name",
        A0,
        `${A0}.bbox`,
        `${A0}.keywords`,
        `${A0}.pattern`,
        A2,
      ],
      photoColumns: [A0, A2],
      spreadsheetData: [
        {
          name: "Alice",
          [A0]: "a.jpg",
          [`${A0}.bbox`]: "1,2,3",
          [`${A0}.keywords`]: "kw",
          [`${A0}.pattern`]: "spotted",
          [A2]: "c.jpg",
        },
      ],
      validationErrors: {
        0: {
          [`${A0}.bbox`]: "BULKIMPORT_ERROR_INVALID_BBOX",
          [A2]: "MISSINGc.jpg",
        },
      },
      validationWarnings: {
        0: {
          name: {
            id: "BULKIMPORT_WARNING_IACLASS_NOT_MATCHABLE",
            values: { allowed: "x" },
          },
        },
      },
    };

    test("photo and per-photo cells are read-only, others editable", () => {
      renderWithProviders(<DataTable store={boxedStore} />);
      ["a.jpg", "1,2,3", "kw", "spotted", "c.jpg"].forEach((v) =>
        expect(screen.getByDisplayValue(v)).toHaveAttribute("readonly"),
      );
      expect(screen.getByDisplayValue("Alice")).not.toHaveAttribute("readonly");
    });

    test("read-only cells still show their errors, on every photo slot", () => {
      renderWithProviders(<DataTable store={boxedStore} />);
      ["1,2,3", "c.jpg"].forEach((v) =>
        expect(
          screen
            .getByDisplayValue(v)
            .parentElement.querySelector(".invalid-feedback"),
        ).not.toBeNull(),
      );
    });

    test("a missing boxed filename with a comma is one item", () => {
      const store = {
        ...boxedStore,
        validationErrors: { 0: { [A2]: "MISSINGx,y.jpg" } },
      };
      renderWithProviders(<DataTable store={store} />);
      const feedback = screen
        .getByDisplayValue("c.jpg")
        .parentElement.querySelector(".invalid-feedback");
      expect(feedback.textContent).toContain("1");
      fireEvent.click(feedback.querySelector("button"));
      const items = feedback.querySelectorAll("li");
      expect(items).toHaveLength(1);
      expect(items[0].textContent).toBe("x,y.jpg");
    });

    test("filename-only 400 renders on photo cells without crashing", () => {
      const A1 = "Encounter.mediaAsset1";
      const issue = {
        type: "INVALID_IMAGE",
        filename: "b.jpg",
        details: "b.jpg could not be read",
      };
      const store = {
        ...boxedStore,
        columnsDef: [A0, A1],
        photoColumns: [A0, A1],
        spreadsheetData: [{ [A0]: "a.jpg", [A1]: "b.jpg" }],
        photoNames: (val) => (val ? [String(val)] : []),
        validationErrors: {
          0: {
            [A1]: {
              id: "BULKIMPORT_SERVER_ERROR",
              values: { details: issue.details, groupKey: "none" },
              issues: [issue],
            },
          },
        },
        validationWarnings: {},
      };
      FormattedMessage.mockImplementation(RealFormattedMessage);
      try {
        renderWithProviders(<DataTable store={store} />);
      } finally {
        FormattedMessage.mockImplementation(({ id }) => id);
      }
      const feedback = screen
        .getByDisplayValue("b.jpg")
        .parentElement.querySelector(".invalid-feedback");
      expect(feedback.textContent).toContain("b.jpg could not be read");
      expect(feedback.querySelectorAll("li")).toHaveLength(1);
      expect(feedback.querySelector("li").textContent).toBe("b.jpg");
      expect(
        screen
          .getByDisplayValue("a.jpg")
          .parentElement.querySelector(".invalid-feedback"),
      ).toBeNull();
    });

    test("local repeated-photo error renders", () => {
      const store = {
        ...boxedStore,
        validationErrors: {
          0: {
            [A0]: {
              id: "BULKIMPORT_ERROR_GROUP_REPEATED_PHOTO",
              values: { key: "G", row: 1 },
            },
          },
        },
        validationWarnings: {},
      };
      FormattedMessage.mockImplementation(RealFormattedMessage);
      try {
        renderWithProviders(<DataTable store={store} />);
      } finally {
        FormattedMessage.mockImplementation(({ id }) => id);
      }
      const feedback = screen
        .getByDisplayValue("a.jpg")
        .parentElement.querySelector(".invalid-feedback");
      expect(feedback.textContent).toBe(
        "This photo is already in group G at row 1. A photo may appear only once in a group.",
      );
    });

    test("a warning with values renders", () => {
      renderWithProviders(<DataTable store={boxedStore} />);
      const warning = screen
        .getByDisplayValue("Alice")
        .parentElement.querySelector(".text-warning");
      expect(warning.textContent).toBe(
        "BULKIMPORT_WARNING_IACLASS_NOT_MATCHABLE",
      );
      expect(FormattedMessage).toHaveBeenCalledWith(
        {
          id: "BULKIMPORT_WARNING_IACLASS_NOT_MATCHABLE",
          values: { allowed: "x" },
        },
        expect.anything(),
      );
    });
  });
});

describe("EditableDataTable on a real store", () => {
  const A0 = "Encounter.mediaAsset0";
  const BASE =
    "Encounter.groupKey,Encounter.year,Encounter.genus,Encounter.specificEpithet,Encounter.locationID";

  jest.setTimeout(30000);

  beforeEach(() => {
    useSiteSettings.mockReturnValue({ data: groupSiteData() });
  });

  const parse = async (csv, rows, uploaded = []) => {
    const store = groupStore();
    store._uploadedImages = uploaded;
    await uploadCsv(csv, rows, store, { unmount: true });
    return store;
  };

  // the input (or select) of a column's cell, found by the column's header
  const cellOf = (col, row = 0) => {
    const headers = Array.from(document.querySelectorAll("thead th")).map(
      (th) => th.textContent,
    );
    const index = headers.indexOf(tableHeaderMapping[col] || col);
    expect(index).toBeGreaterThan(-1);
    const tr = document.querySelectorAll("tbody tr")[row];
    return tr.querySelectorAll("td")[index];
  };
  const inputOf = (col, row = 0) => cellOf(col, row).querySelector("input");

  test("typing then blurring commits once", async () => {
    const store = await parse(
      "Encounter.year,Encounter.genus,Encounter.locationID,Encounter.verbatimLocality\n" +
        "2020,Megaptera novaeangliae,L1,\n",
      1,
    );
    renderWithProviders(<DataTable store={store} />);
    const revalidate = jest.spyOn(store, "revalidate");
    const input = inputOf("Encounter.verbatimLocality");
    fireEvent.focus(input);
    fireEvent.change(input, { target: { value: "Bay" } });
    // typing stays in the cell: the store's display and raw cells change together on blur
    expect(input.value).toBe("Bay");
    expect(store.spreadsheetData[0]["Encounter.verbatimLocality"]).toBe("");
    expect(store.rawData[0]["Encounter.verbatimLocality"]).toBe("");
    fireEvent.blur(input);
    expect(store.spreadsheetData[0]["Encounter.verbatimLocality"]).toBe("Bay");
    expect(store.rawData[0]["Encounter.verbatimLocality"]).toBe("Bay");
    expect(revalidate).toHaveBeenCalledTimes(1);
    expect(store.applyToAllRowModalShow).toBe(false);
  });

  test("a revalidation while typing keeps the typed text, and the blur posts it", async () => {
    const LOCALITY = "Encounter.verbatimLocality";
    const store = await parse(
      `Encounter.year,Encounter.genus,Encounter.locationID,${LOCALITY}\n` +
        "2020,Megaptera novaeangliae,L1,Old Bay\n",
      1,
    );
    renderWithProviders(<DataTable store={store} />);
    const input = inputOf(LOCALITY);
    fireEvent.focus(input);
    fireEvent.change(input, { target: { value: "New Bay" } });
    // e.g. the delayed settings check or a finished upload revalidates the sheet
    act(() => store.revalidate());
    expect(inputOf(LOCALITY)).toBe(input);
    expect(inputOf(LOCALITY).value).toBe("New Bay");
    fireEvent.blur(inputOf(LOCALITY));
    expect(store.submittableRows[0][LOCALITY]).toBe("New Bay");
  });

  test("typing a submitter opens Apply to All", async () => {
    const store = await parse(
      "Encounter.year,Encounter.genus,Encounter.locationID,Encounter.submitterID\n" +
        "2020,Megaptera novaeangliae,L1,\n",
      1,
    );
    renderWithProviders(<DataTable store={store} />);
    const input = inputOf("Encounter.submitterID");
    fireEvent.focus(input);
    fireEvent.change(input, { target: { value: "user1" } });
    fireEvent.blur(input);
    expect(store.rawData[0]["Encounter.submitterID"]).toBe("user1");
    expect(store.applyToAllRowModalShow).toBe(true);
    expect(
      document.getElementById("bulk-import-apply-to-all-rows-modal"),
    ).not.toBeNull();
  });

  test("unchanged focus/blur does nothing", async () => {
    const store = await parse(
      "Encounter.year,Encounter.genus,Encounter.locationID,Encounter.submitterID\n" +
        "2020,Megaptera novaeangliae,L1,user1\n",
      1,
    );
    renderWithProviders(<DataTable store={store} />);
    const revalidate = jest.spyOn(store, "revalidate");
    const updateCellValue = jest.spyOn(store, "updateCellValue");
    const input = inputOf("Encounter.submitterID");
    fireEvent.focus(input);
    fireEvent.blur(input);
    fireEvent.focus(input);
    fireEvent.keyDown(input, { key: "Enter" });
    expect(updateCellValue).not.toHaveBeenCalled();
    expect(revalidate).not.toHaveBeenCalled();
    expect(store.applyToAllRowModalShow).toBe(false);
  });

  test("clearing a date through the input", async () => {
    const store = await parse(
      "Encounter.year,Encounter.month,Encounter.genus,Encounter.locationID\n" +
        "2020,3,Megaptera novaeangliae,L1\n",
      1,
    );
    renderWithProviders(<DataTable store={store} />);
    const input = inputOf("Encounter.year");
    expect(input.value).toBe("2020-03");
    fireEvent.focus(input);
    fireEvent.change(input, { target: { value: "" } });
    fireEvent.blur(input);
    expect(store.rawData[0]["Encounter.year"]).toBe("");
    expect(store.rawData[0]["Encounter.month"]).toBe("");
    expect(store.rawColumns).toEqual([
      "Encounter.year",
      "Encounter.month",
      "Encounter.genus",
      "Encounter.locationID",
    ]);
  });

  test("select change revalidates", async () => {
    const store = await parse(
      "Encounter.year,Encounter.genus,Encounter.locationID,Encounter.sex\n" +
        "2020,Megaptera novaeangliae,L1,\n",
      1,
    );
    renderWithProviders(<DataTable store={store} />);
    const revalidate = jest.spyOn(store, "revalidate");
    const control = cellOf("Encounter.sex").querySelector("input");
    fireEvent.keyDown(control, { key: "ArrowDown" });
    fireEvent.click(await screen.findByText("female"));
    expect(store.rawData[0]["Encounter.sex"]).toBe("female");
    expect(revalidate).toHaveBeenCalledTimes(1);
  });

  test("unchangedBlurKeepsIssue", async () => {
    const store = await parse(
      `${BASE},Encounter.verbatimLocality,${A0}\n` +
        "G1,2020,Megaptera,novaeangliae,L1,Bay,a.jpg\n",
      1,
      ["a.jpg"],
    );
    store.rebuildPhotoSlotsFromRaw();
    store.revalidate();
    const issue = {
      rowNumber: 0,
      fieldName: "Encounter.verbatimLocality",
      type: "INVALID_VALUE",
      groupKey: "G1",
      details: "x",
    };
    store.setSubmissionErrors([issue]);
    renderWithProviders(<DataTable store={store} />);
    const input = inputOf("Encounter.verbatimLocality");
    expect(input).toHaveClass("is-invalid");
    fireEvent.focus(input);
    fireEvent.blur(input);
    expect(store.submissionErrors).toEqual([issue]);
    expect(inputOf("Encounter.verbatimLocality")).toHaveClass("is-invalid");
    expect(
      cellOf("Encounter.verbatimLocality").querySelector(".invalid-feedback")
        .textContent,
    ).toBe("BULKIMPORT_SERVER_ERROR");
  });

  test("removing the last reference to a bad file through the grid removes its issue", async () => {
    const store = await parse(
      "Encounter.year,Encounter.genus,Encounter.specificEpithet,Encounter.locationID," +
        `${A0}\n2020,Megaptera,novaeangliae,L1,a.jpg\n`,
      1,
      ["a.jpg", "b.jpg"],
    );
    const issue = { type: "INVALID_IMAGE", filename: "a.jpg", details: "bad" };
    store.setSubmissionErrors([issue]);
    renderWithProviders(<DataTable store={store} />);
    const input = inputOf(A0);
    expect(input).toHaveClass("is-invalid");
    fireEvent.focus(input);
    fireEvent.change(input, { target: { value: "b.jpg" } });
    fireEvent.blur(input);
    expect(store.rawData[0][A0]).toBe("b.jpg");
    expect(store.submissionErrors).toEqual([]);
    expect(store.unplacedServerIssues).toEqual([]);
    expect(store.validationErrors).toEqual({});
    expect(inputOf(A0)).not.toHaveClass("is-invalid");
  });

  test("known indexed grouped sheet reaches Next", async () => {
    const store = await parse(
      `${BASE},${A0},Encounter.mediaAsset2,Encounter.quality0,Encounter.individualID,` +
        "MarkedIndividual.name0.label,MarkedIndividual.name0.value,TissueSample.sampleID," +
        "MicrosatelliteMarkersAnalysis.alleleNames,MicrosatelliteMarkersAnalysis.alleles0," +
        "MicrosatelliteMarkersAnalysis.alleles1\n" +
        "G1,2020,Megaptera,novaeangliae,L1,a.jpg,,0.5,Ind1,nick,Bob,S1,locA,100,102\n" +
        "G1,,,,,,b.jpg,,,,,,,,\n",
      2,
      ["a.jpg", "b.jpg"],
    );
    store.rebuildPhotoSlotsFromRaw();
    renderWithProviders(<BulkImportTableReview store={store} />);
    expect(store.validationWarnings).toEqual({});
    expect(store.validationErrors).toEqual({});
    expect(document.getElementById("table-review-next-button")).toBeEnabled();
  });

  // a grouped row's coordinate cell: one side may be empty (another member supplies it)
  // and each side is read as Java reads it
  test("grouped coordinate edits through the grid: one side, and a Java number form", async () => {
    const LAT = "Encounter.decimalLatitude";
    const LON = "Encounter.decimalLongitude";
    const store = await parse(
      `${BASE},${A0},${LAT},${LON}\n` +
        "G1,2020,Megaptera,novaeangliae,L1,a.jpg,45,\n" +
        "G1,,,,,b.jpg,,-122\n" +
        "G2,2020,Megaptera,novaeangliae,L1,c.jpg,12,34\n",
      3,
      ["a.jpg", "b.jpg", "c.jpg"],
    );
    renderWithProviders(<DataTable store={store} />);
    act(() => store.revalidate());
    expect(store.validationErrors).toEqual({});
    const edit = (row, text) => {
      const input = inputOf(LAT, row);
      fireEvent.focus(input);
      fireEvent.change(input, { target: { value: text } });
      fireEvent.blur(input);
    };
    expect(inputOf(LAT, 0).value).toBe("45, ");
    edit(0, "46, ");
    expect(store.rawData[0][LAT]).toBe("46");
    expect(store.spreadsheetData[0][LAT]).toBe("46, ");
    // a non-breaking space is not blank as Java trims: one side, not a clear
    edit(0, "\u00A0");
    expect(store.spreadsheetData[0][LAT]).toBe("\u00A0");
    expect(store.validationErrors[0][LAT]).toBe(
      "BULKIMPORT_ERROR_INVALID_INVALIDLATLONG",
    );
    expect(store.rawData[0][LAT]).toBe("46");
    expect(isReadyToImport(store)).toBe(false);
    edit(0, "46, ");
    expect(store.validationErrors).toEqual({});
    edit(2, "1e1, 34");
    expect(store.rawData[2][LAT]).toBe("1e1");
    expect(store.rawData[2][LON]).toBe("34");
    expect(store.spreadsheetData[2][LAT]).toBe("1e1, 34");
    expect(store.validationErrors).toEqual({});
    expect(isReadyToImport(store)).toBe(true);
    // both sides empty, a side Java cannot read, or more than two sides (even with a
    // side left to the server) stays shown with its error, the pair as it was
    [",", "abc, 34", "1, 2,\uFF13"].forEach((text) => {
      edit(2, text);
      expect(store.spreadsheetData[2][LAT]).toBe(text);
      expect(store.validationErrors[2][LAT]).toBe(
        "BULKIMPORT_ERROR_INVALID_INVALIDLATLONG",
      );
      expect(store.rawData[2][LAT]).toBe("1e1");
      expect(store.rawData[2][LON]).toBe("34");
      expect(isReadyToImport(store)).toBe(false);
    });
  });

  test("an edit on page 2 stays on page 2", async () => {
    const LOCALITY = "Encounter.verbatimLocality";
    const rows = Array.from(
      { length: 12 },
      (_, i) => `2020,Megaptera novaeangliae,L1,place${i}\n`,
    ).join("");
    const store = await parse(
      `Encounter.year,Encounter.genus,Encounter.locationID,${LOCALITY}\n${rows}`,
      12,
    );
    renderWithProviders(<DataTable store={store} />);
    const pageButton = Array.from(
      document.querySelectorAll("button.page-link"),
    ).find((b) => b.textContent === "2");
    fireEvent.click(pageButton);
    const firstRowNumber = () =>
      document.querySelector("tbody tr td").textContent;
    expect(firstRowNumber()).toBe("11");
    expect(inputOf(LOCALITY, 0).value).toBe("place10");
    // two edits: the table registers its first data change and would reset the page on
    // the next (in a microtask)
    const edit = async (row, text) => {
      const input = inputOf(LOCALITY, row);
      fireEvent.focus(input);
      fireEvent.change(input, { target: { value: text } });
      fireEvent.blur(input);
      await act(async () => {
        await new Promise((resolve) => setTimeout(resolve, 0));
      });
    };
    await edit(0, "Bay");
    await edit(1, "Cove");
    expect(store.rawData[10][LOCALITY]).toBe("Bay");
    expect(store.rawData[11][LOCALITY]).toBe("Cove");
    expect(firstRowNumber()).toBe("11");
    expect(inputOf(LOCALITY, 1).value).toBe("Cove");
  });
});
