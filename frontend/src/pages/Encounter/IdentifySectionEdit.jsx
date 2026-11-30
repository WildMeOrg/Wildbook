import React, { useEffect, useState } from "react";
import { observer } from "mobx-react-lite";
import TextInput from "../../components/generalInputs/TextInput";
import SelectInput from "../../components/generalInputs/SelectInput";
import SearchAndSelectInput from "../../components/generalInputs/SearchAndSelectInput";
import { Alert, Button } from "react-bootstrap";
import { FormattedMessage } from "react-intl";
import MainButton from "../../components/MainButton";

export const IdentifySectionEdit = observer(({ store }) => {
  const [suggestedId, setSuggestedId] = useState(null);
  // lowercased ids and names (incl. alternate ids) of individuals seen in search
  // results; saving one of these reuses that individual, so don't offer Create
  const [takenIds, setTakenIds] = useState(() => new Set());

  useEffect(() => {
    const id = store.getFieldValue("identify", "individualId");
    const name = store.getFieldValue("identify", "individualDisplayName");
    if (!id) return;

    const exists = store.individualOptions?.some((o) => o.value === String(id));
    if (!exists) {
      store.setIndividualOptions([
        { value: String(id), label: name || String(id).slice(0, 8) },
        ...(store.individualOptions || []),
      ]);
    }
  }, [store]);

  useEffect(() => {
    const locationId = store?.encounterData?.locationId;
    if (locationId) {
      fetch(
        `/api/v3/individuals/info/next_name?locationId=${encodeURIComponent(locationId)}`,
      )
        .then((res) => {
          if (!res.ok) throw new Error(`HTTP ${res.status}`);
          return res.json();
        })
        .then((data) => {
          if (data.success && data.results && data.results.length > 0) {
            const successfulResult = data.results.find((r) => r.success);
            if (successfulResult && successfulResult.nextName) {
              setSuggestedId(successfulResult.nextName);
            } else {
              setSuggestedId(null);
            }
          } else {
            setSuggestedId(null);
          }
        })
        .catch((error) => {
          console.error("Failed to fetch suggested ID:", error);
          setSuggestedId(null);
        });
    } else {
      setSuggestedId(null);
    }
  }, [store?.encounterData?.locationId]);

  return (
    <div>
      <SelectInput
        label="MATCHED_BY"
        value={store.getFieldValue("identify", "identificationRemarks") ?? ""}
        onChange={(v) =>
          store.setFieldValue("identify", "identificationRemarks", v)
        }
        options={store.identificationRemarksOptions}
        className="mb-3"
      />
      {store.encounterData?.individualId && (
        <MainButton
          noArrow={true}
          style={{ marginLeft: 0 }}
          color="red"
          backgroundColor="white"
          borderColor="red"
          shadowColor="red"
          onClick={() => {
            store.setEditIdentifyCard(false);
            store.removeIndividualFromEncounter();
          }}
        >
          <FormattedMessage id="UNASSIGN_INDIVIDUAL" />
        </MainButton>
      )}
      <SearchAndSelectInput
        label="INDIVIDUAL_ID"
        value={store.getFieldValue("identify", "individualId") ?? ""}
        onChange={(v) => store.setFieldValue("identify", "individualId", v)}
        options={store.individualOptions}
        loadOptions={async (q) => {
          const resp = await store.searchIndividualsByNameAndId(q);
          const hits = resp.data.hits || [];
          setTakenIds((prev) => {
            const next = new Set(prev);
            hits.forEach((it) =>
              [it.id, ...(it.names || [])].forEach(
                (n) => n != null && next.add(String(n).trim().toLowerCase()),
              ),
            );
            return next;
          });
          const options = hits.map((it) => ({
            value: String(it.id),
            label: it.displayName,
          }));
          store.setIndividualOptions(options);
          return options;
        }}
        isValidNewOption={(input, selectValue, selectOptions) => {
          const v = (input || "").trim().toLowerCase();
          if (!v || takenIds.has(v)) return false;
          return ![...selectValue, ...selectOptions].some(
            (o) =>
              String(o.value).toLowerCase() === v ||
              String(o.label).toLowerCase() === v,
          );
        }}
        debounceMs={300}
        minChars={2}
      />

      <div className="mb-2 mt-2">
        {suggestedId ? (
          <>
            <span className="text-muted">
              <FormattedMessage id="SUGGESTED_ID" />: {suggestedId}
            </span>{" "}
            <Button
              variant="link"
              size="sm"
              style={{
                color: store.themeColor?.primaryColors?.primary500,
                textDecoration: "none",
              }}
              onClick={() => {
                const newOption = {
                  value: suggestedId,
                  label: suggestedId,
                };

                store.setIndividualOptions([
                  newOption,
                  ...(store.individualOptions || []),
                ]);

                store.setHasSuggestedId(true);
                store.setFieldValue("identify", "individualId", suggestedId);
                store.setFieldValue("identify", "individualId_suggested", {
                  type: "locationId",
                  value: store.getFieldValue("location", "locationName"),
                });
              }}
            >
              <FormattedMessage id="USE_THIS" />
            </Button>
          </>
        ) : null}
      </div>
      <TextInput
        label="ALTERNATE_ID"
        value={store.getFieldValue("identify", "otherCatalogNumbers") ?? ""}
        onChange={(v) =>
          store.setFieldValue("identify", "otherCatalogNumbers", v)
        }
      />
      {store.encounterData?.occurrenceId && (
        <MainButton
          noArrow={true}
          style={{ marginLeft: 0 }}
          onClick={() => {
            store.removeOccurrenceIdFromEncounter();
            store.setEditIdentifyCard(false);
          }}
          color="red"
          backgroundColor="white"
          borderColor="red"
          shadowColor="red"
        >
          <FormattedMessage id="REMOVE_FROM_SIGHTING" />
        </MainButton>
      )}

      <SearchAndSelectInput
        label="SIGHTING_ID"
        value={store.getFieldValue("identify", "occurrenceId") ?? ""}
        onChange={(v) => store.setFieldValue("identify", "occurrenceId", v)}
        options={[]}
        loadOptions={async (q) => {
          const resp = await store.searchSightingsById(q);
          return (
            resp.data?.hits
              ?.filter((data) => data.access === "full")
              .map((it) => ({
                value: it.id,
                label: it.id,
              })) ?? []
          );
        }}
        debounceMs={300}
        minChars={2}
      />
      {store.errors.hasSectionError("identify") && (
        <Alert variant="danger">
          {store.errors.getSectionErrors("identify").join(";")}
        </Alert>
      )}
    </div>
  );
});
