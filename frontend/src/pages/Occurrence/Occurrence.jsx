import React, { useState } from "react";
import { useSearchParams } from "react-router-dom";
import {
  LoadState,
  RecordPage,
  occurrenceUrl,
  useDetail,
  useLabels,
} from "../RecordDetail/RecordLayout";
import { patchDetail } from "../RecordDetail/EditDialog";
import SightingEncounters from "./SightingEncounters";
import SightingSidebar, { distinct } from "./SightingSidebar";
import "./sighting.css";

const endpoint = "/api/v3/occurrences/info/detail";

function Sighting({ data, refetch }) {
  const t = useLabels();
  const [action, setAction] = useState(null);
  const [showSidebar, setShowSidebar] = useState(
    window.location.hash === "#dynamicproperty",
  );
  const { encounters, partial, editable } = data;
  const places = distinct(encounters, "verbatimLocality");
  const sites = distinct(encounters, "locationId");
  const location =
    places.length === 1 ? places[0] : sites.length === 1 ? sites[0] : null;
  const editor = {
    action,
    editable,
    refresh: refetch,
    identified:
      partial && !encounters.length
        ? "—"
        : distinct(encounters, "individualId").length,
    start: (operation) => setAction({ operation, snapshot: data }),
    close: () => setAction(null),
    save: async (values) => {
      await patchDetail(endpoint, { number: data.id }, values);
      await refetch();
    },
  };
  const expanded = showSidebar || !!action;
  return (
    <div className="sighting">
      <header>
        <h1>
          {location ? t("OCCURRENCE_FROM", { location }) : t("RECORD_SIGHTING")}
        </h1>
        <span>{t("SIGHTING_ID")}: </span>
        <a href={occurrenceUrl(data.id)}>{data.id}</a>
        {!editable && (
          <span className="ms-2 small">{t("RECORD_PERMISSION")}</span>
        )}
        {partial && <p className="mb-0 mt-1 small">{t("RECORD_PARTIAL")}</p>}
      </header>
      <div className="sighting-layout">
        <button
          type="button"
          className="sighting-sidebar-toggle"
          disabled={!!action}
          aria-controls="sighting-sidebar"
          aria-expanded={expanded}
          onClick={() => setShowSidebar(!showSidebar)}
        >
          {t("OCCURRENCE_DETAILS")}
          <i
            aria-hidden="true"
            className={"bi ms-2 bi-chevron-" + (expanded ? "up" : "down")}
          />
        </button>
        <div
          id="sighting-sidebar"
          className={expanded ? undefined : "sighting-collapsed"}
        >
          <SightingSidebar data={data} editor={editor} />
        </div>
        <SightingEncounters data={data} refresh={refetch} editing={!!action} />
      </div>
      <p className="mt-4 small">
        {t("OCCURRENCE_HELP")}{" "}
        <a
          className="text-decoration-underline"
          href="https://wildbook.docs.wildme.org/introduction/sighting.html"
        >
          {t("MORE_DETAILS")}
        </a>
      </p>
    </div>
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
