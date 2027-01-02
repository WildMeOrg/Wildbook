import React, { useContext, useId, useRef, useState } from "react";
import axios from "axios";
import { useQuery } from "react-query";
import { useLocation } from "react-router-dom";
import { FormattedMessage, useIntl } from "react-intl";
import { Button, Container, Spinner } from "react-bootstrap";
import DOMPurify from "dompurify";
import PropTypes from "prop-types";
import ThemeColorContext from "../../ThemeColorProvider";
import AuthContext from "../../AuthProvider";
import "./record.css";

// Section queries follow the profile revision and access state that opened
// them. A denied section also triggers a fresh authorization of its profile.
export const DetailScope = React.createContext(null);

export function temporaryFailure(error) {
  const status = error?.response?.status;
  return (
    status === 408 ||
    status === 429 ||
    status >= 500 ||
    (!error?.response && !error?.invalidRecord)
  );
}

// Do not keep a private record cached after logout, or carry its data across IDs.
export function useDetail(endpoint, params, enabled = true) {
  const { isLoggedIn } = useContext(AuthContext) || {};
  const scope = useContext(DetailScope);
  const revoked = useRef(false);
  const query = useQuery(
    ["detail", endpoint, params, isLoggedIn, scope?.revision],
    async ({ signal }) => {
      const { data } = await axios.get(endpoint, { params, signal });
      if (!data?.success || !data.id) {
        throw Object.assign(new Error("Invalid record"), {
          invalidRecord: true,
        });
      }
      return data;
    },
    {
      enabled,
      retry: false,
      cacheTime: 0,
      refetchOnWindowFocus: false,
      onError: (error) => {
        if (!temporaryFailure(error)) revoked.current = true;
        if (
          scope &&
          params.id === scope.id &&
          [401, 403].includes(error?.response?.status)
        )
          scope.recheck({ cancelRefetch: false });
      },
      onSuccess: () => {
        revoked.current = false;
      },
    },
  );
  // Retain an open draft on a network failure. Never restore cached data
  // on a failed retry after a denial, removal, or invalid response.
  const retained =
    enabled &&
    !!query.data &&
    query.isError &&
    !revoked.current &&
    temporaryFailure(query.error);
  return {
    ...query,
    retained,
    data: query.isSuccess || retained ? query.data : undefined,
  };
}

export function RefreshWarning({ query }) {
  const t = useLabels();
  if (!query.retained) return null;
  return (
    <div className="alert alert-warning py-2" role="alert">
      {t("RECORD_REFRESH_FAILED")}{" "}
      <Button
        size="sm"
        variant="outline-dark"
        disabled={query.isFetching}
        onClick={() => query.refetch()}
      >
        {t("RECORD_RETRY")}
      </Button>
    </div>
  );
}

export function useLabels() {
  const intl = useIntl();
  return (id, values) => intl.formatMessage({ id }, values);
}

export {
  encounterUrl,
  individualUrl,
  occurrenceUrl,
} from "../../utils/recordUrls";

export function safeUrl(value) {
  if (!value) return null;
  try {
    const url = new URL(value, window.location.origin);
    return ["https:", "http:"].includes(url.protocol) ? url.href : null;
  } catch {
    return null;
  }
}

export function sexLabel(sex, t) {
  switch (sex?.toLowerCase()) {
    case "male":
      return t("RECORD_MALE");
    case "female":
      return t("RECORD_FEMALE");
    case "unknown":
      return t("UNKNOWN");
    default:
      return sex || "—";
  }
}

function CollaborationRequest({ contact }) {
  const t = useLabels();
  const [state, setState] = useState(contact.state);
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const send = async (e) => {
    e.preventDefault();
    const message = e.currentTarget.elements.message.value;
    setBusy(true);
    try {
      const { data } = await axios.post(
        "/Collaborate",
        new URLSearchParams({
          username: contact.username,
          message,
          json: "1",
        }),
      );
      if (String(data.success) !== "true") throw new Error();
      setState("initialized");
    } catch {
      setFailed(true);
    } finally {
      setBusy(false);
    }
  };
  return (
    <details className="mt-3">
      <summary>
        {t("REQUEST_COLLAB_WITH")} {contact.displayName}
      </summary>
      {state ? (
        <p role="status">
          {t(state === "rejected" ? "REQUEST_REJECTED" : "ACCESS_PENDING")}
        </p>
      ) : (
        <form onSubmit={send}>
          <p className="mt-2">{t("RECORD_INVITATION")}</p>
          <label className="d-block">
            {t("RECORD_MESSAGE")}
            <textarea name="message" className="form-control mt-1" />
          </label>
          <Button type="submit" className="mt-2" disabled={busy}>
            {t("SUBMIT")}
          </Button>
          {failed && <p role="alert">{t("RECORD_SAVE_FAILED")}</p>}
        </form>
      )}
    </details>
  );
}

export function LoadState({ query, missing = false }) {
  const location = useLocation();
  const t = useLabels();
  if (!missing && query.isLoading)
    return (
      <div className="py-5 text-center" role="status">
        <Spinner
          animation="border"
          size="sm"
          aria-hidden="true"
          className="me-2"
        />
        {t("LOADING")}
      </div>
    );
  const { status, data } = query.error?.response || {};
  const messages = {
    400: "RECORD_MISSING_ID",
    401: "RECORD_SIGN_IN",
    403: "ACCESS_DENIED",
    404: "RECORD_NOT_FOUND",
  };
  return (
    <div className="record-card my-4 mx-auto p-4" style={{ maxWidth: 600 }}>
      <div role="alert">
        {t(
          missing
            ? "RECORD_MISSING_ID"
            : messages[status] || "RECORD_LOAD_FAILED",
        )}
      </div>
      {status === 401 && (
        <a
          href={`/react/login?redirect=${encodeURIComponent(
            location.pathname + location.search + location.hash,
          )}`}
        >
          {t("LOGIN_SIGN_IN")}
        </a>
      )}
      {status === 403 &&
        data?.contacts?.map((contact) => (
          <CollaborationRequest key={contact.username} contact={contact} />
        ))}
      {!missing && !messages[status] && (
        <Button className="mt-2" onClick={() => query.refetch()}>
          {t("RECORD_RETRY")}
        </Button>
      )}
    </div>
  );
}

export function RecordPage({ children }) {
  const {
    primaryColors: primary,
    secondaryColors: secondary,
    grayColors: gray,
  } = useContext(ThemeColorContext);
  return (
    <Container
      as="main"
      className="record-page px-3 py-4"
      style={{
        "--record-ink": primary.primary800,
        "--record-link": primary.primary700,
        "--record-accent": primary.primary500,
        "--record-wash": primary.primary50,
        "--record-mint": secondary.secondary50,
        "--record-teal": secondary.secondary800,
        "--record-line": gray.gray100,
        "--record-muted": gray.gray600,
      }}
    >
      {children}
    </Container>
  );
}

export function RecordHeader({ kind, title, id, children, data }) {
  return (
    <header className="mb-4">
      <div className="d-flex gap-2 flex-wrap align-items-center mb-2">
        <span className="record-pill">
          <FormattedMessage id={kind} />
        </span>
        {!data.editable && (
          <span className="small">
            <FormattedMessage id="RECORD_PERMISSION" />
          </span>
        )}
      </div>
      <h1 className="h2 text-break mb-1">{title || id}</h1>
      {title && title !== id && <div className="record-id mb-2">{id}</div>}
      {children}
      {data.partial && (
        <p className="text-secondary small mt-2 mb-0">
          <FormattedMessage id="RECORD_PARTIAL" />
        </p>
      )}
    </header>
  );
}

export function Panel({ title, icon, children, action, id }) {
  const t = useLabels();
  return (
    <section className="record-card h-100" aria-label={t(title)} id={id}>
      <div className="d-flex align-items-center flex-wrap justify-content-between gap-2 mb-3">
        <h2 className="h6 m-0 d-flex align-items-center gap-2 fw-bold">
          <i className={`bi bi-${icon} record-icon`} aria-hidden="true" />
          {t(title)}
        </h2>
        {action}
      </div>
      {children}
    </section>
  );
}
Panel.propTypes = {
  title: PropTypes.string.isRequired,
  icon: PropTypes.string.isRequired,
  children: PropTypes.node,
  action: PropTypes.node,
  id: PropTypes.string,
};

export function Facts({ entries }) {
  const id = useId();
  return (
    <dl className="record-facts m-0">
      {entries.map(([key, value]) => (
        <div key={key}>
          <dt id={id + key}>
            <FormattedMessage id={key} />
          </dt>
          <dd className="m-0" aria-labelledby={id + key}>
            {value === "" || value == null ? "—" : value}
          </dd>
        </div>
      ))}
    </dl>
  );
}

export function Metrics({ entries }) {
  const id = useId();
  return (
    <dl className="record-metrics mb-4">
      {entries.map(([key, value]) => (
        <div key={key}>
          <dt id={id + key}>
            <FormattedMessage id={key} />
          </dt>
          <dd className="m-0 fw-semibold" aria-labelledby={id + key}>
            {value ?? "—"}
          </dd>
        </div>
      ))}
    </dl>
  );
}

export function CommentText({ comments }) {
  const t = useLabels();
  // Classic comments contain HTML for merge history and audit entries. Preserve
  // formatting without accepting attributes, links or embedded resources.
  const markup = DOMPurify.sanitize(comments || "", {
    ALLOWED_TAGS: ["br", "p", "em", "strong", "b", "i", "ul", "li"],
    ALLOWED_ATTR: [],
    ALLOW_DATA_ATTR: false,
    ALLOW_ARIA_ATTR: false,
  });
  return markup ? (
    <div
      className="record-comments"
      role="group"
      aria-label={t("RECORD_COMMENTS")}
      tabIndex={0}
      dangerouslySetInnerHTML={{ __html: markup }}
    />
  ) : (
    <span className="text-secondary">
      <FormattedMessage id="NONE" />
    </span>
  );
}

export function Comments({ comments, action }) {
  return (
    <Panel title="RECORD_COMMENTS" icon="chat-left-text" action={action}>
      <CommentText comments={comments} />
    </Panel>
  );
}
