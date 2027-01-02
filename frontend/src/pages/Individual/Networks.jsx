import React, { useContext, useEffect, useId, useRef, useState } from "react";
import { Button } from "react-bootstrap";
import {
  DetailScope,
  individualUrl,
  LoadState,
  RefreshWarning,
  useDetail,
  Panel,
  sexLabel,
  useLabels,
} from "../RecordDetail/RecordLayout";
import { RecordTable } from "../RecordDetail/RecordTable";
import { EditButton, EditDialog, Field } from "../RecordDetail/EditDialog";
import { SharedSightings } from "./EncounterHistory";
import { IconButton } from "./ViewSwitch";
import ConnectionDiagram, { directionArrow } from "./ConnectionDiagram";
import PartnerPicker, { useRelationshipAccess } from "./PartnerPicker";

const animalLink = (p) => (
  <a title={p.id} href={individualUrl(p.id)}>
    {p.name || p.id}
  </a>
);
const groupLink = (group) =>
  group ? (
    <a href={`/socialUnit.jsp?name=${encodeURIComponent(group)}`}>{group}</a>
  ) : null;
const range = (row) =>
  row.start || row.end ? [row.start || "…", row.end || "…"].join(" – ") : "";

export function SeenTogether({ data, peers, network, view }) {
  const t = useLabels();
  const columns = [
    { label: "RECORD_INDIVIDUAL", value: (p) => p.name, render: animalLink },
    {
      label: "IND_SHARED",
      value: (p) => p.sightings.length,
      render: (p) => (
        <SharedSightings
          peer={p}
          researcher={data.researcher}
          summary={p.sightings.length}
        />
      ),
    },
    { label: "SEX", value: (p) => sexLabel(p.sex, t) },
    ...(!data.anonymous
      ? [
          {
            label: "LOCATION_ID",
            value: (p) =>
              [...new Set(p.sightings.flatMap((s) => s.locations))]
                .sort()
                .join(", "),
          },
        ]
      : []),
  ];
  return (
    <Panel
      title="IND_COOCCURRENCES"
      icon="intersect"
      id={view === "table" ? "cooccurrenceTable" : "cooccurrenceDiagram"}
    >
      <p className="text-secondary">{t("IND_SHARED_HELP")}</p>
      {network.isError && (
        <p role="alert" className="small">
          {t("IND_LINKS_ERROR")}{" "}
          <Button size="sm" variant="link" onClick={() => network.refetch()}>
            {t("RECORD_RETRY")}
          </Button>
        </p>
      )}
      {view === "diagram" ? (
        <ConnectionDiagram
          data={data}
          network={network.data}
          companions={peers}
        />
      ) : (
        <RecordTable
          title="IND_COOCCURRENCES"
          rows={peers}
          columns={columns}
          sortBy="IND_SHARED"
          descending
        />
      )}
    </Panel>
  );
}

const dateFields = (item) => [
  {
    label: "FILTER_FROM",
    type: "date",
    name: "start",
    defaultValue: item?.start,
  },
  { label: "FILTER_TO", type: "date", name: "end", defaultValue: item?.end },
];

export function Memberships({ network, openEdit }) {
  const t = useLabels();
  const edit = (item, remove = false) =>
    openEdit({
      title: "IND_UNITS",
      operation: "membership",
      remove,
      version: network.version,
      values: item ? { group: item.group, membershipId: item.id, remove } : {},
      fields: remove
        ? []
        : [
            {
              label: "FILTER_SOCIAL_UNIT",
              name: "group",
              maxLength: 100,
              defaultValue: item?.group,
              readOnly: !!item,
              required: true,
            },
            {
              label: "GROUP_ROLE",
              name: "role",
              maxLength: 128,
              defaultValue: item?.role,
              suggestions: network.roles,
            },
            ...dateFields(item),
          ],
      children: remove ? item.group : null,
    });
  const columns = [
    {
      label: "FILTER_SOCIAL_UNIT",
      value: (r) => r.group,
      render: (r) => groupLink(r.group),
    },
    { label: "GROUP_ROLE", value: (r) => r.role },
    { label: "FILTER_FROM", value: (r) => r.start },
    { label: "FILTER_TO", value: (r) => r.end },
    {
      label: "IND_MEMBERS",
      value: (r) => r.members.map((m) => m.name).join(" "),
      render: (r) =>
        r.members.length > 0 && (
          <details>
            <summary>{t("SEE_DETAILS")}</summary>
            <ul className="ps-3 mb-0">
              {r.members.map((p, i) => (
                <li key={i}>
                  {animalLink(p)} {p.role} {range(p)}
                </li>
              ))}
            </ul>
          </details>
        ),
    },
  ];
  if (network.editable)
    columns.push({
      label: "RECORD_EDIT",
      render: (item) => (
        <>
          <EditButton context={item.group} onClick={() => edit(item)} />
          <EditButton
            remove
            context={item.group}
            onClick={() => edit(item, true)}
          />
        </>
      ),
    });
  return (
    <Panel
      title="IND_MEMBERSHIPS"
      id="socialGroups"
      icon="people"
      action={
        network.editable && (
          <EditButton
            add
            context={t("FILTER_SOCIAL_UNIT")}
            onClick={() => edit()}
          />
        )
      }
    >
      <RecordTable
        title="IND_MEMBERSHIPS"
        rows={network.memberships}
        columns={columns}
        sortBy="FILTER_SOCIAL_UNIT"
      />
    </Panel>
  );
}

function RelationshipFields({ data, network, item, picked, showNotes }) {
  const t = useLabels();
  const roles = network.roles?.length ? ["", ...network.roles] : undefined;
  const names = [
    data.displayName,
    item?.partner.name || picked?.title || picked?.value || t("IND_PARTNER"),
  ];
  const fields = [
    {
      label: "IND_REL_TYPE",
      name: "type",
      required: true,
      options: network.types?.length ? ["", ...network.types] : undefined,
    },
    {
      label: "FILTER_SOCIAL_UNIT",
      name: "group",
      suggestions: [...new Set(network.memberships.map((m) => m.group))],
    },
    {
      label: "IND_FOCAL_ROLE",
      name: "role",
      options: roles,
      required: !item || !!item.role,
    },
    {
      label: "IND_PARTNER_ROLE",
      name: "partnerRole",
      options: roles,
      required: !item || !!item.partnerRole,
    },
    { label: "IND_FOCAL_DESC", name: "descriptor" },
    { label: "IND_PARTNER_DESC", name: "partnerDescriptor" },
    ...dateFields(item),
  ];
  return (
    <>
      <Field
        field={{
          label: "IND_DIRECTION",
          name: "direction",
          defaultValue: item?.direction || "both",
          options: ["both", "out", "in"].map((d) => [
            d,
            names.join(" " + directionArrow(d) + " "),
          ]),
        }}
      />
      <div className="row gx-3">
        {fields.map((field) => (
          <div className="col-sm-6" key={field.name}>
            <Field
              field={{
                maxLength: 100,
                ...field,
                defaultValue: item?.[field.name],
              }}
            />
          </div>
        ))}
      </div>
      {showNotes && (
        <Field
          field={{
            label: "RECORD_COMMENTS",
            name: "comments",
            type: "textarea",
            defaultValue: item.comments,
          }}
        />
      )}
    </>
  );
}

export function RelationshipDialog({
  data,
  network,
  item,
  refreshRows,
  ...dialog
}) {
  const t = useLabels();
  const id = useId();
  const [picked, choose] = useState(null);
  const [showNotes, setShowNotes] = useState(!!item?.partner.showNotes);
  const other = item?.partner.id || picked?.value || "";
  const access = useRelationshipAccess(data.id, other, picked?.manual);
  const feedback = useRef(null);
  useEffect(() => {
    // The submit button may be a full screen away from the partner field.
    if (access.message && !access.pending)
      feedback.current?.scrollIntoView?.({ block: "nearest" });
  }, [access.message, access.pending]);
  useEffect(() => {
    // Changing an owner's grants may leave the focal profile version unchanged.
    if (item && access.message === "IND_REL_PARTNER") refreshRows?.();
  }, [item, access.message, refreshRows]);
  const notice = other ? (
    <div id={id + "-notice"} className="my-2" ref={feedback} tabIndex={-1}>
      <div className="small" role="status">
        {access.pending && t("IND_REL_CHECKING")}
        {access.allowed && t("IND_REL_OK")}
      </div>
      {access.message && !access.pending && (
        <div className="alert alert-warning py-2" role="alert">
          {t(access.message)}
          {access.retry && (
            <Button
              type="button"
              size="sm"
              variant="outline-dark"
              className="d-block mt-2"
              onClick={() => {
                // Keep keyboard focus in place when the button disappears.
                feedback.current.focus();
                access.retry();
              }}
            >
              {t("IND_REL_RECHECK")}
            </Button>
          )}
        </div>
      )}
    </div>
  ) : null;
  return (
    <EditDialog
      {...dialog}
      blockedBy={
        access.allowed ? undefined : id + (other ? "-notice" : "-help")
      }
      onSave={(values) => dialog.onSave({ ...values, partnerId: other })}
      onFieldError={(issue) => {
        if (issue === "relationshipNotes") {
          // Omit the field on the next save so the stored notes stay intact.
          setShowNotes(false);
          refreshRows?.();
        }
        return access.onFieldError?.(issue);
      }}
      errorContext={other}
      errorMessages={{
        ...dialog.errorMessages,
        relationshipNotes:
          showNotes && !dialog.remove
            ? "IND_REL_NOTES_CHANGED"
            : "IND_REL_NOTES",
        relationshipUnit: "IND_REL_UNIT",
        403: "IND_REL_FORBIDDEN",
      }}
    >
      {item ? (
        <>
          <p>
            {item.partner.name} · <span className="record-id">{other}</span>
          </p>
          {notice}
        </>
      ) : (
        <PartnerPicker
          id={id}
          animalId={data.id}
          picked={picked}
          choose={choose}
          notice={notice}
          invalid={access.invalid}
        />
      )}
      {!dialog.remove && (
        <RelationshipFields
          data={data}
          network={network}
          item={item}
          picked={picked}
          showNotes={showNotes}
        />
      )}
    </EditDialog>
  );
}

export function Relationships({ data, network, openEdit }) {
  const [all, showAll] = useState(false);
  const t = useLabels();
  // A collaboration can change between loading the profile and opening Social.
  const recheck = useContext(DetailScope)?.recheck;
  useEffect(() => {
    if (network.editable !== data.editable) recheck?.({ cancelRefetch: false });
  }, [network.editable, data.editable, recheck]);
  const editable = network.editable && data.editable;
  const readOnly =
    !editable || network.relationships.some((r) => !r.partner.editable);
  const protectedNotes =
    editable &&
    network.relationships.some(
      (r) => r.partner.editable && r.removable === false,
    );
  const edit = (item, remove = false) =>
    openEdit({
      title: "IND_RELATIONS",
      operation: "relationship",
      version: network.version,
      remove,
      values: item
        ? { partnerId: item.partner.id, relationshipId: item.id, remove }
        : {},
      data,
      network,
      item,
    });
  const introduction = (r) =>
    [
      r.type,
      r.role || data.displayName,
      directionArrow(r.direction),
      r.partnerRole || r.partner.name,
    ].join(" ");
  const columns = [
    {
      label: "RECORD_INDIVIDUAL",
      value: (r) => r.partner.name,
      render: (r) => animalLink(r.partner),
    },
    {
      label: "IND_REL_TYPE",
      value: introduction,
      render: (r) => (
        <>
          <strong>{r.type}</strong>
          <div>
            {r.role || data.displayName} {directionArrow(r.direction)}{" "}
            {r.partnerRole || r.partner.name}
          </div>
          {(r.descriptor || r.partnerDescriptor) && (
            <div>
              {[r.descriptor, r.partnerDescriptor].filter(Boolean).join(" · ")}
            </div>
          )}
          {r.comments && (
            <div className="text-secondary small">{r.comments}</div>
          )}
        </>
      ),
    },
    {
      label: "FILTER_SOCIAL_UNIT",
      value: (r) => r.group,
      render: (r) => groupLink(r.group),
    },
    { label: "FILTER_FROM", value: (r) => r.start },
    { label: "FILTER_TO", value: (r) => r.end },
    { label: "SEX", value: (r) => sexLabel(r.partner.sex, t) },
  ];
  const extras = [
    { label: "ALTERNATE_ID", value: (r) => r.partner.alternateId },
    ...(data.allowNicknames
      ? [{ label: "IND_NICKNAME", value: (r) => r.partner.nickname }]
      : []),
    ...(data.researcher
      ? [
          {
            label: "RECORD_HAPLOTYPE",
            value: (r) => r.partner.haplotypes?.join(", "),
          },
        ]
      : []),
  ];
  if (editable)
    columns.push({
      label: "RECORD_EDIT",
      render: (item) =>
        item.partner.editable ? (
          <span className="text-nowrap">
            <IconButton
              icon="pencil"
              label={t("RECORD_EDIT") + " " + item.partner.name}
              onClick={() => edit(item)}
            />
            {item.removable !== false && (
              <IconButton
                icon="trash"
                className="text-danger"
                label={t("RECORD_REMOVE") + " " + item.partner.name}
                onClick={() => edit(item, true)}
              />
            )}
          </span>
        ) : (
          t("RECORD_PERMISSION")
        ),
    });
  return (
    <Panel
      title="IND_RELATIONS"
      id="relationshipTable"
      icon="link-45deg"
      action={
        editable && (
          <EditButton add context={t("IND_RELATIONS")} onClick={() => edit()} />
        )
      }
    >
      {(readOnly || protectedNotes) && (
        <div className="alert alert-secondary py-2" role="note">
          {readOnly && (
            <div>
              {t(editable ? "IND_REL_ROWS" : "IND_REL_PROFILE_READ_ONLY")}{" "}
              {t("IND_PARTNER_HELP")}
            </div>
          )}
          {protectedNotes && <div>{t("IND_REL_NOTES")}</div>}
        </div>
      )}
      {network.relationships.length > 0 && (
        <label className="small mb-2">
          <input
            type="checkbox"
            className="form-check-input me-1"
            checked={all}
            onChange={(e) => showAll(e.target.checked)}
          />
          {t("IND_ALL_COLUMNS")}
        </label>
      )}
      <RecordTable
        title="IND_RELATIONS"
        rows={network.relationships}
        columns={all ? [...columns, ...extras] : columns}
        allColumns={[...columns, ...extras]}
        sortBy="RECORD_INDIVIDUAL"
      />
    </Panel>
  );
}

// Follow one visible animal at a time. Each step is independently authorized,
// without building the whole population graph or inferring kinship across links.
export function SocialDiagram({ data, network }) {
  const t = useLabels();
  const [path, setPath] = useState([]);
  const focal = { id: data.id, name: data.displayName };
  const chain = [focal, ...path];
  const selected = chain[chain.length - 1];
  const description = useRef(null);
  const last = useRef(selected.id);
  useEffect(() => {
    if (last.current !== selected.id) description.current?.focus();
    last.current = selected.id;
  }, [selected.id]);
  const exploration = useDetail(
    "/api/v3/individuals/info/detail",
    { id: selected.id, section: "connections" },
    path.length > 0,
  );
  function explore(node) {
    const index = chain.findIndex((p) => p.id === node.id);
    setPath(
      index < 0
        ? [...path, { id: node.id, name: node.name, sex: node.sex }]
        : path.slice(0, index),
    );
  }
  return (
    <Panel title="IND_SOCIAL" icon="diagram-3" id="socialDiagram">
      <p className="text-secondary" ref={description} tabIndex={-1}>
        <span className="visually-hidden">{selected.name} · </span>
        {t("IND_SOCIAL_HELP")}
      </p>
      {path.length > 0 && (
        <nav
          aria-label={t("IND_SOCIAL")}
          className="d-flex align-items-baseline flex-wrap mb-3"
        >
          {chain.slice(0, -1).map((node) => (
            <React.Fragment key={node.id}>
              <Button
                className="record-edit"
                variant="link"
                onClick={() => explore(node)}
              >
                {node.name}
              </Button>
              <span aria-hidden="true" className="text-secondary">
                ›
              </span>
            </React.Fragment>
          ))}
          <span className="ms-2 fw-bold" aria-current="page">
            {animalLink(selected)}
          </span>
        </nav>
      )}
      {path.length > 0 && <RefreshWarning query={exploration} />}
      {path.length > 0 && !exploration.data ? (
        <LoadState query={exploration} />
      ) : (
        <ConnectionDiagram
          key={selected.id}
          explore={explore}
          data={
            path.length
              ? {
                  displayName: selected.name,
                  id: selected.id,
                  sex: selected.sex,
                }
              : data
          }
          network={path.length ? exploration.data : network}
        />
      )}
    </Panel>
  );
}
