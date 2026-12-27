import React, { lazy, Suspense, useEffect, useRef, useState } from "react";
import { useLocation, useSearchParams } from "react-router-dom";
import { Modal, Nav, Tab } from "react-bootstrap";
import axios from "axios";
import {
  LoadState,
  RecordPage,
  useLabels,
  DetailScope,
  RefreshWarning,
  useDetail,
} from "../RecordDetail/RecordLayout";
import {
  EditDialog,
  patchDetail,
  Properties,
} from "../RecordDetail/EditDialog";
import Gallery from "./Gallery";
import ProfileLayout from "./ProfileLayout";
import { Profile, Names, History, Files, Researchers } from "./Profile";
import EncounterHistory from "./EncounterHistory";
import {
  SeenTogether,
  SocialDiagram,
  Memberships,
  Relationships,
  RelationshipDialog,
} from "./Networks";
import ViewSwitch, { Icon } from "./ViewSwitch";
import Samples from "./Samples";
import "./individual.css";

const IndividualMap = lazy(() => import("./IndividualMap"));
const endpoint = "/api/v3/individuals/info/detail";
const socialAnchors = new Map([
  ["socialdiagram", ["relationships", "diagram"]],
  ["socialrelationships", ["relationships", "diagram"]],
  ["relationshiptable", ["relationships", "table"]],
  ["socialgroups", ["groups", "table"]],
  ["cooccurrence", ["together", "diagram"]],
  ["cooccurrencediagram", ["together", "diagram"]],
  ["cooccurrencetable", ["together", "table"]],
]);

async function upload(data, file, version) {
  const form = new FormData();
  form.append("individual", data.id);
  form.append("version", version);
  form.append("file", file);
  const response = await axios.post("/IndividualAddFile", form, {
    headers: { "X-Requested-With": "XMLHttpRequest" },
  });
  if (!response.data?.success) throw new Error();
}

const dialogs = {
  names: "IND_NAMES",
  samples: "BIOLOGICAL_SAMPLES",
  observations: "RECORD_PROPERTIES",
  researchers: "IND_RESEARCHERS",
  history: "IND_RECORD_HISTORY",
};

function Sidebar({ data, expanded, toggle, open, openEdit }) {
  const t = useLabels();
  const links = [
    ["names", "tags", true],
    ["samples", "droplet", data.showSamples],
    ["observations", "journal-text", !data.anonymous && data.properties],
    ["researchers", "people", data.researchers?.length > 0],
  ];
  return (
    <aside aria-label={t("IND_DETAILS")}>
      <button
        type="button"
        className="individual-collapse"
        aria-expanded={expanded}
        aria-controls="individual-summary"
        onClick={toggle}
      >
        <Icon name="list-ul" />
        {t("IND_DETAILS")}
        <Icon name={expanded ? "chevron-up" : "chevron-down"} />
      </button>
      <div id="individual-summary" className={expanded ? "is-expanded" : ""}>
        <Profile data={data} openEdit={openEdit} />
        {!data.anonymous && data.files && (
          <Files data={data} openEdit={openEdit} />
        )}
        <div className="individual-links">
          {links
            .filter(([, , enabled]) => enabled)
            .map(([key, icon]) => (
              <button key={key} type="button" onClick={() => open(key)}>
                <Icon name={icon} />
                {t(dialogs[key])}
              </button>
            ))}
          {!data.anonymous && (
            <a
              href={
                "/react/encounter-search?individualIDExact=" +
                encodeURIComponent(data.id)
              }
            >
              <Icon name="box-arrow-up-right" />
              {t("IND_OPEN_SEARCH")}
            </a>
          )}
        </div>
      </div>
    </aside>
  );
}

function RecordDialog({ name, data, close, openEdit, highlighted }) {
  const t = useLabels();
  const samples = useDetail(
    endpoint,
    { id: data.id, version: data.version, section: "samples" },
    name === "samples" && !!data.showSamples,
  );
  const content = {
    names: <Names data={data} openEdit={openEdit} />,
    history: data.showComments && <History data={data} openEdit={openEdit} />,
    observations: !data.anonymous && (
      <Properties
        properties={data.properties}
        editable={data.editable}
        openEdit={openEdit}
        highlighted={highlighted}
      />
    ),
    researchers: !!data.researchers?.length && (
      <Researchers researchers={data.researchers} />
    ),
    samples:
      data.showSamples &&
      (samples.data ? (
        <>
          <RefreshWarning query={samples} />
          <Samples data={data} samples={samples.data.samples} />
        </>
      ) : (
        <LoadState query={samples} />
      )),
  };
  if (!content[name]) return null;
  return (
    <Modal
      show
      onHide={close}
      size={name === "samples" ? "xl" : "lg"}
      centered
      scrollable
      className="individual-dialog"
      aria-labelledby="individual-dialog-title"
    >
      <Modal.Header closeButton closeLabel={t("CLOSE")}>
        <Modal.Title id="individual-dialog-title">
          {t(dialogs[name])}
        </Modal.Title>
      </Modal.Header>
      <Modal.Body>{content[name]}</Modal.Body>
    </Modal>
  );
}

function SocialView({ data, kind, mode, choose, together, linked, openEdit }) {
  const t = useLabels();
  const peers = together.data?.companions || [];
  const hasPeers =
    kind === "together" && mode === "diagram" && peers.length > 0;
  const network = useDetail(
    endpoint,
    {
      id: data.id,
      version: data.version,
      section:
        kind === "groups"
          ? "memberships"
          : mode === "table" && kind === "relationships"
            ? "network"
            : "connections",
    },
    !data.anonymous && (kind !== "together" || hasPeers),
  );
  const destinations = [
    ...(!data.anonymous ? [["relationships", "IND_SOCIAL"]] : []),
    ["together", "IND_COOCCURRENCES"],
    ...(!data.anonymous ? [["groups", "IND_MEMBERSHIPS"]] : []),
  ];
  return (
    <>
      <div
        role="group"
        aria-label={t("FILTER_SOCIAL")}
        className="individual-social-nav"
      >
        {destinations.map(([value, key]) => (
          <button
            type="button"
            key={value}
            onClick={() => choose(value)}
            aria-pressed={kind === value}
          >
            {t(key)}
          </button>
        ))}
      </div>
      {kind === "together" && <RefreshWarning query={together} />}
      {kind !== "together" && <RefreshWarning query={network} />}
      {kind === "together" ? (
        !linked || together.data ? (
          <SeenTogether
            data={data}
            peers={peers}
            network={network}
            view={mode}
          />
        ) : (
          <LoadState query={together} />
        )
      ) : !network.data ? (
        <LoadState query={network} />
      ) : kind === "groups" ? (
        <Memberships network={network.data} openEdit={openEdit} />
      ) : mode === "diagram" ? (
        <SocialDiagram data={data} network={network.data} />
      ) : (
        <Relationships
          data={data}
          network={network.data}
          openEdit={(action) =>
            openEdit({ ...action, refreshRows: network.refetch })
          }
        />
      )}
    </>
  );
}

function Animal({ data, refetch, setEditor }) {
  const t = useLabels();
  const location = useLocation();
  const [params] = useSearchParams();
  const [draft, setEdit] = useState(null);
  // A change in encounter visibility need not interrupt a comment or other
  // permitted edit. Never retain a restricted form when its rights narrow.
  const valid =
    data.editable &&
    (draft?.operation === "taxonomy"
      ? data.taxonomy?.editable
      : draft?.operation === "upload" || draft?.operation === "removeFile"
        ? !!data.files
        : draft?.operation === "comment"
          ? data.showComments
          : draft?.operation === "relationship" || draft?.operation === "name"
            ? !data.partial || draft.partial
            : true);
  const edit = draft && valid ? draft : null;
  const Editor =
    edit?.operation === "relationship" ? RelationshipDialog : EditDialog;
  useEffect(() => {
    if (draft && !valid) {
      setEdit(null);
      setEditor({
        closed: true,
        reason:
          draft.operation === "relationship"
            ? data.editable
              ? "IND_REL_NOTES"
              : "IND_PARTNER_HELP"
            : null,
      });
    }
  }, [draft, valid, data.editable, setEditor]);
  const [dialog, open] = useState(null);
  const [expanded, expand] = useState(false);
  const [picking, pick] = useState(false);
  // Honor bookmarks on the first render to avoid fetching companions for an unseen table.
  const hash = location.hash.slice(1).toLowerCase();
  const [kind, mode] = socialAnchors.get(hash) || [];
  const socialLink = kind && (kind === "together" || !data.anonymous);
  const mapLink = hash === "individualmap" && !data.anonymous;
  const [page, setPage] = useState(socialLink ? "social" : "encounters");
  const [encounters, showEncounters] = useState(mapLink ? "map" : "table");
  const [social, showSocial] = useState(
    socialLink ? kind : data.anonymous ? "together" : "relationships",
  );
  const [modes, setModes] = useState({
    relationships: "diagram",
    together: "diagram",
    ...(socialLink && { [kind]: mode }),
  });
  const openEdit = (action) => {
    setEditor({ open: true });
    setEdit({ partial: data.partial, version: data.version, ...action });
  };
  const editName = params.get("edit");
  useEffect(() => {
    if (socialLink) {
      setPage("social");
      showSocial(kind);
      setModes((m) => (m[kind] === mode ? m : { ...m, [kind]: mode }));
      open(null);
      pick(false);
    } else if (mapLink) {
      setPage("encounters");
      showEncounters("map");
      open(null);
      pick(false);
    } else if (hash === "encounterhistory" || hash === "encounters") {
      setPage("encounters");
      showEncounters("table");
      open(null);
      pick(false);
    } else if (hash === "tissuesamples" && data.showSamples) {
      open("samples");
    } else if (hash === "commentboard" && data.showComments) {
      open("history");
    } else if (
      (hash === "dynamicproperty" || editName === "dynamicproperty") &&
      !data.anonymous
    ) {
      open("observations");
    } else if (hash === "files" && !data.anonymous) {
      expand(true);
      open(null);
      const frame = requestAnimationFrame(() =>
        document.getElementById("files")?.scrollIntoView?.({ block: "start" }),
      );
      return () => cancelAnimationFrame(frame);
    }
  }, [
    hash,
    socialLink,
    kind,
    mode,
    mapLink,
    editName,
    data.anonymous,
    data.showSamples,
    data.showComments,
  ]);

  const linked = new Set(
    data.encounters.map((row) => row.occurrenceId).filter(Boolean),
  ).size;
  const together = useDetail(
    endpoint,
    { id: data.id, version: data.version, section: "companions" },
    linked > 0 &&
      (page === "social" ? social === "together" : encounters === "table"),
  );

  return (
    <>
      <article className="individual">
        <Tab.Container
          id="individual-sections"
          activeKey={page}
          onSelect={(key) => {
            if (key === "social" || key === "encounters") {
              pick(false);
              setPage(key);
            }
          }}
          mountOnEnter
          unmountOnExit
        >
          <ProfileLayout
            data={data}
            open={open}
            refetch={refetch}
            endpoint={endpoint}
            pick={() => {
              setPage("encounters");
              showEncounters("gallery");
              pick(true);
            }}
          >
            <div className="individual-toolbar">
              <Nav
                variant="pills"
                className="individual-pills"
                aria-label={t("RECORD_INDIVIDUAL")}
              >
                <Nav.Item>
                  <Nav.Link as="button" eventKey="encounters">
                    {t("ENCOUNTERS")}
                  </Nav.Link>
                </Nav.Item>
                <Nav.Item>
                  <Nav.Link as="button" eventKey="social">
                    {t("FILTER_SOCIAL")}
                  </Nav.Link>
                </Nav.Item>
              </Nav>
              {page === "encounters" ? (
                <ViewSwitch
                  modes={
                    data.anonymous
                      ? ["table", "gallery"]
                      : ["table", "gallery", "map"]
                  }
                  view={encounters}
                  choose={(value) => {
                    showEncounters(value);
                    pick(false);
                  }}
                  label={t("ENCOUNTERS")}
                />
              ) : (
                social !== "groups" && (
                  <ViewSwitch
                    modes={["diagram", "table"]}
                    view={modes[social]}
                    label={t(
                      social === "together"
                        ? "IND_COOCCURRENCES"
                        : "IND_SOCIAL",
                    )}
                    choose={(value) => setModes({ ...modes, [social]: value })}
                    captions
                  />
                )
              )}
            </div>
            <Sidebar
              data={data}
              expanded={expanded}
              toggle={() => expand(!expanded)}
              open={open}
              openEdit={openEdit}
            />
            <Tab.Content>
              <Tab.Pane eventKey="encounters" transition={false}>
                {encounters === "gallery" ? (
                  <Gallery
                    endpoint={endpoint}
                    data={data}
                    refetch={refetch}
                    picking={picking && !!data.canPickPortrait}
                    endPick={() => pick(false)}
                    table={() => {
                      pick(false);
                      showEncounters("table");
                    }}
                  />
                ) : encounters === "map" && !data.anonymous ? (
                  <Suspense
                    fallback={<span role="status">{t("LOADING")}</span>}
                  >
                    <IndividualMap encounters={data.encounters} />
                  </Suspense>
                ) : (
                  <EncounterHistory
                    data={data}
                    sightings={linked}
                    peers={together.data?.companions || []}
                    query={together}
                  />
                )}
              </Tab.Pane>
              <Tab.Pane eventKey="social" transition={false}>
                <SocialView
                  data={data}
                  kind={social}
                  mode={modes[social]}
                  choose={showSocial}
                  linked={linked}
                  together={together}
                  openEdit={openEdit}
                />
              </Tab.Pane>
            </Tab.Content>
          </ProfileLayout>
        </Tab.Container>
      </article>
      {dialog && !edit && (
        <RecordDialog
          name={dialog}
          data={data}
          openEdit={openEdit}
          highlighted={
            editName === "dynamicproperty" ? params.get("name") : null
          }
          close={() => open(null)}
        />
      )}

      {edit && (
        <Editor
          {...edit}
          onConflict={refetch}
          errorMessages={{
            duplicateFile: "IND_DUPLICATE_FILE",
            dateStorage: "IND_DATE_STORAGE",
            dateObservation: "IND_DATE_OBSERVATION",
            propertiesTooLong: "IND_PROPERTIES_LIMIT",
            413: "IND_TOO_LARGE",
          }}
          onClose={() => {
            setEdit(null);
            setEditor(null);
          }}
          onSave={async (values) => {
            if (edit.operation === "upload")
              await upload(data, values.file, edit.version);
            else
              await patchDetail(
                endpoint,
                { id: data.id },
                {
                  version: edit.version,
                  operation: edit.operation,
                  ...edit.values,
                  ...values,
                },
              );
            await refetch({ cancelRefetch: true });
          }}
        />
      )}
    </>
  );
}

export default function Individual() {
  const [params] = useSearchParams();
  const id = params.get("id")?.trim();
  const number = params.get("number")?.trim();
  return (
    <IndividualPage
      key={id ? "id-" + id : "number-" + number}
      id={id}
      number={number}
    />
  );
}

function IndividualPage({ id, number }) {
  const t = useLabels();
  // Keep only the editor status outside the private profile. If we lose the
  // profile entirely, its form unmounts but the discard warning survives.
  const [editor, setEditor] = useState(null);
  const closedNotice = useRef(null);
  const query = useDetail(
    endpoint,
    id ? { id } : { number },
    Boolean(id || number),
  );
  const lostView = !query.data || query.data.anonymous;
  useEffect(() => {
    if (editor?.open && lostView) setEditor({ closed: true });
  }, [editor, lostView]);
  useEffect(() => {
    if (editor?.closed) {
      closedNotice.current?.focus();
      closedNotice.current?.scrollIntoView?.({ block: "center" });
    }
  }, [editor]);
  return (
    <RecordPage>
      <RefreshWarning query={query} />
      {editor?.closed && (
        <p
          ref={closedNotice}
          tabIndex={-1}
          role="alert"
          className="alert alert-warning"
        >
          {t("IND_EDIT_CLOSED")} {editor.reason && t(editor.reason)}
        </p>
      )}
      {query.data && (id || number) ? (
        <DetailScope.Provider
          value={{
            id: query.data.id,
            recheck: query.refetch,
            profile: query,
            revision: [
              query.data.version,
              query.data.photoOrder,
              query.data.partial,
              query.data.editable,
            ],
          }}
        >
          <Animal
            key={query.data.id + "-" + !!query.data.anonymous}
            data={query.data}
            refetch={query.refetch}
            setEditor={setEditor}
          />
        </DetailScope.Provider>
      ) : (
        <LoadState missing={!id && !number} query={query} />
      )}
    </RecordPage>
  );
}
