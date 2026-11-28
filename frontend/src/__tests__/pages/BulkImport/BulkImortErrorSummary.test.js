import React from "react";
import { render, screen } from "@testing-library/react";
import ErrorSummaryBar from "../../../pages/BulkImport/BulkImportErrorSummaryBar";
import { BulkImportStore } from "../../../pages/BulkImport/BulkImportStore";

jest.mock("react-intl", () => ({
  FormattedMessage: ({ id }) => <span>{id}</span>,
}));

describe("ErrorSummaryBar", () => {
  const renderWithStore = (validationErrors, emptyFieldCount = 0) => {
    const cells = Object.values(validationErrors).flatMap(Object.values);
    const store = {
      validationErrors,
      emptyFieldCount,
      errorCellCount: cells.length,
      requiredCellCount: cells.filter((e) => /require/i.test(e)).length,
    };
    render(<ErrorSummaryBar store={store} />);
  };

  test("shows zeros when there are no errors and no empty fields", () => {
    renderWithStore({}, 0);

    expect(screen.getByText(/BULK_IMPORT_ERROR/i)).toBeInTheDocument();
    expect(screen.getByText(/BULK_IMPORT_MISSING_FIELD/i)).toBeInTheDocument();
    expect(screen.getByText(/BULK_IMPORT_EMPTY_FIELD/i)).toBeInTheDocument();
    const items = screen.getAllByText(/\d+/);
    expect(items).toHaveLength(3);
  });

  test("correctly counts required vs invalid/missing errors", () => {
    const errors = {
      row1: {
        colA: "This field is required",
        colB: "Invalid format detected",
        colC: "Value missing in submission",
      },
      row2: {
        colX: "Required value not provided",
        colY: "unexpected value",
      },
    };
    renderWithStore(errors, 2);

    expect(screen.getByText(/BULK_IMPORT_ERROR/i)).toBeInTheDocument();
    expect(screen.getByText(/BULK_IMPORT_MISSING_FIELD/i)).toBeInTheDocument();
    expect(screen.getByText(/BULK_IMPORT_EMPTY_FIELD/i)).toBeInTheDocument();
    const items = screen.getAllByText(/\d+/);
    expect(items).toHaveLength(3);
  });

  test("renders container with correct id and badge classes", () => {
    const errors = {
      r1: { a: "required" },
    };
    renderWithStore(errors, 5);

    const container = document.querySelector("#bulk-import-error-summary-bar");
    expect(container).toBeInTheDocument();
    expect(container).toHaveClass("d-flex", "gap-2", "py-2");

    const badges = container.querySelectorAll(".badge");
    expect(badges.length).toBe(3);
    expect(badges[0]).toHaveClass("bg-danger");
    expect(badges[1]).toHaveClass("bg-danger");
    expect(badges[2]).toHaveClass("bg-primary");
  });

  test("summary bar counts conflicts and unavailable IDs", () => {
    const store = new BulkImportStore();
    store._columnsDef = ["Encounter.sex", "Encounter.catalogNumber"];
    store._spreadsheetData = [
      { "Encounter.sex": "male", "Encounter.catalogNumber": "" },
      { "Encounter.sex": "female", "Encounter.catalogNumber": "" },
      { "Encounter.sex": "", "Encounter.catalogNumber": "x" },
    ];
    store._rawData = store._spreadsheetData.map((row) => ({ ...row }));
    store.setValidationErrors({
      2: { "Encounter.sex": "BULKIMPORT_ERROR_INVALID_REQUIREDFIELD" },
    });
    store.setSubmissionErrors([
      { rowNumber: 0, fieldName: "Encounter.sex", type: "GROUP_CONFLICT" },
      { rowNumber: 1, fieldName: "Encounter.sex", type: "GROUP_CONFLICT" },
      {
        rowNumber: 2,
        fieldName: "Encounter.catalogNumber",
        type: "ID_UNAVAILABLE",
      },
    ]);
    expect(store.errorCellCount).toBe(4);
    expect(store.requiredCellCount).toBe(1);
    render(<ErrorSummaryBar store={store} />);
    const badges = document.querySelectorAll(
      "#bulk-import-error-summary-bar .badge",
    );
    expect(badges[0].textContent.replace(/\s+/g, "")).toBe(
      "BULK_IMPORT_ERROR:3",
    );
    expect(badges[1].textContent.replace(/\s+/g, "")).toBe(
      "BULK_IMPORT_MISSING_FIELD:1",
    );
  });
});
