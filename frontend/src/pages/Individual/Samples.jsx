import React from "react";
import {
  Panel,
  encounterUrl,
  sexLabel,
  useLabels,
} from "../RecordDetail/RecordLayout";
import { RecordTable } from "../RecordDetail/RecordTable";

const fields = {
  alternateId: "ALTERNATE_ID",
  tissue: "IND_TISSUE",
  preservation: "IND_PRESERVATION",
  lab: "IND_LAB",
  permit: "IND_PERMIT",
  state: "IND_STATE",
  protocol: "IND_PROTOCOL",
  effort: "IND_EFFORT",
  fieldNumber: "IND_FIELD_NUMBER",
  notes: "IND_NOTES",
  remarks: "RECORD_COMMENTS",
  start: "FILTER_FROM",
  end: "FILTER_TO",
  institution: "IND_INSTITUTION",
  institutionCode: "IND_INSTITUTION_CODE",
  collection: "IND_COLLECTION",
  collectionCode: "IND_COLLECTION_CODE",
  dataset: "IND_DATASET",
  datasetName: "NAME",
  id: "IND_ANALYSIS_ID",
  taskId: "IND_LAB_TASK",
  haplotype: "RECORD_HAPLOTYPE",
  sex: "SEX",
  contact: "IND_CONTACT",
  contactDetails: "IND_CONTACT_DETAILS",
};

function Values({ item }) {
  const t = useLabels();
  const present = Object.keys(fields).filter(
    (key) => item[key] != null && item[key] !== "",
  );
  if (!present.length) return null;
  return (
    <dl className="mb-0">
      {present.map((key) => (
        <div key={key} className="d-flex flex-wrap gap-2">
          <dt className="text-secondary fw-normal">{t(fields[key])}</dt>
          <dd className="mb-1">
            {key === "sex" ? sexLabel(item[key], t) : item[key]}
          </dd>
        </div>
      ))}
    </dl>
  );
}

function Analyses({ items, id, researcher }) {
  const t = useLabels();
  if (!items.length) return "—";
  return items.map((item, index) => (
    <div className={index ? "mt-3" : ""} key={index}>
      <strong>{item.type}</strong>
      <Values item={item} />
      {item.value != null && (
        <div>
          {item.measurement} · {item.value} {item.units}
        </div>
      )}
      {item.loci && (
        <>
          <dl className="m-0">
            {item.loci.map((l, i) => (
              <div key={i} className="d-flex gap-3">
                <dt>{l.name}</dt>
                <dd>{l.alleles.join(" / ") || "—"}</dd>
              </div>
            ))}
          </dl>
          {researcher && (
            <a
              href={`/individualSearch.jsp?individualDistanceSearch=${encodeURIComponent(id)}`}
            >
              {t("IND_GENETIC_SEARCH")}
            </a>
          )}
        </>
      )}
    </div>
  ));
}

export default function Samples({ samples, data }) {
  const columns = [
    {
      label: "IND_SAMPLE_ID",
      value: (r) => r.sampleId,
      render: (r) => (
        <a
          href={`/encounters/biologicalSamples.jsp?number=${encodeURIComponent(r.encounterId)}#tissueSamples`}
        >
          {r.sampleId}
        </a>
      ),
    },
    {
      label: "ENCOUNTER_ID",
      value: (r) => r.encounterId,
      render: (r) => (
        <a className="record-id" href={encounterUrl(r.encounterId)}>
          {r.encounterId}
        </a>
      ),
    },
    {
      label: "IND_COLLECTION_DETAILS",
      value: (r) => Object.values(r.details).join(" "),
      render: (r) => <Values item={r.details} />,
    },
    {
      label: "ENCOUNTER_ANALYSIS",
      value: (r) =>
        r.analyses
          .map(
            (a) =>
              Object.values(a).join(" ") +
              " " +
              (a.loci || [])
                .map((l) => [l.name, ...l.alleles].join(" "))
                .join(" "),
          )
          .join(" "),
      render: (r) => (
        <Analyses
          items={r.analyses}
          id={data.id}
          researcher={data.researcher}
        />
      ),
    },
  ];
  return (
    <Panel title="BIOLOGICAL_SAMPLES" id="tissueSamples" icon="droplet">
      <RecordTable
        title="BIOLOGICAL_SAMPLES"
        sortBy="IND_SAMPLE_ID"
        columns={columns}
        rows={samples}
      />
    </Panel>
  );
}
