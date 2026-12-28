import React, { useEffect, useRef, useState } from "react";
import { Button, Modal } from "react-bootstrap";
import { Filter, LoadState, useLabels } from "../../components/roster/Roster";
import { changeMembership, denied, useMemberships } from "./organizationApi";

const actions = { add: "ORG_ADD", remove: "ORG_REMOVE", create: "ORG_CREATE" };

function UserPicker({
  legend,
  scope,
  initialSearch,
  focusSearch,
  stale,
  selected,
  onSelect,
  members,
}) {
  const t = useLabels();
  const [term, setTerm] = useState(initialSearch);
  const [q, setQ] = useState("");
  useEffect(() => {
    const timer = setTimeout(() => setQ(term.trim()), 250);
    return () => clearTimeout(timer);
  }, [term]);
  const ready = !stale && !!q && q === term.trim();
  const users = useMemberships(scope, { q }, ready);
  const options = ready && users.isSuccess ? users.data.users : [];
  const message = !term.trim()
    ? ""
    : !ready || users.isLoading
      ? t("LOADING")
      : !users.isSuccess
        ? ""
        : options.length === 0
          ? t(q.length === 1 ? "ORG_LONGER_SEARCH" : "ORG_NO_USER")
          : users.data.more
            ? t("ORG_REFINE")
            : t("ORG_RESULTS", { n: options.length });
  return (
    <fieldset hidden={stale} disabled={stale}>
      <legend className="h6">{legend}</legend>
      <Filter
        label={t("ORG_USER_SEARCH")}
        autoFocus={focusSearch}
        value={term}
        onChange={(value) => {
          onSelect(null);
          setTerm(value);
        }}
      />
      <p className="small text-secondary mt-2 mb-0" role="status">
        {message}
      </p>
      {ready && users.isError && (
        <LoadState message={t("ROSTER_ERROR")} retry={users.refetch} />
      )}
      {options.length > 0 && (
        <div className="org-options">
          {options.map((user) => {
            const present = members.has(user.id);
            return (
              <label key={user.id} className="org-option">
                <input
                  type="radio"
                  name="membership-user"
                  disabled={present || user.serviceAccount}
                  checked={selected?.id === user.id}
                  onChange={() => onSelect(user)}
                />
                <span>
                  <strong>{user.username}</strong>
                  {user.fullName && (
                    <span className="ms-2">{user.fullName}</span>
                  )}
                  {user.orgAdmin && (
                    <small className="d-block">{t("ORG_MANAGER")}</small>
                  )}
                  {present && (
                    <small className="d-block">{t("ORG_ALREADY")}</small>
                  )}
                </span>
              </label>
            );
          })}
        </div>
      )}
    </fieldset>
  );
}

export default function MembershipDialog({
  scope,
  draft,
  members = [],
  stale,
  close,
  saved,
  refresh,
}) {
  const t = useLabels();
  const { action } = draft;
  const remove = action === "remove";
  const create = action === "create";
  const [name, setName] = useState(draft.name || "");
  const [previous, setPrevious] = useState(null);
  const [user, setUser] = useState(draft.user);
  const [review, setReview] = useState(remove);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const saving = useRef(false);
  const recap = useRef(null);
  const alert = useRef(null);
  useEffect(() => {
    if (error) alert.current?.focus();
  }, [error]);
  useEffect(() => {
    if (review) recap.current?.focus();
  }, [review]);
  const org = create ? { name: name.trim() } : draft.organization;
  const onlyManager =
    remove &&
    user?.orgAdmin &&
    !members.some(
      (other) =>
        other.id !== user.id && other.orgAdmin && !other.serviceAccount,
    );
  const valid = !stale && !!user?.id && (!create || !!org.name);

  async function save() {
    if (!valid || !review || saving.current) return;
    saving.current = true;
    setBusy(true);
    try {
      const result = await changeMembership(scope, action, org, user);
      saved(result, action);
    } catch (failure) {
      if (denied(failure)) {
        scope.expire();
        return;
      }
      const code = failure?.response?.data?.error;
      setError(
        code === "duplicate"
          ? "ORG_DUPLICATE"
          : ["missing", "changed", "ineligible"].includes(code)
            ? "ORG_CHANGED"
            : "ORG_SAVE_ERROR",
      );
      refresh();
    } finally {
      saving.current = false;
      setBusy(false);
    }
  }

  const dismiss = () => {
    if (!saving.current) close(error || (stale ? "ORG_RECHECK" : null));
  };

  return (
    <Modal
      show
      centered
      onHide={dismiss}
      aria-labelledby="org-dialog-heading"
      className="org-dialog"
    >
      <Modal.Header>
        <Modal.Title id="org-dialog-heading">{t(actions[action])}</Modal.Title>
      </Modal.Header>
      <Modal.Body>
        {create && !review && (
          <label className="d-block mb-3">
            {t("ORG_NAME")}
            <input
              className="form-control mt-1"
              value={name}
              autoFocus={previous === null}
              maxLength={255}
              onChange={(e) => setName(e.target.value)}
            />
          </label>
        )}
        {!create && !review && (
          <p className="fw-semibold">{org.name || org.id}</p>
        )}
        {!review && (
          <UserPicker
            legend={t(create ? "ORG_INITIAL_USER" : "ORG_USER")}
            stale={stale}
            scope={scope}
            members={new Set(members.map((member) => member.id))}
            initialSearch={previous ?? draft.username ?? ""}
            focusSearch={!create || previous !== null}
            selected={user}
            onSelect={setUser}
          />
        )}
        {review && (
          <div ref={recap} tabIndex={-1}>
            <p className="fw-semibold">
              {t(
                remove
                  ? "ORG_CONFIRM_REMOVE"
                  : create
                    ? "ORG_CONFIRM_CREATE"
                    : "ORG_CONFIRM_ADD",
                {
                  user: user.username || user.id,
                  organization: org.name || org.id,
                },
              )}
            </p>
            {user.fullName && <p>{user.fullName}</p>}
            <p className="small text-secondary">
              {t("ORG_CONTEXT", { context: scope.context })}
              {org.id && <> · {org.id}</>}
            </p>
            {user.orgAdmin && (
              <p className="fw-semibold">{t("ORG_IS_MANAGER")}</p>
            )}
            {onlyManager && (
              <p className="alert alert-warning">{t("ORG_ONLY_MANAGER")}</p>
            )}
            <p>{t(remove ? "ORG_REMOVE_EFFECT" : "ORG_ADD_EFFECT")}</p>
            <p className="mb-0">{t("ORG_SEARCH_LAG")}</p>
          </div>
        )}
        {stale && !error && (
          <LoadState message={t("ROSTER_ERROR")} retry={refresh} />
        )}
        {error && (
          <div
            ref={alert}
            tabIndex={-1}
            className="alert alert-danger mt-3 mb-0"
            role="alert"
          >
            {t(error)}
          </div>
        )}
      </Modal.Body>
      <Modal.Footer>
        <Button variant="outline-secondary" disabled={busy} onClick={dismiss}>
          {t(error ? "CLOSE" : "CANCEL")}
        </Button>
        {!error && !remove && review && (
          <Button
            variant="outline-secondary"
            disabled={busy}
            onClick={() => {
              setPrevious(user.username || "");
              setUser(null);
              setReview(false);
            }}
          >
            {t("PREVIOUS")}
          </Button>
        )}
        {!error &&
          (review ? (
            <Button
              key="confirm"
              variant={remove ? "danger" : "primary"}
              disabled={busy || !valid}
              onClick={save}
            >
              {t(busy ? "ORG_SAVING" : actions[action])}
            </Button>
          ) : (
            <Button
              key="review"
              disabled={!valid}
              onClick={() => setReview(true)}
            >
              {t("ORG_REVIEW")}
            </Button>
          ))}
      </Modal.Footer>
    </Modal>
  );
}
