import { observer } from "mobx-react-lite";
import React, { useEffect, useState } from "react";
import BulkImportStore from "./BulkImportStore";
import { BulkImportImageUpload } from "./BulkImportImageUpload";
import { Container } from "react-bootstrap";
import { FormattedMessage } from "react-intl";
import { BulkImportUploadProgress } from "./BulkImportUploadProgress";
import { BulkImportSpreadsheet } from "./BulkImportSpreadsheet";
import { BulkImportTableReview } from "./BulkImportTableReview";
import { BulkImportSetLocation } from "./BulkImportSetLocation";
import { BulkImportContinueModal } from "./BulkImportContinueModal";
import BulkImportInstructionsModal from "./BulkImportInstructionsModal";
import DraftSaveIndicator from "./BulkImportDraftSavedIndicator";
import useGetBulkImportTask from "../../models/bulkImport/useGetBulkImportTask";
import { BulkImportUnfinishedTaskModal } from "./BulkImportUnfinishedTaskModal";
import { useSiteSettings } from "../../SiteSettingsContext";
import { runInAction } from "mobx";
import convertToTreeData from "../../utils/converToTreeData";
import { getAllDescendantValues } from "../../utils/treeSelectionFunction";

const BulkImport = observer(() => {
  const store = React.useMemo(() => new BulkImportStore(), []);
  const [savedSubmissionId, setSavedSubmissionId] = React.useState(null);
  const lastTask = localStorage.getItem("lastBulkImportTask") || null;
  const { task: unfinishedTask } = useGetBulkImportTask(lastTask);
  const [mountedSteps, setMountedSteps] = useState([0]);
  const [renderMode1, setRenderMode1] = useState();
  const { data: siteData } = useSiteSettings();
  const locationData = siteData?.locationData?.locationID;

  // the site's location tree and its IDs, published together when the site's locations
  // change, before the settings effect below lets a sheet be parsed or resumed; a sheet
  // already there is validated again against them
  useEffect(() => {
    const tree = convertToTreeData(locationData);
    runInAction(() => {
      store.setValidLocationIDs(getAllDescendantValues({ children: tree }));
      store.setLocationIDOptions(tree);
      if (store.rawData.length > 0) store.revalidate();
    });
  }, [store, locationData]);

  // the site's option lists the checks and select cells read, published together when the
  // settings change (never on a render), also before the settings effect below; a sheet
  // already there is validated again against them
  useEffect(() => {
    runInAction(() => {
      store.setValidSubmitterIDs(
        siteData?.users?.map((user) => user.username) || [],
      );
      store.setValidSpecies(
        (siteData?.siteTaxonomies || []).map(
          (species) => species.scientificName,
        ),
      );
      store.setValidCountryIDs(siteData?.country || []);
      store.setValidStates(siteData?.encounterState || []);
      store.setSynonymFields(siteData?.bulkImportFieldNameSynonyms || []);
      store.setValidSex(siteData?.sex || ["male", "female"]);
      store.setValidLifeStages(siteData?.lifeStage || []);
      store.setValidLivingStatus(siteData?.livingStatus || []);
      store.setValidBehavior(siteData?.behavior || []);
      store.setLabeledKeywordAllowedKeys(
        Object.keys(siteData?.labeledKeywordAllowedValues || {}),
      );
      store.setLabeledKeywordAllowedPairs(
        siteData?.labeledKeywordAllowedValues,
      );
      store.setValidViewpoints(siteData?.annotationViewpoint);
      store.setMatchableClasses(siteData?.bulkImportMatchableClasses);
      if (store.rawData.length > 0) store.revalidate();
    });
  }, [store, siteData]);

  // bulk-import boxes: the capability is needed before any parse, resume or submit; the
  // field types too, since a grouped CSV row keeps numeric columns as numbers
  useEffect(() => {
    if (!siteData) return;
    store.setMinimalFields(siteData.bulkImportMinimalFields || {});
    store.setGroupTables({
      aliases: siteData.bulkImportFieldAliases,
      sameTarget: siteData.bulkImportSameTargetFields,
      millis: siteData.bulkImportDateMillisFields,
      calendar: siteData.bulkImportDateCalendarFields,
      measurementNames: siteData.measurement,
    });
    store.setIndexableFields(siteData.bulkImportIndexableFields || []);
  }, [siteData]);

  useEffect(() => {
    if (!mountedSteps.includes(store.activeStep)) {
      setMountedSteps((prev) => [...prev, store.activeStep]);
    }
  }, [store.activeStep]);

  useEffect(() => {
    const savedStore = JSON.parse(localStorage.getItem("BulkImportStore"));
    const submissionId = savedStore?.submissionId;
    if (submissionId) {
      setRenderMode1("list");
      setSavedSubmissionId(submissionId);
    }
  }, []);

  // a committed edit changes the grid and the raw cells together (typing stays in the cell
  // until then); a raw-only change (e.g. a key edit restoring a CSV cell as typed) saves too
  useEffect(() => {
    if (
      store.submissionId &&
      (store.uploadedImages.length > 0 || store.spreadsheetData.length > 0)
    ) {
      store.saveState();
    }
  }, [
    store.uploadedImages.length,
    JSON.stringify(store.spreadsheetData),
    JSON.stringify(store.rawData),
  ]);

  return (
    <Container id="bulk-import-page">
      <div className="d-flex flex-row justify-content-between align-items-center mb-3">
        <h1 className="mt-3">
          <FormattedMessage id="BULK_IMPORT" />
        </h1>
        <DraftSaveIndicator store={store} />
      </div>

      {<BulkImportUploadProgress store={store} />}

      {mountedSteps.includes(0) && (
        <div style={{ display: store.activeStep === 0 ? "block" : "none" }}>
          <BulkImportImageUpload store={store} renderMode1={renderMode1} />
        </div>
      )}
      {mountedSteps.includes(1) && (
        <div style={{ display: store.activeStep === 1 ? "block" : "none" }}>
          <BulkImportSpreadsheet store={store} />
        </div>
      )}
      {mountedSteps.includes(2) && (
        <div style={{ display: store.activeStep === 2 ? "block" : "none" }}>
          <BulkImportTableReview store={store} />
        </div>
      )}
      {mountedSteps.includes(3) && (
        <div style={{ display: store.activeStep === 3 ? "block" : "none" }}>
          <BulkImportSetLocation store={store} />
        </div>
      )}

      {savedSubmissionId && (
        <BulkImportContinueModal
          store={store}
          setRenderMode1={setRenderMode1}
        />
      )}
      <BulkImportInstructionsModal store={store} />

      {!savedSubmissionId &&
      unfinishedTask &&
      unfinishedTask.status &&
      unfinishedTask.status !== "complete" &&
      unfinishedTask.status !== "failed" &&
      unfinishedTask.status !== "error" ? (
        <BulkImportUnfinishedTaskModal
          fileName={unfinishedTask?.sourceName || "file name"}
          dateCreated={unfinishedTask?.dateCreated || "file last edited date"}
          taskId={lastTask}
          taskStatus={unfinishedTask?.status || "status not available"}
        />
      ) : null}
    </Container>
  );
});

export default BulkImport;
