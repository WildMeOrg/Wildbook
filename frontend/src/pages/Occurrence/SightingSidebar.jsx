import React, { useEffect, useMemo, useRef } from "react";
import {
  CommentText,
  Facts,
  encounterUrl,
  useLabels,
} from "../RecordDetail/RecordLayout";
import SightingMap, { locations, pointLabel } from "./SightingMap";
import SightingEditor from "./SightingEditor";

export function distinct(rows, key) {
  return [...new Set(rows.map((row) => row[key]?.trim()).filter(Boolean))];
}

// A month and a day within it cannot be ordered as two exact moments.
// List imprecise dates separately and keep the original precision of endpoints.
export function dateRange(rows, t) {
  const dates = distinct(rows, "date").sort();
  const days = dates.filter((d) => d.length >= 10);
  const ranges = dates.filter((d) => d.length < 10);
  if (days.length)
    ranges.push(
      days.length === 1
        ? days[0]
        : t("OCCURRENCE_DATE_RANGE", { start: days[0], end: days.at(-1) }),
    );
  return ranges.join(", ");
}

export function SightingHeading({ icon, title }) {
  const t = useLabels();
  return (
    <h2>
      <i className={"bi bi-" + icon} aria-hidden="true" />
      {t(title)}
    </h2>
  );
}

function SightingCard({
  title,
  icon,
  operation,
  editor,
  children,
  savedValues = children,
  enabled = true,
  id,
}) {
  const t = useLabels();
  const { action, start, close, save, refresh, editable, identified } = editor;
  const canEdit = editable && enabled;
  const active = action?.operation === operation;
  const section = useRef();
  const wasOpen = useRef(false);
  const add = operation === "observations";
  const label = t(add ? "ADD" : "RECORD_EDIT") + " " + t(title);
  useEffect(() => {
    if (active) {
      section.current.querySelector("input, select, textarea")?.focus();
    } else if (wasOpen.current) {
      section.current
        .querySelector(".sighting-action")
        ?.focus({ preventScroll: true });
    }
    wasOpen.current = active;
  }, [active]);
  return (
    <section
      ref={section}
      id={id}
      aria-label={t(title)}
      className="sighting-card"
    >
      <SightingHeading icon={icon} title={title} />
      {canEdit && !active && (
        <button
          type="button"
          className="sighting-action"
          aria-label={label}
          title={label}
          disabled={!!action}
          onClick={() => start(operation)}
        >
          <i
            className={add ? "bi bi-plus-lg" : "bi bi-pencil-fill"}
            aria-hidden="true"
          />
        </button>
      )}
      {active ? (
        <SightingEditor
          action={action}
          title={t(title)}
          identified={identified}
          onSave={save}
          onClose={close}
          onConflict={refresh}
          savedValues={editor.fresh ? savedValues : null}
        />
      ) : (
        children
      )}
    </section>
  );
}

function Position({ data }) {
  const t = useLabels();
  const points = useMemo(() => locations(data), [data]);
  const coordinates =
    points.length === 1 ? (
      <bdi dir={points[0].approximate ? "auto" : "ltr"}>
        {pointLabel(points[0], t)}
      </bdi>
    ) : points.length > 1 ? (
      <details>
        <summary>{t("OCCURRENCE_POSITIONS", { count: points.length })}</summary>
        <ul
          tabIndex={0}
          aria-label={t("OCCURRENCE_POSITIONS", { count: points.length })}
          className="sighting-scroll mb-0 ps-3"
        >
          {points.map((p, i) => (
            <li key={i}>
              <bdi dir={p.approximate ? "auto" : "ltr"}>{pointLabel(p, t)}</bdi>
            </li>
          ))}
        </ul>
      </details>
    ) : null;
  return (
    <>
      <Facts
        entries={[
          [
            "LOCATION",
            distinct(data.encounters, "verbatimLocality").join(", "),
          ],
          ["LOCATION_ID", distinct(data.encounters, "locationId").join(", ")],
          ["COORDINATES", coordinates],
          ...[
            ["OCCURRENCE_BEARING", data.bearing],
            ["OCCURRENCE_DISTANCE", data.distance],
          ].filter(([, v]) => v != null),
        ]}
      />
      {points.length > 0 && <SightingMap points={points} />}
    </>
  );
}

function Group({ data, identified }) {
  return (
    <Facts
      entries={[
        ["FILTER_GROUP_BEHAVIOR", data.groupBehavior],
        ...(data.visibilityEnabled
          ? [["FILTER_VISIBILIY_INDEX", data.visibilityIndex]]
          : []),
        ["OCCURRENCE_ADULTS", data.numAdults],
        ["OCCURRENCE_IDENTIFIED", identified],
        ["OCCURRENCE_ESTIMATE", data.individualCount],
        ...[
          ["FILTER_GROUP_COMPOSITION", data.groupComposition || null],
          ["OCCURRENCE_BEST", data.bestEstimate],
          ["OCCURRENCE_MINIMUM", data.minimumEstimate],
          ["OCCURRENCE_MAXIMUM", data.maximumEstimate],
        ].filter(([, v]) => v != null),
        ...(data.species.length
          ? [
              [
                "SPECIES",
                data.species.map(({ name, nonSpecific }, i) => (
                  <React.Fragment key={name}>
                    {i > 0 && ", "}
                    {nonSpecific ? name : <i>{name}</i>}
                  </React.Fragment>
                )),
              ],
            ]
          : []),
        ...(data.behaviors.length
          ? [
              [
                "BEHAVIOR",
                data.behaviors.map((item, i) => (
                  <div key={i}>
                    {item.date} {item.name}
                  </div>
                )),
              ],
            ]
          : []),
      ]}
    />
  );
}

function Survey({ data }) {
  const t = useLabels();
  const params = new URLSearchParams({
    occID: data.id,
    surveyID: data.surveyId,
  });
  return (
    <>
      <Facts
        entries={[
          [
            "OCCURRENCE_SURVEY",
            data.surveyId && (
              <a href={"/surveys/survey.jsp?" + params}>{data.surveyId}</a>
            ),
          ],
          [
            "OCCURRENCE_TRACK",
            data.linkedTracks?.join(", ") || data.surveyTrackId,
          ],
          ["SUBMITTER", data.submitters.join(", ")],
          ["OCCURRENCE_CONTRIBUTORS", data.contributors.join(", ")],
        ].filter(([, value]) => value)}
      />
      {data.editable && data.partial && (
        <small>{t("OCCURRENCE_SURVEY_ACCESS")}</small>
      )}
    </>
  );
}

function Observations({ data }) {
  const t = useLabels();
  const remarks = new Map();
  for (const row of data.encounters) {
    const note = row.remarks?.trim();
    if (!note) continue;
    if (!remarks.has(note)) remarks.set(note, []);
    remarks.get(note).push(row.id);
  }
  return (
    <>
      {data.properties.map((item, i) => (
        <div key={item.id || i} className="mb-1">
          {item.name}: {item.value}
        </div>
      ))}
      {remarks.size > 0 && (
        <div className="sighting-scroll">
          {Array.from(remarks, ([note, ids]) => (
            <div className="mb-1" key={ids[0]}>
              <span>{t("OBSERVATION_COMMENTS")}</span>
              <div className="d-flex gap-2 flex-wrap">
                {ids.map((id) => (
                  <a
                    key={id}
                    href={encounterUrl(id)}
                    aria-label={t("OBSERVATION_COMMENTS") + " · " + id}
                    title={id}
                  >
                    {id.length > 16 ? id.slice(0, 8) + "…" : id}
                  </a>
                ))}
              </div>
              {note}
            </div>
          ))}
        </div>
      )}
      {data.comments ? (
        <>
          <span className="d-block mb-1">{t("FILTER_SIGHTING_COMMENTS")}</span>
          <CommentText comments={data.comments} />
        </>
      ) : (
        !data.properties.length && !remarks.size && <span>{t("NONE")}</span>
      )}
    </>
  );
}

export default function SightingSidebar({ data, editor }) {
  const t = useLabels();
  return (
    <div className="sighting-sidebar">
      <SightingCard
        title="DATE"
        icon="calendar"
        operation="date"
        editor={editor}
        enabled={
          !!data.dateEditable && !data.partial && data.encounters.length === 1
        }
      >
        <Facts
          entries={[
            [
              "FILTER_SIGHTING_DATE",
              dateRange(data.encounters, t) || data.date,
            ],
            [
              "VERBATIM_EVENT_DATE",
              distinct(data.encounters, "verbatimEventDate").join(", "),
            ],
          ]}
        />
      </SightingCard>
      <SightingCard
        title="LOCATION"
        icon="map"
        operation="position"
        editor={editor}
        savedValues={
          <Facts
            entries={[
              ["LATITUDE", data.latitude],
              ["LONGITUDE", data.longitude],
              ["OCCURRENCE_BEARING", data.bearing],
              ["OCCURRENCE_DISTANCE", data.distance],
            ]}
          />
        }
      >
        <Position data={data} />
      </SightingCard>
      <SightingCard
        title="OCCURRENCE_DETAILS"
        icon="list-ul"
        operation="group"
        editor={editor}
      >
        <Group data={data} identified={editor.identified} />
      </SightingCard>
      <SightingCard
        title="RECORD_PROPERTIES"
        icon="chat-right"
        operation="observations"
        id="dynamicproperty"
        editor={editor}
      >
        <Observations data={data} />
      </SightingCard>
      {(data.editable ||
        data.surveyId ||
        data.surveyTrackId ||
        data.linkedTracks ||
        data.submitters.length > 0 ||
        data.contributors.length > 0) && (
        <SightingCard
          title="OCCURRENCE_SURVEY"
          icon="clipboard-data"
          operation="survey"
          editor={editor}
          enabled={!data.partial}
        >
          <Survey data={data} />
        </SightingCard>
      )}
    </div>
  );
}
