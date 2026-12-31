import React, { useEffect, useState } from "react";
import { Alert, Button, Card, Form, Spinner } from "react-bootstrap";
import { FormattedMessage, useIntl } from "react-intl";
import Select from "react-select";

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

const request = (body, signal) => fetch("/api/v3/mobile-packs", {
  method: "POST",
  headers: { "Content-Type": "application/json", "X-Requested-With": "XMLHttpRequest" },
  body: JSON.stringify(body),
  signal,
});

const jobUrl = (id) => `/api/v3/mobile-packs?jobId=${encodeURIComponent(id)}`;
const validJobId = (id) => typeof id === "string" &&
  /^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/.test(id);

const compatible = (profile, pack) =>
  profile?.species === pack.species && profile?.featureClass === pack.featureClass;

function PackLookup({ target, onSelect, setConfiguration, disabled }) {
  const intl = useIntl();
  const [input, setInput] = useState("");
  const [result, setResult] = useState(null);
  const [retry, setRetry] = useState(0);
  // All published pack IDs start with pk-. Offer the site's first page before typing.
  const prefix = input.trim() || (target ? "" : "pk-");
  const canSearch = /^(?:pk-[a-z0-9_-]{0,37}|[A-HJ-NP-Z2-9]{2,8}|[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{0,4})$/i.test(prefix);

  useEffect(() => {
    if (!canSearch || disabled) return;
    const controller = new AbortController();
    const timer = setTimeout(async () => {
      try {
        const response = await request({ action: "lookup", prefix }, controller.signal);
        if (controller.signal.aborted) return;
        if (accessDenied(response)) {
          setConfiguration(null);
          return;
        }
        if (!response.ok) throw new Error();
        const { packs } = await response.json();
        if (!Array.isArray(packs)) throw new Error();
        if (!controller.signal.aborted) setResult({ prefix, packs });
      } catch {
        if (!controller.signal.aborted) setResult({ prefix, failed: true });
      }
    }, 300);
    return () => { clearTimeout(timer); controller.abort(); };
  }, [prefix, canSearch, disabled, retry, setConfiguration]);

  const current = result?.prefix === prefix ? result : null;
  const noOptions = prefix.length < 2 ? "MOBILE_PACK_LOOKUP_HINT"
    : current?.failed ? "MOBILE_PACK_LOOKUP_ERROR" : "MOBILE_PACK_NO_MATCH";
  return (
    <Form.Group controlId="mobile-pack-lookup" className="mb-3">
      <Form.Label><FormattedMessage id="MOBILE_PACK_LOOKUP" /></Form.Label>
      <Select
        inputId="mobile-pack-lookup"
        value={target}
        options={current?.packs ?? []}
        inputValue={input}
        onInputChange={(value, { action }) => {
          if (action !== "input-change") return;
          if ((value.trim() || "pk-") !== prefix) setResult(null);
          if (target) onSelect(null);
          setInput(value);
        }}
        onChange={(pack) => {
          // Backspace/Delete can emit a clear event even when there is no selection.
          if (!pack && !target) return;
          setInput("");
          setResult(null);
          onSelect(pack);
        }}
        getOptionValue={(pack) => pack.packId}
        getOptionLabel={(pack) => `${pack.displayName} · ${pack.species} · ${pack.featureClass} · ${pack.code}`}
        formatOptionLabel={(pack, { context }) => context === "value" ? pack.displayName : (
          <>
            <div className="fw-semibold">{pack.displayName}</div>
            <div className="small">{pack.code} · {pack.species} · {pack.featureClass}</div>
          </>
        )}
        filterOption={null}
        isLoading={canSearch && !current}
        loadingMessage={() => intl.formatMessage({ id: "LOADING" })}
        noOptionsMessage={() => intl.formatMessage({ id: noOptions })}
        placeholder={intl.formatMessage({ id: "MOBILE_PACK_LOOKUP_PLACEHOLDER" })}
        isDisabled={disabled}
        isClearable
        tabSelectsValue={false}
        className="text-break"
      />
      {current?.failed && (
        <div role="alert" className="text-danger mt-2">
          <FormattedMessage id="MOBILE_PACK_LOOKUP_ERROR" />{" "}
          <Button size="sm" variant="link" onClick={() => { setResult(null); setRetry(retry + 1); }}>
            <FormattedMessage id="RETRY" />
          </Button>
        </div>
      )}
      {current?.packs?.length === 10 && (
        <div className="form-text"><FormattedMessage id="MOBILE_PACK_REFINE" /></div>
      )}
      {target && (
        <div className="mt-2 text-break" role="status">
          <FormattedMessage id="MOBILE_PACK_REPLACE" values={{ name: target.displayName, code: target.code }} />
        </div>
      )}
    </Form.Group>
  );
}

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

// Share one capability check between the section and its navigation link.
export function useMobilePackConfiguration() {
  const [configuration, setConfiguration] = useState(null);
  useEffect(() => {
    const controller = new AbortController();
    fetch("/api/v3/mobile-packs", { signal: controller.signal })
      .then((response) => response.ok && !accessDenied(response) ? response.json() : null)
      .then((result) => {
        if (!controller.signal.aborted) setConfiguration(result);
      }).catch(() => {});
    return () => controller.abort();
  }, []);
  // Only admins receive either an enabled publisher or specific setup issues.
  const visible = configuration?.enabled === true || configuration?.setupIssues?.length > 0;
  return [visible ? configuration : null, setConfiguration];
}

export default function MobilePackExport({ searchQueryId, configuration, setConfiguration }) {
  const intl = useIntl();
  const [displayName, setDisplayName] = useState("");
  const [profileIndex, setProfileIndex] = useState("");
  const [updating, setUpdating] = useState(false);
  const [target, setTarget] = useState(null);
  const [consent, setConsent] = useState(null);
  const [job, setJob] = useState(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const jobId = job?.jobId, packId = job?.packId;
  const pending = Boolean(jobId && !["ready", "failed"].includes(job.status));
  useEffect(() => {
    if (!pending) return;
    let timer;
    let retry = 3000;
    const controller = new AbortController();
    const poll = async () => {
      let http;
      try {
        const response = await fetch(jobUrl(jobId), { signal: controller.signal, cache: "no-store" });
        if (controller.signal.aborted) return;
        if (accessDenied(response)) {
          setJob(null);
          setConfiguration(null);
          return;
        }
        http = response.status;
        if (!response.ok) throw new Error("status unavailable");
        const status = await response.json();
        if (controller.signal.aborted) return;
        if (status?.jobId !== jobId || status.packId !== packId ||
          !["queued", "building", "publishing", "ready", "failed"].includes(status.status) ||
          (status.status === "ready" && !status.publication?.code)) throw new Error("invalid job status");
        setJob(status);
        setError(null);
        if (["ready", "failed"].includes(status.status)) return;
        retry = 3000;
        timer = setTimeout(poll, 3000);
      } catch {
        if (controller.signal.aborted) return;
        // The submission succeeded. Only retry the read, keeping the original job and pack IDs.
        setError({ id: "MOBILE_PACK_STATUS_ERROR", http });
        timer = setTimeout(poll, retry);
        retry = Math.min(30000, 2 * retry);
      }
    };
    timer = setTimeout(poll, 1000);
    return () => { clearTimeout(timer); controller.abort(); };
  }, [jobId, packId, pending, setConfiguration]);
  const notice = error && (
    <Alert variant={pending ? "warning" : "danger"} className="mt-2 text-break">
      <FormattedMessage id={error.id} />
      {error.http > 0 && <span className="ms-1 text-nowrap">(HTTP {error.http})</span>}
      {pending && (
        <a className="alert-link d-block mt-2" href={jobUrl(jobId)} target="_blank" rel="noreferrer">
          <FormattedMessage id="MOBILE_PACK_JOB_LINK" values={{ id: jobId }} />
        </a>
      )}
    </Alert>
  );
  if (!configuration.enabled || !configuration.profiles?.length) {
    return <Card className="shadow-sm text-break"><Card.Body>
      {notice}
      {configuration.setupIssues?.length ? (
        <details open={configuration.setupIssues.length === 1}>
          <summary className="fw-semibold"><FormattedMessage id="MOBILE_PACK_UNAVAILABLE" /></summary>
          <ul className="mt-2 mb-0">
            {configuration.setupIssues.map((setting) => (
              <li key={setting}>
                <FormattedMessage id={setupMessages[setting] || "MOBILE_PACK_UNAVAILABLE"} values={{ setting }} />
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
  const failureMessage = job?.referencesChanged ? "MOBILE_PACK_REFERENCES_CHANGED" : artifactMessages[job?.failedArtifact];
  const locked = busy || pending || error?.id === "MOBILE_PACK_SUBMIT_UNKNOWN";
  const hasSearch = typeof searchQueryId === "string" && searchQueryId.trim() && searchQueryId.length <= 100;
  const email = configuration.exporterEmail;
  const limit = configuration.maxReferencePhotos;
  const confirmation = email && Number.isSafeInteger(limit) && limit > 0
    ? intl.formatMessage({ id: "MOBILE_PACK_PUBLIC_CONFIRM" }, { email, limit }) : "";
  // A cached translation must show both values. A digit in the email cannot stand in for the limit.
  const canConfirm = Boolean(confirmation && confirmation.includes(email) &&
    confirmation.replace(email, "").includes(String(limit)));
  const confirmed = canConfirm && consent?.email === email && consent?.limit === limit;
  // The selected profile is sent as taxonomy + feature class so the worker can refuse a mismatched search.
  const profile = profileIndex === "" ? null : configuration.profiles[Number(profileIndex)];
  const chooseProfile = (index) => {
    setProfileIndex(index);
    setConsent(null);
    setJob(null);
    setError(null);
  };
  const selectPack = (pack) => {
    setTarget(pack);
    setDisplayName(pack?.displayName ?? "");
    const matches = pack ? configuration.profiles.filter((choice) => compatible(choice, pack)) : [];
    chooseProfile(matches.length === 1 ? String(configuration.profiles.indexOf(matches[0])) : "");
  };
  const changeMode = (update) => {
    setUpdating(update);
    selectPack(null);
  };
  const readyToPublish = !locked && hasSearch && confirmed && displayName.trim() && profile &&
    (!updating || (target && compatible(profile, target)));
  const publish = async () => {
    if (!readyToPublish) return;
    setBusy(true); setError(null); setJob(null); setConsent(null);
    let http, failure = "MOBILE_PACK_SUBMIT_UNKNOWN";
    try {
      const response = await request({
        searchQueryId, displayName, taxonomy: profile.taxonomy, featureClass: profile.featureClass, confirmPublic: confirmed,
        confirmedExporterEmail: consent.email, confirmedReferenceLimit: consent.limit,
        ...(updating ? { packId: target.packId, expectedCode: target.code, expectedRevision: target.revision } : {}),
      });
      if (accessDenied(response)) {
        setConfiguration(null);
        return;
      }
      http = response.status;
      if ([400, 413].includes(http)) {
        setError({ id: "MOBILE_PACK_REJECTED", http });
        return;
      }
      if ([409, 422, 503].includes(http)) {
        let updated = await response.json();
        if (http === 503 && updated?.error === "queueUnavailable") {
          setError({ id: "MOBILE_PACK_QUEUE_ERROR", http });
          return;
        }
        if (http === 409 && ["confirmExporterEmail", "confirmReferenceLimit"].includes(updated?.error)) {
          failure = "MOBILE_PACK_REJECTED";
          // Only the signed-in admin's settings response contains the current address.
          const settings = await fetch("/api/v3/mobile-packs", { cache: "no-store" });
          if (accessDenied(settings)) { setConfiguration(null); return; }
          if (!settings.ok) throw new Error("settings unavailable");
          updated = await settings.json();
        } else if (updated?.enabled) {
          updated = { ...updated, exporterEmail: email };
        }
        if (typeof updated?.enabled === "boolean") {
          setTarget(null);
          chooseProfile("");
          setConfiguration(updated);
          setError({ id: "MOBILE_PACK_CHANGED" });
          return;
        }
      }
      if (http !== 202) throw new Error("no publication receipt");
      const result = await response.json();
      if (!validJobId(result?.jobId) || typeof result.packId !== "string" ||
        !/^pk-[a-zA-Z0-9_-]{1,37}$/.test(result.packId) || (updating && result.packId !== target.packId))
        throw new Error("invalid publication receipt");
      setJob({ jobId: result.jobId, packId: result.packId, status: "queued" });
    } catch { setError({ id: failure, http }); }
    finally { setBusy(false); }
  };

  if (job?.status === "ready") {
    const { publication } = job;
    const updateThisPack = () => {
      setUpdating(true);
      selectPack({
        packId: job.packId, code: publication.code, revision: publication.revision,
        displayName, species: profile.species, featureClass: profile.featureClass,
      });
    };
    return (
      <Card className="shadow-sm"><Card.Body>
        <Alert variant="success" className="text-break">
          <h6><FormattedMessage id="MOBILE_PACK_READY" /> · {displayName}</h6>
          <div><FormattedMessage id="MOBILE_PACK_CODE" /></div>
          <div className="fs-5 fw-semibold font-monospace user-select-all">{publication.code}</div>
          <a href={publication.url} target="_blank" rel="noreferrer">{publication.url}</a>
          <img className="d-block img-fluid my-2" src={publication.qrUrl} width="180" height="180"
            alt={intl.formatMessage({ id: "MOBILE_PACK_QR" })} />
          <details className="mb-2">
            <summary><FormattedMessage id="MOBILE_PACK_SERVER_DETAILS" /></summary>
            <dl className="mt-2 mb-0">
              <dt><FormattedMessage id="MOBILE_PACK_ID" /></dt>
              <dd className="font-monospace user-select-all">{job.packId}</dd>
              <dt><FormattedMessage id="MOBILE_PACK_UPLOAD_RELEASE" /></dt>
              <dd className="font-monospace user-select-all">{job.jobId}</dd>
            </dl>
          </details>
          <FormattedMessage id="MOBILE_PACK_SKIPPED" values={{ count: job.skippedCount }} />
          {job.pendingReviewCount > 0 && (
            <div><FormattedMessage id="MOBILE_PACK_PENDING_REVIEW" values={{ count: job.pendingReviewCount }} /></div>
          )}
        </Alert>
        <div className="d-flex flex-wrap gap-2">
          <Button variant="outline-primary" onClick={updateThisPack}>
            <FormattedMessage id="MOBILE_PACK_UPDATE_THIS" />
          </Button>
          <Button variant="outline-primary" onClick={() => changeMode(false)}>
            <FormattedMessage id="MOBILE_PACK_NEW" />
          </Button>
        </div>
      </Card.Body></Card>
    );
  }

  const noProfile = target && !configuration.profiles.some((choice) => compatible(choice, target));
  return (
    <Card className="shadow-sm"><Card.Body>
      <fieldset disabled={locked} className="mb-3">
        <legend className="h6 mb-2"><FormattedMessage id="MOBILE_PACK_TITLE" /></legend>
        <Form.Check inline type="radio" name="mobile-pack-mode" id="mobile-pack-new"
          checked={!updating} onChange={() => changeMode(false)}
          label={intl.formatMessage({ id: "MOBILE_PACK_NEW" })} />
        <Form.Check inline type="radio" name="mobile-pack-mode" id="mobile-pack-update"
          checked={updating} onChange={() => changeMode(true)}
          label={intl.formatMessage({ id: "MOBILE_PACK_EXISTING" })} />
      </fieldset>
      {updating && (
        <PackLookup target={target} onSelect={selectPack} setConfiguration={setConfiguration} disabled={locked} />
      )}
      {noProfile && (
        <Alert variant="warning" className="text-break">
          <FormattedMessage id="MOBILE_PACK_LOOKUP_PROFILE" values={{ species: target.species, feature: target.featureClass }} />
        </Alert>
      )}
      {(!updating || (target && !noProfile)) && (
        <>
          <Form.Group controlId="mobile-pack-name" className="mb-3">
            <Form.Label><FormattedMessage id="MOBILE_PACK_NAME" /></Form.Label>
            <Form.Control value={displayName} maxLength={200} disabled={locked}
              onChange={(event) => setDisplayName(event.target.value)} />
          </Form.Group>
          <Form.Group controlId="mobile-pack-profile" className="mb-3">
            <Form.Label><FormattedMessage id="MOBILE_PACK_PIPELINE" /></Form.Label>
            <Form.Select className="text-truncate" title={profile?.label} value={profileIndex} disabled={locked}
              onChange={(event) => chooseProfile(event.target.value)}>
              <option value="">{intl.formatMessage({ id: "MOBILE_PACK_SELECT" })}</option>
              {configuration.profiles.map((choice, index) =>
                (!target || compatible(choice, target)) &&
                  <option key={choice.label} value={index}>{choice.label}</option>
              )}
            </Form.Select>
            {profile && <div className="d-lg-none text-break mt-1">{profile.label}</div>}
            <ProfileHelp configuration={configuration} />
          </Form.Group>
          {!hasSearch ? (
            <Alert variant="warning"><FormattedMessage id="MOBILE_PACK_SEARCH_REQUIRED" /></Alert>
          ) : canConfirm ? (
            <Form.Check id="mobile-pack-confirm" className="mb-3 text-break" checked={confirmed}
              onChange={(event) => setConsent(event.target.checked ? { email, limit } : null)}
              disabled={locked} label={confirmation} />
          ) : (
            <Alert variant="warning">
              <FormattedMessage id={email ? "MOBILE_PACK_RELOAD_CONSENT" : "MOBILE_PACK_EMAIL_REQUIRED"} />
            </Alert>
          )}
          <Button onClick={publish} disabled={!readyToPublish}>
            {(busy || pending) && <Spinner size="sm" className="me-2" />}
            <FormattedMessage id={updating ? "MOBILE_PACK_UPDATE" : "MOBILE_PACK_PUBLISH"} />
          </Button>
        </>
      )}
      {notice}
      {job?.status === "failed" && <Alert variant="danger" className="mt-2 text-break">
        {job.missingReferences?.length ? (
          <>
            <FormattedMessage id="MOBILE_PACK_MISSING_REFERENCES" />
            <ul className="mt-2 mb-0 ps-4 overflow-auto" style={{ maxHeight: "12rem" }}>
              {job.missingReferences.map(({ individualId, displayName }) => (
                <li className="py-1" key={individualId}>
                  <a className="alert-link d-block text-decoration-none"
                    href={`/individuals.jsp?id=${encodeURIComponent(individualId)}`}
                    target="_blank" rel="noreferrer">
                    <span className="text-decoration-underline">{displayName || individualId}</span>
                    {displayName && displayName !== individualId && (
                      <span className="d-block small font-monospace fw-normal">{individualId}</span>
                    )}
                  </a>
                </li>
              ))}
            </ul>
          </>
        ) : failureMessage
          ? <FormattedMessage id={failureMessage} />
          : job.message || <FormattedMessage id="MOBILE_PACK_JOB_FAILED" />}
      </Alert>}
    </Card.Body></Card>
  );
}
