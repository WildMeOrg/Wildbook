import MobilePackExport, { useMobilePackConfiguration } from "./MobilePackExport";
import React from "react";
import {
  Modal,
  Row,
  Col,
  Nav,
  Card,
  Button,
  Form,
  Stack,
  Spinner,
  Alert,
} from "react-bootstrap";
import { useState } from "react";
import { FormattedMessage } from "react-intl";

const downloadFunction = async (url, setLoading) => {
  setLoading(true);
  try {
    const response = await fetch(url, {
      method: "GET",
    });

    if (!response.ok) {
      throw new Error("Download failed");
    }

    const blob = await response.blob();
    const downloadUrl = window.URL.createObjectURL(blob);

    const contentDisposition = response.headers.get("content-disposition");
    let filename = "export.xlsx";
    if (contentDisposition) {
      const filenameMatch = contentDisposition.match(
        /filename[^;=\n]*=((['"]).*?\2|[^;\n]*)/,
      );
      if (filenameMatch && filenameMatch[1]) {
        filename = filenameMatch[1].replace(/['"]/g, "");
      }
    }

    const a = document.createElement("a");
    a.href = downloadUrl;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    a.remove();
    window.URL.revokeObjectURL(downloadUrl);

    return { success: true };
  } catch (error) {
    console.error("Download error:", error);
    return { success: false, error: error.message };
  } finally {
    setLoading(false);
  }
};

export default function ExportDialog({ open, setOpen, searchQueryId }) {
  // An ordinary download can finish after the modal closes. Keep its progress and errors.
  const [loadingStates, setLoadingStates] = useState({
    standardFormat: false,
    encounterAnnotation: false,
    obisFormat: false,
    emailAddresses: false,
    googleEarth: false,
    gisShapefile: false,
  });

  const [error, setError] = useState(null);

  const setLoading = (key, value) => {
    setLoadingStates((prev) => ({ ...prev, [key]: value }));
  };

  const handleDownload = async (url, loadingKey) => {
    setError(null);
    const result = await downloadFunction(url, (val) =>
      setLoading(loadingKey, val),
    );
    if (!result.success) {
      setError(`Failed to export: ${result.error}`);
    }
  };

  return (
    <Modal
      show={open}
      onHide={() => setOpen(false)}
      size="xl"
      scrollable
      contentClassName="h-100"
      aria-labelledby="encounter-export-title"
    >
      <ExportContents
        key={searchQueryId}
        searchQueryId={searchQueryId}
        downloads={{ error, setError, handleDownload, loadingStates }}
      />
    </Modal>
  );
}

function ExportContents({ searchQueryId, downloads }) {
  const { error, setError, handleDownload, loadingStates } = downloads;
  const [configuration, setConfiguration] = useMobilePackConfiguration();
  const sections = [
    ["encounters", "ENCOUNTER_RECORDS"],
    ["gis", "GIS_DATA"],
    ["markrecapture", "MARK_RECAPTURE_DATA"],
  ];
  if (configuration) sections.push(["mobile-packs", "MOBILE_PACKS"]);
  const [selectedSection, setSelectedSection] = useState("encounters");
  const activeSection =
    selectedSection === "mobile-packs" && !configuration ? "encounters" : selectedSection;
  const [includeLocale, setIncludeLocale] = useState(false);
  const [timeline, setTimeline] = useState(false);
  const [numberSessions, setNumberSessions] = useState(3);
  const [includeQueryComments, setIncludeQueryComments] = useState(false);
  const [includeIndividialId, setIncludeIndividialId] = useState(false);

  const scrollToSection = (sectionId) => {
    setSelectedSection(sectionId);
    const element = document.getElementById(sectionId);
    if (element) {
      element.focus({ preventScroll: true });
      const reduceMotion = window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;
      element.scrollIntoView({ behavior: reduceMotion ? "instant" : "smooth", block: "start" });
    }
  };

  return (
    <>
      <Modal.Header closeButton>
        <Modal.Title id="encounter-export-title">
          <FormattedMessage id="EXPORT_ENCOUNTER_RECORDS" />
        </Modal.Title>
      </Modal.Header>

      <Modal.Body style={{ containerType: "size", scrollPaddingTop: "var(--bs-modal-padding)" }}>
        {error && (
          <Alert
            variant="danger"
            dismissible
            onClose={() => setError(null)}
            className="mb-3"
          >
            {error}
          </Alert>
        )}

        <Row className="g-4">
          <Col xs={12} lg={3}>
            <Nav as="nav" variant="pills" aria-labelledby="encounter-export-title" className="flex-lg-column gap-2 sticky-lg-top">
              {sections.map(([id, label]) => (
                <Nav.Item key={id}>
                  <Nav.Link
                    active={activeSection === id}
                    href={`#${id}`}
                    aria-current={activeSection === id ? "location" : undefined}
                    onClick={(event) => {
                      event.preventDefault();
                      scrollToSection(id);
                    }}
                    className="text-break"
                  >
                    <FormattedMessage id={label} />
                  </Nav.Link>
                </Nav.Item>
              ))}
            </Nav>
          </Col>

          <Col xs={12} lg={9}>
            <Stack gap={4}>
              <section id="encounters" tabIndex={-1} aria-labelledby="encounters-heading">
                <h5 id="encounters-heading" className="mb-3">
                  <FormattedMessage id="ENCOUNTER_RECORDS" />
                </h5>
                <Stack gap={3}>
                  <Card className="shadow-sm">
                    <Card.Body>
                      <Card.Title as="h6" className="mb-1">
                        <FormattedMessage id="STANDARD_FORMAT" />
                      </Card.Title>
                      <div className="d-flex gap-2">
                        <Button
                          className="my-3"
                          variant="outline-primary"
                          size="sm"
                          onClick={() =>
                            handleDownload(
                              `/EncounterSearchExportMetadataExcel?searchQueryId=${searchQueryId}&regularQuery=true`,
                              "standardFormat",
                            )
                          }
                          disabled={loadingStates.standardFormat}
                        >
                          {loadingStates.standardFormat ? (
                            <>
                              <Spinner
                                as="span"
                                animation="border"
                                size="sm"
                                role="status"
                                aria-hidden="true"
                                className="me-2"
                              />
                              <FormattedMessage id="EXPORTING" />
                            </>
                          ) : (
                            <FormattedMessage id="EXPORT_EXCEL_FILE" />
                          )}
                        </Button>
                      </div>
                    </Card.Body>
                  </Card>

                  <Card className="shadow-sm">
                    <Card.Body>
                      <Card.Title as="h6" className="mb-1">
                        <FormattedMessage id="ENCOUNTER_ANNOTATION" />
                      </Card.Title>
                      <div className="d-flex gap-2">
                        <Button
                          className="my-3"
                          variant="outline-primary"
                          size="sm"
                          onClick={() =>
                            handleDownload(
                              `/EncounterAnnotationExportExcelFile?searchQueryId=${searchQueryId}&regularQuery=true`,
                              "encounterAnnotation",
                            )
                          }
                          disabled={loadingStates.encounterAnnotation}
                        >
                          {loadingStates.encounterAnnotation ? (
                            <>
                              <Spinner
                                as="span"
                                animation="border"
                                size="sm"
                                role="status"
                                aria-hidden="true"
                                className="me-2"
                              />
                              <FormattedMessage id="EXPORTING" />
                            </>
                          ) : (
                            <FormattedMessage id="EXPORT_EXCEL_FILE" />
                          )}
                        </Button>
                      </div>
                    </Card.Body>
                  </Card>

                  <Card className="shadow-sm">
                    <Card.Body>
                      <Card.Title as="h6" className="mb-1">
                        <FormattedMessage id="OBIS_FORMAT" />
                      </Card.Title>
                      <Form.Check
                        type="checkbox"
                        id="includeLocale"
                        label="Include locale information for unreported GPS data."
                        className="mb-3"
                        onChange={(e) => setIncludeLocale(e.target.checked)}
                      />
                      <div className="d-flex gap-2">
                        <Button
                          className="my-3"
                          variant="outline-primary"
                          size="sm"
                          onClick={() => {
                            const url = includeLocale
                              ? `/EncounterSearchExportExcelFile?searchQueryId=${searchQueryId}&regularQuery=true&locales=true`
                              : `/EncounterSearchExportExcelFile?searchQueryId=${searchQueryId}&regularQuery=true`;
                            handleDownload(url, "obisFormat");
                          }}
                          disabled={loadingStates.obisFormat}
                        >
                          {loadingStates.obisFormat ? (
                            <>
                              <Spinner
                                as="span"
                                animation="border"
                                size="sm"
                                role="status"
                                aria-hidden="true"
                                className="me-2"
                              />
                              <FormattedMessage id="EXPORTING" />
                            </>
                          ) : (
                            <FormattedMessage id="EXPORT_EXCEL_FILE" />
                          )}
                        </Button>
                      </div>
                    </Card.Body>
                  </Card>

                  <Card className="shadow-sm">
                    <Card.Body>
                      <Card.Title as="h6" className="mb-1">
                        <FormattedMessage id="DATA_CONTRIBUTOR_EMAIL" />
                      </Card.Title>
                      <div className="d-flex gap-2">
                        <Button
                          className="my-3"
                          variant="outline-primary"
                          size="sm"
                          onClick={() =>
                            handleDownload(
                              `/EncounterSearchExportEmailAddresses?searchQueryId=${searchQueryId}&regularQuery=true`,
                              "emailAddresses",
                            )
                          }
                          disabled={loadingStates.emailAddresses}
                        >
                          {loadingStates.emailAddresses ? (
                            <>
                              <Spinner
                                as="span"
                                animation="border"
                                size="sm"
                                role="status"
                                aria-hidden="true"
                                className="me-2"
                              />
                              <FormattedMessage id="EXPORTING" />
                            </>
                          ) : (
                            <FormattedMessage id="EXPORT_EXCEL_FILE" />
                          )}
                        </Button>
                      </div>
                    </Card.Body>
                  </Card>
                </Stack>
              </section>

              <section id="gis" tabIndex={-1} aria-labelledby="gis-heading">
                <h5 id="gis-heading" className="mb-3">
                  <FormattedMessage id="GIS_DATA" />
                </h5>
                <Stack gap={3}>
                  <Card className="shadow-sm">
                    <Card.Body>
                      <Card.Title as="h6" className="mb-1">
                        <FormattedMessage id="GOOGLE_EARTH_FILE" />
                      </Card.Title>
                      <Form.Check
                        type="checkbox"
                        id="timeline"
                        label="Include timeline data."
                        className="mb-3"
                        onChange={(e) => setTimeline(e.target.checked)}
                      />
                      <div className="d-flex gap-2">
                        <Button
                          className="my-3"
                          variant="outline-primary"
                          size="sm"
                          onClick={() => {
                            const url = timeline
                              ? `/EncounterSearchExportKML?searchQueryId=${searchQueryId}&regularQuery=true&addTimeStamp=true`
                              : `/EncounterSearchExportKML?searchQueryId=${searchQueryId}&regularQuery=true`;
                            handleDownload(url, "googleEarth");
                          }}
                          disabled={loadingStates.googleEarth}
                        >
                          {loadingStates.googleEarth ? (
                            <>
                              <Spinner
                                as="span"
                                animation="border"
                                size="sm"
                                role="status"
                                aria-hidden="true"
                                className="me-2"
                              />
                              <FormattedMessage id="EXPORTING" />
                            </>
                          ) : (
                            <FormattedMessage id="EXPORT_EXCEL_FILE" />
                          )}
                        </Button>
                      </div>
                    </Card.Body>
                  </Card>

                  <Card className="shadow-sm">
                    <Card.Body>
                      <Card.Title as="h6" className="mb-1">
                        <FormattedMessage id="GIS_SHAPEFILE" />
                      </Card.Title>
                      <div className="d-flex gap-2">
                        <Button
                          className="my-3"
                          variant="outline-primary"
                          size="sm"
                          onClick={() =>
                            handleDownload(
                              `/EncounterSearchExportShapefile?searchQueryId=${searchQueryId}&regularQuery=true`,
                              "gisShapefile",
                            )
                          }
                          disabled={loadingStates.gisShapefile}
                        >
                          {loadingStates.gisShapefile ? (
                            <>
                              <Spinner
                                as="span"
                                animation="border"
                                size="sm"
                                role="status"
                                aria-hidden="true"
                                className="me-2"
                              />
                              <FormattedMessage id="EXPORTING" />
                            </>
                          ) : (
                            <FormattedMessage id="EXPORT_EXCEL_FILE" />
                          )}
                        </Button>
                      </div>
                    </Card.Body>
                  </Card>
                </Stack>
              </section>

              <section id="markrecapture" tabIndex={-1} aria-labelledby="markrecapture-heading">
                <h5 id="markrecapture-heading" className="mb-3">
                  <FormattedMessage id="MARK_RECAPTURE_DATA" />
                </h5>
                <Card className="shadow-sm">
                  <Card.Body>
                    <Card.Title as="h6" className="mb-1">
                      <FormattedMessage id="MARK_RECAPTURE_DATA" />
                    </Card.Title>
                    <Stack gap={2}>
                      <Row>
                        <Col xs={12} md={6}>
                          <Form.Control
                            type="number"
                            value={numberSessions || ""}
                            onChange={(e) => setNumberSessions(e.target.value)}
                            placeholder="Number of Sessions"
                          />
                        </Col>
                        <Col xs={12} md={6}>
                          <Button
                            variant="outline-primary"
                            size="sm"
                            onClick={() => {
                              const numberSessionsParam =
                                numberSessions !== null
                                  ? `&numberSessions=${numberSessions}`
                                  : "";
                              const includeQueryCommentsParam =
                                includeQueryComments
                                  ? "&includeQueryComments=true"
                                  : "";
                              const includeIndividialIdParam =
                                includeIndividialId
                                  ? "&includeIndividialId=true"
                                  : "";
                              const url = `/SimpleCMRSpecifySessions.jsp?searchQueryId=${searchQueryId}&regularQuery=true&encounterExport=true${numberSessionsParam}${includeQueryCommentsParam}${includeIndividialIdParam}`;
                              window.open(url, "_blank");
                            }}
                          >
                            {" "}
                            <FormattedMessage id="CONFIGURE_SESSIONS_FOR_EXPORT" />
                          </Button>
                        </Col>
                      </Row>
                      <Form.Check
                        type="checkbox"
                        id="includeQueryComments"
                        label="Include query comments."
                        onChange={(e) =>
                          setIncludeQueryComments(e.target.checked)
                        }
                      />
                      <Form.Check
                        type="checkbox"
                        id="includeIndividialId"
                        label="Include individual ID."
                        onChange={(e) =>
                          setIncludeIndividialId(e.target.checked)
                        }
                      />
                    </Stack>
                  </Card.Body>
                </Card>
              </section>

              {configuration && (
                // Leave room to align the last heading even when only a short setup notice is shown.
                <section
                  id="mobile-packs"
                  tabIndex={-1}
                  aria-labelledby="mobile-packs-heading"
                  style={{ minHeight: "100cqh" }}
                >
                  <h5 id="mobile-packs-heading" className="mb-3">
                    <FormattedMessage id="MOBILE_PACKS" />
                  </h5>
                  <MobilePackExport
                    searchQueryId={searchQueryId}
                    configuration={configuration}
                    setConfiguration={setConfiguration}
                  />
                </section>
              )}
            </Stack>
          </Col>
        </Row>
      </Modal.Body>
    </>
  );
}
