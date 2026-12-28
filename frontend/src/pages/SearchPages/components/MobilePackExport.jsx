import React, { useEffect, useState } from "react";
import { Alert, Button, Card, Form, Spinner } from "react-bootstrap";
import { FormattedMessage, useIntl } from "react-intl";

const setupMessages = {
  mobilePackInstanceUrl: "MOBILE_PACK_SETUP_URL",
  mobilePackServiceUrl: "MOBILE_PACK_SETUP_URL",
  mobilePackWorkDir: "MOBILE_PACK_SETUP_DIRECTORY",
  mobilePackPublisherToken: "MOBILE_PACK_SETUP_TOKEN",
  "IA.json": "MOBILE_PACK_SETUP_IA",
};

const artifactMessages = {
  detectorModel: "MOBILE_PACK_DETECTOR_ERROR",
  detectorConfig: "MOBILE_PACK_CONFIG_ERROR",
  detectorJson: "MOBILE_PACK_YOLO_ERROR",
  embeddingModel: "MOBILE_PACK_MODEL_ERROR",
  artifactCache: "MOBILE_PACK_CACHE_ERROR",
};

// Session expiry can result in a redirect to the login page instead of a 401.
const accessDenied = (response) => response.status === 401 || response.status === 403 ||
  (response.redirected && !response.headers?.get("Content-Type")?.includes("application/json"));

function ProfileHelp({ configuration }) {
  const { profiles, unavailableProfiles = [], missingTaxonomies = [] } = configuration;
  const help = (
    <>
      <p className="mt-2 mb-0"><FormattedMessage id="MOBILE_PACK_ADD_PROFILE" /></p>
      {missingTaxonomies.length > 0 && (
        <details className="mt-2" open={missingTaxonomies.length <= 5}>
          <summary className="fw-semibold"><FormattedMessage id="MOBILE_PACK_MISSING_SPECIES" /></summary>
          {missingTaxonomies.join(", ")}
        </details>
      )}
    </>
  );
  return (
    <div className="mt-2 text-break">
      {unavailableProfiles.length > 0 && (
        <details className="alert alert-warning mb-2" open={unavailableProfiles.length <= 3}>
          <summary className="fw-semibold">
            <FormattedMessage id="MOBILE_PACK_UNAVAILABLE_PROFILES" values={{ count: unavailableProfiles.length }} />
          </summary>
          <p className="my-2"><FormattedMessage id="MOBILE_PACK_CHECK_FIELDS" /></p>
          <ul className="mb-0">
            {unavailableProfiles.map(({ label, fields }) => (
              <li key={label}>
                <strong>{label}</strong>
                <div className="font-monospace">{fields.join(", ")}</div>
              </li>
            ))}
          </ul>
        </details>
      )}
      {profiles?.length || unavailableProfiles.length ? (
        <details className="small">
          <summary><FormattedMessage id="MOBILE_PACK_MISSING_CHOICE" /></summary>
          {help}
        </details>
      ) : help}
    </div>
  );
}

export default function MobilePackExport({ searchQueryId }) {
  const intl = useIntl();
  const [configuration, setConfiguration] = useState(null);
  const [displayName, setDisplayName] = useState("");
  const [profileIndex, setProfileIndex] = useState("");
  const [packId, setPackId] = useState("");
  const [confirmed, setConfirmed] = useState(false);
  const [job, setJob] = useState(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  useEffect(() => {
    const controller = new AbortController();
    fetch("/api/v3/mobile-packs", { signal: controller.signal })
      .then((response) => response.ok ? response.json() : null)
      .then(setConfiguration).catch(() => {});
    return () => controller.abort();
  }, []);
  useEffect(() => {
    if (!job?.jobId || ["ready", "failed"].includes(job.status)) return;
    let stopped = false;
    let timer;
    const controller = new AbortController();
    const poll = async () => {
      try {
        const response = await fetch(`/api/v3/mobile-packs?jobId=${encodeURIComponent(job.jobId)}`, { signal: controller.signal });
        if (accessDenied(response)) {
          if (!stopped) { setJob(null); setConfiguration(null); }
          return;
        }
        if (!response.ok) throw new Error("status unavailable");
        const status = await response.json();
        if (!stopped) { setJob(status); setError(""); }
      } catch {
        if (!stopped) setError("MOBILE_PACK_ERROR");
      }
      if (!stopped) timer = setTimeout(poll, 3000);
    };
    timer = setTimeout(poll, 1000);
    return () => { stopped = true; clearTimeout(timer); controller.abort(); };
  }, [job?.jobId, job?.status]);
  // A denied request or a legacy disabled response does not identify the viewer as an admin.
  if (!configuration?.enabled && !configuration?.setupIssues?.length) return null;
  const notice = error && <Alert variant="danger" className="mt-2"><FormattedMessage id={error} /></Alert>;
  if (!configuration.enabled || !configuration.profiles?.length) {
    return <Card className="mb-3 text-break"><Card.Body>
      {notice}
      {configuration.setupIssues?.length ? (
        <details open={configuration.setupIssues.length === 1}>
          <summary className="fw-semibold"><FormattedMessage id="MOBILE_PACK_UNAVAILABLE" /></summary>
          <ul className="mt-2 mb-0">
            {configuration.setupIssues.map((setting) => (
              <li key={setting}>
                <FormattedMessage id={setupMessages[setting] || "MOBILE_PACK_ERROR"} values={{ setting }} />
              </li>
            ))}
          </ul>
        </details>
      ) : (
        <>
          <strong><FormattedMessage id={configuration.unavailableProfiles?.length
            ? "MOBILE_PACK_UNAVAILABLE" : "MOBILE_PACK_NO_PROFILES"} /></strong>
          <ProfileHelp configuration={configuration} />
        </>
      )}
    </Card.Body></Card>;
  }
  const publishing = job && !["ready", "failed"].includes(job.status);
  // The selected profile is sent as taxonomy + feature class so the worker can refuse a mismatched search.
  const profile = profileIndex === "" ? null : configuration.profiles[Number(profileIndex)];
  const chooseProfile = (index) => {
    if (profileIndex !== "") setPackId("");
    setProfileIndex(index);
    setConfirmed(false);
    setJob(null);
    setError("");
  };
  const publish = async () => {
    setBusy(true); setError(""); setJob(null); setConfirmed(false);
    try {
      const response = await fetch("/api/v3/mobile-packs", {
        method: "POST", headers: { "Content-Type": "application/json", "X-Requested-With": "XMLHttpRequest" },
        body: JSON.stringify({ searchQueryId, displayName, taxonomy: profile.taxonomy, featureClass: profile.featureClass, confirmPublic: confirmed,
          ...(packId.trim() ? { packId: packId.trim() } : {}) }),
      });
      if (accessDenied(response)) {
        setConfiguration(null);
        return;
      }
      if (response.status === 422 || response.status === 503) {
        const updated = await response.json();
        if (typeof updated.enabled === "boolean") {
          chooseProfile("");
          setConfiguration(updated);
          setError("MOBILE_PACK_CHANGED");
          return;
        }
      }
      if (!response.ok) throw new Error("publication failed");
      const result = await response.json();
      setPackId(result.packId);
      setJob({ ...result, status: "queued" });
    } catch { setError("MOBILE_PACK_ERROR"); }
    finally { setBusy(false); }
  };
  return <Card className="shadow-sm mb-3"><Card.Body>
    <Card.Title><FormattedMessage id="MOBILE_PACK_TITLE" /></Card.Title>
    <Form.Group controlId="mobile-pack-name" className="mb-2"><Form.Label><FormattedMessage id="MOBILE_PACK_NAME" /></Form.Label>
      <Form.Control value={displayName} maxLength={200} onChange={(event) => setDisplayName(event.target.value)} disabled={busy || publishing} />
    </Form.Group>
    <Form.Group controlId="mobile-pack-profile" className="mb-2"><Form.Label><FormattedMessage id="MOBILE_PACK_PIPELINE" /></Form.Label>
      <Form.Select className="text-truncate" title={profile?.label} value={profileIndex} disabled={busy || publishing}
        onChange={(event) => chooseProfile(event.target.value)}>
        <option value="">{intl.formatMessage({ id: "MOBILE_PACK_SELECT" })}</option>
        {configuration.profiles.map((choice, index) => <option key={choice.label} value={index}>{choice.label}</option>)}
      </Form.Select>
      <ProfileHelp configuration={configuration} />
    </Form.Group>
    <Form.Group controlId="mobile-pack-id" className="mb-2"><Form.Label><FormattedMessage id="MOBILE_PACK_ID" /></Form.Label>
      <Form.Control value={packId} maxLength={40} onChange={(event) => setPackId(event.target.value)} disabled={busy || publishing} />
    </Form.Group>
    {profile && <div className="d-md-none fw-semibold text-break mb-1">{profile.label}</div>}
    <Form.Check id="mobile-pack-confirm" className="mb-3" checked={confirmed} onChange={(event) => setConfirmed(event.target.checked)}
      label={intl.formatMessage({ id: "MOBILE_PACK_PUBLIC_CONFIRM" })} disabled={busy || publishing} />
    <Button onClick={publish} disabled={busy || publishing || !confirmed || !displayName.trim() || !profile}>
      {(busy || publishing) && <Spinner size="sm" className="me-2" />}
      <FormattedMessage id="MOBILE_PACK_PUBLISH" />
    </Button>
    {notice}
    {job?.status === "failed" && <Alert variant="danger" className="mt-2 text-break">
      {artifactMessages[job.failedArtifact]
        ? <FormattedMessage id={artifactMessages[job.failedArtifact]} />
        : job.message || <FormattedMessage id="MOBILE_PACK_ERROR" />}
    </Alert>}
    {job?.status === "ready" && <Alert variant="success" className="mt-2">
      <FormattedMessage id="MOBILE_PACK_READY" /> {job.publication.code}
      <p><a href={job.publication.url} target="_blank" rel="noreferrer">{job.publication.url}</a></p>
      <img src={job.publication.qrUrl} width="180" height="180" alt={intl.formatMessage({ id: "MOBILE_PACK_QR" })} />
      <p><FormattedMessage id="MOBILE_PACK_SKIPPED" values={{ count: job.skippedCount }} /></p>
    </Alert>}
  </Card.Body></Card>;
}
