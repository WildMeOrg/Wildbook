import React, { useEffect, useMemo, useRef, useState } from "react";
import { Button } from "react-bootstrap";
import PropTypes from "prop-types";
import { useIntl } from "react-intl";
import { encounterUrl, sexLabel, useLabels } from "./RecordLayout";

const PAGE_SIZE = 15;

export function RecordTable({
  rows,
  columns,
  allColumns = columns,
  title,
  sortBy,
  descending = false,
  compact = false,
  selection,
  onSelect,
}) {
  const t = useLabels();
  const { locale } = useIntl();
  const [page, setPage] = useState(0);
  const [search, setSearch] = useState("");
  const [sort, setSort] = useState({ key: sortBy, descending });
  const results = useMemo(() => {
    const term = search.trim().toLocaleLowerCase(locale);
    const matches = term
      ? rows.filter((row) =>
          allColumns.some((col) =>
            String(col.value?.(row) ?? "")
              .toLocaleLowerCase(locale)
              .includes(term),
          ),
        )
      : rows;
    const column = allColumns.find((col) => col.label === sort.key);
    if (!column?.value) return matches;
    const collator = new Intl.Collator(locale, { numeric: true });
    return [...matches].sort((a, b) => {
      const first = column.value(a);
      const second = column.value(b);
      const missing = (value) => value == null || value === "";
      if (missing(first) || missing(second))
        return Number(missing(first)) - Number(missing(second));
      const order =
        typeof first === "number" && typeof second === "number"
          ? first - second
          : collator.compare(first, second);
      return order * (sort.descending ? -1 : 1);
    });
  }, [rows, allColumns, sort, locale, search]);
  const lastPage = Math.max(0, Math.ceil(results.length / PAGE_SIZE) - 1);
  const current = Math.min(page, lastPage);
  const start = current * PAGE_SIZE;
  // Reveal a row selected in the gallery without resetting paging on every
  // table update. A deliberate selection can also clear a conflicting search.
  const revealed = useRef(null);
  useEffect(() => {
    if (!selection?.id || selection === revealed.current) return;
    const index = results.findIndex((row) => row.id === selection.id);
    if (
      selection.deliberate &&
      index < 0 &&
      search &&
      rows.some((row) => row.id === selection.id)
    ) {
      setSearch("");
      return;
    }
    revealed.current = selection;
    if (index >= 0) setPage(Math.floor(index / PAGE_SIZE));
  }, [results, selection, rows, search]);
  if (!rows.length) return <p className="text-secondary mb-0">{t("NONE")}</p>;

  return (
    <div>
      {(!compact || rows.length > PAGE_SIZE || search) && (
        <div className="d-flex align-items-center flex-wrap gap-2 justify-content-between mb-2">
          <span className="small text-secondary" role="status">
            {results.length
              ? t("RECORD_RANGE", {
                  first: start + 1,
                  last: Math.min(results.length, start + PAGE_SIZE),
                  total: results.length,
                })
              : t("NO_RESULTS_FOR_SELECTED_VIEW")}
          </span>
          <input
            className="form-control form-control-sm record-search"
            type="search"
            aria-label={t("SEARCH") + " " + t(title)}
            placeholder={t("SEARCH")}
            value={search}
            onChange={(event) => {
              setSearch(event.target.value);
              setPage(0);
            }}
          />
        </div>
      )}
      <div
        className="table-responsive"
        tabIndex={0}
        role="region"
        aria-label={t(title)}
      >
        <table
          className="table table-hover align-middle record-table mb-0"
          aria-label={t(title)}
        >
          <thead>
            <tr>
              {columns.map((col) => {
                const sorted = sort.key === col.label;
                return (
                  <th
                    key={col.label}
                    scope="col"
                    aria-sort={
                      sorted
                        ? sort.descending
                          ? "descending"
                          : "ascending"
                        : undefined
                    }
                  >
                    {col.value ? (
                      <button
                        type="button"
                        className="record-sort"
                        onClick={() => {
                          setSort({
                            key: col.label,
                            descending: sorted && !sort.descending,
                          });
                          setPage(0);
                        }}
                      >
                        {t(col.heading || col.label)}
                        <i
                          className={`bi ms-1 bi-${sorted ? (sort.descending ? "arrow-down" : "arrow-up") : "arrow-down-up"}`}
                          aria-hidden="true"
                        />
                      </button>
                    ) : (
                      t(col.heading || col.label)
                    )}
                  </th>
                );
              })}
            </tr>
          </thead>
          <tbody>
            {results.slice(start, start + PAGE_SIZE).map((row, i) => (
              <tr
                key={row.id ?? i}
                aria-current={
                  selection?.id && selection.id === row.id ? "true" : undefined
                }
                onClick={
                  onSelect
                    ? (event) => {
                        if (!event.target.closest("a, button"))
                          onSelect(row.id);
                      }
                    : undefined
                }
              >
                {columns.map((col) => {
                  const value = col.render ? col.render(row) : col.value(row);
                  return (
                    <td key={col.label} className={col.className}>
                      {value === "" || value == null ? "—" : value}
                    </td>
                  );
                })}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {lastPage > 0 && (
        <div className="mt-3 d-flex justify-content-end gap-2">
          <Button
            size="sm"
            variant="outline-secondary"
            disabled={!current}
            onClick={() => setPage(current - 1)}
          >
            {t("PREVIOUS")}
          </Button>
          <Button
            size="sm"
            variant="outline-secondary"
            disabled={current === lastPage}
            onClick={() => setPage(current + 1)}
          >
            {t("NEXT")}
          </Button>
        </div>
      )}
    </div>
  );
}
RecordTable.propTypes = {
  rows: PropTypes.array.isRequired,
  columns: PropTypes.array.isRequired,
  allColumns: PropTypes.array,
  title: PropTypes.string.isRequired,
  sortBy: PropTypes.string,
  descending: PropTypes.bool,
  compact: PropTypes.bool,
  selection: PropTypes.object,
  onSelect: PropTypes.func,
};

const types = (row) =>
  [
    row.hasMedia && ["IMAGES", "images"],
    row.hasVideo && ["RECORD_VIDEO", "play-btn"],
    row.hasTissue && ["BIOLOGICAL_SAMPLES", "droplet"],
    row.hasMeasurements && ["FILTER_MEASUREMENTS", "rulers"],
  ].filter(Boolean);

export function EncounterTable({
  tableOptions,
  rows,
  extraColumns,
  selectColumns,
  showLocality = false,
  showHaplotype = true,
  anonymous = false,
}) {
  const t = useLabels();
  const columns = [
    { label: "DATE", value: (row) => row.date, className: "text-nowrap" },
    {
      label: "ENCOUNTER_ID",
      value: (row) => row.id,
      render: (row) => (
        <a className="record-id" href={encounterUrl(row.id)}>
          {row.id}
        </a>
      ),
    },
    ...extraColumns,
    ...(!anonymous
      ? [
          {
            label: showLocality ? "LOCATION" : "LOCATION_ID",
            value: (row) =>
              (showLocality && row.verbatimLocality) || row.locationId,
          },
        ]
      : []),
    {
      label: "RECORD_DATA_TYPES",
      value: (row) =>
        types(row)
          .map(([key]) => t(key))
          .join(", "),
      render: (row) =>
        types(row).length ? (
          <a href={encounterUrl(row.id)} className="d-flex gap-2">
            {types(row).map(([key, icon]) => (
              <i
                key={key}
                className={"bi bi-" + icon}
                title={t(key)}
                aria-label={t(key)}
                role="img"
              />
            ))}
          </a>
        ) : (
          "—"
        ),
    },
    { label: "ALTERNATE_ID", value: (row) => row.otherCatalogNumbers },
    { label: "SEX", value: (row) => sexLabel(row.sex, t) },
    { label: "BEHAVIOR", value: (row) => row.behavior },
    ...(showHaplotype
      ? [{ label: "RECORD_HAPLOTYPE", value: (row) => row.haplotype }]
      : []),
  ];
  return (
    <RecordTable
      rows={rows}
      columns={selectColumns ? selectColumns(columns) : columns}
      allColumns={columns}
      title="ENCOUNTERS"
      sortBy="DATE"
      descending
      {...tableOptions}
    />
  );
}
