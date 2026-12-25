import React, { useId, useState } from "react";
import { Dropdown, Form } from "react-bootstrap";
import { useIntl } from "react-intl";
import { Icon, IconButton } from "./ViewSwitch";
import { EditButton } from "../RecordDetail/EditDialog";
import {
  Comments,
  Panel,
  safeUrl,
  sexLabel,
  useLabels,
} from "../RecordDetail/RecordLayout";

export function alternateNames(data) {
  return [
    ...new Set(
      [
        ...data.names
          .filter((entry) => entry.key === "Alternate ID")
          .flatMap((entry) => entry.values),
        data.alternateId,
      ].filter(Boolean),
    ),
  ];
}

function ScarList({ scars }) {
  const t = useLabels();
  if (scars.length < 3) return scars.join(", ");
  return (
    <>
      {scars[0]}
      <details>
        <summary>
          {t("MORE_DETAILS")} (+{scars.length - 1})
        </summary>
        {scars.slice(1).join(", ")}
      </details>
    </>
  );
}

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
  const aliases = alternateNames(data);
  const status =
    data.death || data.livingStatus === "dead"
      ? "IND_DEAD"
      : data.livingStatus === "alive"
        ? "IND_ALIVE"
        : "UNKNOWN";
  return (
    <Panel
      title="IND_DETAILS"
      icon="list-ul"
      action={
        data.editable && (
          <IconButton
            icon="pencil-fill"
            className="individual-pencil"
            label={t("RECORD_EDIT") + " " + t("IND_DETAILS")}
            onClick={editProfile}
          />
        )
      }
    >
      <dl className="individual-facts">
        {tax && (
          <div>
            <dt>{t("TAXONOMY")}</dt>
            <dd>
              <em>
                {tax.value || tax.derived || tax.mixed?.join(", ") || "—"}
              </em>
              {tax.editable && (
                <IconButton
                  icon="pencil"
                  className="individual-inline"
                  label={t("RECORD_EDIT") + " " + t("TAXONOMY")}
                  onClick={editTax}
                />
              )}
              {!tax.value && (tax.derived || tax.mixed) && (
                <span className="small text-secondary d-block">
                  {t(tax.mixed ? "IND_MIXED_TAXONOMY" : "IND_DERIVED")}
                </span>
              )}
            </dd>
          </div>
        )}
        <div>
          <dt>{t("SEX")}</dt>
          <dd>{sexLabel(data.sex, t)}</dd>
        </div>
        <div>
          <dt>{t("FILTER_BIRTH")}</dt>
          <dd>{data.birth || "—"}</dd>
        </div>
        {data.death && (
          <div>
            <dt>{t("FILTER_DEATH")}</dt>
            <dd>{data.death}</dd>
          </div>
        )}
        <div>
          <dt>{t("IND_STATE")}</dt>
          <dd title={t("IND_STATUS_HELP")}>{t(status)}</dd>
        </div>
        {data.scars?.length > 0 && (
          <div>
            <dt>{t("DISTINGUISHING_SCAR")}</dt>
            <dd>
              <ScarList scars={data.scars} />
            </dd>
          </div>
        )}
        {aliases.length > 0 && (
          <div>
            <dt>{t("ALTERNATE_ID")}</dt>
            <dd>{aliases.join(", ")}</dd>
          </div>
        )}
      </dl>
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
      <div className="mb-2">
        {t("INDIVIDUAL_ID")} · <span className="record-id">{data.id}</span>
        {data.legacyId && (
          <div>
            {t("IND_LEGACY_ID")} · {data.legacyId}
          </div>
        )}
        {data.alternateId &&
          !data.names.some(
            (n) =>
              n.key === "Alternate ID" && n.values.includes(data.alternateId),
          ) && (
            <div>
              {t("ALTERNATE_ID")} · {data.alternateId}
            </div>
          )}
      </div>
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

function fileIcon(name) {
  const ext = name.split(".").pop().toLowerCase();
  if (["xls", "xlsx", "csv", "tsv"].includes(ext))
    return "file-earmark-spreadsheet";
  if (["jpg", "jpeg", "gif", "png", "webp", "tiff"].includes(ext))
    return "file-earmark-image";
  return ext === "pdf" ? "file-earmark-pdf" : "file-earmark-text";
}

export function Files({ data, openEdit }) {
  const intl = useIntl();
  const size = (bytes) => {
    const level = bytes < 1000 ? 0 : bytes < 1e6 ? 1 : bytes < 1e9 ? 2 : 3;
    return (
      intl.formatNumber(bytes / 1000 ** level, { maximumFractionDigits: 1 }) +
      " " +
      ["B", "kB", "MB", "GB"][level]
    );
  };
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
      icon="folder2-open"
      action={
        data.editable && (
          <IconButton
            icon="plus-lg"
            label={t("ADD") + " " + t("IND_FILES")}
            className="individual-pencil"
            onClick={add}
          />
        )
      }
    >
      {!data.files.length && (
        <span className="text-secondary">{t("NONE")}</span>
      )}
      {data.files.map((file) => {
        const path =
          "/api/v3/individuals/info/file?" +
          new URLSearchParams({ id: data.id, name: file });
        const bytes = data.fileSizes?.[file];
        return (
          <div className="individual-file" key={file}>
            <Icon name={fileIcon(file)} />
            <div>
              <a href={path}>{file}</a>
              {Number.isFinite(bytes) && (
                <div className="small text-secondary">{size(bytes)}</div>
              )}
            </div>
            <Dropdown align="end">
              <Dropdown.Toggle
                variant="link"
                className="individual-file-menu"
                aria-label={t("IND_ACTIONS") + " " + file}
              >
                <Icon name="three-dots-vertical" />
              </Dropdown.Toggle>
              <Dropdown.Menu>
                <Dropdown.Item href={path}>{t("IND_DOWNLOAD")}</Dropdown.Item>
                {data.editable && (
                  <Dropdown.Item
                    as="button"
                    type="button"
                    className="text-danger"
                    aria-label={t("RECORD_REMOVE") + " " + file}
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
                  >
                    {t("RECORD_REMOVE")}
                  </Dropdown.Item>
                )}
              </Dropdown.Menu>
            </Dropdown>
          </div>
        );
      })}
    </Panel>
  );
}

export function Researchers({ researchers }) {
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

export function History({ data, openEdit }) {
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
              help: t("IND_COMMENT_AUDIENCE"),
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
    <div id="commentBoard">
      <Comments
        comments={data.comments === "None" ? "" : data.comments}
        action={comment}
      />
    </div>
  );
}
