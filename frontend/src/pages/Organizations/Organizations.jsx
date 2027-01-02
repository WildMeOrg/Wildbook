import React, { useEffect, useMemo, useRef, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { useQueryClient } from "react-query";
import { Button } from "react-bootstrap";
import { useIntl } from "react-intl";
import Select from "react-select";
import queryKeys from "../../constants/queryKeys";
import {
  Cell,
  Filter,
  Icon,
  LoadState,
  RosterPage,
  RosterTable,
  useLabels,
  useRoster,
} from "../../components/roster/Roster";
import MembershipDialog from "./MembershipDialog";
import { denied, membershipKey, useMemberships } from "./organizationApi";
import "./organizations.css";

function whenSaved({ changed }, action) {
  if (!changed) return "ORG_UNCHANGED";
  return action === "remove"
    ? "ORG_REMOVED"
    : action === "add"
      ? "ORG_ADDED"
      : "ORG_CREATED";
}

function DirectMembers({ data, open, hints }) {
  const t = useLabels();
  const { members, organization } = data;
  const columns = useMemo(
    () => [
      {
        label: "LOGIN_USERNAME",
        value: (row) => row.username,
        search: (row) => row.username || row.id,
      },
      { label: "NAME", value: (row) => row.fullName },
      {
        label: "ORG_ACCESS",
        value: (row) =>
          t(
            row.serviceAccount
              ? "ORG_SERVICE"
              : row.orgAdmin
                ? "ORG_MANAGER"
                : "ORG_MEMBER",
          ),
      },
      { label: "ORG_REMOVE" },
    ],
    [t],
  );
  const roster = useRoster(
    members,
    columns,
    hints.remove ? hints.username : "",
  );
  const remove = (user) => open({ action: "remove", organization, user });
  const add = () =>
    open({
      action: "add",
      organization,
      username: hints.remove ? "" : hints.username,
    });
  return (
    <section className="roster-card">
      <div className="d-flex align-items-center gap-3 flex-wrap justify-content-between mb-3">
        <h2 className="h4 mb-0">
          {t("ORG_MEMBERS")}{" "}
          <span className="roster-pill">{members.length}</span>
        </h2>
        <Button onClick={add}>
          <Icon name="person-plus" /> {t("ORG_ADD")}
        </Button>
      </div>
      <div className="mb-3">
        <Filter
          value={roster.search}
          onChange={roster.filter}
          label={t("ROSTER_FIND")}
        />
      </div>
      <RosterTable roster={roster} title={t("ORG_MEMBERS")}>
        <tbody>
          {roster.rows.map((user) => (
            <tr key={user.id} role="row">
              <th scope="row" role="rowheader" title={user.id}>
                {user.username || user.id}
              </th>
              <Cell label={t("NAME")}>{user.fullName || "—"}</Cell>
              <Cell label={t("ORG_ACCESS")}>
                <span
                  className={user.orgAdmin ? "roster-pill" : "roster-muted"}
                >
                  {columns[2].value(user)}
                </span>
              </Cell>
              <Cell className="org-actions roster-wide">
                {user.serviceAccount ? (
                  <small>{t("ORG_MANAGED")}</small>
                ) : (
                  <Button
                    variant="outline-danger"
                    className="org-remove"
                    size="sm"
                    aria-label={t("ORG_REMOVE_USER", {
                      user: user.username || user.id,
                    })}
                    onClick={() => remove(user)}
                  >
                    <Icon name="person-dash" /> {t("ORG_REMOVE")}
                  </Button>
                )}
              </Cell>
            </tr>
          ))}
        </tbody>
      </RosterTable>
    </section>
  );
}

function Directory({ scope, organizations, params, refresh, stale, fetching }) {
  const intl = useIntl();
  const t = useLabels();
  const [draft, setDraft] = useState(null);
  const [notice, setNotice] = useState(null);
  const confirmation = useRef(null);
  useEffect(() => {
    if (notice) confirmation.current?.focus();
  }, [notice]);
  const [bookmark, setBookmark] = useState(params.has("review"));
  const hints = bookmark
    ? {
        name: params.get("organization") || "",
        username: params.get("username") || "",
        remove: params.get("remove") === "1",
        create: params.get("create") === "1",
      }
    : {};
  const orgs = useMemo(() => {
    const compare = new Intl.Collator(intl.locale, { numeric: true }).compare;
    const names = new Set();
    const repeated = new Set();
    for (const org of organizations) {
      if (names.has(org.name)) repeated.add(org.name);
      names.add(org.name);
    }
    return organizations
      .map((org) => ({
        ...org,
        value: org.id,
        label: !org.name
          ? org.id
          : repeated.has(org.name)
            ? org.name + " · " + org.id
            : org.name,
      }))
      .sort((a, b) => compare(a.label, b.label));
  }, [organizations, intl.locale]);
  const matches = hints.name
    ? orgs.filter((org) => org.name === hints.name)
    : [];
  const [id, setId] = useState(() => {
    if (bookmark && hints.name)
      return matches.length === 1 ? matches[0].id : null;
    return orgs[0]?.id;
  });
  const current = orgs.find((org) => org.id === id);
  const roster = useMemberships(
    scope,
    { id: current?.id },
    !!current && !stale,
  );
  const open = (change) => {
    setNotice(null);
    setDraft(change);
  };
  const create = () =>
    open({
      action: "create",
      name: hints.create ? hints.name : "",
      username: hints.username,
    });
  const choose = (orgId) => {
    setId(orgId);
    setBookmark(false);
    setNotice(null);
    setDraft(null);
  };
  const saved = (result, action) => {
    choose(result.organization.id);
    setNotice({ message: whenSaved(result, action), success: true });
    refresh();
  };
  return (
    <>
      {bookmark && <p className="alert alert-info">{t("ORG_BOOKMARK")}</p>}
      <div role="status">
        {notice && (
          <p
            ref={confirmation}
            tabIndex={-1}
            className={
              notice.success ? "alert alert-success" : "alert alert-warning"
            }
          >
            {t(notice.message)}
          </p>
        )}
      </div>
      <section className="org-selector mb-4" aria-label={t("ORG_NAME")}>
        <div className="org-choice">
          <label className="fw-semibold mb-1" htmlFor="organization-choice">
            {t("ORG_NAME")}
          </label>
          <Select
            inputId="organization-choice"
            classNamePrefix="org-select"
            options={orgs}
            isDisabled={stale}
            value={current || null}
            onChange={(o) => choose(o.id)}
            placeholder={t("ORG_CHOOSE")}
            noOptionsMessage={() => t("NO_RESULTS_FOR_SELECTED_VIEW")}
          />
          {current && (
            <small className="roster-muted font-monospace">{current.id}</small>
          )}
        </div>
        <Button variant="outline-primary" onClick={create} disabled={stale}>
          <Icon name="plus-lg" /> {t("ORG_CREATE")}
        </Button>
      </section>
      {stale ? null : !current ? (
        fetching ? (
          <LoadState />
        ) : (
          <p>
            {bookmark && hints.name && !hints.create
              ? t("ORG_LINK_UNRESOLVED", { name: hints.name })
              : t("ORG_CHOOSE")}
          </p>
        )
      ) : roster.isError ? (
        <LoadState message={t("ROSTER_ERROR")} retry={refresh} />
      ) : !roster.isSuccess ? (
        <LoadState />
      ) : (
        <DirectMembers
          key={current.id + (bookmark ? ":prefill" : "")}
          data={roster.data}
          open={open}
          hints={hints}
        />
      )}
      {draft && (
        <MembershipDialog
          draft={draft}
          members={draft.action === "create" ? [] : roster.data?.members}
          stale={stale || (draft.action !== "create" && roster.isError)}
          scope={scope}
          close={(message) => {
            setDraft(null);
            if (message) setNotice({ message });
          }}
          saved={saved}
          refresh={refresh}
        />
      )}
    </>
  );
}

export default function Organizations({ actorId, paused = false }) {
  const t = useLabels();
  const [params] = useSearchParams();
  const client = useQueryClient();
  const [expired, setExpired] = useState(false);
  const scope = {
    actorId,
    expire() {
      setExpired(true);
      client.invalidateQueries(queryKeys.me);
    },
  };
  const list = useMemberships(scope, {}, !expired && !!actorId && !paused);
  const refresh = () => {
    if (paused) client.invalidateQueries(queryKeys.me);
    client.invalidateQueries(
      [membershipKey, actorId],
      {},
      { cancelRefetch: true },
    );
  };
  const stale = paused || list.isError;
  const locked = expired || !actorId || denied(list.error);
  // Keep the selection and a pending save warning on a transient refresh failure.
  // Loss of authorization must discard the whole directory, including the dialog.
  const data = !locked && list.data;
  return (
    <RosterPage
      kind={t("ADMINISTER")}
      title={t("ORG_EDITOR_TITLE")}
      actions={
        data && (
          <span className="roster-muted">
            <Icon name="shield-lock" />{" "}
            {t("ORG_CONTEXT", { context: data.context })}
          </span>
        )
      }
    >
      {locked ? (
        <LoadState
          message={t("ORG_DENIED")}
          retry={() => window.location.reload()}
        />
      ) : (
        <>
          {stale && <LoadState message={t("ROSTER_ERROR")} retry={refresh} />}
          {data ? (
            <Directory
              key={actorId + ":" + data.context + "?" + params.toString()}
              scope={{ ...scope, context: data.context }}
              organizations={data.organizations}
              params={params}
              refresh={refresh}
              fetching={list.isFetching}
              stale={stale}
            />
          ) : (
            !stale && <LoadState />
          )}
        </>
      )}
    </RosterPage>
  );
}
