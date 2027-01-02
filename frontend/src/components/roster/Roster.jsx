import React, {
  useCallback,
  useContext,
  useMemo,
  useRef,
  useState,
} from "react";
import { Button, Container, Spinner } from "react-bootstrap";
import { useIntl } from "react-intl";
import ThemeColorContext from "../../ThemeColorProvider";
import "./roster.css";

export function useLabels() {
  const intl = useIntl();
  return useCallback(
    (id, values) => intl.formatMessage({ id }, values),
    [intl],
  );
}

export function Icon({ name }) {
  return <i className={"bi bi-" + name} aria-hidden="true" />;
}

export function RosterPage({ kind, title, actions, children, className = "" }) {
  const { primaryColors: primary, grayColors: gray } =
    useContext(ThemeColorContext);
  return (
    <Container
      as="main"
      className={"roster-page py-4 px-3 " + className}
      style={{
        "--roster-ink": primary.primary800,
        "--roster-link": primary.primary700,
        "--roster-wash": primary.primary50,
        "--roster-accent": primary.primary500,
        "--roster-line": gray.gray100,
        "--roster-muted": gray.gray600,
      }}
    >
      <header className="d-flex flex-wrap align-items-end gap-3 justify-content-between mb-4">
        <div>
          <span className="roster-pill">{kind}</span>
          <h1 className="fw-semibold mt-2 mb-0">{title}</h1>
        </div>
        {actions}
      </header>
      {children}
    </Container>
  );
}

export function LoadState({ message, retry }) {
  const t = useLabels();
  if (message === undefined)
    return (
      <div className="my-4 text-center" role="status">
        <Spinner size="sm" animation="border" aria-hidden="true" />{" "}
        {t("LOADING")}
      </div>
    );
  return (
    <div className="alert alert-warning" role="alert">
      {message || t("ROSTER_ERROR")}
      {retry && (
        <Button
          variant="outline-dark"
          size="sm"
          className="ms-2"
          onClick={retry}
        >
          {t("RETRY")}
        </Button>
      )}
    </div>
  );
}

const PAGE_SIZE = 10;

export function useRoster(rows, columns, initialSearch = "") {
  const { locale } = useIntl();
  const [search, setSearch] = useState(initialSearch);
  const [page, setPage] = useState(0);
  const [sort, setSort] = useState({ desc: false });
  const sortable = columns.filter((c) => c.value);
  const column = sortable.find((c) => c.label === sort.column) ?? sortable[0];
  const sorted = useMemo(() => {
    if (!column) return rows;
    const compare = new Intl.Collator(locale, { numeric: true }).compare;
    const values = new Map(
      rows.map((r) => {
        const value = column.value(r);
        return [r, value instanceof Date ? value.getTime() : value];
      }),
    );
    const empty = (value) =>
      value == null || value === "" || Number.isNaN(value);
    return [...rows].sort((a, b) => {
      const first = values.get(a);
      const second = values.get(b);
      if (empty(first) !== empty(second)) return empty(first) ? 1 : -1;
      const order = empty(first)
        ? 0
        : typeof first === "number" && typeof second === "number"
          ? first - second
          : compare(first, second);
      return (sort.desc ? -order : order) || compare(a.id, b.id);
    });
  }, [column, locale, rows, sort.desc]);
  const ordered = useMemo(() => {
    const term = search.trim().toLocaleLowerCase(locale);
    return term
      ? sorted.filter(
          (row) =>
            row.id.toLocaleLowerCase(locale) === term ||
            columns.some((col) => {
              const value = String(
                (col.search ?? col.value)?.(row) ?? "",
              ).toLocaleLowerCase(locale);
              return col.prefixOnly
                ? value.startsWith(term)
                : value.includes(term);
            }),
        )
      : sorted;
  }, [columns, locale, search, sorted]);
  const last = Math.max(0, Math.ceil(ordered.length / PAGE_SIZE) - 1);
  const offset = Math.min(last, page) * PAGE_SIZE;
  return {
    rows: ordered.slice(offset, offset + PAGE_SIZE),
    total: ordered.length,
    offset,
    page: Math.min(last, page),
    last,
    setPage,
    search,
    filter: (value) => {
      setSearch(value);
      setPage(0);
    },
    columns,
    sort: { column: column?.label, desc: sort.desc },
    sortBy: (label) => {
      setSort({ column: label, desc: label === column?.label && !sort.desc });
      setPage(0);
    },
  };
}

export function Filter({ label, value, onChange, autoFocus }) {
  const t = useLabels();
  const input = useRef(null);
  return (
    <div className="roster-filter">
      <Icon name="search" />
      <input
        ref={input}
        type="text"
        className="form-control"
        aria-label={label}
        placeholder={label}
        value={value}
        onChange={(e) => onChange(e.target.value)}
        autoComplete="off"
        autoFocus={autoFocus}
      />
      {value && (
        <button
          type="button"
          className="btn"
          onClick={() => {
            onChange("");
            input.current.focus();
          }}
          aria-label={t("CLEAR")}
        >
          <Icon name="x-lg" />
        </button>
      )}
    </div>
  );
}

export function Cell({ label, children, ...props }) {
  return (
    <td role="cell" {...props}>
      {label && (
        <span className="roster-mobile-label" aria-hidden="true">
          {label}
        </span>
      )}
      {children}
    </td>
  );
}

export function RosterTable({ roster, title, groups, children }) {
  const t = useLabels();
  const { rows, columns, page, last, sort, sortBy, setPage, total, offset } =
    roster;
  const table = useRef(null);
  const turnPage = (n) => {
    setPage(n);
    table.current.focus();
    table.current.scrollIntoView?.({ block: "start" });
  };
  const direction = sort.desc ? "descending" : "ascending";
  const arrow = sort.desc ? "arrow-down" : "arrow-up";
  return (
    <>
      {sort.column && (
        <div className="roster-mobile-sort">
          <label>
            {t("ROSTER_SORT")}
            <select
              className="form-select"
              value={sort.column}
              onChange={(e) => sortBy(e.target.value)}
            >
              {columns
                .filter((col) => col.value)
                .map((col) => (
                  <option key={col.label} value={col.label}>
                    {t(col.label)}
                  </option>
                ))}
            </select>
          </label>
          <Button
            variant="outline-secondary"
            aria-label={t("ROSTER_REVERSE")}
            onClick={() => sortBy(sort.column)}
          >
            <Icon name={arrow} />
          </Button>
        </div>
      )}
      <div className="table-responsive">
        <table
          role="table"
          ref={table}
          tabIndex={-1}
          className="table roster-table align-middle mb-0"
          aria-label={title}
        >
          {groups?.map(({ label, span }) => (
            <colgroup key={label} span={span} />
          ))}
          <thead>
            {groups && (
              <tr className="roster-groups" role="row">
                {groups.map(({ label, span }) => (
                  <th scope="colgroup" colSpan={span} key={label}>
                    {t(label)}
                  </th>
                ))}
              </tr>
            )}
            <tr role="row">
              {columns.map(({ label, shortLabel, value }) => (
                <th
                  role="columnheader"
                  key={label}
                  scope="col"
                  aria-sort={sort.column === label ? direction : undefined}
                >
                  {value && (
                    <span className="roster-mobile-label">{t(label)}</span>
                  )}
                  {value ? (
                    <button
                      type="button"
                      title={shortLabel && t(label)}
                      onClick={() => sortBy(label)}
                    >
                      {t(shortLabel ?? label)}{" "}
                      <Icon
                        name={sort.column === label ? arrow : "arrow-down-up"}
                      />
                    </button>
                  ) : (
                    <span className="visually-hidden">{t(label)}</span>
                  )}
                </th>
              ))}
            </tr>
          </thead>
          {children}
        </table>
      </div>
      <div className="d-flex flex-wrap gap-2 align-items-center justify-content-between mt-3">
        <span role="status" className="roster-muted">
          {total
            ? t("ROSTER_ROWS", {
                first: offset + 1,
                last: offset + rows.length,
                total,
              })
            : t("NO_RESULTS_FOR_SELECTED_VIEW")}
        </span>
        {last > 0 && (
          <div className="d-flex gap-2">
            <Button
              size="sm"
              variant="outline-secondary"
              disabled={!page}
              onClick={() => turnPage(page - 1)}
            >
              <Icon name="chevron-left" /> {t("PREVIOUS")}
            </Button>
            <Button
              size="sm"
              variant="outline-secondary"
              disabled={page >= last}
              onClick={() => turnPage(page + 1)}
            >
              {t("NEXT")} <Icon name="chevron-right" />
            </Button>
          </div>
        )}
      </div>
    </>
  );
}
