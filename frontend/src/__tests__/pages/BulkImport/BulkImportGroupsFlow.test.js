import React from "react";
import fs from "fs";
import path from "path";
import { act } from "@testing-library/react";
import usePostBulkImport from "../../../models/bulkImport/usePostBulkImport";
import { useSiteSettings } from "../../../SiteSettingsContext";
import { BulkImportTableReview } from "../../../pages/BulkImport/BulkImportTableReview";
import { renderWithProviders } from "../../../utils/utils";
import { startImport, uploadCsv } from "../../../__fixtures__/bulkImportUpload";
import {
  SPECIES,
  groupSiteData,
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
jest.mock("../../../SiteSettingsContext", () => ({
  useSiteSettings: jest.fn(),
}));
jest.mock("antd/es/tree-select", () => {
  const TreeSelect = () => <div data-testid="tree-select" />;
  TreeSelect.displayName = "TreeSelect";
  return TreeSelect;
});

const submitMock = jest.fn();

// the real parser, as on the page, with the page's site settings and both photos uploaded
const parse = async (csv, rows) => {
  const store = groupStore();
  store._uploadedImages = ["a.jpg", "b.jpg"];
  await uploadCsv(csv, rows, store, { unmount: true });
  return store;
};

// every test parses through the real spreadsheet step, slow on a loaded build
jest.setTimeout(30000);

beforeEach(() => {
  submitMock.mockReset();
  submitMock.mockResolvedValue({ status: 200, data: { bulkImportId: "b1" } });
  usePostBulkImport.mockReturnValue({ submit: submitMock, isLoading: false });
  useSiteSettings.mockReturnValue({ data: groupSiteData() });
  localStorage.clear();
});

test("splitGroupParsesToReviewWithoutErrors", async () => {
  const store = await parse(
    "Encounter.groupKey,Encounter.mediaAsset0,Encounter.genus,Encounter.specificEpithet," +
      "Encounter.decimalLatitude,Encounter.decimalLongitude,Encounter.year,Encounter.month," +
      "Encounter.locationID\n" +
      "G1,a.jpg,Megaptera,,45,,2020,,L1\n" +
      "g1,b.jpg,,novaeangliae,,-122,,3,\n",
    2,
  );
  expect(store._validspecies).toContain(SPECIES);
  expect(store.validateSpreadsheet().errors).toEqual({});
  store.revalidate();
  const { fieldNames, rows } = await startImport(store, submitMock);
  expect(fieldNames).toEqual(store.submittableColumns);
  // the file's own cells: text as typed, numeric columns as the parser's numbers
  expect(rows).toEqual([
    {
      "Encounter.groupKey": "G1",
      "Encounter.mediaAsset0": "a.jpg",
      "Encounter.genus": "Megaptera",
      "Encounter.specificEpithet": "",
      "Encounter.decimalLatitude": 45,
      "Encounter.decimalLongitude": "",
      "Encounter.year": 2020,
      "Encounter.month": "",
      "Encounter.locationID": "L1",
    },
    {
      "Encounter.groupKey": "g1",
      "Encounter.mediaAsset0": "b.jpg",
      "Encounter.genus": "",
      "Encounter.specificEpithet": "novaeangliae",
      "Encounter.decimalLatitude": "",
      "Encounter.decimalLongitude": -122,
      "Encounter.year": "",
      "Encounter.month": 3,
      "Encounter.locationID": "",
    },
  ]);
});

test("mixedPrefixDateGroupReachesNext", async () => {
  const store = await parse(
    "Encounter.groupKey,Encounter.mediaAsset0,Encounter.genus,Encounter.specificEpithet," +
      "Encounter.year,Sighting.month,Encounter.locationID\n" +
      "G1,a.jpg,Megaptera,novaeangliae,2020,,L1\n" +
      "G1,b.jpg,,,,3,\n",
    2,
  );
  expect(store.dateDisplayMap).toEqual({
    "Encounter.year": "Encounter",
    "Sighting.year": "Sighting",
  });
  expect(store.validateSpreadsheet().errors).toEqual({});
  jest.useFakeTimers();
  try {
    renderWithProviders(<BulkImportTableReview store={store} />);
    act(() => jest.advanceTimersByTime(500));
  } finally {
    jest.useRealTimers();
  }
  expect(store.validationErrors).toEqual({});
  expect(document.getElementById("table-review-next-button")).toBeEnabled();
});

// the worked example in the field-reference doc must be a sheet the page accepts
test("fieldReferenceExampleIsValid", async () => {
  const doc = fs.readFileSync(
    path.resolve(
      __dirname,
      "../../../../../docs/bulk-import-groupkey-field-reference.md",
    ),
    "utf8",
  );
  const csv = doc.match(/```csv\n([\s\S]*?)```/)[1];
  expect(csv.split("\n").filter(Boolean).length).toBe(5);
  const store = groupStore();
  store._uploadedImages = [
    "photo-a1-1.jpg",
    "photo-a1-2.jpg",
    "photo-b2-1.jpg",
    "photo-b2-2.jpg",
  ];
  await uploadCsv(csv, 4, store, { unmount: true });
  expect(store.validateSpreadsheet().errors).toEqual({});
  store.revalidate();
  expect(store.validationErrors).toEqual({});
});
