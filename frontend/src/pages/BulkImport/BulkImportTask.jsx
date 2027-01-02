import React, { useState, useContext, useEffect } from "react";
import {
  Container,
  Row,
  Col,
  Breadcrumb,
  Button,
  Spinner,
} from "react-bootstrap";
import { FormattedMessage, useIntl } from "react-intl";
import { FaImage } from "react-icons/fa";
import useGetBulkImportTask from "../../models/bulkImport/useGetBulkImportTask";
import { ProgressCard } from "../../components/ProgressCard";
import ThemeColorContext from "../../ThemeColorProvider";
import InfoAccordion from "../../components/InfoAccordion";
import SimpleDataTable from "../../components/SimpleDataTable";
import { Modal } from "react-bootstrap";
import { Suspense, lazy } from "react";
import { useSiteSettings } from "../../SiteSettingsContext";
import axios from "axios";
import MainButton from "../../components/MainButton";
import { individualUrl, occurrenceUrl } from "../../utils/recordUrls";
import convertToTreeData from "../../utils/converToTreeData";
import { useLocalObservable, observer } from "mobx-react-lite";
import { BulkImportTaskStore } from "./BulkImportTaskStore";

const TreeSelect = lazy(() => import("antd/es/tree-select"));

// image file names shown before the rest collapse behind "+N more" (#1795)
const VISIBLE_FILENAMES = 3;

// supplied boxes replace detection (detectionStatus "skipped"), so identification can still run
export const detectionDone = (iaSummary) =>
  iaSummary?.detectionStatus === "complete" ||
  iaSummary?.annotationsImported === true;

const BulkImportTask = observer(() => {
  const intl = useIntl();
  const theme = useContext(ThemeColorContext);
  const [showError, setShowError] = useState(false);
  const taskId = new URLSearchParams(window.location.search).get("id");
  const { task, isLoading, error, refetch } = useGetBulkImportTask(taskId);
  const { data: siteData } = useSiteSettings();
  const [userRoles, setUserRoles] = useState(null);
  const store = useLocalObservable(() => new BulkImportTaskStore());
  const [rowsPerPage, setRowsPerPage] = useState(10);
  const [searchText, setSearchText] = useState("");
  const [isDeleting, setIsDeleting] = useState(false);
  const [isSendingToIdentification, setIsSendingToIdentification] =
    useState(false);
  const previousLocationID = task?.matchingLocations || [];
  const importFailed = task?.status === "failed";
  const importErrors = Array.isArray(task?.errors)
    ? task.errors.map((err) => err?.details).filter(Boolean)
    : [];
  const canSendToIdentification =
    (userRoles?.includes("admin") || userRoles?.includes("researcher")) &&
    !!store.locationIDString &&
    task?.status === "complete" &&
    detectionDone(task?.iaSummary);

  const fetchData = async () => {
    const response = await axios.get("/api/v3/user");
    setUserRoles(response.data.roles || []);
  };

  useEffect(() => {
    fetchData();
  }, []);

  useEffect(() => {
    if (!siteData?.locationData?.locationID) return;
    const options = convertToTreeData(siteData?.locationData?.locationID) || [];
    store.setOptions(options);
  }, [siteData, store]);

  useEffect(() => {
    if (!store.locationOptions.length) return;
    if (!previousLocationID?.length) return;
    if (store.locationID.length) return;
    store.initFromPrevious(previousLocationID);
  }, [store, store.locationOptions.length, previousLocationID?.join?.(",")]);

  useEffect(() => {
    if (error?.message || importFailed) {
      setShowError(true);
    }
  }, [error, importFailed]);

  if (isLoading) {
    return (
      <div className="d-flex justify-content-center p-5">
        <Spinner animation="border" />
      </div>
    );
  }

  const deleteTask = async () => {
    if (!task?.id) return;
    if (isDeleting) return;

    const confirmed = window.confirm(
      intl.formatMessage({ id: "BULK_IMPORT_DELETE_TASK_CONFIRM" }),
    );
    if (!confirmed) return;

    setIsDeleting(true);
    try {
      const res = await fetch(`/api/v3/bulk-import/${task.id}`, {
        method: "DELETE",
      });

      if (res.status === 409) {
        throw new Error(
          intl.formatMessage({ id: "BULK_IMPORT_TASK_DELETE_RUNNING" }),
        );
      }
      if (!res.ok) {
        const text = await res.text();
        throw new Error(text || `HTTP ${res.status}`);
      }

      alert(intl.formatMessage({ id: "BULK_IMPORT_TASK_DELETED" }));
      window.location.href = "/react/";
    } catch (err) {
      console.error("Failed to delete import task:", err);
      alert(
        intl.formatMessage(
          { id: "BULK_IMPORT_TASK_DELETE_ERROR" },
          { error: err.message || "" },
        ),
      );
      setIsDeleting(false);
    }
  };

  const tableData =
    task?.encounters?.map((item) => {
      const taskArray =
        task?.iaSummary?.statsAnnotations?.encounterTaskInfo?.[item.id] || [];
      // Issue #1744: keep every per-annotation match task of this encounter
      // (an encounter can hold several matched annotations, e.g. body + part).
      // only well-formed [taskId, status, class] tuples, so search matches
      // exactly what the Class cell shows
      const classArray = Array.isArray(taskArray)
        ? taskArray.filter((arr) => Array.isArray(arr) && arr.length === 3)
        : [];
      return {
        encounterID: item.id,
        encounterDate: item.date,
        user: item.submitter?.displayName || "-",
        occurrenceID: item.occurrenceId || "-",
        individualID: item.individualId || "-",
        individualName: item.individualDisplayName || item.individualId || "-",
        imageCount: item.numberMediaAssets,
        imageFilenames: Array.isArray(item.mediaAssetFilenames)
          ? item.mediaAssetFilenames
          : [],
        class: classArray,
        createdMillis: item.createdMillis || "-",
      };
    }) || [];

  const sortedTableData = tableData
    ?.sort((a, b) => {
      return new Date(a.createdMillis) - new Date(b.createdMillis);
    })
    .map((item, index) => ({
      tableID: index + 1,
      ...item,
    }));

  // Case-insensitive match on the text shown in each row (including file
  // names collapsed under "+N more"). Rows keep their original "#" number.
  const searchTerm = searchText.trim().toLowerCase();
  const filteredTableData = searchTerm
    ? sortedTableData.filter((row) =>
        [
          row.encounterID,
          row.encounterDate,
          row.user,
          row.occurrenceID,
          row.individualID,
          row.individualName,
          ...row.imageFilenames,
          ...row.class.flatMap((arr) => [arr[1], arr[2]]),
        ].some((value) =>
          String(value ?? "")
            .toLowerCase()
            .includes(searchTerm),
        ),
      )
    : sortedTableData;

  const columns = [
    {
      name: "#",
      cell: (row) => row.tableID,
      selector: (row) => row.tableID,
    },
    {
      name: "Encounter ID",
      selector: (row) => row.encounterID,
      cell: (row) =>
        row.encounterID ? (
          <a
            href={`/encounters/encounter.jsp?number=${row.encounterID}`}
            target="_blank"
            rel="noreferrer"
          >
            {row.encounterID}
          </a>
        ) : (
          "-"
        ),
    },
    {
      name: "Encounter Date",
      cell: (row) => row.encounterDate,
      selector: (row) => row.encounterDate,
    },
    {
      name: "User",
      cell: (row) => row.user,
      selector: (row) => row.user,
    },
    {
      name: "Sighting",
      cell: (row) =>
        row.occurrenceID !== "-" ? (
          <a
            href={occurrenceUrl(row.occurrenceID)}
            target="_blank"
            rel="noreferrer"
          >
            {row.occurrenceID}
          </a>
        ) : (
          "-"
        ),
      selector: (row) => row.occurrenceID,
    },
    {
      name: "Individual ID",
      selector: (row) => row.individualName,
      cell: (row) =>
        row.individualName !== "-" ? (
          <a
            href={individualUrl(row.individualID)}
            target="_blank"
            rel="noreferrer"
          >
            {row.individualName}
          </a>
        ) : (
          "-"
        ),
    },
    {
      name: intl.formatMessage({
        id: "BULK_IMPORT_TASK_IMAGE_FILE_NAME",
        defaultMessage: "Image File Name",
      }),
      selector: (row) => row.imageFilenames.join(", "),
      cell: (row) => {
        if (row.imageFilenames.length === 0) return "-";
        if (row.imageFilenames.length === 1) {
          return <span className="text-break">{row.imageFilenames[0]}</span>;
        }
        // Long names wrap over several lines, so give each its own bullet;
        // stacked plain lines read as one long name. Past the first few,
        // the rest collapse so one big encounter can't swamp the table.
        const listItems = (names) =>
          names.map((filename, index) => (
            <li key={`${index}-${filename}`} className="mb-1">
              {filename}
            </li>
          ));
        const shown = row.imageFilenames.slice(0, VISIBLE_FILENAMES);
        const hidden = row.imageFilenames.slice(VISIBLE_FILENAMES);
        return (
          <div className="text-break my-1">
            <ul className="ps-3 mb-0">{listItems(shown)}</ul>
            {hidden.length > 0 && (
              <details>
                <summary>
                  {intl.formatMessage(
                    {
                      id: "BULK_IMPORT_TASK_MORE_FILE_NAMES",
                      defaultMessage: "+{count} more",
                    },
                    { count: hidden.length },
                  )}
                </summary>
                <ul className="ps-3 mb-0">{listItems(hidden)}</ul>
              </details>
            )}
          </div>
        );
      },
    },
    {
      name: "Image Count",
      cell: (row) => row.imageCount,
      selector: (row) => row.imageCount,
    },
    {
      name: "Class",
      selector: (row) => row.class,
      cell: (row) => {
        // row.class holds only well-formed [taskId, status, class] tuples
        const tuples = row.class;
        if (tuples.length === 0) return "-";
        return (
          <div className="d-flex flex-column">
            {tuples.map((arr) => (
              <a
                key={arr[0]}
                href={`/react/match-results?taskId=${arr[0]}`}
                target="_blank"
                rel="noreferrer"
              >
                {arr[2]} {": "}
                {arr[1]}
              </a>
            ))}
          </div>
        );
      },
    },
  ];

  const ExcelIcon = () => (
    <svg
      xmlns="http://www.w3.org/2000/svg"
      width="30"
      height="30"
      viewBox="0 0 100 100"
      stroke="#979593"
      strokeMiterlimit="10"
      strokeWidth="2"
      fill="white"
    >
      <path
        stroke="#979593"
        d="M67.1716,7H27c-1.1046,0-2,0.8954-2,2v78 c0,1.1046,0.8954,2,2,2h58c1.1046,0,2-0.8954,2-2V26.8284c0-0.5304-0.2107-1.0391-0.5858-1.4142L68.5858,7.5858 C68.2107,7.2107,67.702,7,67.1716,7z"
      />
      <path
        fill="none"
        stroke="#979593"
        d="M67,7v18c0,1.1046,0.8954,2,2,2h18"
      />
      <path
        fill="#C8C6C4"
        d="M51 61H41v-2h10c.5523 0 1 .4477 1 1l0 0C52 60.5523 51.5523 61 51 61zM51 55H41v-2h10c.5523 0 1 .4477 1 1l0 0C52 54.5523 51.5523 55 51 55zM51 49H41v-2h10c.5523 0 1 .4477 1 1l0 0C52 48.5523 51.5523 49 51 49zM51 43H41v-2h10c.5523 0 1 .4477 1 1l0 0C52 42.5523 51.5523 43 51 43zM51 67H41v-2h10c.5523 0 1 .4477 1 1l0 0C52 66.5523 51.5523 67 51 67zM79 61H69c-.5523 0-1-.4477-1-1l0 0c0-.5523.4477-1 1-1h10c.5523 0 1 .4477 1 1l0 0C80 60.5523 79.5523 61 79 61zM79 67H69c-.5523 0-1-.4477-1-1l0 0c0-.5523.4477-1 1-1h10c.5523 0 1 .4477 1 1l0 0C80 66.5523 79.5523 67 79 67zM79 55H69c-.5523 0-1-.4477-1-1l0 0c0-.5523.4477-1 1-1h10c.5523 0 1 .4477 1 1l0 0C80 54.5523 79.5523 55 79 55zM79 49H69c-.5523 0-1-.4477-1-1l0 0c0-.5523.4477-1 1-1h10c.5523 0 1 .4477 1 1l0 0C80 48.5523 79.5523 49 79 49zM79 43H69c-.5523 0-1-.4477-1-1l0 0c0-.5523.4477-1 1-1h10c.5523 0 1 .4477 1 1l0 0C80 42.5523 79.5523 43 79 43zM65 61H55c-.5523 0-1-.4477-1-1l0 0c0-.5523.4477-1 1-1h10c.5523 0 1 .4477 1 1l0 0C66 60.5523 65.5523 61 65 61zM65 67H55c-.5523 0-1-.4477-1-1l0 0c0-.5523.4477-1 1-1h10c.5523 0 1 .4477 1 1l0 0C66 66.5523 65.5523 67 65 67zM65 55H55c-.5523 0-1-.4477-1-1l0 0c0-.5523.4477-1 1-1h10c.5523 0 1 .4477 1 1l0 0C66 54.5523 65.5523 55 65 55zM65 49H55c-.5523 0-1-.4477-1-1l0 0c0-.5523.4477-1 1-1h10c.5523 0 1 .4477 1 1l0 0C66 48.5523 65.5523 49 65 49zM65 43H55c-.5523 0-1-.4477-1-1l0 0c0-.5523.4477-1 1-1h10c.5523 0 1 .4477 1 1l0 0C66 42.5523 65.5523 43 65 43z"
      />
      <path
        fill="#107C41"
        d="M12,74h32c2.2091,0,4-1.7909,4-4V38c0-2.2091-1.7909-4-4-4H12c-2.2091,0-4,1.7909-4,4v32 C8,72.2091,9.7909,74,12,74z"
      />
      <path d="M16.9492,66l7.8848-12.0337L17.6123,42h5.8115l3.9424,7.6486c0.3623,0.7252,0.6113,1.2668,0.7471,1.6236 h0.0508c0.2617-0.58,0.5332-1.1436,0.8164-1.69L33.1943,42h5.335l-7.4082,11.9L38.7168,66H33.041l-4.5537-8.4017 c-0.1924-0.3116-0.374-0.6858-0.5439-1.1215H27.876c-0.0791,0.2684-0.2549,0.631-0.5264,1.0878L22.6592,66H16.9492z" />
    </svg>
  );

  return (
    <Container className="mt-3 d-flex flex-column gap-3" id="bulk-import-task">
      <div>
        <h2 className="mb-0">
          <FormattedMessage
            id="BULK_IMPORT_TASK"
            defaultMessage="Bulk Import Task"
          />
        </h2>
        <Breadcrumb className="small mb-2 mt-2">
          <Breadcrumb.Item active>
            {intl.formatMessage(
              {
                id: "BULK_IMPORT_TASK_BREADCRUMB",
                defaultMessage: "Import Task: {id}",
              },
              { id: task?.id },
            )}
          </Breadcrumb.Item>
        </Breadcrumb>
      </div>

      <Row className="g-2">
        <div className="d-flex flex-row gap-3">
          {[
            (() => {
              // Import is "done" once it hits 100%, or once a later phase
              // proves it finished (task complete, detection complete, or the
              // pipeline overlay is running). Compute once so progress and
              // status stay consistent. NOTE: the bar must show the *actual*
              // fractional importPercent while in progress — guarding only
              // against `=== 1` here, not any truthy value, otherwise a 30%
              // import renders as a full bar.
              // A failed import can have reached 100% before it failed.
              const importComplete =
                !importFailed &&
                (task?.importPercent === 1 ||
                  task?.status === "complete" ||
                  task?.iaSummary?.detectionStatus === "complete" ||
                  task?.status === "processing-pipeline");
              const unfinishedStatus = task?.importPercent
                ? "in_progress"
                : "not_started";
              return {
                title: intl.formatMessage({
                  id: "IMPORT",
                }),
                progress: importComplete ? 1 : task?.importPercent || 0,
                status: importFailed
                  ? "failed"
                  : importComplete
                    ? "complete"
                    : unfinishedStatus,
              };
            })(),
            {
              title: intl.formatMessage({
                id: "DETECTION",
              }),
              progress: task?.iaSummary?.detectionPercent || 0,
              status: task?.iaSummary?.detectionStatus || "not_started",
            },
            {
              title: intl.formatMessage({
                id: "IDENTIFICATION",
              }),
              progress: task?.iaSummary?.identificationPercent || 0,
              status: task?.iaSummary?.identificationStatus || "not_started",
            },
          ].map(({ title, progress, status }) => (
            <ProgressCard
              key={title}
              title={title}
              progress={progress}
              status={status}
            />
          ))}
        </div>
      </Row>

      <section>
        <h6 className="fw-semibold mb-2">
          <FormattedMessage
            id="BULK_IMPORT_DATA_UPLOADED"
            defaultMessage="Data Uploaded"
          />
        </h6>

        <div
          style={{
            marginTop: "2rem",
            marginBottom: "4rem",
            display: "flex",
            flexDirection: "row",
            gap: "1rem",
          }}
        >
          <InfoAccordion
            icon={<FaImage size={20} color={theme.primaryColors.primary500} />}
            title={intl.formatMessage(
              {
                id: "PHOTOS_UPLOADED_TITLE",
                defaultMessage: "Images uploaded: {count}",
              },
              { count: task?.iaSummary?.numberMediaAssets || 0 },
            )}
            data={[
              {
                label: intl.formatMessage({
                  id: "HAS_ACM_ID",
                  defaultMessage: "Has acmID",
                }),
                value: task?.iaSummary?.numberMediaAssetACMIds || 0,
              },
              {
                label: intl.formatMessage({
                  id: "TOTAL_ANNOTATIONS",
                  defaultMessage: "Total Annotations",
                }),
                value: task?.iaSummary?.numberAnnotations || 0,
              },
              {
                label: intl.formatMessage({
                  id: "VALID_FOR_IMAGE_ANALYSIS",
                  defaultMessage: "Valid for Image Analysis",
                }),
                // images whose detection already finished are not re-checked
                // on every poll, so their validity can be unknown; show that
                // separately rather than counting it as valid or invalid
                value: task?.iaSummary?.numberMediaAssetValidIAUnknown
                  ? `${task?.iaSummary?.numberMediaAssetValidIA || 0} (${intl.formatMessage(
                      {
                        id: "VALID_FOR_IMAGE_ANALYSIS_UNCHECKED",
                        defaultMessage: "{count} unchecked",
                      },
                      { count: task.iaSummary.numberMediaAssetValidIAUnknown },
                    )})`
                  : task?.iaSummary?.numberMediaAssetValidIA || 0,
              },
              {
                label: intl.formatMessage({
                  id: "TOTAL_MARKED_INDIVIDUALS",
                  defaultMessage: "Total Marked Individuals",
                }),
                value: task?.numberMarkedIndividuals || 0,
              },
            ]}
          />
          <InfoAccordion
            icon={<ExcelIcon />}
            title={intl.formatMessage(
              {
                id: "SPREADSHEET_UPLOADED_TITLE",
                defaultMessage: "Spreadsheet Uploaded: {fileName}",
              },
              { fileName: task?.sourceName || "N/A" },
            )}
            data={[
              {
                label: intl.formatMessage({
                  id: "FILE_UPLOADED_SUCCESSFULLY",
                  defaultMessage: "File Uploaded Successfully",
                }),
              },
            ]}
          />
        </div>

        <div className="mb-2 d-flex flex-wrap align-items-end gap-3">
          <label>
            <span className="d-block h6 mb-2">
              <FormattedMessage
                id="SEARCH_ENCOUNTERS"
                defaultMessage="Search Encounters"
              />
            </span>
            <input
              type="search"
              className="form-control"
              value={searchText}
              onChange={(e) => setSearchText(e.target.value)}
              placeholder={intl.formatMessage({
                id: "BULK_IMPORT_TASK_SEARCH_PLACEHOLDER",
                defaultMessage: "Encounter, sighting, individual, file name…",
              })}
            />
          </label>
          <label>
            <h6 className="mb-2">
              <FormattedMessage
                id="RESULTS_PER_PAGE"
                defaultMessage="Results per page"
              />
            </h6>

            <select
              value={rowsPerPage}
              onChange={(e) => setRowsPerPage(Number(e.target.value))}
            >
              <option value={10}>10</option>
              <option value={25}>25</option>
              <option value={50}>50</option>
              <option value={100}>100</option>
              <option value={250}>250</option>
              <option value={sortedTableData.length}>All</option>
            </select>
          </label>
        </div>
        {/* stays mounted so screen readers announce changes to the count */}
        <p
          className="text-muted small mb-2"
          aria-live="polite"
          aria-atomic="true"
        >
          {searchTerm && (
            <FormattedMessage
              id="BULK_IMPORT_TASK_SEARCH_COUNT"
              defaultMessage="Matching encounters: {shown} / {total}"
              values={{
                shown: filteredTableData.length,
                total: sortedTableData.length,
              }}
            />
          )}
        </p>
        <SimpleDataTable
          columns={columns}
          data={filteredTableData}
          perPage={rowsPerPage}
          resetPageKey={searchTerm}
          emptyMessage={
            searchTerm ? (
              <FormattedMessage
                id="BULK_IMPORT_TASK_SEARCH_NO_MATCH"
                defaultMessage="No encounters match your search."
              />
            ) : importFailed ? (
              <FormattedMessage id="BULK_IMPORT_TASK_ERROR_DEFAULT" />
            ) : undefined
          }
        />
      </section>

      <Row>
        <Col>
          <h6 className="fw-semibold mb-2">
            <FormattedMessage id="LOCATION_ID" defaultMessage="Location ID" />
          </h6>
          <div className="mb-3">
            <p>
              <FormattedMessage id="BULK_IMPORT_LOCATION_ID_DESC" />
            </p>
          </div>
        </Col>
      </Row>

      <Row>
        <Col>
          <div
            style={{
              width: "300px",
              maxWidth: "100%",
            }}
          >
            <Suspense fallback={<div>Loading location picker...</div>}>
              <TreeSelect
                id="location-tree-select"
                treeData={store.locationOptions}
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
                onChange={(vals, labels, extra) =>
                  store.handleStrictChange(vals, labels, extra)
                }
              />
            </Suspense>
          </div>
        </Col>
      </Row>

      <Row className="g-2 mb-4">
        <Col xs="auto">
          <MainButton
            id="re-id-button"
            disabled={isSendingToIdentification || !canSendToIdentification}
            onClick={async () => {
              setShowError(false);
              setIsSendingToIdentification(true);

              try {
                const response = await axios.get(
                  `/appadmin/resendBulkImportID.jsp?importIdTask=${taskId}${store.locationIDString}`,
                );

                if (response.status === 200) {
                  alert(
                    intl.formatMessage({
                      id: "BULK_IMPORT_RE_ID_SUCCESS",
                      defaultMessage:
                        "Re-identification task started successfully.",
                    }),
                  );
                  window.location.reload();
                } else {
                  throw new Error(
                    intl.formatMessage({
                      id: "BULK_IMPORT_RE_ID_ERROR",
                      defaultMessage: "Failed to start re-identification task.",
                    }),
                  );
                }
              } catch (error) {
                console.error("Error starting re-identification task:", error);
                alert(
                  intl.formatMessage({
                    id: "BULK_IMPORT_RE_ID_ERROR",
                    defaultMessage: "Failed to start re-identification task.",
                  }),
                );
              } finally {
                setIsSendingToIdentification(false);
              }
            }}
            backgroundColor={theme.wildMeColors.cyan700}
            color={theme.defaultColors.white}
            noArrow={true}
            style={{
              width: "auto",
              height: "40px",
              fontSize: "1rem",
              marginLeft: 0,
            }}
          >
            {isSendingToIdentification && (
              <Spinner
                animation="border"
                size="sm"
                className="me-2"
                role="status"
                aria-hidden="true"
              />
            )}
            <FormattedMessage id="BULK_IMPORT_SEND_TO_IDENTIFICATION" />
          </MainButton>
          {!canSendToIdentification && (
            <p
              style={{
                color: theme.grayColors.gray500,
              }}
            >
              <FormattedMessage
                id="BULK_IMPORT_SEND_TO_IDENTIFICATION_DISABLED_DESC"
                defaultMessage="Button is disabled if detection or initial identification task is incomplete"
              />
            </p>
          )}
        </Col>
      </Row>
      <Row>
        <h5 className="text-danger">
          <FormattedMessage id="DANGER_ZONE" />
        </h5>
        <Col xs="auto">
          <MainButton
            onClick={deleteTask}
            disabled={isDeleting}
            shadowColor={theme.statusColors.red500}
            color={theme.statusColors.red500}
            noArrow={true}
            style={{
              width: "auto",
              height: "40px",
              fontSize: "1rem",
              border: `1px solid ${theme.statusColors.red500}`,
              marginLeft: 0,
              marginTop: "1rem",
              marginBottom: "2rem",
              opacity: isDeleting ? 0.7 : 1,
              cursor: isDeleting ? "not-allowed" : "pointer",
            }}
          >
            {isDeleting ? (
              <>
                <Spinner
                  animation="border"
                  size="sm"
                  role="status"
                  className="me-2"
                />
                <FormattedMessage id="BULK_IMPORT_DELETE_TASK_IN_PROGRESS" />
              </>
            ) : (
              <FormattedMessage id="BULK_IMPORT_DELETE_TASK" />
            )}
          </MainButton>
        </Col>
      </Row>
      <Modal show={showError} onHide={() => setShowError(false)} centered>
        <Modal.Header closeButton>
          <Modal.Title>
            {importFailed ? (
              <FormattedMessage
                id="BULK_IMPORT_FAILED"
                defaultMessage="Bulk Import Failed"
              />
            ) : (
              <FormattedMessage
                id="BULK_IMPORT_TASK_ERROR"
                defaultMessage="Error Loading Bulk Import Task"
              />
            )}
          </Modal.Title>
        </Modal.Header>
        <Modal.Body>
          <p className="text-danger">
            {error?.message ||
              intl.formatMessage({
                id: "BULK_IMPORT_TASK_ERROR_DEFAULT",
                defaultMessage: "An error occurred while loading the task.",
              })}
          </p>
          {importFailed && importErrors.length > 0 && (
            <ul className="text-break">
              {importErrors.map((details, index) => (
                <li key={index}>{details}</li>
              ))}
            </ul>
          )}
        </Modal.Body>
        <Modal.Footer>
          <Button variant="secondary" onClick={() => setShowError(false)}>
            <FormattedMessage id="CLOSE" defaultMessage="Close" />
          </Button>
          <Button
            variant="primary"
            onClick={() => {
              refetch();
              setShowError(false);
            }}
          >
            <FormattedMessage id="RETRY" defaultMessage="Retry" />
          </Button>
        </Modal.Footer>
      </Modal>
    </Container>
  );
});

export default BulkImportTask;
