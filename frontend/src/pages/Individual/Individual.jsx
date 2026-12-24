import React, { lazy, Suspense, useEffect, useState } from "react";
import { useLocation, useSearchParams } from "react-router-dom";
import { Col, Row, Tab, Tabs } from "react-bootstrap";
import axios from "axios";
import {
  LoadState,
  Metrics,
  RecordHeader,
  RecordPage,
  useLabels,
  useDetail,
} from "../RecordDetail/RecordLayout";
import { EditDialog, patchDetail } from "../RecordDetail/EditDialog";
import RecordGallery from "../RecordDetail/RecordGallery";
import { Profile, Names, AdditionalDetails } from "./Profile";
import EncounterHistory, { yearRange } from "./EncounterHistory";
import { SeenTogether, Social } from "./Networks";
import Samples from "./Samples";
import "./individual.css";

const IndividualMap = lazy(() => import("./IndividualMap"));
const endpoint = "/api/v3/individuals/info/detail";
const anchors = {
  "#individualMap": "map",
  "#tissueSamples": "samples",
  "#socialDiagram": "social",
  "#relationshipTable": "social",
  "#coOccurrence": "together",
  "#cooccurrence": "together",
  "#cooccurrenceDiagram": "together",
  "#cooccurrenceTable": "together",
  "#socialRelationships": "social",
  "#dynamicproperty": "details",
  "#commentBoard": "details",
  "#files": "details",
};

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

function Animal({ data, refetch }) {
  const t = useLabels();
  const location = useLocation();
  const [params] = useSearchParams();
  const [edit, setEdit] = useState(null);
  const [active, setActive] = useState("history");
  const [posted, setPosted] = useState(false);
  const openEdit = (action) => setEdit({ version: data.version, ...action });

  useEffect(() => {
    const target =
      anchors[location.hash] ||
      (params.get("edit") === "dynamicproperty" && "details");
    if (
      target &&
      !(data.anonymous && ["map", "social", "details"].includes(target)) &&
      !(target === "samples" && !data.showSamples)
    ) {
      setActive(target);
      const frame = requestAnimationFrame(() => {
        const id = location.hash.slice(1);
        const section =
          document.getElementById(id) ||
          document.getElementById("individual-sections-tab-" + target);
        section?.scrollIntoView?.({ block: "start" });
      });
      return () => cancelAnimationFrame(frame);
    }
  }, [location.hash, params, data.anonymous, data.showSamples]);

  const [first, last] = yearRange(data.encounters);
  const linked = new Set(
    data.encounters.map((row) => row.occurrenceId).filter(Boolean),
  ).size;
  // Include the parent version in section keys. Editing never reuses a stale diagram.
  const section = { id: data.id, version: data.version };
  const together = useDetail(
    endpoint,
    { ...section, section: "companions" },
    linked > 0,
  );
  const peers = together.data?.companions || [];
  const network = useDetail(
    endpoint,
    { ...section, section: active === "together" ? "connections" : "network" },
    !data.anonymous &&
      (active === "social" || (active === "together" && peers.length > 0)),
  );
  const samples = useDetail(
    endpoint,
    { ...section, section: "samples" },
    data.showSamples && active === "samples",
  );
  const hasPhotos = data.photos.length > 0;
  const search = !data.anonymous && (
    <a
      href={`/react/encounter-search?individualIDExact=${encodeURIComponent(data.id)}`}
    >
      {t("IND_OPEN_SEARCH")}{" "}
      <i aria-hidden="true" className="bi bi-box-arrow-up-right small" />
    </a>
  );
  return (
    <>
      <RecordHeader
        kind="RECORD_INDIVIDUAL"
        title={data.displayName}
        id={data.id}
        data={data}
      >
        {search}
      </RecordHeader>
      <Metrics
        entries={[
          ["ENCOUNTERS", data.encounters.length],
          ["IND_SIGHTINGS", linked],
          ["IND_FIRST_YEAR", first],
          ["IND_LAST_YEAR", last],
        ]}
      />
      <Row className="g-4 mb-4">
        {hasPhotos && (
          <Col lg={5}>
            <RecordGallery photos={data.photos} />
          </Col>
        )}
        <Col lg={hasPhotos ? 7 : 12}>
          <Row className="g-4 h-100">
            <Col md={hasPhotos ? 12 : 6}>
              <Profile data={data} openEdit={openEdit} />
            </Col>
            <Col md={hasPhotos ? 12 : 6}>
              <Names data={data} openEdit={openEdit} />
            </Col>
          </Row>
        </Col>
      </Row>
      <Tabs
        id="individual-sections"
        variant="pills"
        activeKey={active}
        onSelect={setActive}
        mountOnEnter
        unmountOnExit
        transition={false}
        className="individual-sections mb-3"
      >
        <Tab eventKey="history" title={t("IND_HISTORY")}>
          <EncounterHistory data={data} peers={peers} query={together} />
        </Tab>
        {!data.anonymous && (
          <Tab eventKey="map" title={t("MAP")}>
            <Suspense fallback={<span role="status">{t("LOADING")}</span>}>
              <IndividualMap encounters={data.encounters} />
            </Suspense>
          </Tab>
        )}
        <Tab eventKey="together" title={t("IND_TOGETHER")}>
          {!linked || together.isSuccess ? (
            <SeenTogether data={data} peers={peers} network={network} />
          ) : (
            <LoadState query={together} />
          )}
        </Tab>
        {!data.anonymous && (
          <Tab eventKey="social" title={t("IND_SOCIAL")}>
            {network.isSuccess ? (
              <Social data={data} network={network.data} openEdit={openEdit} />
            ) : (
              <LoadState query={network} />
            )}
          </Tab>
        )}
        {data.showSamples && (
          <Tab eventKey="samples" title={t("BIOLOGICAL_SAMPLES")}>
            {samples.isSuccess ? (
              <Samples data={data} samples={samples.data.samples} />
            ) : (
              <LoadState query={samples} />
            )}
          </Tab>
        )}
        {(!data.anonymous || data.researchers?.length > 0) && (
          <Tab eventKey="details" title={t("MORE_DETAILS")}>
            <AdditionalDetails
              data={data}
              openEdit={openEdit}
              posted={posted}
              highlighted={
                params.get("edit") === "dynamicproperty"
                  ? params.get("name")
                  : null
              }
            />
          </Tab>
        )}
      </Tabs>
      {edit && (
        <EditDialog
          {...edit}
          onConflict={refetch}
          errorMessages={{
            duplicateFile: "IND_DUPLICATE_FILE",
            dateStorage: "IND_DATE_STORAGE",
            dateObservation: "IND_DATE_OBSERVATION",
            propertiesTooLong: "IND_PROPERTIES_LIMIT",
            413: "IND_TOO_LARGE",
          }}
          onClose={() => setEdit(null)}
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
            if (edit.operation === "comment") setPosted(true);
            await refetch();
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
  const query = useDetail(
    endpoint,
    id ? { id } : { number },
    Boolean(id || number),
  );
  return (
    <RecordPage>
      {query.isSuccess && (id || number) ? (
        <Animal key={query.data.id} data={query.data} refetch={query.refetch} />
      ) : (
        <LoadState missing={!id && !number} query={query} />
      )}
    </RecordPage>
  );
}
