import React, { useId, useRef, useState } from "react";
import { Alert, Button } from "react-bootstrap";
import { Field } from "../RecordDetail/EditDialog";
import { encounterUrl, useLabels } from "../RecordDetail/RecordLayout";

const numeric = { type: "number", min: 0, max: 2147483647 };
const choices = (values) => (values?.length ? ["", ...values] : undefined);

function GroupFields({ data, identified }) {
  const t = useLabels();
  return (
    <>
      <Field
        field={{
          name: "groupBehavior",
          label: "FILTER_GROUP_BEHAVIOR",
          maxLength: 500,
          defaultValue: data.groupBehavior,
          options: choices(data.groupBehaviors),
        }}
      />
      {data.visibilityEnabled && (
        <Field
          field={{
            name: "visibilityIndex",
            label: "FILTER_VISIBILIY_INDEX",
            type: "number",
            step: "any",
            defaultValue: data.visibilityIndex,
            options: choices(data.visibilityOptions),
          }}
        />
      )}
      <Field
        field={{
          ...numeric,
          name: "numAdults",
          label: "OCCURRENCE_ADULTS",
          defaultValue: data.numAdults,
        }}
      />
      <Field
        field={{
          label: "OCCURRENCE_IDENTIFIED",
          readOnly: true,
          value: identified,
          help: t("OCCURRENCE_DISTINCT"),
        }}
      />
      <Field
        field={{
          ...numeric,
          name: "individualCount",
          label: "OCCURRENCE_ESTIMATE",
          defaultValue: data.individualCount,
        }}
      />
    </>
  );
}

function DateFields({ row }) {
  const t = useLabels();
  const [date, setDate] = useState(row.date || "");
  const [calendar, setCalendar] = useState(false);
  const id = useId();
  const [day, time] = date.split(/[ T]/);
  return (
    <>
      <label htmlFor={id}>{t("FILTER_SIGHTING_DATE")}</label>
      <div className="input-group">
        <input
          id={id}
          className="form-control"
          name="date"
          value={date}
          onChange={(event) => setDate(event.target.value)}
          aria-describedby={id + "-help"}
          placeholder="YYYY-MM-DD HH:mm"
        />
        <button
          type="button"
          className="input-group-text"
          aria-expanded={calendar}
          aria-label={t("OCCURRENCE_CALENDAR")}
          onClick={() => setCalendar(!calendar)}
        >
          <i className="bi bi-calendar3" aria-hidden="true" />
        </button>
      </div>
      {calendar && (
        <input
          className="form-control mt-1"
          type="date"
          aria-label={t("OCCURRENCE_CALENDAR")}
          value={day.length === 10 ? day : ""}
          onChange={({ target }) => {
            // An incomplete native date emits an empty value. Only the text
            // input should clear the date or its recorded time.
            if (target.value)
              setDate(time ? target.value + " " + time : target.value);
          }}
        />
      )}
      <small className="form-text d-block mb-2" id={id + "-help"}>
        {t("OCCURRENCE_DATE_HELP")}
      </small>
      <Field
        field={{
          name: "verbatimEventDate",
          label: "VERBATIM_EVENT_DATE",
          defaultValue: row.verbatimEventDate,
          maxLength: 255,
        }}
      />
      <small>
        {t("OCCURRENCE_DATE_TARGET")}{" "}
        <a href={encounterUrl(row.id)}>{row.id}</a>
      </small>
    </>
  );
}

function PositionFields({ data }) {
  const t = useLabels();
  return (
    <>
      {[
        ["latitude", "LATITUDE", -90, 90],
        ["longitude", "LONGITUDE", -180, 180],
        ["bearing", "OCCURRENCE_BEARING", 0, 360],
        ["distance", "OCCURRENCE_DISTANCE", 0],
      ].map(([name, label, min, max]) => (
        <Field
          key={name}
          field={{
            name,
            label,
            type: "number",
            step: "any",
            defaultValue: data[name],
            // Permit corrections to individual fields even on a historical record.
            min: Math.min(min, data[name] ?? min),
            max:
              max === undefined ? undefined : Math.max(max, data[name] ?? max),
          }}
        />
      ))}
      <small>
        {t("OCCURRENCE_POSITION_HELP")}{" "}
        {data.encounters.length === 1 && (
          <a href={encounterUrl(data.encounters[0].id)}>
            {t("VIEW_ENCOUNTER")}
          </a>
        )}
      </small>
    </>
  );
}

function SurveyFields({ data }) {
  const t = useLabels();
  return (
    <>
      <Field
        field={{
          name: "surveyId",
          label: "OCCURRENCE_SURVEY",
          defaultValue: data.surveyId,
        }}
      />
      <Field
        field={{
          name: "surveyTrackId",
          label: "OCCURRENCE_TRACK",
          required: !!data.surveyTrackId || !!data.linkedTracks,
          suggestions: data.linkedTracks,
          defaultValue: data.surveyTrackId,
        }}
      />
      <small>
        {t(
          data.linkedTracks
            ? "OCCURRENCE_MULTIPLE_TRACKS"
            : "OCCURRENCE_SURVEY_HELP",
        )}
      </small>
    </>
  );
}

function ObservationFields({ items, setItems }) {
  const t = useLabels();
  const nextKey = useRef(items.length);
  const change = (item, values) =>
    setItems(
      items.map((entry) => (entry === item ? { ...entry, ...values } : entry)),
    );
  return (
    <>
      <button
        className="sighting-action"
        type="button"
        aria-label={t("ADD") + " " + t("RECORD_PROPERTIES")}
        onClick={() =>
          setItems([...items, { key: nextKey.current++, focus: true }])
        }
      >
        <i className="bi bi-plus-lg" aria-hidden="true" />
      </button>
      {items.map((item) => (
        <div key={item.key} className="sighting-property">
          {item.remove ? (
            <s>{item.name}</s>
          ) : (
            <>
              <label>
                {t("OCCURRENCE_LABEL")}
                <input
                  className="form-control"
                  aria-label={t("FILTER_OBSERVATION_NAME")}
                  readOnly={!!item.original && !item.id}
                  value={item.name || ""}
                  maxLength={255}
                  required={!!item.value && item.value !== item.original?.value}
                  autoFocus={item.focus}
                  onChange={(e) => change(item, { name: e.target.value })}
                />
              </label>
              <label>
                {t("OCCURRENCE_VALUE")}
                <input
                  className="form-control"
                  aria-label={t("FILTER_OBSERVATION_VALUE")}
                  readOnly={!!item.original && !item.id}
                  value={item.value || ""}
                  maxLength={2048}
                  required={!!item.name && item.name !== item.original?.name}
                  onChange={(e) => change(item, { value: e.target.value })}
                />
              </label>
            </>
          )}
          <button
            type="button"
            disabled={!!item.original && !item.id}
            className={item.remove ? "" : "text-danger"}
            aria-label={
              t(item.remove ? "OCCURRENCE_UNDO" : "RECORD_REMOVE") +
              " " +
              (item.name || t("RECORD_PROPERTIES"))
            }
            onClick={() =>
              item.id
                ? change(item, { remove: !item.remove })
                : setItems(items.filter((entry) => entry !== item))
            }
          >
            <i
              className={
                item.remove ? "bi bi-arrow-counterclockwise" : "bi bi-dash-lg"
              }
              aria-hidden="true"
            />
          </button>
        </div>
      ))}
      <Field
        field={{
          name: "comment",
          type: "textarea",
          label: "OBSERVATION_COMMENTS",
          maxLength: 10000,
          help: t("OCCURRENCE_APPEND"),
        }}
      />
    </>
  );
}

function changes(items) {
  return items.flatMap(({ id, name = "", value = "", original, remove }) => {
    if (original && !id) return [];
    if (remove) return [{ id, remove: true }];
    if (!id && !name.trim() && !value.trim()) return [];
    if (
      original &&
      name === (original.name ?? "") &&
      value === (original.value ?? "")
    )
      return [];
    return [{ ...(id && { id }), name: name.trim(), value: value.trim() }];
  });
}

export default function SightingEditor({
  action,
  title,
  identified,
  onSave,
  onClose,
  onConflict,
  savedValues,
}) {
  const { operation, snapshot } = action;
  const t = useLabels();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const [items, setItems] = useState(() =>
    operation === "observations"
      ? [
          ...snapshot.properties.map((item, key) => ({
            ...item,
            original: item,
            key,
          })),
          { key: snapshot.properties.length },
        ]
      : [],
  );
  const submit = async (event) => {
    event.preventDefault();
    if (busy || error === "RECORD_CONFLICT") return;
    const values = Object.fromEntries(new FormData(event.currentTarget));
    if (snapshot.legacyRevision)
      values.legacyRevision = snapshot.legacyRevision;
    if (operation === "observations") {
      if (snapshot.propertyRevision)
        values.propertyRevision = snapshot.propertyRevision;
      values.changes = changes(items);
      if (!values.changes.length && !values.comment.trim()) return onClose();
    }
    if (operation === "date") {
      values.encounterId = snapshot.encounters[0].id;
      values.encounterVersion = snapshot.encounters[0].version;
    }
    setBusy(true);
    setError(null);
    try {
      await onSave({ ...values, operation, version: snapshot.version });
      onClose();
    } catch (ex) {
      const message =
        ex.response?.data?.error === "duplicate"
          ? "RECORD_DUPLICATE"
          : {
              400: "RECORD_INVALID",
              401: "RECORD_SIGN_IN",
              403: "ACCESS_DENIED",
              404: "RECORD_NOT_FOUND",
              409: "RECORD_CONFLICT",
            }[ex.response?.status] || "RECORD_SAVE_FAILED";
      setError(message);
      if (
        message === "RECORD_CONFLICT" ||
        [401, 403, 404].includes(ex.response?.status)
      )
        await onConflict({ cancelRefetch: true });
      setBusy(false);
    }
  };
  return (
    <form
      onSubmit={submit}
      aria-label={t("RECORD_EDIT") + " " + title}
      className="sighting-editor"
    >
      <fieldset disabled={busy}>
        {operation === "group" && (
          <GroupFields data={snapshot} identified={identified} />
        )}
        {operation === "survey" && <SurveyFields data={snapshot} />}
        {operation === "position" && <PositionFields data={snapshot} />}
        {operation === "date" && <DateFields row={snapshot.encounters[0]} />}
        {operation === "observations" && (
          <ObservationFields items={items} setItems={setItems} />
        )}
        {error && (
          <Alert variant="danger" role="alert" className="my-2 p-2">
            {t(error)}
          </Alert>
        )}
        <div className="d-flex gap-2 mt-2">
          <Button type="submit" disabled={error === "RECORD_CONFLICT"}>
            {t("SAVE")}
          </Button>
          <Button variant="outline-primary" onClick={onClose}>
            {t("CANCEL")}
          </Button>
        </div>
      </fieldset>
      {error === "RECORD_CONFLICT" && !busy && savedValues && (
        <details className="mt-2">
          <summary>{t("OCCURRENCE_SAVED_VALUES")}</summary>
          {savedValues}
        </details>
      )}
    </form>
  );
}
