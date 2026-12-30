// Test copies of the server's bulk-import site settings (BulkValidator): the page itself reads
// these from useSiteSettings(), never from code.
import BulkImportStore from "../pages/BulkImport/BulkImportStore";

export const INDEXABLE = [
  "Encounter.keyword#",
  "Encounter.mediaAsset#",
  "Encounter.mediaAsset#.keywords",
  "Encounter.mediaAsset#.bbox",
  "Encounter.mediaAsset#.iaClass",
  "Encounter.mediaAsset#.viewpoint",
  "Encounter.mediaAsset#.theta",
  "Encounter.mediaAsset#.bboxSource",
  "Encounter.project#.projectIdPrefix",
  "Encounter.project#.researchProjectName",
  "Encounter.project#.ownerUsername",
  "Encounter.quality#",
  "Encounter.submitter#.affiliation",
  "Encounter.submitter#.emailAddress",
  "Encounter.submitter#.fullName",
  "Encounter.informOther#.emailAddress",
  "Encounter.photographer#.emailAddress",
  "MicrosatelliteMarkersAnalysis.alleles#",
  "MarkedIndividual.name#.label",
  "MarkedIndividual.name#.value",
];

export const ALIASES = [
  ["Encounter.id", "Encounter.catalogNumber"],
  ["Encounter.sightingID", "Sighting.sightingID"],
  ["Encounter.individualID", "MarkedIndividual.individualID"],
  [
    "Encounter.decimalLatitude",
    "Encounter.latitude",
    "Sighting.decimalLatitude",
  ],
  [
    "Encounter.decimalLongitude",
    "Encounter.longitude",
    "Sighting.decimalLongitude",
  ],
  [
    "Encounter.dateInMilliseconds",
    "Sighting.dateInMilliseconds",
    "Sighting.millis",
  ],
  ["Encounter.year", "Sighting.year"],
  ["Encounter.month", "Sighting.month"],
  ["Encounter.day", "Sighting.day"],
  ["Encounter.hour", "Sighting.hour"],
  ["Encounter.minutes", "Sighting.minutes"],
  ["MarkedIndividual.nickName", "MarkedIndividual.nickname"],
  ["Sighting.fieldSurveyCode", "Survey.id"],
  ["Sighting.seaSurfaceTemp", "Sighting.seaSurfaceTemperature"],
  ["Survey.vessel", "SurveyTrack.vesselID"],
  [
    "TissueSample.sampleID",
    "MicrosatelliteMarkersAnalysis.analysisID",
    "SexAnalysis.processingLabTaskID",
  ],
];

export const SAME_TARGET = [
  ["Encounter.behavior", "Sighting.groupBehavior"],
  ["Sighting.comments", "Survey.comments"],
];

export const MILLIS = [
  "Encounter.dateInMilliseconds",
  "Sighting.dateInMilliseconds",
  "Sighting.millis",
];

export const CALENDAR = [
  "Encounter.day",
  "Encounter.hour",
  "Encounter.minutes",
  "Encounter.month",
  "Encounter.year",
  "Sighting.day",
  "Sighting.hour",
  "Sighting.minutes",
  "Sighting.month",
  "Sighting.year",
];

// a few of the server's minimal fields
export const MINIMAL = {
  "Encounter.groupKey": "string",
  "Encounter.individualID": "string",
  "MicrosatelliteMarkersAnalysis.alleleNames": "string",
  "Sighting.groupSize": "int",
  "Encounter.depth": "double",
};

export const SPECIES = "Megaptera novaeangliae";

export const GROUP_TABLES = {
  aliases: ALIASES,
  sameTarget: SAME_TARGET,
  millis: MILLIS,
  calendar: CALENDAR,
  measurementNames: [],
};

// the site settings the review table reads (useSiteSettings().data)
export const groupSiteData = (extra = {}) => ({
  bulkImportMinimalFields: MINIMAL,
  bulkImportIndexableFields: INDEXABLE,
  bulkImportFieldAliases: ALIASES,
  bulkImportSameTargetFields: SAME_TARGET,
  bulkImportDateMillisFields: MILLIS,
  bulkImportDateCalendarFields: CALENDAR,
  bulkImportFieldNameSynonyms: [],
  measurement: [],
  locationData: { locationID: [{ id: "L1" }] },
  users: [{ username: "user1" }],
  siteTaxonomies: [{ scientificName: SPECIES }],
  sex: ["male", "female"],
  ...extra,
});

// a store with those settings, as the page has them once settings load
export const groupStore = () => {
  const store = new BulkImportStore();
  store.setIndexableFields(INDEXABLE);
  store.setMinimalFields(MINIMAL);
  store.setGroupTables(GROUP_TABLES);
  store.setValidSpecies([SPECIES]);
  store.setValidLocationIDs(["L1"]);
  store.setValidSex(["male", "female"]);
  store.setValidSubmitterIDs(["user1"]);
  return store;
};
