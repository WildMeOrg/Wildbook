import React, { useEffect, useMemo, useState } from "react";
import { Spinner } from "react-bootstrap";
import { useSearchParams } from "react-router-dom";
import { MAX_POLL_CYCLES, POLL_INTERVAL_MS } from "../Encounter/pollingHelpers";
import { EncounterTable } from "../RecordDetail/RecordTable";
import {
  encounterUrl,
  individualUrl,
  useLabels,
} from "../RecordDetail/RecordLayout";
import SightingMedia from "./SightingMedia";
import {
  isDetecting,
  parents,
  photoKey,
  selectedAnnotation,
} from "./sightingPhotos";
import { SightingHeading } from "./SightingSidebar";

// Mount only during detection or preparation of a recent upload. Do not overlap requests, replace
// an active draft, or spend the polling budget in an invisible browser tab.
function MediaProgress({ refresh, paused, detecting }) {
  const t = useLabels();
  const [cycles, setCycles] = useState(0);
  const exhausted = cycles >= MAX_POLL_CYCLES;
  useEffect(() => {
    if (paused || exhausted) return;
    let stopped = false;
    let timeout;
    const check = async () => {
      if (document.hidden) {
        timeout = setTimeout(check, POLL_INTERVAL_MS);
        return;
      }
      await refresh({ cancelRefetch: false });
      if (!stopped) setCycles((n) => n + 1);
    };
    timeout = setTimeout(check, POLL_INTERVAL_MS);
    return () => {
      stopped = true;
      clearTimeout(timeout);
    };
  }, [refresh, cycles, paused, exhausted]);
  return (
    <div className="sighting-detection" role="status">
      {!exhausted && (
        <Spinner animation="border" size="sm" aria-hidden="true" />
      )}
      {t(
        detecting
          ? exhausted
            ? "OCCURRENCE_CHECK_STATUS"
            : "DETECTION_IN_PROGRESS"
          : exhausted
            ? "NO_IMAGE_AVAILABLE"
            : "LOADING_IMAGE",
      )}
      {exhausted && (
        <button
          type="button"
          className="btn btn-link p-0"
          disabled={paused}
          onClick={() => {
            setCycles(0);
            refresh();
          }}
        >
          {t("RECORD_RETRY")}
        </button>
      )}
    </div>
  );
}

function Identification({ groups, filter, setFilter }) {
  const t = useLabels();
  return (
    <div className="sighting-filters">
      <h3 className="h6">{t("OCCURRENCE_COVERAGE")}</h3>
      <div className="sighting-coverage" aria-hidden="true">
        <span
          style={{
            width: (100 * groups.identified.length) / groups.all.length + "%",
          }}
        />
      </div>
      <div
        className="d-flex flex-wrap gap-2"
        role="group"
        aria-label={t("OCCURRENCE_COVERAGE")}
      >
        {Object.entries({
          all: "OCCURRENCE_ALL",
          identified: "OCCURRENCE_LINKED",
          unidentified: "OCCURRENCE_UNLINKED",
        }).map(([key, label]) => (
          <button
            type="button"
            key={key}
            aria-pressed={key === filter}
            onClick={() => setFilter(key)}
          >
            {t(label)} <b>{groups[key].length}</b>
          </button>
        ))}
      </div>
      <small>{t("OCCURRENCE_EXPLAIN")}</small>
    </div>
  );
}

function SightingTable({
  rows,
  selection,
  select,
  firstPhoto,
  filter,
  setFilter,
}) {
  const t = useLabels();
  const [more, setMore] = useState(false);
  const groups = {
    all: rows,
    identified: rows.filter((row) => row.individualId),
    unidentified: rows.filter((row) => !row.individualId),
  };
  const individual = {
    label: "OCCURRENCE_ANIMALS",
    value: (row) =>
      [row.individualName, row.individualId].filter(Boolean).join(" "),
    render: (row) =>
      row.individualId ? (
        <a href={individualUrl(row.individualId)} title={row.individualId}>
          {row.individualName || row.individualId}
        </a>
      ) : (
        t("OCCURRENCE_UNLINKED")
      ),
  };
  const selectColumns = (columns) => {
    const core = [
      individual.label,
      "ENCOUNTER_ID",
      "SEX",
      "RECORD_HAPLOTYPE",
      "BEHAVIOR",
    ];
    const main = core.map((key) => columns.find((c) => c.label === key));
    main[1] = {
      ...main[1],
      render: (row) => (
        <div className="sighting-encounter-id">
          {firstPhoto.has(row.id) && (
            <button
              type="button"
              title={t("OCCURRENCE_SELECT_PHOTO", { id: row.id })}
              aria-label={t("OCCURRENCE_SELECT_PHOTO", { id: row.id })}
              aria-pressed={row.id === selection?.id}
              onClick={() => select(row.id)}
            >
              <i className="bi bi-image" aria-hidden="true" />
            </button>
          )}
          <a href={encounterUrl(row.id)}>{row.id}</a>
        </div>
      ),
    };
    return more
      ? [...main, ...columns.filter((c) => !core.includes(c.label))]
      : main;
  };
  const toggle = (
    <button
      type="button"
      className="sighting-options"
      aria-expanded={more}
      onClick={() => {
        if (more) setFilter("all");
        setMore(!more);
      }}
    >
      <i
        aria-hidden="true"
        className={"bi bi-chevron-" + (more ? "up" : "down")}
      />
      {t("OCCURRENCE_COLUMNS")}
    </button>
  );
  return (
    <>
      {more && (
        <Identification groups={groups} filter={filter} setFilter={setFilter} />
      )}
      <EncounterTable
        rows={groups[filter]}
        extraColumns={[individual]}
        showLocality
        selectColumns={selectColumns}
        tableOptions={{ compact: !more, selection, onSelect: select }}
      />
      {rows.length > 0 && toggle}
    </>
  );
}

export default function SightingEncounters({ data, refresh, editing }) {
  const t = useLabels();
  const { photos, encounters: rows } = data;
  const [params] = useSearchParams();
  const [picked, setPicked] = useState(null);
  // Return links can resolve late or move to a different authorized encounter
  // during detection. A deliberate choice takes precedence over the URL.
  const target = picked?.deliberate ? picked.boxId : params.get("annotationId");
  const parent = picked?.deliberate ? picked.id : params.get("encounterId");
  const match = useMemo(
    () => selectedAnnotation(photos, target, parent),
    [photos, target, parent],
  );
  const [filter, setFilter] = useState("all");
  const rowById = useMemo(() => new Map(rows.map((r) => [r.id, r])), [rows]);
  const firstPhoto = useMemo(() => {
    const map = new Map();
    photos.forEach((photo, i) =>
      parents(photo).forEach((id) => {
        if (!map.has(id)) map.set(id, i);
      }),
    );
    return map;
  }, [photos]);
  // Preserve selection by identity even if detection adds a row or reorders images.
  const preferred = match ?? picked;
  const index = Math.max(
    0,
    photos.findIndex((p) => photoKey(p) === preferred?.key),
  );
  const current = photos[index];
  const detecting = photos.some(isDetecting);
  const key = current && photoKey(current);
  const id =
    current &&
    preferred &&
    key === preferred.key &&
    parents(current).includes(preferred.id)
      ? preferred.id
      : current?.encounterId;
  const boxId = match?.boxId;
  const selection = useMemo(() => {
    if (!id) return undefined;
    if (
      picked &&
      picked.key === key &&
      picked.id === id &&
      picked.boxId === boxId
    )
      return picked;
    // Returning the same object on an unchanged poll also preserves a search.
    return { key, id, boxId };
  }, [key, id, boxId, picked]);
  useEffect(() => {
    if (selection && !picked) setPicked(selection);
  }, [selection, picked]);
  const choose = (i, id, boxId) => {
    const photo = photos[i];
    if (!photo) return;
    const next =
      id ||
      (parents(photo).includes(selection?.id)
        ? selection.id
        : photo.encounterId);
    if (
      filter !== "all" &&
      (filter === "identified") !== !!rowById.get(next)?.individualId
    )
      setFilter("all");
    setPicked({ key: photoKey(photo), id: next, boxId, deliberate: true });
  };
  const select = (id) => {
    if (firstPhoto.has(id))
      choose(parents(current).includes(id) ? index : firstPhoto.get(id), id);
  };
  return (
    <section
      className="sighting-card sighting-encounters"
      aria-label={t("OCCURRENCE_ENCOUNTERS")}
    >
      <SightingHeading title="OCCURRENCE_ENCOUNTERS" icon="list-ul" />
      {target && !match && (
        <p role="status" className="small">
          {t("OCCURRENCE_MISSING_BOX")}
        </p>
      )}
      {data.partial && !rows.length ? (
        t("OCCURRENCE_RESTRICTED")
      ) : (
        <>
          {current && (
            <SightingMedia
              occurrenceId={data.id}
              index={index}
              photos={photos}
              rowById={rowById}
              choose={choose}
              select={(box) => choose(index, box.encounterId, box.id)}
              selection={selection}
            />
          )}
          <SightingTable
            rows={rows}
            firstPhoto={firstPhoto}
            selection={selection}
            select={select}
            filter={filter}
            setFilter={setFilter}
          />
          {(detecting || photos.some((photo) => photo.previewPending)) && (
            <MediaProgress
              paused={editing}
              refresh={refresh}
              detecting={detecting}
            />
          )}
        </>
      )}
    </section>
  );
}
