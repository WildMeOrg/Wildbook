import React, { useState, useEffect, useRef, useMemo } from "react";
import {
  tableHeaderMapping,
  columnsUseSelectCell,
} from "./BulkImportConstants";
import { throttle } from "lodash";
import { FormattedMessage } from "react-intl";

import {
  useReactTable,
  getCoreRowModel,
  getPaginationRowModel,
  flexRender,
} from "@tanstack/react-table";
import { observer } from "mobx-react-lite";
import { useSiteSettings } from "../../SiteSettingsContext";
import SelectCell from "../../components/SelectCell";
import BulkImportApplyToAllRowsModal from "./BulkImportApplyToAllRowsModal";
import { isPhotoSlotColumn } from "./bulkImportSlots";

const EditableCell = observer(
  ({ store, value, rowIndex, columnId, setColId, setColValue }) => {
    const selectOptions = useMemo(() => {
      return store.getOptionsForSelectCell(columnId);
    }, [columnId, store]);
    const selectValue = useMemo(() => {
      if (
        value === null ||
        value === undefined ||
        String(value).trim() === ""
      ) {
        return null;
      }
      return { value, label: String(value) };
    }, [value]);

    const [showDetail, setShowDetail] = useState(false);
    // the text being typed stays in the cell (never in the store, so a draft saved while
    // typing never holds a display value its raw cells lack); a blur or Enter commits it,
    // display and raw cells together, when it differs from the text the cell had on focus
    const [typed, setTyped] = useState(null);
    const focusValueRef = useRef(null);
    const commit = (e) => {
      const newValue = e.target.value;
      const changed = newValue !== focusValueRef.current;
      focusValueRef.current = newValue;
      setTyped(null);
      if (!changed) return;
      // revalidate on every change, also when nothing was written (e.g. date text that
      // does not parse, or text typed back to what the raw cells hold)
      store.updateCellValue(rowIndex, columnId, newValue);
      store.revalidate();
      if (columnId === "Encounter.submitterID") {
        setColId(columnId);
        setColValue(newValue);
        store.setApplyToAllRowModalShow(true);
      }
    };

    // photo and per-photo cells of a sheet that keeps photo slots are fixed in the
    // spreadsheet, not here; the date cell next to a millis column is edited in the file too
    const readOnly = !store.isCellEditable(columnId);
    const useSelectCell = !readOnly && columnsUseSelectCell.includes(columnId);

    const renderInput = () => {
      if (useSelectCell) {
        return (
          <SelectCell
            options={selectOptions}
            value={selectValue}
            setColId={setColId}
            setColValue={setColValue}
            store={store}
            columnId={columnId}
            rowIndex={rowIndex}
            error={!!store.validationErrors?.[rowIndex]?.[columnId]}
          />
        );
      } else {
        return (
          <input
            type="text"
            className={`form-control form-control-sm rounded ${store.validationErrors?.[rowIndex]?.[columnId] ? "is-invalid" : ""}`}
            value={typed ?? store.spreadsheetData?.[rowIndex]?.[columnId] ?? ""}
            title={value}
            readOnly={readOnly}
            onFocus={(e) => {
              focusValueRef.current = e.target.value;
            }}
            onKeyDown={(e) => {
              if (e.key === "Enter") {
                e.preventDefault();
                commit(e);
              }
            }}
            onChange={(e) => setTyped(e.target.value)}
            onBlur={commit}
            style={{ minWidth: "100px", maxWidth: "250px" }}
          />
        );
      }
    };

    return (
      <div>
        {renderInput()}
        {!!store.validationErrors?.[rowIndex]?.[columnId] &&
          (() => {
            const rawError = store.validationErrors[rowIndex][columnId];
            const isMediaAsset = isPhotoSlotColumn(columnId);

            // a photo cell can also carry a group error ({ id, values })
            if (!isMediaAsset || typeof rawError === "object") {
              if (typeof rawError === "object" && rawError.id) {
                // a server file error names the cell's photos the server could not use
                const badFiles = new Set(
                  (rawError.issues || [])
                    .filter((issue) => issue.type === "INVALID_IMAGE")
                    .map((issue) => issue.filename),
                );
                const badNames =
                  isMediaAsset && badFiles.size > 0 && store.photoNames
                    ? store
                        .photoNames(value, rowIndex)
                        .filter((name) => badFiles.has(name))
                    : [];
                return (
                  <div
                    className="invalid-feedback"
                    style={{ whiteSpace: "normal" }}
                  >
                    {rawError.field && (
                      <strong>{`${rawError.field}: `}</strong>
                    )}
                    <FormattedMessage
                      id={rawError.id}
                      defaultMessage={rawError.id}
                      values={rawError.values}
                    />
                    {badNames.length > 0 && (
                      <ul className="list-unstyled mb-0 ps-3">
                        {badNames.map((name, idx) => (
                          <li key={idx}>{name}</li>
                        ))}
                      </ul>
                    )}
                  </div>
                );
              }
              return (
                <div
                  className="invalid-feedback"
                  style={{ whiteSpace: "normal" }}
                >
                  <FormattedMessage id={rawError} defaultMessage={rawError} />
                </div>
              );
            }
            const missingText = rawError.replace(/^MISSING/, "");
            const verbatim = store.photoCellVerbatim
              ? store.photoCellVerbatim(rowIndex)
              : store.isBoxedSheet;
            const missingList = verbatim
              ? [missingText] // one exact filename, commas included
              : missingText
                  .split(",")
                  .map((name) => name.trim())
                  .filter(Boolean);

            return (
              <div
                className="invalid-feedback"
                style={{ whiteSpace: "normal" }}
              >
                <div>
                  <FormattedMessage id="BULKIMPORT_ERROR_INVALID_MISSINGIMAGES" />{" "}
                  {missingList.length}
                  <button
                    type="button"
                    className="btn btn-link btn-sm p-0 ms-2"
                    onClick={() => setShowDetail(!showDetail)}
                  >
                    {showDetail ? (
                      <i className="bi bi-chevron-up"></i>
                    ) : (
                      <i className="bi bi-chevron-down"></i>
                    )}
                  </button>
                </div>
                {showDetail && (
                  <ul className="list-unstyled mb-0 ps-3 ">
                    {missingList.map((img, idx) => (
                      <li key={idx}>{img}</li>
                    ))}
                  </ul>
                )}
              </div>
            );
          })()}
        {!!store.validationWarnings?.[rowIndex]?.[columnId] && (
          <div
            className="text-warning small mt-1"
            style={{ whiteSpace: "normal" }}
          >
            {(() => {
              const warning = store.validationWarnings[rowIndex][columnId];
              return typeof warning === "object" ? (
                <FormattedMessage id={warning.id} values={warning.values} />
              ) : (
                <FormattedMessage id={warning} />
              );
            })()}
          </div>
        )}
      </div>
    );
  },
);

export const DataTable = observer(({ store }) => {
  const data = store.spreadsheetData || [];
  const columnsDef = store.columnsDef || [];
  const { data: siteData } = useSiteSettings();
  const minimalFields = siteData?.bulkImportMinimalFields || {};
  const validLocationIDs = siteData?.locationData.locationID || [];
  const validSubmitterIDs = siteData?.users?.map((user) => user.username) || [];
  const validSpecies = siteData?.siteTaxonomies || [];
  const validCountryIDs = siteData?.country || [];
  const validStates = siteData?.encounterState || [];
  const synonymFields = siteData?.bulkImportFieldNameSynonyms || [];
  const validSex = siteData?.sex || ["male", "female"];
  const validLifeStages = siteData?.lifeStage || [];
  const validLivingStatus = siteData?.livingStatus || [];
  const validBehavior = siteData?.behavior || [];
  const LabeledKeywordAllowedKeys =
    Object.keys(siteData?.labeledKeywordAllowedValues || {}) || [];
  const LabeledKeywordAllowedPairs = siteData?.labeledKeywordAllowedValues;
  const [columnPinning, setColumnPinning] = useState({
    left: ["rowNumber", columnsDef[0] || ""],
    right: [],
  });

  const [colId, setColId] = useState("");
  const [colValue, setColValue] = useState("");

  const extractAllValues = (treeData) => {
    const values = [];
    const traverse = (nodes) => {
      nodes.forEach((node) => {
        values.push(node.value);
        if (node.children && node.children.length > 0) {
          traverse(node.children);
        }
      });
    };
    traverse(treeData);
    return values;
  };

  store.setMinimalFields(minimalFields);
  store.setValidLocationIDs(
    extractAllValues(store.convertToTreeData(validLocationIDs)),
  );
  store.setLocationIDOptions(store.convertToTreeData(validLocationIDs));
  store.setValidSubmitterIDs(validSubmitterIDs);
  store.setValidSpecies(validSpecies.map((species) => species.scientificName));
  store.setValidCountryIDs(validCountryIDs);
  store.setValidStates(validStates);
  store.setSynonymFields(synonymFields);
  store.setGroupTables({
    aliases: siteData?.bulkImportFieldAliases,
    sameTarget: siteData?.bulkImportSameTargetFields,
    millis: siteData?.bulkImportDateMillisFields,
    calendar: siteData?.bulkImportDateCalendarFields,
    measurementNames: siteData?.measurement,
  });
  store.setValidSex(validSex);
  store.setValidLifeStages(validLifeStages);
  store.setValidLivingStatus(validLivingStatus);
  store.setValidBehavior(validBehavior);
  store.setLabeledKeywordAllowedKeys(LabeledKeywordAllowedKeys);
  store.setLabeledKeywordAllowedPairs(LabeledKeywordAllowedPairs);
  store.setValidViewpoints(siteData?.annotationViewpoint);
  store.setMatchableClasses(siteData?.bulkImportMatchableClasses);

  useEffect(() => {
    if (!siteData) return;
    const timeout = setTimeout(() => {
      store.revalidate();
    }, 500);

    return () => clearTimeout(timeout);
  }, [siteData]);

  // a finished upload can fix (or not) a missing-photo error: the whole sheet is checked
  // again, so the photo errors other checks give (repeated photo, cap, no photo) stay
  const revalidateAfterUpload = useRef(
    throttle(() => store.revalidate(), 2000),
  ).current;

  useEffect(() => {
    revalidateAfterUpload();
  }, [store.uploadedImages.length]);

  const columns = useMemo(() => {
    const colDefs = columnsDef.map((col) => ({
      header: tableHeaderMapping[col] || col,
      accessorKey: col,
      cell: ({ row }) => {
        const rowIndex = row.index;
        const value = store.spreadsheetData?.[rowIndex]?.[col] ?? "";
        const error = store.validationErrors?.[rowIndex]?.[col] ?? "";

        return (
          <EditableCell
            store={store}
            value={value}
            error={error}
            rowIndex={rowIndex}
            columnId={col}
            setColId={setColId}
            setColValue={setColValue}
          />
        );
      },
    }));

    colDefs.unshift({
      id: "rowNumber",
      header: "#",
      cell: ({ row }) => <div className="text-center">{row.index + 1}</div>,
    });

    return colDefs;
  }, [columnsDef, store.spreadsheetData, store.validationErrors]);

  const rowNumberColumn = {
    id: "rowNumber",
    header: "#",
    cell: ({ row }) => <div className="text-center">{row.index + 1}</div>,
  };
  columns.unshift(rowNumberColumn);

  const table = useReactTable({
    data,
    columns,
    columnResizeMode: "onChange",
    columnResizeDirection: "ltr",
    state: { columnPinning },
    onColumnPinningChange: setColumnPinning,
    defaultColumn: {
      enableResizing: true,
      size: 150,
      minSize: 50,
      maxSize: 500,
    },
    getCoreRowModel: getCoreRowModel(),
    getPaginationRowModel: getPaginationRowModel(),
    initialState: {
      pagination: {
        pageIndex: 0,
        pageSize: 10,
      },
      columnPinning: columnPinning,
    },
  });

  const pageCount = table.getPageCount();
  const currentPage = table.getState().pagination.pageIndex;

  return (
    <div
      className="p-3 border rounded shadow-sm bg-white mt-4"
      style={{
        overflowY: "auto",
      }}
      id="editable-data-table"
    >
      <BulkImportApplyToAllRowsModal
        store={store}
        columnId={colId}
        newValue={colValue}
      />

      <div className="table-responsive">
        <table
          className="table table-bordered table-hover table-sm"
          style={{
            maxHeight: "500px",
            overflowY: "auto",
            tableLayout: "auto",
            width: "max-content",
          }}
        >
          <thead className="table-light">
            {table.getHeaderGroups().map((headerGroup) => (
              <tr key={headerGroup.id}>
                {headerGroup.headers.map((header) => {
                  return (
                    <th
                      key={header.id}
                      className="text-capitalize position-relative text-center align-middle"
                      style={{
                        width: header.getSize(),
                      }}
                    >
                      {flexRender(
                        header.column.columnDef.header,
                        header.getContext(),
                      )}

                      {header.column.getCanResize() && (
                        <div
                          onMouseDown={header.getResizeHandler()}
                          onTouchStart={header.getResizeHandler()}
                          className="resizer"
                          style={{
                            position: "absolute",
                            right: 0,
                            top: 0,
                            width: "6px",
                            height: "100%",
                            cursor: "col-resize",
                            userSelect: "none",
                            touchAction: "none",
                            zIndex: 1,
                          }}
                        />
                      )}
                    </th>
                  );
                })}
              </tr>
            ))}
          </thead>

          <tbody>
            {table.getRowModel().rows.map((row) => (
              <tr key={row.id}>
                {row.getVisibleCells().map((cell) => (
                  <td key={cell.id}>
                    {flexRender(cell.column.columnDef.cell, cell.getContext())}
                  </td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
        <p className="text-muted small mb-4">
          <FormattedMessage
            id="REQUIRED_FIELD_NOTE"
            defaultMessage="* denotes required fields"
          />
          <br />
          <FormattedMessage
            id="APPLY_TO_ALL_ROWS_NOTE"
            defaultMessage="+ denotes change can apply to all rows for this column"
          />
        </p>
      </div>

      <nav className="d-flex justify-content-between align-items-center mt-3">
        <div>
          <FormattedMessage
            id="SHOWING_PAGE_INFO"
            defaultMessage="Showing page {current} of {total}"
            values={{
              current: <strong>{currentPage + 1}</strong>,
              total: <strong>{pageCount}</strong>,
            }}
          />
        </div>

        <ul
          className="pagination pagination-sm mb-0"
          style={{
            flexWrap: "wrap",
            maxWidth: "100%",
            overflow: "auto",
          }}
        >
          <li
            className={`page-item ${!table.getCanPreviousPage() ? "disabled" : ""}`}
          >
            <button className="page-link" onClick={() => table.previousPage()}>
              <FormattedMessage id="PREV" />
            </button>
          </li>

          {Array.from({ length: pageCount }).map((_, i) => (
            <li
              key={i}
              className={`page-item ${i === currentPage ? "active" : ""}`}
            >
              <button
                className={`page-link ${store.errorPages.has(i) ? "bg-danger text-white" : ""}`}
                onClick={() => table.setPageIndex(i)}
              >
                {i + 1}
              </button>
            </li>
          ))}

          <li
            className={`page-item ${!table.getCanNextPage() ? "disabled" : ""}`}
          >
            <button className="page-link" onClick={() => table.nextPage()}>
              <FormattedMessage id="NEXT" />
            </button>
          </li>
        </ul>
      </nav>
    </div>
  );
});

export default DataTable;
