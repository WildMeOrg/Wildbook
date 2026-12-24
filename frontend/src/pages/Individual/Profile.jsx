import React, { useId, useState } from "react";
import { Col, Form, Row } from "react-bootstrap";
import { EditButton, Properties } from "../RecordDetail/EditDialog";
import {
  Comments,
  Facts,
  Panel,
  safeUrl,
  sexLabel,
  useLabels,
} from "../RecordDetail/RecordLayout";

export function Profile({ data, openEdit }) {
  const t = useLabels();
  const tax = data.taxonomy;
  const editTax = () =>
    openEdit({
      title: "TAXONOMY",
      operation: "taxonomy",
      fields: [
        {
          name: "taxonomy",
          label: "TAXONOMY",
          defaultValue: tax.value || "",
          required: true,
          options: [
            "",
            ...(tax.derived
              ? [
                  [
                    "__FROM_ENCOUNTERS__",
                    t("IND_DERIVED") + " · " + tax.derived,
                  ],
                ]
              : []),
            ...tax.options.map((option) => [option.value, option.label]),
          ],
        },
      ],
    });
  const editProfile = () =>
    openEdit({
      title: "RECORD_OVERVIEW",
      operation: "profile",
      fields: [
        {
          name: "sex",
          label: "SEX",
          defaultValue: data.sex || "",
          options: [
            "",
            ...["female", "male", "unknown"].map((s) => [s, sexLabel(s, t)]),
          ],
        },
        {
          name: "birth",
          label: "FILTER_BIRTH",
          pattern: "[0-9]{4}(-[0-9]{2}(-[0-9]{2})?)?",
          maxLength: 10,
          placeholder: "2023-04-25",
          defaultValue: data.birth,
        },
        {
          name: "death",
          label: "FILTER_DEATH",
          pattern: "[0-9]{4}(-[0-9]{2}(-[0-9]{2})?)?",
          maxLength: 10,
          placeholder: "2023-04-25",
          defaultValue: data.death,
        },
      ],
      children: (
        <p className="small text-secondary">{t("IND_LIFE_DATES_HELP")}</p>
      ),
    });
  return (
    <Panel
      title="RECORD_OVERVIEW"
      icon="binoculars"
      action={
        data.editable && (
          <EditButton context={t("RECORD_OVERVIEW")} onClick={editProfile} />
        )
      }
    >
      <Facts
        entries={[
          ...(tax
            ? [
                [
                  "TAXONOMY",
                  <div
                    key="species"
                    className="d-flex align-items-baseline justify-content-between gap-2"
                  >
                    <div>
                      <em>
                        {tax.value ||
                          tax.derived ||
                          tax.mixed?.join(", ") ||
                          "—"}
                      </em>
                      {!tax.value && (tax.derived || tax.mixed) && (
                        <span className="small text-secondary d-block">
                          {t(tax.mixed ? "IND_MIXED_TAXONOMY" : "IND_DERIVED")}
                        </span>
                      )}
                    </div>
                    {tax.editable && (
                      <EditButton context={t("TAXONOMY")} onClick={editTax} />
                    )}
                  </div>,
                ],
              ]
            : []),
          ["SEX", sexLabel(data.sex, t)],
          ["FILTER_BIRTH", data.birth],
          ["FILTER_DEATH", data.death],
          ...(data.legacyId ? [["IND_LEGACY_ID", data.legacyId]] : []),
          ...(data.alternateId ? [["ALTERNATE_ID", data.alternateId]] : []),
        ]}
      />
    </Panel>
  );
}

function keyLabel(key, t) {
  if (key === "*") return t("IND_DEFAULT_NAME");
  if (key === "Nickname") return t("IND_NICKNAME");
  if (key === "Alternate ID") return t("ALTERNATE_ID");
  return key;
}

function NameFields({ data, nameKey, value }) {
  const t = useLabels();
  const control = useId();
  const [selected, setSelected] = useState(nameKey);
  const keys = new Set([
    "*",
    ...(data.allowNicknames ? ["Nickname"] : []),
    "Alternate ID",
    ...data.names.map((entry) => entry.key),
    ...(data.projectNames || []),
  ]);
  return (
    <>
      <Form.Group className="mb-3" controlId={control + "-key"}>
        <Form.Label>{t("IND_NAME_TYPE")}</Form.Label>
        <Form.Select
          name={selected ? "key" : undefined}
          value={selected}
          onChange={(e) => setSelected(e.target.value)}
        >
          {Array.from(keys).map((key) => (
            <option key={key} value={key}>
              {keyLabel(key, t)}
            </option>
          ))}
          <option value="">{t("IND_NEW_TYPE")}</option>
        </Form.Select>
      </Form.Group>
      {!selected && (
        <Form.Group className="mb-3" controlId={control + "-custom"}>
          <Form.Label>{t("IND_NEW_TYPE")}</Form.Label>
          <Form.Control name="key" required maxLength={255} />
        </Form.Group>
      )}
      <Form.Group controlId={control + "-value"}>
        <Form.Label>{t("NAME")}</Form.Label>
        <Form.Control
          name="value"
          required
          maxLength={255}
          defaultValue={value}
        />
        {!value && <Form.Text>{t("IND_PREVIOUS_HELP")}</Form.Text>}
      </Form.Group>
    </>
  );
}

export function Names({ data, openEdit }) {
  const t = useLabels();
  function edit(key, value, remove = false) {
    openEdit({
      title: "IND_NAMES",
      operation: "name",
      remove,
      values: value
        ? {
            oldKey: key,
            oldValue: value,
            key,
            remove,
          }
        : {},
      children: remove ? (
        value
      ) : (
        <NameFields data={data} nameKey={key} value={value} />
      ),
    });
  }
  const row = (key, value) => (
    <div
      key={value}
      className="d-flex gap-2 justify-content-between align-items-baseline"
    >
      <span>{value}</span>
      {data.editable && (
        <span className="d-flex flex-wrap justify-content-end flex-shrink-0">
          <EditButton context={value} onClick={() => edit(key, value)} />
          <EditButton
            remove
            context={value}
            onClick={() => edit(key, value, true)}
          />
        </span>
      )}
    </div>
  );
  return (
    <Panel
      title="IND_NAMES"
      icon="tags"
      action={
        data.editable && (
          <EditButton add context={t("NAME")} onClick={() => edit("*")} />
        )
      }
    >
      {!data.names.length && (
        <span className="text-secondary">{t("NONE")}</span>
      )}
      <dl className="individual-names mb-0">
        {data.names.map(({ key, values }) => (
          <div key={key}>
            <dt className="small text-secondary">{keyLabel(key, t)}</dt>
            <dd className="m-0">
              {row(key, values[0])}
              {values.length > 1 && (
                <details className="small">
                  <summary>
                    {t("IND_PREVIOUS")} ({values.length - 1})
                  </summary>
                  {values.slice(1).map((value) => row(key, value))}
                </details>
              )}
            </dd>
          </div>
        ))}
      </dl>
    </Panel>
  );
}

function Files({ data, openEdit }) {
  const t = useLabels();
  const add = () =>
    openEdit({
      title: "IND_FILES",
      operation: "upload",
      fields: [
        {
          name: "file",
          type: "file",
          label: "IND_FILES",
          required: true,
          help: t("IND_UPLOAD_LIMIT", { size: data.maxFileMB }),
        },
      ],
    });
  return (
    <Panel
      title="IND_FILES"
      id="files"
      icon="paperclip"
      action={
        data.editable && (
          <EditButton add context={t("IND_FILES")} onClick={add} />
        )
      }
    >
      {!data.files.length && t("NONE")}
      {data.files.map((file) => (
        <div
          className="d-flex justify-content-between gap-2 align-items-baseline"
          key={file}
        >
          <a
            href={
              "/api/v3/individuals/info/file?" +
              new URLSearchParams({ id: data.id, name: file })
            }
          >
            {file}
          </a>
          {data.editable && (
            <EditButton
              remove
              context={file}
              onClick={() =>
                openEdit({
                  title: "IND_FILES",
                  operation: "removeFile",
                  remove: true,
                  values: { file },
                  children: (
                    <p>
                      {file} · {t("IND_UNLINK_FILE")}
                    </p>
                  ),
                })
              }
            />
          )}
        </div>
      ))}
    </Panel>
  );
}

function Researchers({ researchers }) {
  return (
    <Panel title="IND_RESEARCHERS" icon="people">
      {researchers.map((person) => (
        <div key={person.id} className="d-flex gap-3 mb-3">
          {safeUrl(person.imageURL) && (
            <img
              src={safeUrl(person.imageURL)}
              alt=""
              width="52"
              height="52"
              loading="lazy"
              className="rounded-circle object-fit-cover"
            />
          )}
          <div>
            <strong>{person.displayName}</strong>
            {person.affiliation && <div>{person.affiliation}</div>}
            {person.project && <div>{person.project}</div>}
            {person.statement && <p className="my-1">{person.statement}</p>}
            {safeUrl(person.website) && (
              <a href={safeUrl(person.website)} rel="noreferrer">
                {person.website}
              </a>
            )}
          </div>
        </div>
      ))}
    </Panel>
  );
}

export function AdditionalDetails({ data, openEdit, posted, highlighted }) {
  const t = useLabels();
  const comment = data.editable && (
    <EditButton
      add
      context={t("RECORD_COMMENTS")}
      onClick={() =>
        openEdit({
          title: "RECORD_COMMENTS",
          operation: "comment",
          fields: [
            {
              name: "comment",
              label: "RECORD_COMMENTS",
              type: "textarea",
              required: true,
              maxLength: 10000,
            },
          ],
        })
      }
    />
  );
  return (
    <Row className="g-4">
      {data.properties && (
        <Col lg={6}>
          <Properties
            properties={data.properties}
            editable={data.editable}
            openEdit={openEdit}
            highlighted={highlighted}
          />
        </Col>
      )}
      {data.files && (
        <Col lg={6}>
          <Files data={data} openEdit={openEdit} />
        </Col>
      )}
      {data.researchers?.length > 0 && (
        <Col lg={6}>
          <Researchers researchers={data.researchers} />
        </Col>
      )}
      {(data.showNotes || data.editable) && (
        <Col lg={6}>
          {data.showNotes ? (
            <Comments
              comments={data.comments === "None" ? "" : data.comments}
              action={comment}
            />
          ) : (
            <Panel title="RECORD_COMMENTS" icon="lock" action={comment}>
              <p className="mb-0 text-secondary">{t("IND_RESTRICTED_NOTES")}</p>
              {posted && <p role="status">{t("IND_COMMENT_SAVED")}</p>}
            </Panel>
          )}
        </Col>
      )}
    </Row>
  );
}
