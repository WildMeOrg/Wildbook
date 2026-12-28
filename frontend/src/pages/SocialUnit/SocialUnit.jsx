import React, { useMemo, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { useQuery } from "react-query";
import { useIntl } from "react-intl";
import axios from "axios";
import useGetMe from "../../models/auth/users/useGetMe";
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
import "./socialUnit.css";

const endpoint = "/api/v3/individuals/info/social-unit";
class InvalidUnitResponse extends Error {}

const span = (years) =>
  years.length ? years[years.length - 1] - years[0] : null;
const yearRange = (years) =>
  !years.length
    ? "—"
    : years.length === 1
      ? years[0]
      : years[0] + "–" + years[years.length - 1];

function useUnit(name, viewerId, members, refresh) {
  return useQuery(
    ["socialUnit", name, viewerId, members],
    async ({ signal }) => {
      if (members) {
        // Searching is immediate. Allow the visible page to settle before
        // resolving its thumbnails, and skip requests React Query cancelled.
        await new Promise((resolve) => setTimeout(resolve, 220));
        if (signal?.aborted) throw new Error("Cancelled");
      }
      const params = new URLSearchParams({ name });
      members?.forEach((id) => params.append("member", id));
      const { data } = await axios.get(endpoint, { params, signal });
      const list = members ? data?.photos : data?.members;
      if (data?.success !== true || data.name !== name || !Array.isArray(list))
        throw new InvalidUnitResponse("Invalid social unit response");
      return data;
    },
    {
      enabled: !!viewerId && !!name && (!members || members.length > 0),
      retry: false,
      cacheTime: 0,
      refetchOnWindowFocus: false,
      onError: (error) => {
        if (
          refresh &&
          (error instanceof InvalidUnitResponse ||
            [401, 403, 404].includes(error?.response?.status))
        )
          refresh();
      },
    },
  );
}

function memberColumns(nicknames, intl) {
  const sex = ({ sex }) => {
    switch (sex?.toLowerCase()) {
      case "male":
        return intl.formatMessage({ id: "UNIT_MALE" });
      case "female":
        return intl.formatMessage({ id: "UNIT_FEMALE" });
      case "unknown":
        return intl.formatMessage({ id: "UNKNOWN" });
      default:
        return sex;
    }
  };
  const membership = (label, shortLabel, field) => ({
    label,
    shortLabel,
    field,
    value: (row) =>
      row.periods.reduce(
        (latest, p) =>
          (latest?.startDate ?? "") > (p.startDate ?? "") ? latest : p,
        null,
      )?.[field],
    search: (row) => row.periods.map((p) => p[field]).join(" "),
  });
  return [
    {
      label: "UNIT_INDIVIDUAL",
      value: (r) => r.displayName,
      search: (r) => [r.displayName, r.firstSeen].join(" "),
    },
    ...(nicknames
      ? [{ label: "UNIT_NICKNAME", value: (r) => r.nickname }]
      : []),
    { label: "SEX", value: sex, prefixOnly: true },
    {
      label: "ENCOUNTERS",
      shortLabel: "UNIT_COUNT",
      value: (r) => r.numberEncounters,
    },
    { label: "UNIT_LOCATIONS", value: (r) => r.numberLocations },
    {
      label: "UNIT_SPAN",
      shortLabel: "UNIT_PERIOD",
      value: (r) => span(r.years),
      search: (r) => r.years.join(" "),
    },
    membership("GROUP_ROLE", "UNIT_ROLE", "role"),
    membership("UNIT_START", "UNIT_FROM", "startDate"),
    membership("UNIT_END", "UNIT_TO", "endDate"),
  ];
}

function Thumbnail({ url }) {
  const [broken, setBroken] = useState(null);
  let safe = false;
  if (url && broken !== url) {
    try {
      safe = ["https:", "http:"].includes(
        new URL(url, window.location.origin).protocol,
      );
    } catch {
      safe = false;
    }
  }
  return (
    <span className="unit-thumbnail">
      {safe ? (
        <img
          src={url}
          alt=""
          loading="lazy"
          referrerPolicy="no-referrer"
          onError={() => setBroken(url)}
        />
      ) : (
        <Icon name="image" />
      )}
    </span>
  );
}

// All rows share a calendar scale, even when the list is filtered or paged.
function SightingYears({ years, scale, selected }) {
  const t = useLabels();
  if (!years.length) return "—";
  const label = t("UNIT_SEEN_YEARS", { years: years.join(", ") });
  const points = years.map((year) => ({
    year,
    x: span(scale) ? 5 + ((year - scale[0]) / span(scale)) * 110 : 60,
  }));
  return (
    <div className="unit-years">
      <span>{t("UNIT_N_YEARS", { n: span(years) })}</span>
      {years.length > 1 ? (
        <details>
          <summary>{yearRange(years)}</summary>
          <small>{label}</small>
        </details>
      ) : (
        <small className="roster-muted">{years[0]}</small>
      )}
      <svg viewBox="0 0 120 14" role="img" aria-label={label}>
        <title>{label}</title>
        <line x1="5" x2="115" y1="7" y2="7" />
        {points.map(({ year, x }) => (
          <circle
            key={year}
            cx={x}
            cy="7"
            r={String(year) === selected ? 5 : 2.4}
          />
        ))}
      </svg>
    </div>
  );
}

function MemberRows({ row, columns, url, scale, year }) {
  const t = useLabels();
  const intl = useIntl();
  const periods = row.periods.length ? row.periods : [{}];
  return (
    <tbody>
      {periods.map((period, i) => (
        <tr role="row" key={i}>
          {!i && (
            <th role="rowheader" rowSpan={periods.length} scope="rowgroup">
              <a
                className="unit-member"
                href={"/individuals.jsp?number=" + encodeURIComponent(row.id)}
              >
                <Thumbnail url={url} />
                <span>
                  <strong>{row.displayName}</strong>
                  {row.firstSeen && (
                    <small className="roster-muted d-block fw-normal">
                      {t("UNIT_FIRST", {
                        date: (
                          <time dateTime={row.firstSeen}>{row.firstSeen}</time>
                        ),
                      })}
                    </small>
                  )}
                </span>
              </a>
            </th>
          )}
          {columns.slice(1).map(({ label, field, value }) => {
            if (i && !field) return null;
            const item = field ? period[field] : value(row);
            return (
              <Cell
                key={label}
                label={t(label)}
                rowSpan={field ? 1 : periods.length}
                className={
                  field === "role"
                    ? "roster-wide"
                    : field || label === "SEX"
                      ? "unit-fixed"
                      : undefined
                }
              >
                {!!i && field === "role" && (
                  <span className="visually-hidden">{row.displayName} </span>
                )}
                {label === "UNIT_SPAN" ? (
                  <SightingYears
                    years={row.years}
                    scale={scale}
                    selected={year}
                  />
                ) : typeof item === "number" ? (
                  intl.formatNumber(item)
                ) : (
                  item || "—"
                )}
              </Cell>
            );
          })}
        </tr>
      ))}
    </tbody>
  );
}

function Members({ data, viewerId, refresh }) {
  const intl = useIntl();
  const t = useLabels();
  const { members, nicknames, name } = data;
  const [year, setYear] = useState("");
  const years = useMemo(
    () =>
      Array.from(new Set(members.flatMap((row) => row.years))).sort(
        (a, b) => a - b,
      ),
    [members],
  );
  const selected = years.includes(Number(year)) ? year : "";
  const columns = useMemo(
    () => memberColumns(nicknames, intl),
    [nicknames, intl],
  );
  const rows = useMemo(
    () =>
      selected
        ? members.filter((row) => row.years.includes(Number(selected)))
        : members,
    [members, selected],
  );
  const roster = useRoster(rows, columns);
  const photos = useUnit(
    name,
    viewerId,
    roster.rows.map((r) => r.id).sort(),
    refresh,
  );
  const urls = new Map(
    photos.isSuccess ? photos.data.photos.map((p) => [p.id, p.url]) : [],
  );
  const metrics = [
    ["UNIT_RECORDED", "people", intl.formatNumber(members.length)],
    [
      "ENCOUNTERS",
      "journal-text",
      intl.formatNumber(
        members.reduce((total, r) => total + r.numberEncounters, 0),
      ),
    ],
    ["UNIT_YEARS", "calendar3", yearRange(years)],
  ];
  return (
    <>
      <dl className="unit-summary">
        {metrics.map(([id, icon, value]) => (
          <div key={id}>
            <dt>
              <Icon name={icon} /> {t(id)}
            </dt>
            <dd>{value}</dd>
          </div>
        ))}
      </dl>
      <section className="roster-card">
        <div className="d-flex flex-wrap align-items-center justify-content-between gap-3 mb-2">
          <h2 className="h4 mb-0">{t("UNIT_MEMBERS")}</h2>
          <div className="unit-filters">
            <Filter
              label={t("ROSTER_FIND")}
              value={roster.search}
              onChange={roster.filter}
            />
            {years.length > 0 && (
              <select
                className="form-select"
                aria-label={t("UNIT_FILTER_YEAR")}
                value={selected}
                onChange={(e) => {
                  setYear(e.target.value);
                  roster.setPage(0);
                }}
              >
                <option value="">{t("UNIT_ALL_YEARS")}</option>
                {years.map((v) => (
                  <option value={v} key={v}>
                    {v}
                  </option>
                ))}
              </select>
            )}
          </div>
        </div>
        <div className="small mb-3">
          <div className="roster-muted">{t("UNIT_SCOPE")}</div>
          <details className="unit-guide">
            <summary>{t("UNIT_DATES")}</summary>
            <p className="roster-muted mb-0">{t("UNIT_DATE_GUIDE")}</p>
          </details>
          {selected && (
            <div role="status" className="mt-2 fw-medium">
              {t("UNIT_FILTER_SCOPE", { year: selected })}
            </div>
          )}
        </div>
        {photos.isError && (
          <LoadState
            message={t("UNIT_PHOTO_ERROR")}
            retry={() => {
              refresh();
              photos.refetch();
            }}
          />
        )}
        <RosterTable
          title={t("UNIT_MEMBERS")}
          roster={roster}
          groups={[
            { label: "IDENTITY", span: nicknames ? 3 : 2 },
            { label: "ENCOUNTERS", span: 3 },
            { label: "UNIT_MEMBERSHIP", span: 3 },
          ]}
        >
          {roster.rows.map((row) => (
            <MemberRows
              key={row.id}
              row={row}
              columns={columns}
              url={urls.get(row.id)}
              scale={years}
              year={selected}
            />
          ))}
        </RosterTable>
      </section>
    </>
  );
}

export default function SocialUnit() {
  const t = useLabels();
  const account = useGetMe();
  const viewerId =
    account.isLoading || account.isError ? null : account.data?.id;
  const [params] = useSearchParams();
  const value = params.get("name");
  const name = value?.trim() ? value : "";
  const unit = useUnit(name, viewerId);
  if (account.isLoading) return <LoadState />;
  if (account.errorStatusCode === 401 || unit.error?.response?.status === 401) {
    return (
      <RosterPage kind={t("UNIT_LABEL")} title={t("UNIT_MEMBERS")}>
        <p role="alert">{t("ERROR_PAGE_UNAUTHORIZED_DESC")}</p>
        <a
          className="btn btn-primary"
          href={window.location.href.split("#")[0]}
        >
          {t("LOGIN_SIGN_IN")}
        </a>
      </RosterPage>
    );
  }
  if (!viewerId)
    return <LoadState message={t("ROSTER_ERROR")} retry={account.refetch} />;
  const unavailable =
    !name || [400, 403, 404].includes(unit.error?.response?.status);
  return (
    <RosterPage
      className="unit-page"
      kind={t("UNIT_LABEL")}
      title={unit.isSuccess ? unit.data.name : t("UNIT_MEMBERS")}
      actions={
        unit.isSuccess && (
          <a
            className="btn btn-outline-primary"
            href={
              "/individualSearchResults.jsp?community=" +
              encodeURIComponent(name)
            }
          >
            <Icon name="search" /> {t("UNIT_SEARCH")}
          </a>
        )
      }
    >
      {unavailable ? (
        <LoadState message={t("UNIT_UNAVAILABLE")} />
      ) : unit.isError ? (
        <LoadState message={t("ROSTER_ERROR")} retry={unit.refetch} />
      ) : !unit.isSuccess ? (
        <LoadState />
      ) : (
        <Members
          key={name}
          data={unit.data}
          viewerId={viewerId}
          refresh={unit.refetch}
        />
      )}
    </RosterPage>
  );
}
