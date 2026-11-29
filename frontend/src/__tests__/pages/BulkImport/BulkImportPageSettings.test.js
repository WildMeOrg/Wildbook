import React from "react";
import { act, render } from "@testing-library/react";
import BulkImport from "../../../pages/BulkImport/BulkImport";
import useGetBulkImportTask from "../../../models/bulkImport/useGetBulkImportTask";
import { useSiteSettings } from "../../../SiteSettingsContext";
import { isReadyToImport } from "../../../pages/BulkImport/bulkImportReady";
import {
  INDEXABLE,
  groupSiteData,
} from "../../../__fixtures__/bulkImportGroupSettings";

// the page's own store (a real one), kept for the test to read
let mockPageStore;
jest.mock("../../../pages/BulkImport/BulkImportStore", () => {
  const actual = jest.requireActual(
    "../../../pages/BulkImport/BulkImportStore",
  );
  const Real = actual.default;
  return {
    __esModule: true,
    ...actual,
    default: function BulkImportStore(...args) {
      mockPageStore = new Real(...args);
      return mockPageStore;
    },
  };
});
jest.mock("../../../models/bulkImport/useGetBulkImportTask");
jest.mock("../../../SiteSettingsContext", () => ({
  useSiteSettings: jest.fn(),
}));
jest.mock("../../../pages/BulkImport/BulkImportImageUpload", () => ({
  BulkImportImageUpload: () => null,
}));
jest.mock("../../../pages/BulkImport/BulkImportUploadProgress", () => ({
  BulkImportUploadProgress: () => null,
}));
jest.mock("../../../pages/BulkImport/BulkImportSpreadsheet", () => ({
  BulkImportSpreadsheet: () => null,
}));
jest.mock("../../../pages/BulkImport/BulkImportTableReview", () => ({
  BulkImportTableReview: () => null,
}));
jest.mock("../../../pages/BulkImport/BulkImportSetLocation", () => ({
  BulkImportSetLocation: () => null,
}));
jest.mock("../../../pages/BulkImport/BulkImportContinueModal", () => ({
  BulkImportContinueModal: () => null,
}));
jest.mock("../../../pages/BulkImport/BulkImportUnfinishedTaskModal", () => ({
  BulkImportUnfinishedTaskModal: () => null,
}));
jest.mock("../../../pages/BulkImport/BulkImportInstructionsModal", () => {
  const Modal = () => null;
  Modal.displayName = "BulkImportInstructionsModal";
  return Modal;
});
jest.mock("../../../pages/BulkImport/BulkImportDraftSavedIndicator", () => {
  const Indicator = () => null;
  Indicator.displayName = "DraftSaveIndicator";
  return Indicator;
});

const KEY = "Encounter.groupKey";
const QUALITY = "Encounter.quality0";
const COLUMNS = [
  KEY,
  "Encounter.year",
  "Encounter.genus",
  "Encounter.specificEpithet",
  "Encounter.locationID",
  "Encounter.mediaAsset0",
  QUALITY,
];

beforeEach(() => {
  localStorage.clear();
  useGetBulkImportTask.mockReturnValue({ task: null });
});

// a settings refresh that changes what a sheet is checked against: the page validates a
// sheet already there once, after the field tables and templates are published, so the
// readiness Next and Start Import read follows the new settings both ways
test("a settings refresh revalidates a sheet against the published templates, both ways", () => {
  useSiteSettings.mockReturnValue({ data: groupSiteData() });
  const view = render(<BulkImport />);
  act(() => {
    mockPageStore._uploadedImages = ["a.jpg"];
    mockPageStore.setParsedSheet({
      rawData: [
        {
          [KEY]: "G1",
          "Encounter.year": 2020,
          "Encounter.genus": "Megaptera",
          "Encounter.specificEpithet": "novaeangliae",
          "Encounter.locationID": "L1",
          "Encounter.mediaAsset0": "a.jpg",
          [QUALITY]: "0.5",
        },
      ],
      rawLiteral: {},
      rawColumns: COLUMNS,
      columnsDef: COLUMNS,
      photoSlotsKept: true,
    });
    mockPageStore.revalidate();
  });
  expect(mockPageStore.validationErrors).toEqual({});
  expect(isReadyToImport(mockPageStore)).toBe(true);

  // the quality template is removed from the site's indexable fields
  useSiteSettings.mockReturnValue({
    data: groupSiteData({
      bulkImportIndexableFields: INDEXABLE.filter(
        (f) => f !== "Encounter.quality#",
      ),
    }),
  });
  view.rerender(<BulkImport refresh={1} />);
  expect(mockPageStore.validationErrors[0][QUALITY]).toEqual(
    expect.objectContaining({ id: "BULKIMPORT_ERROR_GROUP_UNKNOWN_COLUMN" }),
  );
  expect(isReadyToImport(mockPageStore)).toBe(false);

  // and added back
  useSiteSettings.mockReturnValue({ data: groupSiteData() });
  view.rerender(<BulkImport refresh={2} />);
  expect(mockPageStore.validationErrors).toEqual({});
  expect(isReadyToImport(mockPageStore)).toBe(true);
});
