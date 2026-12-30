/* global expect */
import React from "react";
import { act, fireEvent, screen, waitFor } from "@testing-library/react";
import { BulkImportSpreadsheet } from "../pages/BulkImport/BulkImportSpreadsheet";
import BulkImportStore from "../pages/BulkImport/BulkImportStore";
import { BulkImportSetLocation } from "../pages/BulkImport/BulkImportSetLocation";
import { renderWithProviders } from "../utils/utils";

// site settings' indexable fields that allow photo slots and boxes
export const CAPABLE = ["Encounter.mediaAsset#", "Encounter.mediaAsset#.bbox"];

// a store whose site settings allow photo slots and boxes
export const boxStore = () => {
  const store = new BulkImportStore();
  store.setIndexableFields(CAPABLE);
  return store;
};

// parses a CSV through the real spreadsheet step and waits for the parse to finish
// (progress 100) with that many rows; unmount: true removes the spreadsheet step after
export const uploadCsv = async (
  csv,
  rows = 1,
  store = boxStore(),
  { unmount = false } = {},
) => {
  const view = renderWithProviders(<BulkImportSpreadsheet store={store} />);
  fireEvent.change(screen.getByTestId("spreadsheet-input"), {
    target: { files: [new File([csv], "sheet.csv", { type: "text/csv" })] },
  });
  await waitFor(
    () => {
      expect(store.spreadsheetUploadProgress).toBe(100);
      expect(store.spreadsheetData.length).toBe(rows);
    },
    { timeout: 5000 },
  );
  if (unmount) view.unmount();
  return store;
};

// clicks Start Import on the location step, as the page does, and returns what the
// page handed to usePostBulkImport().submit; the calling test file mocks that hook so
// its submit is submitMock, and mocks antd/es/tree-select
export const startImport = async (store, submitMock) => {
  const view = renderWithProviders(<BulkImportSetLocation store={store} />);
  const button = screen.getByText(/START_BULK_IMPORT/).closest("button");
  expect(button).toBeEnabled();
  const before = submitMock.mock.calls.length;
  await act(async () => {
    fireEvent.click(button);
  });
  expect(submitMock.mock.calls.length).toBe(before + 1);
  const [, fieldNames, rows] = submitMock.mock.calls[before];
  view.unmount();
  return { fieldNames, rows, at: (r, f) => rows[r][f] };
};
