import React, { useMemo, useState } from "react";
import { Button } from "react-bootstrap";
import { EncounterTable } from "../RecordDetail/RecordTable";
import {
  individualUrl,
  occurrenceUrl,
  encounterUrl,
  Metrics,
  useLabels,
} from "../RecordDetail/RecordLayout";

export function year(row) {
  const value = row.date?.match(/^(\d{4})(?:-| |$)/);
  return value && Number(value[1]) > 0 ? Number(value[1]) : null;
}

export function yearRange(rows) {
  const dates = rows.map(year).filter(Boolean);
  return dates.length
    ? [
        dates.reduce((a, b) => Math.min(a, b)),
        dates.reduce((a, b) => Math.max(a, b)),
      ]
    : [];
}

export function annualCounts(rows) {
  const counts = new Map();
  for (const row of rows) {
    const y = year(row);
    counts.set(y, (counts.get(y) || 0) + 1);
  }
  const [first, last] = yearRange(rows);
  // Preserve empty years, but do not create thousands of elements for an outlying date.
  if (last - first <= 100) {
    for (let y = first; y <= last; y++) if (!counts.has(y)) counts.set(y, 0);
  }
  return Array.from(counts, ([y, n]) => ({ y, n })).sort(
    (a, b) => (a.y ?? Infinity) - (b.y ?? Infinity),
  );
}

function Frequency({ rows, selected, choose }) {
  const t = useLabels();
  const bins = useMemo(() => annualCounts(rows), [rows]);
  const max = bins.reduce((best, bin) => Math.max(best, bin.n), 1);
  if (!bins.length) return null;
  return (
    <div className="mb-4">
      <div className="d-flex gap-2 align-items-baseline justify-content-between">
        <h3 className="h6">{t("IND_YEAR_COUNTS")}</h3>
        {selected !== undefined && (
          <Button
            size="sm"
            variant="outline-secondary"
            onClick={() => choose(undefined)}
          >
            {t("RESET")}
          </Button>
        )}
      </div>
      <p className="text-secondary small mb-2">{t("IND_YEAR_HELP")}</p>
      <div
        className="annual-chart"
        role="group"
        aria-label={t("IND_YEAR_COUNTS")}
      >
        {bins.map(({ y, n }, i) => (
          <React.Fragment key={y || "unknown"}>
            {y && i > 0 && y - bins[i - 1].y > 1 && (
              <span aria-hidden="true" className="align-self-end">
                …
              </span>
            )}
            <button
              type="button"
              disabled={!n}
              className="annual-bin"
              aria-pressed={selected === y}
              aria-label={t("IND_YEAR_LABEL", {
                year: y || t("IND_UNDATED"),
                count: n,
              })}
              onClick={() => choose(selected === y ? undefined : y)}
            >
              <span className="annual-count">{n}</span>
              <span
                aria-hidden="true"
                className="annual-bar"
                style={{ height: n ? Math.max(2, (76 * n) / max) : 0 }}
              />
              <span className="annual-label">{y || t("IND_UNDATED")}</span>
            </button>
          </React.Fragment>
        ))}
      </div>
    </div>
  );
}

// Retain complete identifiers as accessible names, tooltips and link targets.
const compactId = (id) =>
  /^[a-f0-9]{8}-[a-f0-9-]{27}$/i.test(id) ? id.slice(0, 8) + "…" : id;

export function SightingLink({ id, researcher, compact = false }) {
  return !id ? null : researcher ? (
    <a
      className="record-id"
      title={id}
      aria-label={id}
      href={occurrenceUrl(id)}
    >
      {compact ? compactId(id) : id}
    </a>
  ) : (
    <span title={id} className="record-id">
      {compact ? compactId(id) : id}
    </span>
  );
}

// Large histories can share hundreds of sightings per pair. Create the
// links only while an evidence list is open.
export function SharedSightings({ peer, researcher, summary }) {
  const [expanded, expand] = useState(false);
  return (
    <details onToggle={(event) => expand(event.currentTarget.open)}>
      <summary>{summary}</summary>
      {expanded && (
        <div className="connection-evidence">
          {peer.sightings.map((s) => (
            <div key={s.id}>
              <SightingLink id={s.id} researcher={researcher} />{" "}
              {s.locations?.join(", ")}
            </div>
          ))}
        </div>
      )}
    </details>
  );
}

function PeerList({ items }) {
  const t = useLabels();
  const links = (peers) =>
    peers.map((peer, i) => (
      <React.Fragment key={peer.id}>
        {i > 0 && ", "}
        <a title={peer.id} href={individualUrl(peer.id)}>
          {peer.name || peer.id}
        </a>
      </React.Fragment>
    ));
  if (items.length <= 4) return items.length ? links(items) : "—";
  return (
    <>
      {links(items.slice(0, 3))}
      <details>
        <summary>
          {t("MORE_DETAILS")} (+{items.length - 3})
        </summary>
        {links(items.slice(3))}
      </details>
    </>
  );
}

export default function EncounterHistory({ data, peers, query, sightings }) {
  const t = useLabels();
  const [selected, choose] = useState(undefined);
  const [allColumns, setAllColumns] = useState(false);
  const [chart, setChart] = useState(false);
  const [first, last] = yearRange(data.encounters);
  const pickColumns = (columns) => {
    const order = [
      "DATE",
      "LOCATION",
      "ENCOUNTER_ID",
      "RECORD_SIGHTING",
      "IND_COOCCURRENCES",
      "BEHAVIOR",
    ];
    const primary = order
      .map((key) => columns.find((col) => col.label === key))
      .filter(Boolean);
    if (allColumns)
      return [
        ...primary,
        ...columns.filter((col) => !order.includes(col.label)),
      ];
    return primary.map((col) =>
      col.label !== "ENCOUNTER_ID"
        ? col
        : {
            ...col,
            heading: "ENCOUNTER",
            render: (row) => (
              <a
                className="record-id"
                href={encounterUrl(row.id)}
                title={row.id}
                aria-label={row.id}
              >
                {compactId(row.id)}
              </a>
            ),
          },
    );
  };
  const groups = useMemo(() => {
    const index = new Map();
    peers.forEach((peer) =>
      peer.sightings.forEach((s) => {
        if (!index.has(s.id)) index.set(s.id, []);
        index.get(s.id).push(peer);
      }),
    );
    return index;
  }, [peers]);
  const rows =
    selected === undefined
      ? data.encounters
      : data.encounters.filter((row) => year(row) === selected);
  function members(row) {
    return groups.get(row.occurrenceId) || [];
  }
  return (
    <section
      className="record-card individual-encounters"
      id="encounterHistory"
      aria-label={t("IND_HISTORY")}
    >
      <Metrics
        entries={[
          ["ENCOUNTERS", data.encounters.length],
          ["IND_SIGHTINGS", sightings],
          ["IND_FIRST_YEAR", first],
          ["IND_LAST_YEAR", last],
        ]}
      />
      <div className="individual-data-options">
        <button
          type="button"
          aria-expanded={chart}
          onClick={() => {
            setChart(!chart);
            choose(undefined);
          }}
        >
          <i className="bi bi-bar-chart me-1" aria-hidden="true" />
          {t("IND_YEAR_COUNTS")}
        </button>
        <label className="small">
          <input
            className="form-check-input me-1"
            type="checkbox"
            checked={allColumns}
            onChange={(e) => setAllColumns(e.target.checked)}
          />
          {t("IND_ALL_COLUMNS")}
        </label>
      </div>
      {chart && (
        <Frequency rows={data.encounters} selected={selected} choose={choose} />
      )}
      {query.isError && (
        <p role="alert">
          {t("IND_COMPANIONS_ERROR")}{" "}
          <Button variant="link" size="sm" onClick={() => query.refetch()}>
            {t("RECORD_RETRY")}
          </Button>
        </p>
      )}
      <EncounterTable
        key={String(selected)}
        rows={rows}
        showLocality
        selectColumns={pickColumns}
        anonymous={data.anonymous}
        showHaplotype={data.showSamples}
        extraColumns={[
          ...(!data.anonymous
            ? [{ label: "LOCATION_ID", value: (r) => r.locationId }]
            : []),
          {
            label: "RECORD_SIGHTING",
            value: (r) => r.occurrenceId,
            render: (r) =>
              r.occurrenceId ? (
                <SightingLink
                  compact={!allColumns}
                  id={r.occurrenceId}
                  researcher={data.researcher}
                />
              ) : null,
          },
          {
            label: "IND_COOCCURRENCES",
            value: (r) =>
              members(r)
                .map((peer) => peer.name || peer.id)
                .join(", "),
            render: (r) =>
              !r.occurrenceId ? null : query.isLoading ? (
                t("LOADING")
              ) : query.isError ? (
                t("UNKNOWN")
              ) : (
                <PeerList items={members(r)} />
              ),
          },
        ]}
      />
    </section>
  );
}
