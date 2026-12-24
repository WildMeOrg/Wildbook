import React, { useMemo, useState } from "react";
import { Button } from "react-bootstrap";
import { EncounterTable } from "../RecordDetail/RecordTable";
import {
  individualUrl,
  occurrenceUrl,
  Panel,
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

export function SightingLink({ id, researcher }) {
  return !id ? null : researcher ? (
    <a className="record-id" href={occurrenceUrl(id)}>
      {id}
    </a>
  ) : (
    <span className="record-id">{id}</span>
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

export default function EncounterHistory({ data, peers, query }) {
  const t = useLabels();
  const [selected, choose] = useState(undefined);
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
    <Panel title="IND_HISTORY" icon="calendar3">
      <Frequency rows={data.encounters} selected={selected} choose={choose} />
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
        anonymous={data.anonymous}
        showHaplotype={data.showSamples}
        extraColumns={[
          {
            label: "RECORD_SIGHTING",
            value: (r) => r.occurrenceId,
            render: (r) =>
              r.occurrenceId ? (
                <SightingLink
                  id={r.occurrenceId}
                  researcher={data.researcher}
                />
              ) : null,
          },
          {
            label: "IND_TOGETHER",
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
    </Panel>
  );
}
