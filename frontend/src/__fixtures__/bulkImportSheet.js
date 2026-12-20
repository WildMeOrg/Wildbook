import { runInAction } from "mobx";

// Gives a store a sheet without parsing one: its raw rows (copied) and, when given, its
// grid columns and source headers. The grid (store.spreadsheetData) is derived from these.
export const setSheet = (store, rows, { columns, rawColumns } = {}) =>
  runInAction(() => {
    store._rawData = rows.map((row) => ({ ...row }));
    if (columns) store._columnsDef = columns;
    if (rawColumns) store._rawColumns = rawColumns;
  });
