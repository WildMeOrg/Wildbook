import React, { useEffect } from "react";
import { observer } from "mobx-react-lite";
import { FormattedMessage, useIntl } from "react-intl";
import { useContext, useCallback } from "react";
import ThemeContext from "../../ThemeColorProvider";
import MainButton from "../../components/MainButton";
import usePostBulkImport from "../../models/bulkImport/usePostBulkImport";
import { v4 as uuidv4 } from "uuid";
import { reaction } from "mobx";
import SuccessModal from "./BulkImportSuccessModal";
import { useState } from "react";
import dayjs from "dayjs";
import FailureModal from "./BulkImportFailureModal";
import { Suspense, lazy } from "react";
import { isReadyToImport } from "./bulkImportReady";

const TreeSelect = lazy(() => import("antd/es/tree-select"));

function findNodeByValue(treeData, value) {
  for (const node of treeData) {
    if (node.value === value) return node;
    if (node.children) {
      const found = findNodeByValue(node.children, value);
      if (found) return found;
    }
  }
  return null;
}

function getAllDescendantValues(node) {
  let res = [];
  if (node.children) {
    for (const child of node.children) {
      res.push(child.value);
      res = res.concat(getAllDescendantValues(child));
    }
  }
  return res;
}

export const BulkImportSetLocation = observer(({ store }) => {
  const theme = useContext(ThemeContext);
  const intl = useIntl();
  const { submit, isLoading } = usePostBulkImport();
  const submissionId = store.submissionId || uuidv4();
  const [showSuccessModal, setShowSuccessModal] = useState(false);
  const [showFailureModal, setShowFailureModal] = useState(false);
  const [lastEditedDate, setLastEditedDate] = useState(
    dayjs().format("YYYY-MM-DD"),
  );

  useEffect(() => {
    const disposer = reaction(
      () => store.spreadsheetData.map((row) => row["Encounter.locationID"]),
      (locationIDs) => {
        // a cell's ID as text, whether the sheet gave a number or a string
        const uniqueIDs = Array.from(
          new Set(
            locationIDs
              .map((id) => (id == null ? "" : String(id)))
              .filter((id) => id.length > 0),
          ),
        );

        const allIDs = new Set();
        uniqueIDs.forEach((id) => {
          allIDs.add(id);
          const node = findNodeByValue(store.locationIDOptions, id);
          if (node) {
            getAllDescendantValues(node).forEach((childId) =>
              allIDs.add(childId),
            );
          }
        });

        store.setLocationID(Array.from(allIDs));
      },
      { fireImmediately: true },
    );
    return () => disposer();
  }, [store.locationIDOptions]);

  const handleChange = (checkedValues, _labelList, extra) => {
    const newSet = new Set(store.locationID);
    const { triggerValue, checked } = extra;

    const node = findNodeByValue(store.locationIDOptions, triggerValue);

    if (checked) {
      newSet.add(triggerValue);
      if (node?.children) {
        getAllDescendantValues(node).forEach((v) => newSet.add(v));
      }
    } else {
      newSet.delete(triggerValue);
      if (node?.children) {
        getAllDescendantValues(node).forEach((v) => newSet.delete(v));
      }
    }
    store.setLocationID(Array.from(newSet));
  };

  const handleStartImport = useCallback(async () => {
    // a message the response body carries ({errors: "..."} or {message}), else null
    const messageOf = (data) =>
      [data?.errors, data?.message].find(
        (m) => typeof m === "string" && m !== "",
      ) ?? null;
    // A 400 is the server's verdict on this submit: its issue list replaces the shown one
    // (empty when it sends none) and any message it carries is shown on its own. Any other
    // failure (another status, no response) says nothing about the sheet: the issues stay
    // and the message is shown. submissionErrors never holds a string.
    const showRejection = (data) => {
      store.setSubmissionErrors(Array.isArray(data?.errors) ? data.errors : []);
      store.setSubmissionTransportError(messageOf(data));
      setShowFailureModal(true);
    };
    const showFailure = (data, fallback) => {
      store.setSubmissionTransportError(messageOf(data) ?? fallback);
      setShowFailureModal(true);
    };
    // nothing is cleared before the request: a transport failure keeps the issues shown
    try {
      const result = await submit(
        submissionId,
        store.submittableColumns,
        store.submittableRows,
        store.spreadsheetFileName,
        store.locationID,
        store.skipDetection,
        store.skipIdentification,
      );
      if (result?.status === 200) {
        store.clearSubmissionErrors();
        localStorage.removeItem("BulkImportStore");
        localStorage.setItem(
          "lastBulkImportTask",
          result?.data?.bulkImportId || submissionId,
        );
        setLastEditedDate(dayjs().format("YYYY-MM-DD"));
        setShowSuccessModal(true);
      } else {
        console.error("Bulk import failed with unexpected status:", result);
        showFailure(null, "Unexpected error during import");
      }
    } catch (err) {
      const data = err.response?.data;
      if (
        err.response?.status === 409 &&
        data?.errors?.[0]?.type === "DUPLICATE_IMPORT"
      ) {
        store.setSubmissionTransportError(
          intl.formatMessage({ id: "BULK_IMPORT_ALREADY_SUBMITTED" }),
        );
        setShowFailureModal(true);
        return;
      }
      // Axios rejects every non-2xx response, so a 400's issue list arrives here
      if (err.response?.status === 400) {
        showRejection(data);
        return;
      }
      showFailure(
        data,
        err?.message || "An unexpected error occurred during import",
      );
    }
  });

  return (
    <div className="d-flex flex-column mt-4" id="bulk-import-set-location">
      <h5>
        <FormattedMessage id="BULK_IMPORT_SET_LOCATION" />
      </h5>
      <p>
        <FormattedMessage id="BULK_IMPORT_SET_LOCATION_DESC" />
      </p>
      <div
        style={{
          width: "500px",
          maxWidth: "100%",
        }}
      >
        <Suspense fallback={<div>Loading location picker...</div>}>
          <TreeSelect
            id="location-tree-select"
            treeData={store.locationIDOptions}
            value={store.locationID}
            treeCheckable
            treeCheckStrictly
            showCheckedStrategy="SHOW_ALL"
            treeNodeFilterProp="value"
            treeLine
            showSearch
            size="large"
            allowClear
            style={{ width: "100%" }}
            placeholder="Select locations"
            dropdownStyle={{ maxHeight: "500px", zIndex: 9999 }}
            onChange={handleChange}
          />
        </Suspense>
      </div>

      <div className="d-flex flex-row justify-content-between mt-4">
        <MainButton
          id="set-location-previous-button"
          onClick={() => {
            store.setActiveStep(2);
          }}
          backgroundColor={theme.wildMeColors.cyan700}
          color={theme.defaultColors.white}
          noArrow={true}
          style={{
            width: "auto",
            fontSize: "1rem",
            marginTop: "auto",
          }}
        >
          {isLoading ? (
            <FormattedMessage id="LOADING" defaultMessage="Loading..." />
          ) : (
            <FormattedMessage id="PREVIOUS" />
          )}
        </MainButton>
        <div
          className="d-flex flex-column "
          style={{ width: "300px", marginLeft: "auto" }}
        >
          {store.unboxedPhotoCount > 0 && (
            <div
              className="alert alert-warning mt-3 mb-0"
              id="unboxed-photos-warning"
            >
              <FormattedMessage
                id="BULKIMPORT_UNBOXED_PHOTOS_WARNING"
                values={{ count: store.unboxedPhotoCount }}
              />
            </div>
          )}
          <div className="form-check mt-3">
            <input
              className="form-check-input"
              type="checkbox"
              id="skipDetection"
              checked={store.skipDetection}
              onChange={(e) => store.setSkipDetection(e.target.checked)}
            />
            <label className="form-check-label" htmlFor="skipDetection">
              <FormattedMessage
                id="SKIP_DETECTION_AND_ID"
                defaultMessage="Skip Detection and Identification"
              />
            </label>
          </div>

          <div className="form-check mt-2">
            <input
              className="form-check-input"
              type="checkbox"
              id="skipDetectionAndID"
              checked={store.skipIdentification}
              onChange={(e) => store.setSkipIdentification(e.target.checked)}
            />
            <label className="form-check-label" htmlFor="skipDetectionAndID">
              <FormattedMessage
                id="SKIP_ONLY_IDENTIFICATION"
                defaultMessage="Skip only identification"
              />
            </label>
          </div>

          <MainButton
            id="start-bulk-import-button"
            onClick={() => {
              handleStartImport();
            }}
            disabled={isLoading || !isReadyToImport(store)}
            backgroundColor={theme.wildMeColors.cyan700}
            color={theme.defaultColors.white}
            noArrow={true}
            style={{
              width: "auto",
              fontSize: "1rem",
              marginRight: "auto",
            }}
          >
            {isLoading ? (
              <FormattedMessage id="LOADING" defaultMessage="Loading..." />
            ) : (
              <FormattedMessage id="START_BULK_IMPORT" />
            )}
          </MainButton>
        </div>
      </div>
      <SuccessModal
        show={showSuccessModal}
        onHide={() => setShowSuccessModal(false)}
        fileName={store.spreadsheetFileName}
        submissionId={submissionId}
        lastEdited={lastEditedDate}
      />
      <FailureModal
        show={showFailureModal}
        onHide={() => {
          store.setActiveStep(2);
          window.scrollTo(0, document.body.scrollHeight);
          setShowFailureModal(false);
        }}
        errorMessage={store.submissionTransportError ?? store.submissionErrors}
      />
    </div>
  );
});
