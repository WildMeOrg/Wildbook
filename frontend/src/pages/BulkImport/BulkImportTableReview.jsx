import React from "react";
import { observer } from "mobx-react-lite";
import EditableDataTable from "./EditableDataTable";
import { useContext } from "react";
import ThemeContext from "../../ThemeColorProvider";
import { FormattedMessage } from "react-intl";
import MainButton from "../../components/MainButton";
import { BulkImportImageUploadInfo } from "./BulkImportImageUploadInfo";
import { BulkImportSpreadsheetUploadInfo } from "./BulkImportSpreadsheetUploadInfo";
import BulkImportSeeInstructionsButton from "./BulkImportSeeInstructionsButton";
import ErrorSummaryBar from "./BulkImportErrorSummaryBar";
import { useIntl } from "react-intl";
import { boxSuffixOf, isPhotoSlotColumn } from "./bulkImportSlots";
import { isReadyToImport } from "./bulkImportReady";

// the server's reason for a photo or box error (e.g. "box 1000,0,296,342 exceeds image
// 1152x768") says what to fix in the spreadsheet, since those cells cannot be edited here
const boxReason = (error) => {
  const field = error?.fieldName || "";
  if (!boxSuffixOf(field) && !isPhotoSlotColumn(field)) return null;
  if (typeof error?.details !== "string") return null;
  return error.details.replace(/^[\w.$]+Exception:\s*/, "");
};

export const BulkImportTableReview = observer(({ store }) => {
  const intl = useIntl();
  const theme = useContext(ThemeContext);
  // the server issues no grid cell shows; the others are on their cells
  const unplaced = store.unplacedServerIssues || [];
  const hasSubmissionErrors = unplaced.length > 0;
  let tableErrors = [];
  let rowErrors = [];
  const renderErrorCode = (code) =>
    intl.formatMessage({
      id: `BULK_IMPORT_ERROR_${code}`,
      defaultMessage: code,
    });

  if (hasSubmissionErrors) {
    rowErrors = unplaced.filter((e) => typeof e.rowNumber === "number");

    tableErrors = unplaced.filter((e) => typeof e.rowNumber !== "number");
  }
  return (
    <div className="mt-4" id="bulk-import-table-review">
      <div>
        <div>
          <div className="d-flex flex-row justify-content-between">
            <div>
              <h5 style={{ fontWeight: "600" }}>
                <FormattedMessage id="BULK_IMPORT_TABLE_REVIEW" />
              </h5>
              <p>
                <FormattedMessage id="BULK_IMPORT_TABLE_REVIEW_DESC" />
              </p>
            </div>
            <BulkImportSeeInstructionsButton store={store} />
          </div>
        </div>
      </div>
      <div className="d-flex flex-row ">
        <BulkImportImageUploadInfo store={store} />
        <BulkImportSpreadsheetUploadInfo store={store} />
      </div>

      {store.missingRequiredColumns.length > 0 && (
        <div className="text-danger mt-3">
          <strong>
            <FormattedMessage
              id="BULK_IMPORT_MISSING_REQUIRED_COLUMNS"
              defaultMessage="Required fields missing: "
            />
          </strong>
          {store.missingRequiredColumns.join(",")}
        </div>
      )}

      {store.hasNoDataRows && (
        <div className="text-danger mt-3">
          <FormattedMessage id="BULK_IMPORT_NO_DATA_ROWS" />
        </div>
      )}

      {(store.conflictingHeaders || []).map((headers) => (
        <div className="text-danger mt-3" key={headers.join()}>
          <FormattedMessage
            id="BULKIMPORT_ERROR_INVALID_SYNONYMFIELDS"
            values={{ list: headers.join(", ") }}
          />
        </div>
      ))}

      <EditableDataTable store={store} />
      <ErrorSummaryBar store={store} />

      <div
        id="buttons"
        className="d-flex flex-row justify-content-between mt-4 mb-4"
      >
        <MainButton
          id="table-review-previous-button"
          onClick={() => {
            store.setActiveStep(1);
          }}
          backgroundColor={theme.wildMeColors.cyan700}
          color={theme.defaultColors.white}
          noArrow={true}
          style={{ width: "auto", fontSize: "1rem" }}
        >
          <FormattedMessage id="PREVIOUS" />
        </MainButton>
        <MainButton
          id="table-review-next-button"
          onClick={() => {
            store.setActiveStep(3);
          }}
          disabled={!isReadyToImport(store)}
          backgroundColor={theme.wildMeColors.cyan700}
          color={theme.defaultColors.white}
          noArrow={true}
          style={{ width: "auto", fontSize: "1rem", marginLeft: "auto" }}
        >
          <FormattedMessage id="NEXT" />
        </MainButton>
      </div>
      {hasSubmissionErrors && (
        <div className="alert alert-danger">
          <strong>
            <FormattedMessage
              id="SUBMISSION_ISSUE_HEADER"
              defaultMessage="There are some issues with your submission:"
            />
          </strong>

          {unplaced.length > 0 && (
            <ul>
              {tableErrors.map((error, index) => {
                const name =
                  error.fieldNames?.length > 0
                    ? error.fieldNames?.join(", ")
                    : error.fieldName
                      ? error.fieldName
                      : error?.filename || "Unknown";
                return (
                  <li key={index}>
                    {renderErrorCode(error?.type)}: {name}
                  </li>
                );
              })}
              {rowErrors.map((error, index) => {
                const reason = boxReason(error);
                const name =
                  error?.fieldNames?.length > 0
                    ? error?.fieldNames?.join(", ")
                    : error.fieldName;
                return (
                  <li key={index}>
                    <FormattedMessage id="ROW" /> {Number(error.rowNumber) + 1}:{" "}
                    {renderErrorCode(error.type)} {": "}
                    {name}
                    {reason && ` (${reason})`}
                  </li>
                );
              })}
            </ul>
          )}
        </div>
      )}
    </div>
  );
});
