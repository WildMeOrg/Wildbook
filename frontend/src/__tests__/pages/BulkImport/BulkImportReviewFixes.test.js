import React from "react";
import { act, fireEvent, screen, waitFor } from "@testing-library/react";
import { autorun } from "mobx";
import * as XLSX from "xlsx";
import { BulkImportSpreadsheet } from "../../../pages/BulkImport/BulkImportSpreadsheet";
import BulkImportStore from "../../../pages/BulkImport/BulkImportStore";
import { isReadyToImport } from "../../../pages/BulkImport/bulkImportReady";
import { renderWithProviders } from "../../../utils/utils";
import { GROUP_TABLES } from "../../../__fixtures__/bulkImportGroupSettings";
import { CAPABLE, startImport } from "../../../__fixtures__/bulkImportUpload";

const mockSubmit = jest.fn();
jest.mock("../../../models/bulkImport/usePostBulkImport", () => ({
  __esModule: true,
  default: () => ({ submit: mockSubmit, isLoading: false }),
}));
jest.mock("@flowjs/flow.js", () =>
  jest.fn().mockImplementation(() => ({
    opts: { query: {} },
    assignBrowse: jest.fn(),
    on: jest.fn(),
    files: [],
  })),
);
jest.mock("antd/es/tree-select", () => {
  const TreeSelect = () => <div data-testid="tree-select" />;
  TreeSelect.displayName = "TreeSelect";
  return TreeSelect;
});

const A0 = "Encounter.mediaAsset0";
const KEY = "Encounter.groupKey";
const GENUS = "Encounter.genus";
const EPITHET = "Encounter.specificEpithet";
const YEAR = "Encounter.year";
const MONTH = "Encounter.month";
const DAY = "Encounter.day";
const LOC = "Encounter.locationID";
const IACLASS = `${A0}.iaClass`;

jest.setTimeout(30000);

// the real parser on a real .xlsx; cells keep their types, so text cells stay text
const uploadXlsx = async (aoa, format) => {
  const store = new BulkImportStore();
  store.setIndexableFields([...CAPABLE, "Encounter.mediaAsset#.iaClass"]);
  // the site's field tables: a grouped row's year is read as Java reads it
  store.setGroupTables(GROUP_TABLES);
  store.setValidSpecies(["Panthera leo", "Giraffa giraffa giraffa"]);
  store.setValidLocationIDs(["L1"]);
  store._uploadedImages = ["a.jpg", "b.jpg"];
  const ws = XLSX.utils.aoa_to_sheet(aoa);
  if (format) format(ws);
  const wb = XLSX.utils.book_new();
  XLSX.utils.book_append_sheet(wb, ws, "S");
  const buf = XLSX.write(wb, { type: "array", bookType: "xlsx" });
  const view = renderWithProviders(<BulkImportSpreadsheet store={store} />);
  fireEvent.change(screen.getByTestId("spreadsheet-input"), {
    target: { files: [new File([buf], "sheet.xlsx")] },
  });
  await waitFor(() => expect(store.spreadsheetUploadProgress).toBe(100));
  view.unmount();
  store.revalidate();
  return store;
};

describe("species and dates are sent as the review page shows them", () => {
  beforeEach(() => {
    mockSubmit.mockReset();
    mockSubmit.mockResolvedValue({ status: 200, data: {} });
  });

  test.each([
    ["spaces around both names", "Panthera ", " leo ", "Panthera", "leo"],
    ["both names in the genus", "Panthera leo", null, "Panthera", "leo"],
    [
      "a subspecies",
      "Giraffa",
      " giraffa giraffa",
      "Giraffa",
      "giraffa giraffa",
    ],
  ])("%s", async (_, genus, epithet, sentGenus, sentEpithet) => {
    const store = await uploadXlsx([
      [A0, GENUS, EPITHET, YEAR, LOC],
      ["a.jpg", genus, epithet, 2020, "L1"],
    ]);
    expect(store.validationErrors).toEqual({});
    const { at } = await startImport(store, mockSubmit);
    expect(at(0, GENUS)).toBe(sentGenus);
    expect(at(0, EPITHET)).toBe(sentEpithet);
    // only what is sent changes
    expect(store.rawData[0][GENUS]).toBe(genus);
  });

  test("both names in the genus of a sheet with no epithet column", async () => {
    const store = await uploadXlsx([
      [A0, GENUS, YEAR, LOC],
      ["a.jpg", "Panthera leo", 2020, "L1"],
    ]);
    const row = store.submittableRows[0];
    expect([row[GENUS], row[EPITHET]]).toEqual(["Panthera", "leo"]);
    expect(store.submittableColumns).toContain(EPITHET);
  });

  test("a whole date in the year cell, and date parts with spaces", async () => {
    const store = await uploadXlsx([
      [A0, GENUS, EPITHET, YEAR, MONTH, DAY, LOC],
      ["a.jpg", "Panthera", "leo", "2020-03-05", null, null, "L1"],
      ["b.jpg", "Panthera", "leo", " 2020", 3, "5 ", "L1"],
    ]);
    expect(store.validationErrors).toEqual({});
    const { at } = await startImport(store, mockSubmit);
    [0, 1].forEach((r) =>
      expect([YEAR, MONTH, DAY].map((f) => at(r, f))).toEqual([2020, 3, 5]),
    );
  });

  test("clean cells and a date that does not parse are left as uploaded", async () => {
    const store = await uploadXlsx([
      [A0, GENUS, EPITHET, YEAR, MONTH, LOC],
      ["a.jpg", "Panthera", "leo", "2020", 3, "L1"],
      ["b.jpg", "Panthera", "leo", "spring", 3, "L1"],
    ]);
    const [clean, bad] = store.submittableRows;
    expect([clean[YEAR], clean[MONTH]]).toEqual(["2020", 3]);
    expect([bad[YEAR], bad[MONTH]]).toEqual(["spring", 3]);
    expect(store.validationErrors[1][YEAR]).toBeTruthy();
  });

  test("a grouped row's species names are trimmed; its other cells are sent as uploaded", async () => {
    const store = await uploadXlsx([
      [KEY, A0, GENUS, EPITHET, YEAR, LOC],
      ["G", "a.jpg", "Panthera ", " leo", " 2020", "L1"],
      [null, "b.jpg", "Panthera ", " leo", " 2020", "L1"],
    ]);
    // the group check rejects the date text; the species is fine
    expect(Object.keys(store.validationErrors)).toEqual(["0"]);
    expect(Object.keys(store.validationErrors[0])).toEqual([YEAR]);
    const [grouped, ungrouped] = store.submittableRows;
    [grouped, ungrouped].forEach((row) =>
      expect([row[GENUS], row[EPITHET]]).toEqual(["Panthera", "leo"]),
    );
    expect(grouped[YEAR]).toBe(" 2020");
    expect(ungrouped[YEAR]).toBe(2020);
  });

  test("picking the species a grouped row already shows splits it into its two cells", async () => {
    const store = await uploadXlsx([
      [KEY, A0, GENUS, EPITHET, YEAR, LOC],
      ["G", "a.jpg", "Panthera leo", null, 2020, "L1"],
    ]);
    expect(isReadyToImport(store)).toBe(false);
    store.updateCellValue(0, GENUS, "Panthera leo");
    store.revalidate();
    const { [GENUS]: genus, [EPITHET]: epithet } = store.rawData[0];
    expect([genus, epithet]).toEqual(["Panthera", "leo"]);
    expect(isReadyToImport(store)).toBe(true);
  });

  test("picking the shown species again clears its server issue only when it changed a cell", async () => {
    const store = await uploadXlsx([
      [A0, GENUS, EPITHET, YEAR, LOC],
      ["a.jpg", "Panthera", "leo", 2020, "L1"],
    ]);
    const issue = { rowNumber: 0, fieldName: GENUS, type: "INVALID_VALUE" };
    store.setSubmissionErrors([issue]);
    expect(store.updateCellValue(0, GENUS, "Panthera leo")).toBe(false);
    expect(store.submissionErrors).toEqual([issue]);
  });
});

describe("server issues that no edit can clear do not lock the page", () => {
  const boxed = () =>
    uploadXlsx([
      [A0, `${A0}.bbox`, IACLASS, GENUS, EPITHET, YEAR, LOC],
      ["a.jpg", "1,2,30,40", "lion_old", "Panthera", "leo", 2020, "L1"],
    ]);

  test("a rejected box class is shown, and Next still works", async () => {
    const store = await boxed();
    expect(isReadyToImport(store)).toBe(true);
    const issue = { rowNumber: 0, fieldName: IACLASS, type: "INVALID_VALUE" };
    store.setSubmissionErrors([issue]);
    expect(store.isCellEditable(IACLASS)).toBe(false);
    expect(store.validationErrors[0][IACLASS].issues).toEqual([issue]);
    expect(store.errorCellCount).toBe(1);
    expect(isReadyToImport(store)).toBe(true);
  });

  test("a mounted page follows the change from blocked to ready", async () => {
    const store = await boxed();
    const seen = [];
    const stop = autorun(() => seen.push(isReadyToImport(store)));
    const onLocation = { rowNumber: 0, fieldName: LOC, type: "INVALID_VALUE" };
    const onClass = { rowNumber: 0, fieldName: IACLASS, type: "INVALID_VALUE" };
    act(() => store.setSubmissionErrors([onLocation, onClass]));
    expect(seen.at(-1)).toBe(false);
    act(() => store.setSubmissionErrors([onClass]));
    expect(seen.at(-1)).toBe(true);
    stop();
  });

  test("after a real 400 on a box class, Start Import can be clicked again with the skip option", async () => {
    const store = await boxed();
    const issue = { rowNumber: 0, fieldName: IACLASS, type: "INVALID_VALUE" };
    mockSubmit.mockReset();
    mockSubmit.mockRejectedValueOnce({
      response: { status: 400, data: { errors: [issue] } },
    });
    mockSubmit.mockResolvedValue({ status: 200, data: {} });
    await startImport(store, mockSubmit);
    expect(store.submissionErrors).toEqual([issue]);
    store.setSkipIdentification(true);
    await startImport(store, mockSubmit);
    expect(mockSubmit.mock.calls[1][6]).toBe(true);
    expect(store.submissionErrors).toEqual([]);
  });

  test("an issue on an editable cell still blocks", async () => {
    const store = await boxed();
    store.setSubmissionErrors([
      { rowNumber: 0, fieldName: LOC, type: "INVALID_VALUE" },
    ]);
    expect(isReadyToImport(store)).toBe(false);
  });

  test("a local error on a read-only cell still blocks", async () => {
    const store = await uploadXlsx([
      [A0, `${A0}.bbox`, IACLASS, GENUS, EPITHET, YEAR, LOC],
      ["a.jpg", "not a box", "lion", "Panthera", "leo", 2020, "L1"],
    ]);
    expect(store.isCellEditable(`${A0}.bbox`)).toBe(false);
    expect(isReadyToImport(store)).toBe(false);
  });

  test("uploading a file the server did not find clears that report only", async () => {
    const store = await uploadXlsx([
      [A0, GENUS, EPITHET, YEAR, LOC],
      ["a.jpg", "Panthera", "leo", 2020, "L1"],
      ["b.jpg", "Panthera", "leo", 2020, "L1"],
    ]);
    const missing = (rowNumber, name) => ({
      rowNumber,
      fieldName: A0,
      type: "REQUIRED_VALUE",
      details: `org.ecocean.api.bulk.BulkValidatorException: file '${name}' not found in uploaded files`,
    });
    const [a, b] = [missing(0, "a.jpg"), missing(1, "b.jpg")];
    store.setSubmissionErrors([a, b]);
    expect(isReadyToImport(store)).toBe(false);
    store.dropImageIssues("a.jpg");
    expect(store.submissionErrors).toEqual([b]);
  });
});

describe("numeric group keys of an .xlsx", () => {
  const sheet = (k1, k2, format) =>
    uploadXlsx(
      [
        [KEY, A0, GENUS, EPITHET, YEAR, LOC],
        [k1, "a.jpg", "Panthera", "leo", 2020, "L1"],
        [k2, "b.jpg", "Panthera", "leo", 2020, "L1"],
      ],
      format,
    );
  const keys = (store) => store.rawData.map((r) => r[KEY]);

  test("long numbers shown in E-notation stay different keys", async () => {
    const store = await sheet(202401150001, 202401150002);
    expect(keys(store)).toEqual(["202401150001", "202401150002"]);
    expect(store.groups.membersByKey.size).toBe(2);
  });

  test("so do numbers, whole or not, in cells formatted as scientific", async () => {
    const scientific = (ws) => {
      ws.A2.z = "0.00E+00";
      ws.A3.z = "0.00E+00";
    };
    expect(keys(await sheet(123456, 123457, scientific))).toEqual([
      "123456",
      "123457",
    ]);
    expect(
      keys(await sheet(202401150001.25, 202401150001.5, scientific)),
    ).toEqual(["202401150001.25", "202401150001.5"]);
    // General format also rounds a long decimal, with no E-notation
    expect(
      keys(
        await sheet(2024011500, 2024011500.25, (ws) => {
          ws.A2.z = "0.00E+00";
        }),
      ),
    ).toEqual(["2024011500", "2024011500.25"]);
    const noLeadingZero = await sheet(0.121, 0.124, (ws) => {
      ws.A2.z = "#.00";
      ws.A3.z = "#.00";
    });
    expect(keys(noLeadingZero)).toEqual(["0.121", "0.124"]);
  });

  test("a number too long to read exactly is refused; the same key as text is not", async () => {
    const alertSpy = jest.spyOn(window, "alert").mockImplementation(() => {});
    const store = new BulkImportStore();
    store.setIndexableFields(CAPABLE);
    const ws = XLSX.utils.aoa_to_sheet([
      [KEY, A0],
      [20240115000100000, "a.jpg"],
    ]);
    const wb = XLSX.utils.book_new();
    XLSX.utils.book_append_sheet(wb, ws, "S");
    const buf = XLSX.write(wb, { type: "array", bookType: "xlsx" });
    const view = renderWithProviders(<BulkImportSpreadsheet store={store} />);
    fireEvent.change(screen.getByTestId("spreadsheet-input"), {
      target: { files: [new File([buf], "sheet.xlsx")] },
    });
    await waitFor(() =>
      expect(alertSpy).toHaveBeenCalledWith(
        expect.stringContaining(`"${KEY}" has a number too long`),
      ),
    );
    expect(store.spreadsheetData).toEqual([]);
    alertSpy.mockRestore();
    view.unmount();
    const text = await sheet("20240115000100001", "20240115000100002");
    expect(keys(text)).toEqual(["20240115000100001", "20240115000100002"]);
  });

  test("other keys are still the text the cell shows", async () => {
    const store = await sheet(7, "1E5", (ws) => {
      ws.A2.z = "000";
    });
    expect(keys(store)).toEqual(["007", "1E5"]);
  });
});
