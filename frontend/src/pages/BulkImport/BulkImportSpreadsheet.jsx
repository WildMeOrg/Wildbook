import React, { useContext } from "react";
import { FormattedMessage } from "react-intl";
import MainButton from "../../components/MainButton";
import * as XLSX from "xlsx";
import { observer } from "mobx-react-lite";
import ThemeContext from "../../ThemeColorProvider";
import ProgressBar from "react-bootstrap/ProgressBar";
import { specifiedColumns, removedColumns } from "./BulkImportConstants";
import BulkImportSeeInstructionsButton from "./BulkImportSeeInstructionsButton";
import {
  boxSuffixOf,
  hasBoxColumns,
  isPhotoSlotColumn,
} from "./bulkImportSlots";
import {
  datePrefixOf,
  dateDisplayMapFor,
  findHeaderCollision,
  formatDate,
  getLatLong,
  hasAnyValue,
  normalizeHeader,
  photoListDisplay,
  speciesDisplay,
  YEAR_COLUMNS,
} from "./bulkImportHeaders";
import {
  GROUP_KEY,
  groupKeyOf,
  isNumericField,
  TEXT_KEY_COLUMNS,
} from "./bulkImportGroups";

const TEXT_BOX_SUFFIXES = ["bbox", "iaClass", "bboxSource"];
const WHOLE_NUMBER_RE = /^\s*[+-]?\d+\s*$/;
const isUnsafeInteger = (v) =>
  typeof v === "number" &&
  Number.isInteger(v) &&
  Math.abs(v) > Number.MAX_SAFE_INTEGER;

export const BulkImportSpreadsheet = observer(({ store }) => {
  const theme = useContext(ThemeContext);

  const CHUNK_SIZE = 5;
  const [isDragging, setIsDragging] = React.useState(false);

  const processFile = (file) => {
    if (!file) return;
    const reader = new FileReader();

    reader.onerror = (error) => {
      alert(`Error reading file: ${error.message}`);
      store.resetSpreadsheet();
    };

    const failParse = (error) => {
      alert(`Error processing file: ${error.message}`);
      store.resetSpreadsheet();
    };

    reader.onload = (e) => {
      try {
        const data = new Uint8Array(e.target.result);
        const workbook = XLSX.read(data, { type: "array" });
        const sheetNames = workbook.SheetNames;

        const sheetStats = sheetNames.map((name) => {
          const ws = workbook.Sheets[name];
          // raw: false reads headers as the cells show them, the same text the
          // object-mode read below uses for its keys
          const arr = XLSX.utils.sheet_to_json(ws, {
            header: 1,
            defval: "",
            raw: false,
          });
          const colCount = arr[0]?.length || 0;
          const rowCount = arr.length - 1;
          return { name, rowCount, colCount, header: arr[0] || [] };
        });

        const totalRows = sheetStats.reduce((sum, s) => sum + s.rowCount, 0);
        const maxCols = Math.max(...sheetStats.map((s) => s.colCount), 0);

        store.setWorksheetInfo(
          sheetNames.length,
          sheetNames,
          maxCols,
          totalRows,
          file.name,
        );

        const hit = findHeaderCollision(sheetStats[0]?.header || []);
        if (hit) {
          throw new Error(
            `Columns "${hit[0]}" and "${hit[1]}" are the same field; keep one.`,
          );
        }

        const firstSheetName = workbook.SheetNames[0];
        const worksheet = workbook.Sheets[firstSheetName];
        const allJsonDataRaw = XLSX.utils.sheet_to_json(worksheet, {
          defval: "",
        });
        const sourceKeys = Object.keys(allJsonDataRaw[0] || {});
        const isCsv = file.name.toLowerCase().endsWith(".csv");
        // keys and IDs are text, never numbers
        const textKeys = sourceKeys.filter((k) =>
          TEXT_KEY_COLUMNS.includes(normalizeHeader(k)),
        );
        // the parser reads a box like "362,285,296,342" as one number with
        // thousands separators (and "00123" as 123); keep the text the cell
        // shows for box columns that hold text, but leave theta a number.
        // In an .xlsx, group keys and IDs are also the text the cell shows.
        const boxKeys = sourceKeys.filter(
          (k) =>
            TEXT_BOX_SUFFIXES.includes(boxSuffixOf(k)) ||
            (!isCsv && textKeys.includes(k)),
        );
        // a whole number past 2^53 (e.g. long millis) loses digits as a JS number: such a
        // cell keeps its text (the CSV's literal characters, the .xlsx cell's displayed
        // text) when that text is a whole number
        const unsafeCells = [];
        allJsonDataRaw.forEach((row, i) =>
          Object.keys(row).forEach((k) => {
            if (isUnsafeInteger(row[k])) unsafeCells.push([i, k]);
          }),
        );
        const keepWholeNumberText = (texts) =>
          unsafeCells.forEach(([i, k]) => {
            const text = texts[i]?.[k];
            if (typeof text === "string" && WHOLE_NUMBER_RE.test(text)) {
              allJsonDataRaw[i][k] = text;
            }
          });
        if (boxKeys.length > 0 || (!isCsv && unsafeCells.length > 0)) {
          const shown = XLSX.utils.sheet_to_json(worksheet, {
            defval: "",
            raw: false,
          });
          allJsonDataRaw.forEach((row, i) =>
            boxKeys.forEach((k) => {
              row[k] = shown[i][k];
            }),
          );
          if (!isCsv) keepWholeNumberText(shown);
        }
        // A CSV's cells as typed: "1/2/2020" and "01/02/2020", or "007", would otherwise
        // be read as dates and numbers. Keys and IDs are always taken as typed; a grouped
        // row takes every column that is not numeric as typed, so "001" and "1" stay
        // different values. Numeric columns keep the parser's numbers. An ungrouped row
        // keeps today's values, and its typed text cells that differ are kept aside
        // (rawLiteral), for the edit that gives the row a key. A CSV with no key or ID
        // column, and no long whole number, is read once, as before.
        const literalByRow = []; // source row -> { header: text as typed }
        if (isCsv && (textKeys.length > 0 || unsafeCells.length > 0)) {
          const literalBook = XLSX.read(data, { type: "array", raw: true });
          const literal = XLSX.utils.sheet_to_json(
            literalBook.Sheets[literalBook.SheetNames[0]],
            { defval: "", raw: false },
          );
          if (literal.length !== allJsonDataRaw.length) {
            throw new Error("The CSV rows could not be read as typed.");
          }
          keepWholeNumberText(literal);
          const types = store.groupTypes || {};
          const typedKeys = sourceKeys.filter((k) => {
            const name = normalizeHeader(k);
            return !isNumericField(name, types) && datePrefixOf(name) === null;
          });
          const keyColumn = textKeys.find(
            (k) => normalizeHeader(k) === GROUP_KEY,
          );
          allJsonDataRaw.forEach((row, i) => {
            textKeys.forEach((k) => {
              row[k] = literal[i][k];
            });
            if (!keyColumn) return;
            if (groupKeyOf({ [GROUP_KEY]: row[keyColumn] }) !== null) {
              typedKeys.forEach((k) => {
                row[k] = literal[i][k];
              });
              return;
            }
            const aside = {};
            typedKeys.forEach((k) => {
              if (literal[i][k] !== row[k]) {
                aside[normalizeHeader(k)] = literal[i][k];
              }
            });
            if (Object.keys(aside).length > 0) literalByRow[i] = aside;
          });
        }
        // whitespace-only rows are dropped here, once, so rawData and
        // spreadsheetData stay index-aligned (and rawLiteral with them)
        const kept = allJsonDataRaw
          .map((row, i) => {
            const normalizedRow = {};
            for (const key in row) {
              const newKey = normalizeHeader(key);
              normalizedRow[newKey] = row[key];
            }
            return { row: normalizedRow, literal: literalByRow[i] };
          })
          .filter(({ row }) => hasAnyValue(row));
        const allJsonData = kept.map(({ row }) => row);
        const rawLiteral = {};
        kept.forEach(({ literal }, i) => {
          if (literal) rawLiteral[i] = literal;
        });
        const processRows = allJsonData.length;

        store.setRawData(allJsonData || []);
        store.setRawLiteral(rawLiteral);
        const processedData = [];
        let currentIndex = 0;

        // a sheet whose rows are all blank still keeps its headers
        const rowKeys =
          allJsonData.length > 0
            ? Object.keys(allJsonData[0])
            : (sheetStats[0]?.header || [])
                .map((h) => String(h ?? ""))
                .filter((h) => h !== "")
                .map(normalizeHeader);
        store.setRawColumns(rowKeys);
        // a sheet with box columns, or with a grouped row, keeps every numbered photo
        // slot (no merge, spec 4.6); a mixed sheet keeps every row's original slot cells
        const boxed = hasBoxColumns(rowKeys, store.indexableFields);
        const grouped = allJsonData.some((r) => groupKeyOf(r) !== null);
        const mediaAssetsCols =
          boxed || grouped ? [] : rowKeys.filter(isPhotoSlotColumn);

        const remaining = rowKeys
          .filter((k) => !specifiedColumns.includes(k))
          .filter((k) => !removedColumns.includes(k))
          .filter((k) => !mediaAssetsCols.includes(k));

        // dates: one display column per prefix (dateDisplayMapFor, the same mapping the
        // store derives from rawColumns). The year entries of specifiedColumns are shown
        // by that map, every other specified column by upload; removedColumns already
        // hides the other date parts, which stay in the source data.
        const dateDisplayMap = dateDisplayMapFor(rowKeys);
        const dateEntries = Object.entries(dateDisplayMap);
        const userUploadedCols = new Set(rowKeys);
        const includedSpecified = specifiedColumns.filter((col) =>
          YEAR_COLUMNS.includes(col)
            ? col in dateDisplayMap
            : userUploadedCols.has(col),
        );
        // the comma-joined photo cell until a row gets a group key
        store.setPhotoSlotsKept(grouped);
        store.setColumnsDef([...includedSpecified, ...remaining]);
        if (
          !store.columnsDef.includes("Encounter.mediaAsset0") &&
          mediaAssetsCols.length > 0
        ) {
          store.columnsDef.unshift("Encounter.mediaAsset0");
          store.rawColumns.unshift("Encounter.mediaAsset0");
        }

        store.applyDynamicValidationRules();

        const processChunk = () => {
          try {
            const chunk = allJsonData.slice(
              currentIndex,
              currentIndex + CHUNK_SIZE,
            );
            const normalizedChunk = chunk.map((row) => {
              const normalizedRow = { ...row };
              const mediaAssets = photoListDisplay(row, mediaAssetsCols);
              if (mediaAssets) {
                normalizedRow["Encounter.mediaAsset0"] = mediaAssets;
              }

              const Encounter_decimalLatitude = getLatLong(
                row["Encounter.decimalLatitude"],
                row["Encounter.decimalLongitude"],
              );
              if (Encounter_decimalLatitude) {
                normalizedRow["Encounter.decimalLatitude"] =
                  Encounter_decimalLatitude;
              }

              const Encounter_latitude = getLatLong(
                row["Encounter.latitude"],
                row["Encounter.longitude"],
              );
              if (Encounter_latitude) {
                normalizedRow["Encounter.latitude"] = Encounter_latitude;
              }

              const Sighting_decimalLatitude = getLatLong(
                row["Sighting.decimalLatitude"],
                row["Sighting.decimalLongitude"],
              );

              if (Sighting_decimalLatitude) {
                normalizedRow["Sighting.decimalLatitude"] =
                  Sighting_decimalLatitude;
              }

              dateEntries.forEach(([displayCol, prefix]) => {
                normalizedRow[displayCol] = formatDate(
                  row[`${prefix}.year`] ?? "",
                  row[`${prefix}.month`] ?? "",
                  row[`${prefix}.day`] ?? "",
                  row[`${prefix}.hour`] ?? "",
                  row[`${prefix}.minutes`] ?? "",
                );
              });

              const genusCombined = speciesDisplay(
                row["Encounter.genus"],
                row["Encounter.specificEpithet"],
              );
              if (genusCombined) {
                normalizedRow["Encounter.genus"] = genusCombined;
              }

              return normalizedRow;
            });

            processedData.push(...normalizedChunk);
            currentIndex += CHUNK_SIZE;

            store.setSpreadsheetUploadProgress(
              Math.min(100, Math.round((currentIndex / processRows) * 100)),
            );
            if (currentIndex < processRows) {
              setTimeout(processChunk, 0);
            } else {
              if (store && store.setSpreadsheetData) {
                store.setSpreadsheetData(processedData);
                store.revalidate();
                store.setActiveStep(2);
              }
            }
          } catch (e) {
            failParse(e);
          }
        };
        processChunk();
      } catch (error) {
        failParse(error);
      }
    };
    reader.readAsArrayBuffer(file);
  };

  // the box capability decides how photo columns are parsed, so wait for site settings
  const settingsReady = store.indexableFields !== null;

  const handleFileUpload = (event) => {
    if (!settingsReady) return;
    store.clearSubmissionErrors();
    const file = event.target.files[0];
    const filename = file?.name || "";
    store.setSpreadsheetFileName(filename);
    store.setSpreadsheetUploadProgress(0);
    if (!file) return;
    processFile(file);
  };

  const handleDragOver = (event) => {
    event.preventDefault();
    setIsDragging(true);
  };
  const handleDragLeave = (event) => {
    event.preventDefault();
    setIsDragging(false);
  };
  const handleDrop = (event) => {
    event.preventDefault();
    setIsDragging(false);
    if (!settingsReady) return;
    const file = event.dataTransfer.files[0];
    if (!file) return;

    const validExtensions = [".csv", ".xlsx"];
    const lowerName = file.name.toLowerCase();
    if (!validExtensions.some((ext) => lowerName.endsWith(ext))) {
      alert("Please upload a valid CSV or XLSX file.");
      return;
    }

    store.setSpreadsheetFileName(file.name);
    store.setSpreadsheetUploadProgress(0);
    processFile(file);
  };

  const handleUploadClick = () => {
    document.getElementById("spreadsheet-input").click();
  };

  return (
    <div className="mt-4" id="bulk-import-spreadsheet">
      <div
        className="d-flex flex-row justify-content-between"
        id="bulk-import-spreadsheet"
      >
        <div>
          <h5 style={{ fontWeight: "600" }}>
            <FormattedMessage id="BULK_IMPORT_UPLOAD_SPREADSHEET" />
          </h5>
          <p>
            <FormattedMessage id="BULK_IMPORT_UPLOAD_SPREADSHEET_DESC_PART1" />
            <FormattedMessage id="BULK_IMPORT_UPLOAD_SPREADSHEET_DESC_PART2" />
          </p>
        </div>
        <BulkImportSeeInstructionsButton store={store} />
      </div>

      {store.spreadsheetUploadProgress === 0 ? (
        <div
          className={`d-flex 
                flex-column 
                align-items-center 
                justify-content-center
                `}
          onDragOver={handleDragOver}
          onDragLeave={handleDragLeave}
          onDrop={handleDrop}
          style={{
            width: "100%",
            height: "300px",
            borderRadius: "10px",
            border: `1px dashed ${theme.primaryColors.primary500}`,
            backgroundColor: isDragging
              ? theme.primaryColors.primary100
              : theme.primaryColors.primary50,
            transition: "background-color 0.3s ease",
          }}
        >
          <input
            type="file"
            id="spreadsheet-input"
            data-testid="spreadsheet-input"
            accept=".csv,.xlsx"
            style={{ display: "none" }}
            onChange={handleFileUpload}
          />
          <MainButton
            id="browse-button"
            backgroundColor={theme.wildMeColors.cyan700}
            color={theme.defaultColors.white}
            noArrow={true}
            style={{ width: "auto", fontSize: "1rem", margin: "0 auto" }}
            onClick={handleUploadClick}
            disabled={!settingsReady}
          >
            <FormattedMessage id="BROWSE" />
          </MainButton>
        </div>
      ) : (
        <div
          className="mt-4 d-flex flex-column "
          style={{
            position: "relative",
            width: "300px",
            backgroundColor: theme.primaryColors.primary50,
            borderRadius: "10px",
            overflow: "hidden",
          }}
        >
          <div
            id="close-button"
            onClick={() => {
              store.resetSpreadsheet();
            }}
            className="position-absolute bg-white rounded-circle d-flex align-items-center justify-content-center shadow-sm border"
            style={{
              top: "20px",
              right: "10px",
              cursor: "pointer",
              zIndex: 10,
              height: 25,
              width: 25,
            }}
          >
            <i
              style={{
                color: theme.primaryColors.primary500,
                WebkitTextStroke: "0.5px " + theme.primaryColors.primary500,
              }}
              className="bi bi-x-lg"
            ></i>
          </div>
          <div className="d-flex flex-row align-items-center ps-3 pt-1">
            <svg
              xmlns="http://www.w3.org/2000/svg"
              x="0px"
              y="0px"
              width="50"
              height="50"
              viewBox="0 0 50 50"
            >
              <path
                fill="#4CAF50"
                d="M41,10H25v28h16c0.553,0,1-0.447,1-1V11C42,10.447,41.553,10,41,10z"
              ></path>
              <path
                fill="#FFF"
                d="M32 15H39V18H32zM32 25H39V28H32zM32 30H39V33H32zM32 20H39V23H32zM25 15H30V18H25zM25 25H30V28H25zM25 30H30V33H25zM25 20H30V23H25z"
              ></path>
              <path fill="#2E7D32" d="M27 42L6 38 6 10 27 6z"></path>
              <path
                fill="#FFF"
                d="M19.129,31l-2.411-4.561c-0.092-0.171-0.186-0.483-0.284-0.938h-0.037c-0.046,0.215-0.154,0.541-0.324,0.979L13.652,31H9.895l4.462-7.001L10.274,17h3.837l2.001,4.196c0.156,0.331,0.296,0.725,0.42,1.179h0.04c0.078-0.271,0.224-0.68,0.439-1.22L19.237,17h3.515l-4.199,6.939l4.316,7.059h-3.74V31z"
              ></path>
            </svg>
            <span>{store.spreadsheetFileName} </span>
          </div>
          <ProgressBar
            now={store.spreadsheetUploadProgress}
            variant="info"
            label={
              store.spreadsheetUploadProgress === 100 ? (
                <FormattedMessage id="COMPLETE" />
              ) : (
                `${store.spreadsheetUploadProgress}%`
              )
            }
            style={{
              height: "10px",
              // marginTop: "10px",
              borderRadius: " 0  0 10px 10px",
              backgroundColor: theme.primaryColors.primary50,
            }}
          >
            <div
              className="progress-bar"
              role="progressbar"
              style={{
                width: `${store.spreadsheetUploadProgress}%`,
                backgroundColor: theme.primaryColors.primary500,
              }}
            />
          </ProgressBar>
        </div>
      )}

      <div className="mt-3">
        {store.spreadsheetUploadProgress === 100 ? (
          <FormattedMessage id="BULK_IMPORT_SPREADSHEET_UPLOAD_COMPLETE" />
        ) : store.spreadsheetUploadProgress !== 0 ? (
          `${store.spreadsheetUploadProgress}%`
        ) : null}
      </div>

      <div className="d-flex flex-row justify-content-between mt-4 mb-4">
        <MainButton
          id="previous-button"
          onClick={() => store.setActiveStep(0)}
          backgroundColor={theme.wildMeColors.cyan700}
          color={theme.defaultColors.white}
          noArrow={true}
          style={{ width: "auto", fontSize: "1rem" }}
        >
          <FormattedMessage id="PREVIOUS" />
        </MainButton>
        <MainButton
          id="next-button"
          onClick={() => store.setActiveStep(2)}
          backgroundColor={theme.wildMeColors.cyan700}
          disabled={store.spreadsheetUploadProgress !== 100}
          color={theme.defaultColors.white}
          noArrow={true}
          style={{ width: "auto", fontSize: "1rem" }}
        >
          <FormattedMessage id="NEXT" />
        </MainButton>
      </div>
    </div>
  );
});
