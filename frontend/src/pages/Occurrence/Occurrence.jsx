import React, { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { Col, Row } from "react-bootstrap";
import {
  Comments,
  Facts,
  LoadState,
  Metrics,
  Panel,
  RecordHeader,
  RecordPage,
  individualUrl,
  useDetail,
  useLabels,
} from "../RecordDetail/RecordLayout";
import RecordGallery from "../RecordDetail/RecordGallery";
import { EncounterTable } from "../RecordDetail/RecordTable";
import {
  EditButton,
  EditDialog,
  Properties,
  patchDetail,
} from "../RecordDetail/EditDialog";

const endpoint = "/api/v3/occurrences/info/detail";

function Species({ species }) {
  if (!species.length) return "—";
  return (
    <ul className="list-unstyled mb-0">
      {species.map((item) => (
        <li key={item.name}>
          {item.nonSpecific ? (
            <span className="text-secondary">{item.name}</span>
          ) : (
            <i>{item.name}</i>
          )}
        </li>
      ))}
    </ul>
  );
}

function optionsWithCurrent(values, current) {
  if (!values?.length) return undefined;
  return [...new Set(["", ...values, String(current ?? "")])];
}

function Group({ data, openEdit }) {
  const t = useLabels();
  const edit = () =>
    openEdit({
      operation: "group",
      title: "RECORD_OVERVIEW",
      fields: [
        {
          name: "groupBehavior",
          label: "FILTER_GROUP_BEHAVIOR",
          type: "textarea",
          maxLength: 500,
          defaultValue: data.groupBehavior,
          options: optionsWithCurrent(data.groupBehaviors, data.groupBehavior),
        },
        {
          name: "individualCount",
          label: "OCCURRENCE_ESTIMATE",
          type: "number",
          min: 0,
          max: 2147483647,
          defaultValue: data.individualCount,
        },
        ...(data.visibilityEnabled
          ? [
              {
                name: "visibilityIndex",
                label: "FILTER_VISIBILIY_INDEX",
                type: "number",
                step: "any",
                defaultValue: data.visibilityIndex,
                options: optionsWithCurrent(
                  data.visibilityOptions,
                  data.visibilityIndex,
                ),
              },
            ]
          : []),
      ],
    });
  return (
    <Panel
      title="RECORD_OVERVIEW"
      icon="binoculars"
      action={
        data.editable && (
          <EditButton onClick={edit} context={t("RECORD_OVERVIEW")} />
        )
      }
    >
      <Facts
        entries={[
          ["SPECIES", <Species key="species" species={data.species} />],
          ["FILTER_GROUP_BEHAVIOR", data.groupBehavior],
          ...(data.groupComposition
            ? [["FILTER_GROUP_COMPOSITION", data.groupComposition]]
            : []),
          ["OCCURRENCE_ESTIMATE", data.individualCount],
          ...[
            ["OCCURRENCE_BEST", data.bestEstimate],
            ["OCCURRENCE_MINIMUM", data.minimumEstimate],
            ["OCCURRENCE_MAXIMUM", data.maximumEstimate],
          ].filter(([, value]) => value != null),
          ...(data.visibilityEnabled
            ? [["FILTER_VISIBILIY_INDEX", data.visibilityIndex]]
            : []),
          ...(data.behaviors.length
            ? [
                [
                  "BEHAVIOR",
                  data.behaviors.map((item, i) => (
                    <div key={i}>
                      <span className="text-secondary">{item.date}</span>{" "}
                      {item.name}
                    </div>
                  )),
                ],
              ]
            : []),
        ]}
      />
    </Panel>
  );
}

function Position({ data, openEdit }) {
  const t = useLabels();
  const locationIds = [
    ...new Set(data.encounters.map((row) => row.locationId).filter(Boolean)),
  ];
  const fields = [
    { name: "latitude", label: "LATITUDE", min: -90, max: 90 },
    { name: "longitude", label: "LONGITUDE", min: -180, max: 180 },
    { name: "bearing", label: "OCCURRENCE_BEARING", min: 0, max: 360 },
    { name: "distance", label: "OCCURRENCE_DISTANCE", min: 0 },
  ];
  return (
    <Panel
      title="LOCATION"
      icon="geo-alt"
      action={
        data.editable && (
          <EditButton
            context={t("LOCATION")}
            onClick={() =>
              openEdit({
                title: "LOCATION",
                operation: "position",
                fields: fields.map((field) => ({
                  ...field,
                  type: "number",
                  step: "any",
                  min: Math.min(field.min, data[field.name] ?? field.min),
                  max:
                    field.max === undefined
                      ? undefined
                      : Math.max(field.max, data[field.name] ?? field.max),
                  defaultValue: data[field.name],
                })),
              })
            }
          />
        )
      }
    >
      <Facts
        entries={[
          ["LOCATION_ID", locationIds.join(", ")],
          ...fields.map((field) => [field.label, data[field.name]]),
        ]}
      />
    </Panel>
  );
}

function Survey({ data, openEdit }) {
  const t = useLabels();
  const surveyHref =
    "/surveys/survey.jsp?" +
    new URLSearchParams({ occID: data.id, surveyID: data.surveyId });
  return (
    <Panel
      title="OCCURRENCE_SURVEY"
      icon="clipboard-data"
      action={
        data.editable &&
        !data.partial && (
          <EditButton
            context={t("OCCURRENCE_SURVEY")}
            onClick={() =>
              openEdit({
                title: "OCCURRENCE_SURVEY",
                operation: "survey",
                fields: [
                  {
                    name: "surveyId",
                    label: "OCCURRENCE_SURVEY",
                    defaultValue: data.surveyId,
                  },
                  {
                    name: "surveyTrackId",
                    label: "OCCURRENCE_TRACK",
                    required: !!data.surveyTrackId || !!data.linkedTracks,
                    suggestions: data.linkedTracks,
                    defaultValue: data.surveyTrackId,
                  },
                ],
                children: (
                  <p className="text-secondary">
                    {t(
                      data.linkedTracks
                        ? "OCCURRENCE_MULTIPLE_TRACKS"
                        : "OCCURRENCE_SURVEY_HELP",
                    )}
                  </p>
                ),
              })
            }
          />
        )
      }
    >
      <Facts
        entries={[
          [
            "OCCURRENCE_SURVEY",
            data.surveyId ? (
              <a href={surveyHref}>{data.surveyId}</a>
            ) : (
              t("NONE")
            ),
          ],
          [
            "OCCURRENCE_TRACK",
            data.linkedTracks?.join(", ") || data.surveyTrackId,
          ],
          ["SUBMITTER", data.submitters.join(", ")],
          ["OCCURRENCE_CONTRIBUTORS", data.contributors.join(", ")],
        ]}
      />
      {data.editable && data.partial && (
        <p className="text-secondary small mt-2">
          {t("OCCURRENCE_SURVEY_ACCESS")}
        </p>
      )}
    </Panel>
  );
}

function Identification({ rows }) {
  const t = useLabels();
  const [filter, setFilter] = useState("all");
  const linked = rows.filter((row) => row.individualId);
  const groups = {
    all: rows,
    identified: linked,
    unidentified: rows.filter((row) => !row.individualId),
  };
  const labels = {
    all: "OCCURRENCE_ALL",
    identified: "OCCURRENCE_LINKED",
    unidentified: "OCCURRENCE_UNLINKED",
  };
  return (
    <Panel title="ENCOUNTERS" icon="table">
      {rows.length > 0 && (
        <div className="mb-4">
          <h3 className="h6 mt-1">{t("OCCURRENCE_COVERAGE")}</h3>
          <div
            className="rounded-pill overflow-hidden"
            aria-hidden="true"
            style={{ background: "var(--record-line)" }}
          >
            <div
              style={{
                height: 10,
                width: `${(100 * linked.length) / rows.length}%`,
                background: "var(--record-link)",
              }}
            />
          </div>
          <div
            className="d-flex flex-wrap gap-2 mt-2"
            role="group"
            aria-label={t("OCCURRENCE_COVERAGE")}
          >
            {Object.keys(groups).map((key) => (
              <button
                key={key}
                type="button"
                className="btn btn-sm rounded-pill"
                aria-pressed={key === filter}
                onClick={() => setFilter(key)}
                style={{
                  background: key === filter ? "var(--record-wash)" : undefined,
                  borderColor:
                    key === filter
                      ? "var(--record-link)"
                      : "var(--record-line)",
                }}
              >
                {key !== "all" && (
                  <i
                    className="bi bi-circle-fill me-1"
                    aria-hidden="true"
                    style={{
                      color:
                        key === "identified"
                          ? "var(--record-link)"
                          : "var(--record-line)",
                    }}
                  />
                )}
                {t(labels[key])} <strong>{groups[key].length}</strong>
              </button>
            ))}
          </div>
          <small className="text-secondary d-block mt-2">
            {t("OCCURRENCE_EXPLAIN")}
          </small>
        </div>
      )}
      <EncounterTable
        key={filter}
        rows={groups[filter]}
        showLocality
        extraColumns={[
          {
            label: "INDIVIDUAL_ID",
            value: (row) =>
              [row.individualName, row.individualId].filter(Boolean).join(" "),
            render: (row) =>
              row.individualId && (
                <a
                  href={individualUrl(row.individualId)}
                  title={row.individualId}
                >
                  {row.individualName || row.individualId}
                </a>
              ),
          },
        ]}
      />
    </Panel>
  );
}

function Sighting({ data, refetch }) {
  const t = useLabels();
  const [edit, setEdit] = useState(null);
  const photoCount = data.photos.length;
  const restricted = data.partial && data.encounters.length === 0;
  const identified = new Set(
    data.encounters.map((row) => row.individualId).filter(Boolean),
  );
  const openEdit = (action) => setEdit({ ...action, version: data.version });
  return (
    <>
      <RecordHeader kind="RECORD_SIGHTING" id={data.id} data={data}>
        <p className="text-secondary mb-0">
          {t("OCCURRENCE_HELP")}{" "}
          <a
            className="text-decoration-underline"
            href="https://wildbook.docs.wildme.org/introduction/sighting.html"
          >
            {t("MORE_DETAILS")}
          </a>
        </p>
      </RecordHeader>
      <Metrics
        entries={[
          ["ENCOUNTERS", restricted ? "—" : data.encounters.length],
          ["OCCURRENCE_IDENTIFIED", restricted ? "—" : identified.size],
          ["OCCURRENCE_ESTIMATE", data.individualCount],
          ["OCCURRENCE_ADULTS", data.numAdults],
        ]}
      />
      <Row className="g-4">
        {photoCount > 0 && (
          <Col lg={6}>
            <RecordGallery photos={data.photos} />
          </Col>
        )}
        <Col lg={photoCount ? 6 : 4}>
          <Group data={data} openEdit={openEdit} />
        </Col>
        <Col lg={photoCount ? 6 : 4}>
          <Position data={data} openEdit={openEdit} />
        </Col>
        <Col lg={photoCount ? 6 : 4}>
          <Survey data={data} openEdit={openEdit} />
        </Col>
        <Col xs={12}>
          {restricted ? (
            <Panel title="ENCOUNTERS" icon="lock">
              {t("OCCURRENCE_RESTRICTED")}
            </Panel>
          ) : (
            <Identification rows={data.encounters} />
          )}
        </Col>
        <Col md={6}>
          <Properties
            properties={data.properties}
            editable={data.editable}
            openEdit={openEdit}
          />
        </Col>
        <Col md={6}>
          <Comments comments={data.comments} />
        </Col>
      </Row>
      {edit && (
        <EditDialog
          {...edit}
          onConflict={refetch}
          onClose={() => setEdit(null)}
          onSave={async (values) => {
            await patchDetail(
              endpoint,
              { number: data.id },
              {
                operation: edit.operation,
                version: edit.version,
                ...edit.values,
                ...values,
              },
            );
            await refetch();
          }}
        />
      )}
    </>
  );
}

export default function Occurrence() {
  const [params] = useSearchParams();
  const number = params.get("number")?.trim();
  const query = useDetail(endpoint, { number }, Boolean(number));
  return (
    <RecordPage>
      {query.isSuccess && number ? (
        <Sighting key={number} data={query.data} refetch={query.refetch} />
      ) : (
        <LoadState missing={!number} query={query} />
      )}
    </RecordPage>
  );
}
