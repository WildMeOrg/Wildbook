import React, { useContext } from "react";
import { FormattedMessage } from "react-intl";
import ThemeColorContext from "../../ThemeColorProvider";
import { Col, Row, Alert, Modal } from "react-bootstrap";
import MainButton from "../../components/MainButton";
import { useLocation } from "react-router-dom";
import {
  encounterUrl,
  occurrenceUrl,
  safeUrl,
  useLabels,
} from "../RecordDetail/RecordLayout";
import "./reportConfirm.css";

function UploadWarnings({ responseData }) {
  return (
    <>
      {responseData?.invalidFiles?.length > 0 && (
        <Alert variant="warning" dismissible>
          <p className="fs-5 fw-semibold">
            <FormattedMessage id="INVALID_FILES" />
          </p>
          <p className="fs-6 mb-1">
            <FormattedMessage
              id="INVALID_FILES_MESSAGE"
              values={{
                link: (
                  <a href="https://wildbook.docs.wildme.org/data/photography-guidelines.html">
                    <FormattedMessage id="IMAGE_REQUIREMENTS" />
                  </a>
                ),
              }}
            />
          </p>

          {responseData?.invalidFiles?.map((invalidFile, index) => (
            <p key={index} className="fs-6 mb-0">
              {invalidFile.filename}
            </p>
          ))}
        </Alert>
      )}
    </>
  );
}

function SubmissionDetails({ responseData }) {
  return (
    <>
      <p className="fs-5 lh-lg fw-bold m-0">
        <FormattedMessage id="ENCOUNTER" /> {responseData?.id}
      </p>
      <p className="fs-6 lh-sm fw-normal m-0">
        <FormattedMessage id="SUBMISSION_SUCCESS_LOCATION_ID" />{" "}
        {responseData.locationId}
      </p>
      <p className="fs-6 lh-sm fw-normal m-0">
        <FormattedMessage id="SUBMISSION_SUCCESS_SUBMITTED_ON" />{" "}
        {responseData.submissionDate}
      </p>
    </>
  );
}

// Only signed-in researchers receive a sighting ID with a successful submission.
export function SuccessfulSighting({ responseData }) {
  const theme = useContext(ThemeColorContext);
  const t = useLabels();
  const assets = responseData.assets || [];
  return (
    <Modal
      show
      centered
      scrollable
      backdrop="static"
      keyboard={false}
      dialogClassName="report-sighting-success"
      aria-labelledby="submission-title"
      onHide={() => window.location.assign("/react/report")}
    >
      <Modal.Header
        closeButton
        closeLabel={t("CLOSE")}
        className="border-0 pb-0"
      >
        <Modal.Title as="h2" id="submission-title">
          {t("SUBMISSION_SUCCESSFUL")}
        </Modal.Title>
      </Modal.Header>
      <Modal.Body
        className="pt-2"
        style={{ "--confirm-color": theme.primaryColors.primary700 }}
      >
        <p className="mb-2">
          {t(
            assets.length ? "OCCURRENCE_SUBMITTED" : "SUBMISSION_SUCCESS_ALERT",
          )}
        </p>
        <UploadWarnings responseData={responseData} />
        {assets.length > 0 && (
          <>
            <h3 className="h6 mb-1">{t("OCCURRENCE_SUBMITTED_IMAGES")}</h3>
            <div className="report-success-images">
              {assets.map((asset) =>
                safeUrl(asset.url) ? (
                  <img
                    key={asset.id}
                    loading="lazy"
                    src={safeUrl(asset.url)}
                    alt={asset.filename || t("IMAGES")}
                    title={asset.filename}
                  />
                ) : (
                  <span key={asset.id}>{asset.filename}</span>
                ),
              )}
            </div>
          </>
        )}
        <details className="small mt-2">
          <summary>{t("MORE_DETAILS")}</summary>
          <SubmissionDetails responseData={responseData} />
        </details>
        <p className="my-2">
          {t("CONTACT_MESSAGE")}{" "}
          <a href="https://community.wildme.org">community.wildme.org</a>
        </p>
        <div className="d-flex gap-2 flex-wrap">
          <a className="btn" href={encounterUrl(responseData.id)}>
            {t("VIEW_ENCOUNTER")}
          </a>
          <a className="btn" href={occurrenceUrl(responseData.occurrenceId)}>
            {t("OCCURRENCE_VIEW")}
          </a>
          <a className="btn outline" href="/react/report">
            {t("SUBMIT_NEXT_ENCOUNTER")}
          </a>
        </div>
      </Modal.Body>
    </Modal>
  );
}

export const ReportConfirm = () => {
  const location = useLocation();
  const responseData = location.state?.responseData;
  const themeColor = useContext(ThemeColorContext);
  if (!responseData)
    return (
      <a href="/react/report">
        <FormattedMessage id="SUBMIT_NEXT_ENCOUNTER" />
      </a>
    );
  if (responseData.occurrenceId)
    return <SuccessfulSighting responseData={responseData} />;

  return (
    <div className="report-confirm w-100 px-3" style={{ maxWidth: "720px" }}>
      <h2 className="mt-3">
        <FormattedMessage id="SUBMISSION_SUCCESSFUL" />
      </h2>
      <p className="fs-5 lh-lg m-0">
        <FormattedMessage id="SUBMISSION_SUCCESS_ALERT" />
      </p>
      <UploadWarnings responseData={responseData} />
      <SubmissionDetails responseData={responseData} />
      <Row className="mt-2">
        {responseData.assets?.map((asset, index) => (
          <div
            key={asset.id}
            className="d-inline-block text-center mt-1 mb-1 pe-0"
            style={{ width: "150px" }}
          >
            <img
              className="img-fluid"
              style={{ width: "150px", height: "150px" }}
              // NOTE: Assuming we will get correct image url else use this 'asset.url.replace('localhost', window.location.hostname)'
              src={safeUrl(asset.url) || undefined}
              alt={`img${index + 1}`}
            />
            <div
              className="text-truncate"
              style={{ width: "100%", maxWidth: "150px" }}
              title={asset.filename}
            >
              {asset.filename}
            </div>
          </div>
        ))}
      </Row>
      <p className="fs-6 lh-sm fw-normal m-0">
        <FormattedMessage id="CONTACT_MESSAGE" />
        <a href="https://community.wildme.org">community.wildme.org</a>
      </p>
      <Row className="mb-5 report-confirm-actions">
        <Col xs={12} sm={6}>
          <MainButton
            borderColor={themeColor.wildMeColors.cyan600}
            backgroundColor={themeColor.wildMeColors.white}
            color={themeColor.wildMeColors.cyan600}
            shadowColor={themeColor.wildMeColors.cyan600}
            noArrow={true}
            style={{
              width: "calc(100% - 20px)",
              fontSize: "1rem",
              marginTop: "20px",
              marginBottom: "20px",
              fontWeight: "normal",
            }}
            onClick={() =>
              window.open(
                `/encounters/encounter.jsp?number=${encodeURIComponent(responseData.id)}`,
                "_blank",
              )
            }
          >
            <FormattedMessage id="VIEW_ENCOUNTER" />
          </MainButton>
        </Col>
        <Col xs={12} sm={6}>
          <MainButton
            borderColor={themeColor.wildMeColors.cyan600}
            backgroundColor={themeColor.defaultColors.white}
            color={themeColor.wildMeColors.cyan600}
            shadowColor={themeColor.wildMeColors.cyan600}
            noArrow={true}
            style={{
              width: "calc(100% - 20px)",
              fontSize: "16px",
              marginTop: "20px",
              marginBottom: "20px",
              fontWeight: "normal",
            }}
            onClick={() => (window.location.href = "/react/report")}
          >
            <FormattedMessage id="SUBMIT_NEXT_ENCOUNTER" />
          </MainButton>
        </Col>
      </Row>
    </div>
  );
};

export default ReportConfirm;
