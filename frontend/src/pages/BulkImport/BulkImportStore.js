import {
  computed,
  makeAutoObservable,
  observable,
  runInAction,
  toJS,
} from "mobx";
import Flow from "@flowjs/flow.js";
import { v4 as uuidv4 } from "uuid";
import dayjs from "dayjs";
import customParseFormat from "dayjs/plugin/customParseFormat";
import {
  allRequiredColumns,
  extraStringCols,
  intRule,
  doubleRule,
  stringRule,
  allColumns,
  latlongRule,
  LATLONG_PAIR_RE,
  parseEncounterDateString,
  FLEXIBLE_DATE_RE,
} from "./BulkImportConstants";
import { defaultMaxMediaSize } from "../../constants/photoUpload.js";
import {
  boxSuffixOf,
  DRAFT_FORMAT,
  hasBoxColumns,
  isBlank,
  isPhotoSlotColumn,
  isSlotColumn,
  isValidBbox,
  isValidTheta,
  javaDoubleToken,
  javaIntToken,
  javaTrim,
  labeledKeywordOf,
  ORDINAL_META_RE,
  SLOT_META_RE,
} from "./bulkImportSlots";
import { toast } from "react-toastify";
import {
  DATE_PARTS,
  dateDisplayMapFor,
  formatDate,
  normalizeHeader,
  datePrefixOf,
  getLatLong,
  isNonEmpty,
  speciesDisplay,
  speciesParts,
  YEAR_COLUMNS,
} from "./bulkImportHeaders";
import {
  buildGroups,
  coordinatePairsFor,
  displayCell,
  displayColumnFor,
  displayRow,
  effectiveRow,
  foldGroupKey,
  GROUP_KEY,
  groupKeyOf,
  ID_COLUMNS,
  isPerPhotoColumn,
  LONGITUDE_OF,
  mapServerIssues,
} from "./bulkImportGroups";
import { checkGroups } from "./bulkImportGroupChecks";

// date-in-milliseconds columns: each stands in for the calendar date
const MILLIS_COLUMNS = [
  "Encounter.dateInMilliseconds",
  "Sighting.dateInMilliseconds",
  "Sighting.millis",
];
const PHOTO0 = "Encounter.mediaAsset0";
const REQUIRED_ERROR = "BULKIMPORT_ERROR_INVALID_REQUIREDFIELD";
const NO_ISSUES = Object.freeze(mapServerIssues([]));
const SYNONYM_ERROR = "BULKIMPORT_ERROR_INVALID_SYNONYMFIELDS";
// a cell error that says a required value is missing: the local string or { id } form, or
// a server cell carrying a REQUIRED_VALUE issue
const isRequiredError = (error) =>
  error === REQUIRED_ERROR ||
  error?.id === REQUIRED_ERROR ||
  (Array.isArray(error?.issues) &&
    error.issues.some((issue) => issue.type === "REQUIRED_VALUE"));
const GENUS = "Encounter.genus";
const EPITHET = "Encounter.specificEpithet";
// the numbered person fields the page knows: [, role, field]
const PERSON_FIELD_RE =
  /^Encounter\.(photographer|submitter|informOther)\d+\.(emailAddress|fullName|affiliation)$/;
// the server's highest index in a numbered column (BulkValidator.MAX_INDEX)
const MAX_INDEX = 199;
const slotIndex = (col) => Number(/(\d+)$/.exec(col)[1]);
const byIndex = (a, b) => slotIndex(a) - slotIndex(b);
const escapeRegex = (text) => text.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
// the numbered compound family of a column (e.g. "Encounter.submitter" for
// Encounter.submitter1.fullName), else null
const COMPOUND_SLOT_RE =
  /^(Encounter\.(?:submitter|photographer|informOther|project)|MarkedIndividual\.name)\d+\.[^.]+$/;
const compoundFamilyOf = (field) => {
  const m = COMPOUND_SLOT_RE.exec(field);
  return m ? m[1] : null;
};
// a coordinate cell's text split at every comma: a pair has exactly two parts. Edit
// validation (cannotHold) and the raw write-back read the same split
const coordinateParts = (text) => String(text ?? "").split(",");
// never sent: the server's date has no seconds part
const UNSENT_COLUMNS = ["Encounter.seconds", "Sighting.seconds"];
// the server reads a millis cell with Java Long.valueOf: a signed whole number in
// [Long.MIN_VALUE, now]; compared as BigInt, since Number loses precision past 2^53
const LONG_MIN = BigInt("-9223372036854775808");
const isValidMillisText = (str) =>
  /^[-+]?\d+$/.test(str) &&
  BigInt(str) >= LONG_MIN &&
  BigInt(str) <= BigInt(Date.now());

// a date cell (FLEXIBLE_DATE_RE, the same strings write-back reads) that is a real,
// non-future date
const isValidDateCell = (val) => {
  const m = String(val ?? "")
    .trim()
    .match(FLEXIBLE_DATE_RE);
  if (!m) return false;
  const [, year, month, day, hour, minute] = m;
  let normalized = year;
  let format = "YYYY";
  if (month !== undefined) {
    normalized += "-" + month.padStart(2, "0");
    format += "-MM";
  }
  if (day !== undefined) {
    normalized += "-" + day.padStart(2, "0");
    format += "-DD";
  }
  if (hour !== undefined) {
    normalized += "T" + hour.padStart(2, "0");
    format += "[T]HH";
  }
  if (minute !== undefined) {
    normalized += ":" + minute.padStart(2, "0");
    format += ":mm";
  }
  const parsed = dayjs(normalized, format, true);
  return parsed.isValid() && !parsed.isAfter(dayjs());
};

dayjs.extend(customParseFormat);
export class BulkImportStore {
  _minimalFields = {};
  _STRING_COLS = [];
  _INT_COLS = [];
  _DOUBLE_COLS = [];
  _imagePreview = [];
  _imageSectionFileNames = [];
  _imageRequired = false;
  _imageSectionError = false;
  _imageCountGenerateThumbnail = 50;
  _flow = null;
  _submissionId = null;
  _spreadsheetFileName = "";
  _rawData = [];
  _activeStep = 0;
  _imageUploadProgress = 0;
  _failedImages = [];
  _spreadsheetUploadProgress = 0;
  _uploadedImages = [];
  _columnsDef = [];
  _rawColumns = [];
  _maxImageCount = 200;
  _maxImageSizeMB = defaultMaxMediaSize;
  _rejectedTooLarge = [];
  _rejectedToastTimer = null;
  _pageSize = 10;
  _locationID = [];
  _locationIDOptions = [];
  _worksheetInfo = {
    fileName: "",
    sheetCount: 0,
    sheetNames: "",
    columnCount: 0,
    rowCount: 0,
    uploadProgress: this._spreadsheetUploadProgress,
  };
  // the server's issues from the last rejected Submit (objects, filtered by identity)
  _submissionErrors = [];
  _submissionTransportError = null;
  _showInstructions = false;
  _isSavingDraft = false;
  _lastSavedAt = null;
  _errorSummary = {};
  _cachedValidation = null;
  _filesParsed = false;
  _filesParsingCount = 0;
  _pendingReadCount = 0;
  _imageFileMap = new Map();
  _pendingDropFileCount = 0;
  _hasWarnedDropLimit = false;
  _collectedValidFiles = [];
  _MAX_DROP_FILE_COUNT = 1000;
  _skipDetection = false;
  _skipIdentification = false;
  // photo slots stay separate cells (a grouped sheet); never reset by an edit
  _photoSlotsKept = false;
  // a resumed draft's spreadsheet could not be restored: the upload step says why
  _draftSheetDropped = false;
  // a CSV's text cells as typed, only where the text differs from the parsed value held in
  // the raw row ({ row: { column: text } }); a grouped row is read with this text
  // (effectiveRow), an ungrouped row with the parsed value. An edit drops the entries of
  // the cells it writes.
  _rawLiteral = {};
  // text a cell shows that its raw parts cannot hold ({ row: { column: text } }): date
  // text that does not parse, coordinate text that is not a pair. The grid shows it in
  // place of the derived value and validation reports it until the cell is committed again.
  _displayOverrides = {};
  // the server's tables the group checks use (site settings)
  _groupTables = {
    aliases: [],
    sameTarget: [],
    millis: [],
    calendar: [],
    measurementNames: [],
  };

  isValidISO(val) {
    const dt = new Date(val);
    return !isNaN(dt.getTime());
  }

  _validLocationIDs = [];
  _validSubmitterIDs = [];
  _validGenus = [];
  _validspecies = [];
  _validCountryIDs = [];
  _validLivingStatus = [];
  _validLifeStages = [];
  _validSex = [];
  _validBehavior = [];
  _validState = [];
  _synonymFields = [];
  _labeledKeywordAllowedKeys = [];
  _labeledKeywordAllowedPairs = [];
  _validViewpoints = [];
  _matchableClasses = {};
  _indexableFields = null; // null until site settings load
  _applyToAllRowModalShow = false;
  _validationErrors = {};
  _validationWarnings = {};
  _emptyFieldCount = 0;

  _validationRules = {
    "Encounter.mediaAsset0": {
      required: false,
      validate: (val, rowIndex) => this.photoCellValid(val, rowIndex),
      message: (val, rowIndex) => this.photoCellMessage(val, rowIndex),
    },
    "Encounter.year": {
      required: true,
      validate: isValidDateCell,
      message: "BULKIMPORT_ERROR_INVALID_DATEFORMAT",
    },

    "Sighting.year": {
      required: false,
      validate: (val) => !val || isValidDateCell(val),
      message: "BULKIMPORT_ERROR_INVALID_DATEFORMAT",
    },
    "Encounter.genus": {
      required: true,
      validate: (val) => {
        return this._validspecies.includes(val);
      },
      message: "BULKIMPORT_ERROR_INVALID_INVALIDSPECIES",
    },
    "Encounter.decimalLatitude": latlongRule,
    "Encounter.latitude": latlongRule,
    "Sighting.decimalLatitude": latlongRule,

    "Sighting.dateInMilliseconds": this.millisRule(),
    "Encounter.locationID": {
      required: true,
      validate: (value) => {
        if (!value) {
          return true;
        }
        return this._validLocationIDs.includes(value);
      },
      message: "BULKIMPORT_ERROR_INVALID_INVALIDLOCATIONID",
    },
    "Encounter.submitterID": {
      required: false,
      validate: (value) => {
        if (!value) {
          return true;
        }
        return this._validSubmitterIDs.includes(value);
      },
      message: "BULKIMPORT_ERROR_INVALID_INVALIDSUBMITTERID",
    },
    "Encounter.country": {
      required: false,
      validate: (val) => {
        if (!val) {
          return true;
        }
        return this._validCountryIDs.includes(val);
      },
      message: "BULKIMPORT_ERROR_INVALID_INVALIDCOUNTRYID",
    },
    "Encounter.state": {
      required: false,
      validate: (val) => {
        if (!val) {
          return true;
        }
        return this._validState.includes(val);
      },
      message: "BULKIMPORT_ERROR_INVALID_INVALIDSTATE",
    },
    "Encounter.livingStatus": {
      required: false,
      validate: (val) => {
        if (!val) {
          return true;
        }
        return this._validLivingStatus.includes(val);
      },
      message: "BULKIMPORT_ERROR_INVALID_INVALIDLIVINGSTATUS",
    },
    "Encounter.lifeStage": {
      required: false,
      validate: (val) => {
        if (!val) {
          return true;
        }
        return this._validLifeStages.includes(val);
      },
      message: "BULKIMPORT_ERROR_INVALID_INVALIDLIFESTAGE",
    },
    "Encounter.sex": {
      required: false,
      validate: (val) => {
        if (!val) return true;
        return this._validSex.includes(val);
      },
      message: "BULKIMPORT_ERROR_INVALID_INVALIDSEX",
    },
    "Encounter.photographer0.emailAddress": {
      required: false,
      validate: (val) => {
        if (!val) {
          return true;
        }
        const re =
          /^[a-zA-Z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\.[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)*$/;
        return re.test(val);
      },
      message: "BULKIMPORT_ERROR_INVALID_INVALIDEAMILADDRESS",
    },
    "Encounter.informOther0.emailAddress": {
      required: false,
      validate: (val) => {
        if (!val) {
          return true;
        }
        const re =
          /^[a-zA-Z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\.[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)*$/;
        return re.test(val);
      },
      message: "BULKIMPORT_ERROR_INVALID_INVALIDEAMILADDRESS",
    },
    "Encounter.dateInMilliseconds": this.millisRule(),

    "Sighting.millis": this.millisRule(),
  };

  constructor() {
    // the issue array is replaced, never mutated, and its objects keep their identity (an
    // edit filters them by reference); the grid stays cached between reads
    makeAutoObservable(this, {
      _submissionErrors: observable.ref,
      spreadsheetData: computed({ keepAlive: true }),
    });

    this._validationRules = {
      ...this._validationRules,
      ...Object.fromEntries(this._INT_COLS.map((col) => [col, intRule])),
      ...Object.fromEntries(this._DOUBLE_COLS.map((col) => [col, doubleRule])),
      ...Object.fromEntries(
        this._STRING_COLS.map((col) => [col, { stringRule }]),
      ),
    };
  }

  // A draft holds only a committed sheet: while a parse runs (progress below 100) it keeps
  // its images and no spreadsheet, so it resumes at the upload with Browse available
  get stateSnapshot() {
    const committed = this._spreadsheetUploadProgress === 100;
    return {
      submissionId: this._submissionId,

      rawData: committed ? toJS(this._rawData) : [],
      rawColumns: committed ? toJS(this._rawColumns) : [],
      columnsDef: committed ? toJS(this._columnsDef) : [],

      imagePreview: toJS(this._imagePreview),
      imageSectionFileNames: toJS(this._imageSectionFileNames),
      imageUploadProgress: "100%",
      uploadedImages: toJS(this._uploadedImages),

      spreadsheetUploadProgress: committed ? 100 : 0,
      spreadsheetFileName: committed ? this._spreadsheetFileName : "",

      worksheetInfo: committed
        ? toJS(this._worksheetInfo)
        : {
            sheetCount: 0,
            sheetNames: [],
            columnCount: 0,
            rowCount: 0,
            uploadProgress: 0,
            fileName: "",
          },
      lastSavedAt: this._lastSavedAt,
      validationErrors: committed ? toJS(this._validationErrors) : {},
      photoSlotsKept: committed && this._photoSlotsKept,
      rawLiteral: committed ? toJS(this._rawLiteral) : {},
      displayOverrides: committed ? toJS(this._displayOverrides) : {},
      draftFormat: DRAFT_FORMAT,
    };
  }

  get imagePreview() {
    return this._imagePreview;
  }

  get imageSectionFileNames() {
    return this._imageSectionFileNames;
  }

  get imageRequired() {
    return this._imageRequired;
  }

  get imageSectionError() {
    return this._imageSectionError;
  }

  get flow() {
    return this._flow;
  }

  // the grid: the one formatter (displayRow) over each effective row, with the row's
  // display overrides on top; never written
  get spreadsheetData() {
    const ctx = this.displayContext;
    return this._rawData.map((_, rowIndex) =>
      Object.assign(
        displayRow(this.effectiveRow(rowIndex) || {}, this._columnsDef, ctx),
        this._displayOverrides[rowIndex],
      ),
    );
  }

  get rawData() {
    return this._rawData;
  }

  get activeStep() {
    return this._activeStep;
  }

  get imageUploadProgress() {
    const previews = this._imagePreview;
    if (previews.length === 0) return 0;
    const total = previews.reduce((sum, f) => sum + (f.progress || 0), 0);
    return total / previews.length;
  }

  get spreadsheetUploadProgress() {
    return this._spreadsheetUploadProgress;
  }

  get uploadedImages() {
    return this._uploadedImages;
  }

  get columnsDef() {
    return this._columnsDef;
  }
  get validationRules() {
    return this._validationRules;
  }

  get validLocationIDs() {
    return this._validLocationIDs;
  }
  get validSubmitterIDs() {
    return this._validSubmitterIDs;
  }

  get rawColumns() {
    return this._rawColumns;
  }

  // which display column shows which prefix's date; derived from the source headers only
  get dateDisplayMap() {
    return dateDisplayMapFor(this._rawColumns);
  }

  get dateDisplaySource() {
    return this.dateDisplayMap["Encounter.year"] ?? null;
  }

  // the display column showing a <prefix>.year|month|day|hour|minutes field, else null
  dateDisplayColumnFor(field) {
    const prefix = datePrefixOf(field);
    if (!prefix) return null;
    const hit = Object.entries(this.dateDisplayMap).find(
      ([, p]) => p === prefix,
    );
    return hit ? hit[0] : null;
  }

  // the columns sent on submit: the uploaded headers, then (first seen first) every other
  // column a submitted row holds a value for: a part an edit wrote (specificEpithet, a
  // longitude, a date part of a mapped prefix) or a photo slot the row's photo list posts.
  // A date part of a prefix no display column shows is not added; never
  // Encounter/Sighting.seconds. rawColumns itself is never changed by an edit.
  get submittableColumns() {
    const shownPrefixes = Object.values(this.dateDisplayMap);
    const columns = new Set(this._rawColumns);
    this.submittableRows.forEach((row) =>
      Object.keys(row).forEach((col) => {
        if (columns.has(col) || !isNonEmpty(row[col])) return;
        const prefix = datePrefixOf(col);
        if (prefix && !shownPrefixes.includes(prefix)) return;
        columns.add(col);
      }),
    );
    return [...columns].filter((col) => !UNSENT_COLUMNS.includes(col));
  }

  // a row's cells as validated, shown and sent (bulkImportGroups' effectiveRow)
  effectiveRow(rowIndex) {
    return effectiveRow(this._rawData[rowIndex], this._rawLiteral[rowIndex]);
  }

  get effectiveRows() {
    return this._rawData.map((_, rowIndex) => this.effectiveRow(rowIndex));
  }

  // the rows sent on submit: the effective rows, with each row's bare photo slots
  // replaced by its photo list (photoListOf), its species names trimmed, and an ungrouped
  // row's species, date and millis cells sent as the grid shows and validates them
  get submittableRows() {
    return this._rawData.map((_, rowIndex) => {
      const row = toJS(this.effectiveRow(rowIndex)) || {};
      Object.keys(row)
        .filter(isPhotoSlotColumn)
        .forEach((col) => delete row[col]);
      this.photoListOf(rowIndex).forEach(({ name, postedField }) => {
        row[postedField] = name;
      });
      // the server reads an ungrouped row's millis cell with Long.valueOf, which rejects
      // spaces; a grouped row is sent as it is
      if (groupKeyOf(row) === null) {
        MILLIS_COLUMNS.forEach((col) => {
          if (typeof row[col] === "string") row[col] = row[col].trim();
        });
        this.splitSpeciesCell(row);
        this.splitDateCells(row);
      } else {
        // the group checks trim both names; the server compares them exactly
        [GENUS, EPITHET].forEach((col) => {
          if (typeof row[col] === "string") row[col] = javaTrim(row[col]);
        });
      }
      return row;
    });
  }

  // the species as the grid shows it ("Genus epithet", trimmed) split back into its two
  // cells: the server compares them exactly, and needs both
  splitSpeciesCell(row) {
    const { genus, epithet } = speciesParts(
      speciesDisplay(row[GENUS], row[EPITHET]),
    );
    if (genus === "") return;
    row[GENUS] = genus;
    if (epithet !== "" || EPITHET in row) row[EPITHET] = epithet;
  }

  // a date the grid shows as valid although a text cell is not a plain number (" 2020", or
  // a whole date in the year cell) is sent as its number parts; the server parses each
  // part exactly. Any other date is sent as uploaded.
  splitDateCells(row) {
    Object.values(this.dateDisplayMap).forEach((prefix) => {
      const fields = DATE_PARTS.map((part) => `${prefix}.${part}`);
      const needsSplit = fields.some(
        (f) =>
          typeof row[f] === "string" && row[f] !== "" && !/^\d+$/.test(row[f]),
      );
      if (!needsSplit) return;
      const parsed = {};
      parseEncounterDateString(
        prefix,
        formatDate(...fields.map((f) => row[f] ?? "")),
        parsed,
      );
      Object.entries(parsed).forEach(([f, v]) => {
        if (v !== "" || f in row) row[f] = v;
      });
    });
  }

  // the server needs a year or a millis value on every row: with no calendar year
  // column, each row's millis cell is required, a whole number, and not in the future
  millisRule() {
    const blank = (val) => !isNonEmpty(val);
    return {
      required: false,
      validate: (val, rowIndex) => {
        if (blank(val)) {
          return this._rawColumns.some((c) => YEAR_COLUMNS.includes(c));
        }
        // an ungrouped row's millis cell is trimmed at submit; a grouped row's is sent as
        // it is, and Long.valueOf does not trim
        const grouped =
          rowIndex !== undefined &&
          groupKeyOf(this._rawData[rowIndex]) !== null;
        return isValidMillisText(grouped ? String(val) : String(val).trim());
      },
      message: (val) =>
        blank(val)
          ? "BULKIMPORT_ERROR_INVALID_REQUIREDFIELD"
          : "BULKIMPORT_ERROR_INVALID_INVALIDDATEMILLISECONDS",
    };
  }

  // the combined date cell is not editable next to a millis column: an edit would add
  // calendar columns that the server rejects as synonyms of the millis column
  isReadOnlyColumn(col) {
    return (
      col === "Encounter.year" &&
      this._columnsDef.some((c) => MILLIS_COLUMNS.includes(c))
    );
  }

  // a cell the grid lets the user edit: not a read-only date, and not a photo or per-photo
  // cell of a sheet that keeps photo slots (those are fixed in the spreadsheet)
  isCellEditable(col) {
    return (
      !this.isReadOnlyColumn(col) &&
      !(this.keepsPhotoSlots && isSlotColumn(col))
    );
  }

  get submissionId() {
    return this._submissionId;
  }

  get maxImageCount() {
    return this._maxImageCount;
  }

  get maxImageSizeMB() {
    return this._maxImageSizeMB;
  }

  get worksheetInfo() {
    return this._worksheetInfo;
  }

  get submissionErrors() {
    return this._submissionErrors;
  }

  get submissionTransportError() {
    return this._submissionTransportError;
  }

  get failedImages() {
    return this._failedImages;
  }

  get showInstructions() {
    return this._showInstructions;
  }

  get isSavingDraft() {
    return this._isSavingDraft;
  }
  get lastSavedAt() {
    return this._lastSavedAt;
  }

  get applyToAllRowModalShow() {
    return this._applyToAllRowModalShow;
  }

  // the local errors, plus a server issue's cell entry wherever no local error is shown
  get validationErrors() {
    return this.withServerErrors(() => true);
  }

  // the errors that keep Next and Start Import disabled. A server issue on a read-only
  // cell is shown but does not block: no edit can clear it, and its fix can be elsewhere
  // (a skip option on the last step, a photo uploaded again). The next submit checks it.
  get blockingErrors() {
    return this.withServerErrors((col) => this.isCellEditable(col));
  }

  withServerErrors(includeColumn) {
    const server = this.serverCellErrors;
    const serverRows = Object.keys(server);
    if (serverRows.length === 0) return this._validationErrors;
    const merged = {};
    Object.entries(this._validationErrors).forEach(([row, cols]) => {
      merged[row] = { ...cols };
    });
    serverRows.forEach((row) => {
      Object.entries(server[row]).forEach(([col, entry]) => {
        if (!includeColumn(col)) return;
        if (!merged[row]) merged[row] = {};
        if (!merged[row][col]) merged[row][col] = entry;
      });
    });
    return merged;
  }

  // the server issues placed on grid cells, and those no cell shows
  get serverIssueMapping() {
    if (this._submissionErrors.length === 0) return NO_ISSUES;
    return mapServerIssues(this._submissionErrors, this.serverIssueContext);
  }

  get serverCellErrors() {
    return this.serverIssueMapping.cells;
  }

  get unplacedServerIssues() {
    return this.serverIssueMapping.unplaced;
  }

  // cells with an error, and those of them that say a required value is missing
  get errorCellCount() {
    return Object.values(this.validationErrors).reduce(
      (n, cols) => n + Object.keys(cols || {}).length,
      0,
    );
  }

  get requiredCellCount() {
    return Object.values(this.validationErrors).reduce(
      (n, cols) => n + Object.values(cols || {}).filter(isRequiredError).length,
      0,
    );
  }

  get validationWarnings() {
    return this._validationWarnings;
  }

  get missingRequiredColumns() {
    const has = (col) => this._columnsDef.includes(col);
    return allRequiredColumns.filter((col) => {
      if (col === "Encounter.year") {
        return ![...YEAR_COLUMNS, ...MILLIS_COLUMNS].some(has);
      }
      return !has(col);
    });
  }

  get synonymFields() {
    return this._synonymFields;
  }

  // the synonym groups the sheet has two or more columns of. Checked against the uploaded
  // headers (rawColumns), so a display-only Encounter.year built from Sighting.* is not a
  // second date column
  get synonymConflicts() {
    const sourceColumns = new Set(this._rawColumns);
    return this._synonymFields
      .map((group) => ({
        group,
        present: group.filter((col) => sourceColumns.has(col)),
      }))
      .filter(({ present }) => present.length > 1);
  }

  // the uploaded headers that conflict, one list per conflict; a list another one
  // contains (both years, next to a millis column) is left out
  get conflictingHeaders() {
    const lists = this.synonymConflicts.map(({ present }) => present);
    return lists.filter(
      (list, i) =>
        !lists.some(
          (other, j) =>
            j !== i &&
            list.every((col) => other.includes(col)) &&
            (other.length > list.length || j < i),
        ),
    );
  }

  get errorPages() {
    const pageSet = new Set();

    Object.entries(this.validationErrors).forEach(([rowIndexStr, errorMap]) => {
      if (errorMap && Object.keys(errorMap).length > 0) {
        const rowIndex = Number(rowIndexStr);
        const pageIndex = Math.floor(rowIndex / this._pageSize);
        pageSet.add(pageIndex);
      }
    });

    return pageSet;
  }

  get missingPhotos() {
    const missing = new Set();

    this.spreadsheetData.forEach((row, rowIndex) => {
      this.photoColumns.forEach((col) => {
        const mediaAssets = row[col];
        if (!mediaAssets) return;
        this.photoNames(mediaAssets, rowIndex).forEach((name) => {
          if (!this._uploadedImages.includes(name)) {
            missing.add(name);
          }
        });
      });
    });
    return Array.from(missing);
  }

  // a photo cell holds one exact filename on a grouped row and on a boxed sheet; an
  // ungrouped row of an unboxed sheet keeps the legacy comma list (photoListOf's rule).
  // Without a row, the sheet's photo mode decides.
  photoCellVerbatim(rowIndex) {
    if (rowIndex === undefined) return this.keepsPhotoSlots;
    return this.isBoxedSheet || groupKeyOf(this._rawData[rowIndex]) !== null;
  }

  photoNames(val, rowIndex) {
    const text = String(val ?? "");
    if (this.photoCellVerbatim(rowIndex)) return javaTrim(text) ? [text] : []; // as the server matches it
    return text
      .split(/\s*,\s*/)
      .map((img) => img.trim())
      .filter((img) => img !== "");
  }

  photoCellValid(val, rowIndex) {
    if (!val) return true;
    return this.photoNames(val, rowIndex).every((img) =>
      this._uploadedImages.includes(img),
    );
  }

  photoCellMessage(val, rowIndex) {
    const missing = this.photoNames(val, rowIndex).filter(
      (img) => !this._uploadedImages.includes(img),
    );
    return `MISSING${missing.join(", ")}`;
  }

  // The one row-aware photo conversion (validation, the POST and server-error placement).
  // A grouped row, and every row of a boxed sheet: each non-blank bare slot verbatim, in
  // index order. An ungrouped row of an unboxed sheet: its slots in header (raw key) order,
  // as the parser and displayFromRaw join them, each split on commas, posted as
  // Encounter.mediaAsset0..n.
  photoListOf(rowIndex) {
    const raw = this.effectiveRow(rowIndex) || {};
    const slots = Object.keys(raw).filter(isPhotoSlotColumn);
    if (this.photoCellVerbatim(rowIndex)) {
      return [...slots]
        .sort(byIndex)
        .filter((col) => javaTrim(raw[col]) !== "")
        .map((col) => ({
          name: String(raw[col]),
          displayCol: col,
          postedField: col,
        }));
    }
    const list = [];
    slots.forEach((col) => {
      this.photoNames(raw[col], rowIndex).forEach((name) => {
        list.push({
          name,
          displayCol: this.keepsPhotoSlots ? col : PHOTO0,
          postedField: `Encounter.mediaAsset${list.length}`,
        });
      });
    });
    return list;
  }

  // which of these filenames some row's committed photo list (photoListOf) names
  photoFilesNamed(filenames) {
    const found = new Set();
    if (filenames.size === 0) return found;
    this._rawData.forEach((_, r) =>
      this.photoListOf(r).forEach(({ name }) => {
        if (filenames.has(name)) found.add(name);
      }),
    );
    return found;
  }

  // the grid cell that shows a posted photo field (or a per-photo field, which follows its
  // photo), else null: the reverse of photoListOf
  photoDisplayColumnFor(rowIndex, field) {
    const shown = (col) => this._columnsDef.includes(col);
    const fallback = shown(PHOTO0) ? PHOTO0 : null;
    if (isPhotoSlotColumn(field)) {
      const hit = this.photoListOf(rowIndex).find(
        (p) => p.postedField === field,
      );
      if (hit) return hit.displayCol;
      return shown(field) ? field : fallback;
    }
    if (shown(field)) return field;
    const slot = SLOT_META_RE.exec(field);
    if (slot) {
      return this.photoDisplayColumnFor(
        rowIndex,
        `Encounter.mediaAsset${slot[1]}`,
      );
    }
    const ordinal = ORDINAL_META_RE.exec(field);
    if (ordinal) {
      const n = Number(ordinal[2]);
      if (this.isBoxedSheet) {
        return this.photoDisplayColumnFor(rowIndex, `Encounter.mediaAsset${n}`);
      }
      return this.photoListOf(rowIndex)[n]?.displayCol ?? fallback;
    }
    return fallback;
  }

  // what mapServerIssues needs to place a server issue on a grid cell
  get serverIssueContext() {
    return {
      columnsDef: this._columnsDef,
      keepsPhotoSlots: this.keepsPhotoSlots,
      dateDisplayColumnFor: (field) => this.dateDisplayColumnFor(field),
      photoDisplayColumnFor: (row, field) =>
        this.photoDisplayColumnFor(row, field),
      coordinatePairs: this.longitudeOf,
      rows: this.spreadsheetData,
      photoColumns: this.photoColumns,
      photoNames: (val, row) => this.photoNames(val, row),
    };
  }

  // each latitude display column and the longitude column the sheet pairs with it
  get longitudeOf() {
    return coordinatePairsFor(this._rawColumns);
  }

  // bulk-import boxes (spec 4.6): a sheet with box columns keeps every numbered photo slot
  get isBoxedSheet() {
    return hasBoxColumns(this._columnsDef, this._indexableFields);
  }

  // photo slots stay separate cells on a boxed sheet and on a grouped one
  get keepsPhotoSlots() {
    return this.isBoxedSheet || this._photoSlotsKept;
  }

  // which rows share an encounter (live: follows every key edit)
  get groups() {
    return buildGroups(this._rawData);
  }

  get photoColumns() {
    return this.keepsPhotoSlots
      ? this._columnsDef.filter(isPhotoSlotColumn)
      : [PHOTO0];
  }

  // photos that get no annotation: only counted when at least one box is filled in
  get unboxedPhotoCount() {
    if (!this.isBoxedSheet) return 0;
    const filled = (row, col) => javaTrim(row[col]) !== "";
    const grid = this.spreadsheetData;
    const anyBox = grid.some((row) =>
      this.photoColumns.some((col) => filled(row, `${col}.bbox`)),
    );
    if (!anyBox) return 0;
    let count = 0;
    grid.forEach((row) => {
      this.photoColumns.forEach((col) => {
        if (filled(row, col) && !filled(row, `${col}.bbox`)) count++;
      });
    });
    return count;
  }

  get emptyFieldCount() {
    let count = 0;
    this.spreadsheetData.forEach((row) => {
      Object.values(row).forEach((cell) => {
        if (String(cell ?? "").trim() === "") {
          count++;
        }
      });
    });
    return count;
  }

  get errorSummary() {
    let error = 0,
      missingField = 0,
      emptyField = 0,
      imgVerifyPending = 0;
    const { errors = {} } = this.validateSpreadsheet() || {};

    const uploadingSet = new Set(
      this._imagePreview
        .filter((p) => p.progress > 0 && p.progress < 100)
        .map((p) => p.fileName),
    );

    this.spreadsheetData.forEach((row, rowIdx) => {
      let rowHasPendingUpload = false;
      this._columnsDef.forEach((col) => {
        const rules = this._validationRules[col] ?? {};
        const value = String(row[col] ?? "").trim();
        const errMsg =
          this.serverCellErrors[rowIdx]?.[col] ?? errors[rowIdx]?.[col];

        if (errMsg) {
          error += 1;
          if (isRequiredError(errMsg) || /required/i.test(errMsg))
            missingField += 1;
          return;
        }

        if (!value) {
          if (rules.required) missingField += 1;
          else emptyField += 1;
        }

        if (isPhotoSlotColumn(col) && value) {
          const imgs = this.photoNames(row[col], rowIdx);
          if (imgs.some((img) => uploadingSet.has(img)))
            rowHasPendingUpload = true;
        }
      });

      if (rowHasPendingUpload) imgVerifyPending += 1;
    });

    return { error, missingField, emptyField, imgVerifyPending };
  }

  get spreadsheetFileName() {
    return this._spreadsheetFileName;
  }

  get locationID() {
    return this._locationID;
  }

  get filesParsed() {
    return this._filesParsed;
  }

  get skipDetection() {
    return this._skipDetection;
  }

  get skipIdentification() {
    return this._skipIdentification;
  }

  get locationIDOptions() {
    return this._locationIDOptions;
  }

  setLabeledKeywordAllowedKeys(keys) {
    this._labeledKeywordAllowedKeys = keys;
  }

  setLabeledKeywordAllowedPairs(values) {
    this._labeledKeywordAllowedPairs = values;
  }

  setValidViewpoints(viewpoints) {
    this._validViewpoints = viewpoints || [];
  }

  setMatchableClasses(classes) {
    this._matchableClasses = classes || {};
  }

  setIndexableFields(fields) {
    this._indexableFields = fields ?? null;
  }

  get indexableFields() {
    return this._indexableFields;
  }

  // what the spreadsheet step's close button clears; uploaded images are kept
  resetSpreadsheet() {
    this.setSpreadsheetUploadProgress(0);
    this.setSpreadsheetFileName("");
    this._displayOverrides = {};
    this.setRawData([]);
    this.setRawColumns([]);
    this.setColumnsDef([]);
    this.setWorksheetInfo(0, [], 0, 0, "");
    this.setValidationErrors({});
    this.setValidationWarnings({});
    this.setPhotoSlotsKept(false);
    this.setRawLiteral({});
    this.clearSubmissionErrors();
    this.invalidateValidation();
  }

  setRawData(data) {
    this._rawData = data;
  }

  setRawLiteral(literal) {
    this._rawLiteral = literal || {};
  }

  // the parsed sheet, published in one action when the parse finishes, together with
  // progress 100, so an autosave never sees a complete parse without its rows
  setParsedSheet({
    rawData,
    rawLiteral,
    rawColumns,
    columnsDef,
    photoSlotsKept,
  }) {
    this._rawData = rawData;
    this._rawLiteral = rawLiteral || {};
    this._rawColumns = rawColumns;
    this._columnsDef = columnsDef;
    this._photoSlotsKept = photoSlotsKept;
    this._draftSheetDropped = false;
    this._displayOverrides = {};
    this._spreadsheetUploadProgress = 100;
    this.invalidateValidation();
    this.applyDynamicValidationRules();
  }

  get draftSheetDropped() {
    return this._draftSheetDropped;
  }

  // a parsed sheet that has headers but no row with a value
  get hasNoDataRows() {
    return (
      this._spreadsheetUploadProgress === 100 && this._rawData.length === 0
    );
  }

  setActiveStep(step) {
    this._activeStep = step;
  }

  setSpreadsheetUploadProgress(progress) {
    this._spreadsheetUploadProgress = progress;
  }

  setValidLocationIDs(locationIDs) {
    this._validLocationIDs = locationIDs;
  }
  setValidSubmitterIDs(submitterIDs) {
    this._validSubmitterIDs = submitterIDs;
  }

  setValidSpecies(species) {
    this._validspecies = species;
  }

  setValidCountryIDs(countryIDs) {
    this._validCountryIDs = countryIDs;
  }

  setValidStates(states) {
    this._validState = states;
  }

  setValidLivingStatus(livingStatus) {
    this._validLivingStatus = livingStatus;
  }

  setValidLifeStages(lifeStages) {
    this._validLifeStages = lifeStages;
  }

  setValidSex(sex) {
    this._validSex = sex;
  }

  setValidBehavior(behavior) {
    this._validBehavior = behavior;
  }

  setColumnsDef(columns) {
    this._columnsDef = columns;
  }

  setRawColumns(columns) {
    this._rawColumns = columns;
  }

  setMaxImageCount(maxImageCount) {
    this._maxImageCount = maxImageCount;
  }

  setMaxImageSizeMB(mb) {
    this._maxImageSizeMB = Number(mb) || defaultMaxMediaSize;
  }

  setLocationIDOptions(options) {
    this._locationIDOptions = options;
  }

  setSynonymFields(synonymFields) {
    this._synonymFields = synonymFields;
  }

  // the server's group tables, from site settings (never copied into code)
  setGroupTables({ aliases, sameTarget, millis, calendar, measurementNames }) {
    this._groupTables = {
      aliases: aliases || [],
      sameTarget: sameTarget || [],
      millis: millis || [],
      calendar: calendar || [],
      measurementNames: measurementNames || [],
    };
    this.invalidateValidation();
  }

  setPhotoSlotsKept(kept) {
    this._photoSlotsKept = kept;
  }

  // field types for comparing grouped values by their stored form: the minimal fields
  // (which carry every measurement spelling as double), millis columns (long) and calendar
  // parts (int)
  get groupTypes() {
    const types = { ...this._minimalFields };
    this._groupTables.millis.forEach((col) => (types[col] = "long"));
    this._groupTables.calendar.forEach((col) => (types[col] = "int"));
    return types;
  }

  // the columns every encounter needs (per row, or once per group)
  get requiredColumns() {
    return Object.entries(this._validationRules)
      .filter(([, rule]) => rule?.required)
      .map(([col]) => col);
  }

  setWorksheetInfo(sheetCount, sheetNames, columnCount, rowCount, fileName) {
    this._worksheetInfo.sheetCount = sheetCount;
    this._worksheetInfo.sheetNames = sheetNames;
    this._worksheetInfo.columnCount = columnCount;
    this._worksheetInfo.rowCount = rowCount;
    this._worksheetInfo.uploadProgress = this._spreadsheetUploadProgress;
    this._worksheetInfo.fileName = fileName || "";
  }

  setLocationID(locationID) {
    this._locationID = locationID;
  }

  // replaces the issue array (a later 400 never adds to an earlier one)
  setSubmissionErrors(issues) {
    this._submissionErrors = Array.isArray(issues) ? issues : [];
  }

  // a file uploaded again: the server's rejection of the earlier file, or its report that
  // the file was not uploaded (named only in the message), no longer holds
  dropImageIssues(filename) {
    const isMissingFile = (i) =>
      i.type === "REQUIRED_VALUE" &&
      isPhotoSlotColumn(normalizeHeader(String(i.fieldName ?? ""))) &&
      String(i.details ?? "").includes(
        `file '${filename}' not found in uploaded files`,
      );
    const kept = this._submissionErrors.filter(
      (i) =>
        !(i.type === "INVALID_IMAGE" && i.filename === filename) &&
        !isMissingFile(i),
    );
    if (kept.length !== this._submissionErrors.length) {
      this._submissionErrors = kept;
    }
  }

  setSubmissionTransportError(message) {
    this._submissionTransportError = message;
  }

  setFailedImages(image) {
    this._failedImages.push(image);
  }

  setShowInstructions(show) {
    this._showInstructions = show;
  }

  setFilesParsed(filesParsed) {
    this._filesParsed = filesParsed;
  }

  setApplyToAllRowModalShow(show) {
    this._applyToAllRowModalShow = show;
  }

  setValidationErrors(errors) {
    this._validationErrors = errors;
  }

  setValidationWarnings(warnings) {
    this._validationWarnings = warnings;
  }

  setSkipDetection(skip) {
    this._skipDetection = skip;
    this.revalidate();
  }

  setSkipIdentification(skip) {
    this._skipIdentification = skip;
    this.revalidate();
  }

  // the iaClass warning depends on the skip flags
  revalidate() {
    this.invalidateValidation();
    const { errors, warnings } = this.validateSpreadsheet();
    this._validationErrors = errors;
    this._validationWarnings = warnings;
  }

  setMinimalFields(minimalFields) {
    runInAction(() => {
      this._minimalFields = minimalFields;

      this._STRING_COLS = Object.keys(minimalFields)
        .filter((k) => minimalFields[k] === "string")
        .concat(extraStringCols);
      this._INT_COLS = Object.keys(minimalFields).filter(
        (k) => minimalFields[k] === "int",
      );
      this._DOUBLE_COLS = Object.keys(minimalFields).filter(
        (k) => minimalFields[k] === "double",
      );

      this._validationRules = {
        ...this._validationRules,
        ...Object.fromEntries(this._INT_COLS.map((c) => [c, intRule])),
        ...Object.fromEntries(this._DOUBLE_COLS.map((c) => [c, doubleRule])),
        ...Object.fromEntries(this._STRING_COLS.map((c) => [c, stringRule])),
      };
    });
  }

  setSpreadsheetFileName(fileName) {
    this._spreadsheetFileName = fileName;
  }

  // returns true when the saved spreadsheet could not be restored and was cleared
  // (images are kept): the user uploads the spreadsheet again
  hydrate(state) {
    return runInAction(() => {
      Object.entries(state).forEach(([key, value]) => {
        const field = `_${key}`;
        if (field in this) this[field] = value;
      });
      // old drafts: the old parser could repeat a column (once per row)...
      if (Array.isArray(state.columnsDef)) {
        this._columnsDef = [...new Set(this._columnsDef)];
      }
      if (Array.isArray(state.rawColumns)) {
        this._rawColumns = [...new Set(this._rawColumns)];
      }
      // ...and dropped whitespace-only rows from its saved grid but not from rawData, so
      // its edits could land on the wrong record: such a draft's spreadsheet is cleared
      if ((state.draftFormat ?? 1) < DRAFT_FORMAT) {
        const grid = state.spreadsheetData || [];
        if (
          (this._rawData?.length ?? 0) !== grid.length ||
          this.legacyDraftHidesCoordinate(grid)
        ) {
          this.resetSpreadsheet();
          this._draftSheetDropped = true;
          return true;
        }
        this.migrateLegacyDisplayEdits(grid);
      }
      return false;
    });
  }

  // A draft saved before raw cells were written at edit, of a sheet that pairs a latitude
  // with another prefix's longitude: a saved coordinate cell that is blank while that
  // longitude still holds a value cannot be read (the old editor never showed that
  // longitude), so the spreadsheet is uploaded again rather than sending the longitude
  legacyDraftHidesCoordinate(savedGrid) {
    return this._rawData.some((raw, rowIndex) => {
      const grid = savedGrid[rowIndex] || {};
      return Object.keys(LONGITUDE_OF).some((col) => {
        const lon = this.longitudeOf[col];
        return (
          col in grid &&
          !isNonEmpty(grid[col]) &&
          lon != null &&
          lon !== LONGITUDE_OF[col] &&
          isNonEmpty(raw?.[lon])
        );
      });
    });
  }

  // Once, on resuming a draft saved before raw cells were written at edit. The old editor
  // wrote the grid's combined text into the raw row and the old submit split it again;
  // this repairs what that submit repaired. Combined text is recognized in the raw cells
  // (not by comparing with displayFromRaw, which shows the same text for "Genus species"
  // written into the raw genus); a date shown in the saved grid but held in no raw cell
  // (old drafts whose raw row kept another prefix's parts) is copied from the grid, or kept
  // as a display override when it does not parse; a date or coordinate cell saved blank is
  // cleared, and coordinate text that is not a pair is kept as a display override.
  migrateLegacyDisplayEdits(savedGrid) {
    const dateCols = Object.keys(this.dateDisplayMap);
    const parses = (text) => FLEXIBLE_DATE_RE.test(String(text ?? "").trim());
    this._rawData.forEach((raw, rowIndex) => {
      if (!raw) return;
      const grid = savedGrid[rowIndex] || {};
      if (typeof raw[GENUS] === "string" && raw[GENUS].trim().includes(" ")) {
        this.writeRawComponents(rowIndex, GENUS, raw[GENUS]);
      }
      Object.keys(LONGITUDE_OF).forEach((col) => {
        // saved coordinate text that is not a pair ("," or a lone "12") stays as shown,
        // with its error, and the raw parts are left as they are
        if (col in grid && this.cannotHold(rowIndex, col, String(grid[col]))) {
          this.setDisplayOverride(rowIndex, col, String(grid[col]));
          return;
        }
        if (typeof raw[col] === "string" && raw[col].includes(",")) {
          this.writeRawComponents(rowIndex, col, raw[col]);
          return;
        }
        // a coordinate cell the old editor cleared: it blanked the raw latitude and kept
        // the raw longitude, which its submit then sent; both are cleared
        const ownLon = LONGITUDE_OF[col];
        if (
          col in grid &&
          !isNonEmpty(grid[col]) &&
          this.longitudeOf[col] === ownLon &&
          getLatLong(raw[col], raw[ownLon]) !== ""
        ) {
          this.writeRawComponents(rowIndex, col, "");
        }
      });
      dateCols.forEach((col) => {
        const own = raw[col];
        if (
          typeof own === "string" &&
          isNonEmpty(own) &&
          !/^\s*[+-]?\d+(\.\d+)?\s*$/.test(own) &&
          parses(own)
        ) {
          this.writeRawComponents(rowIndex, col, own);
        }
      });
      dateCols.forEach((col) => {
        const shown = String(grid[col] ?? "");
        const derived = this.displayFromRaw(rowIndex, col);
        if (shown === derived) return;
        // a date the user cleared, though its source prefix still holds parts
        if (!isNonEmpty(shown)) {
          if (col in grid && isNonEmpty(derived)) {
            this.writeRawComponents(rowIndex, col, "");
          }
          return;
        }
        if (parses(shown)) this.writeRawComponents(rowIndex, col, shown);
        else this.setDisplayOverride(rowIndex, col, shown);
      });
      // an unboxed sheet: the bare slots are rebuilt from the grid's photo cell
      if (!this.keepsPhotoSlots) {
        this.writeRawComponents(rowIndex, PHOTO0, String(grid[PHOTO0] ?? ""));
      }
    });
    this.invalidateValidation();
  }

  clearSubmissionErrors() {
    this._submissionErrors = [];
    this._submissionTransportError = null;
  }

  resetToDefaults() {
    runInAction(() => {
      this.clearSubmissionErrors();
      this._submissionId = null;
      this._imagePreview = [];
      this._imageSectionFileNames = [];
      this._imageUploadProgress = 0;
      this._spreadsheetUploadProgress = 0;
      this._activeStep = 0;
      this._uploadedImages = [];
      this._rawData = [];
      this._displayOverrides = {};
      this._columnsDef = [];
      this._rawColumns = [];
      this._draftSheetDropped = false;
      this._photoSlotsKept = false;
      this._rawLiteral = {};
      this._worksheetInfo = {
        sheetCount: 0,
        sheetNames: "",
        columnCount: 0,
        rowCount: 0,
        uploadProgress: 0,
      };
    });

    window.localStorage.removeItem("BulkImportStore");
  }

  saveState() {
    try {
      runInAction(() => {
        this._isSavingDraft = true;
        this._lastSavedAt = Date.now();
      });

      const json = JSON.stringify(this.stateSnapshot);
      window.localStorage.setItem("BulkImportStore", json);
    } catch (e) {
      console.error("saving as draft failed", e);
    } finally {
      setTimeout(
        () =>
          runInAction(() => {
            this._isSavingDraft = false;
          }),
        700,
      );
    }
  }

  applyServerUploadStatus(uploaded = []) {
    const uploadedFileNames = uploaded.map((p) => p[0]);

    runInAction(() => {
      this._uploadedImages = this._uploadedImages.filter((img) =>
        uploadedFileNames.includes(img),
      );

      this._imageSectionFileNames = this._imageSectionFileNames.filter((name) =>
        uploadedFileNames.includes(name.trim()),
      );

      this._imagePreview = this._imagePreview
        .filter((preview) =>
          uploadedFileNames.includes(preview.fileName.trim()),
        )
        .map((preview) => ({
          ...preview,
          progress: 100,
          src: null,
        }));
    });
  }

  async fetchAndApplyUploaded() {
    if (!this._submissionId) return;
    try {
      const resp = await fetch(
        `/api/v3/bulk-import/${this._submissionId}/files`,
      );

      if (!resp.ok) {
        console.error("Unexpected response", resp.status);
        return;
      }

      const data = await resp.json();
      this.applyServerUploadStatus(data.files);
    } catch (error) {
      console.error("Failed to fetch uploaded files", error);
    }
  }

  getOptionsForSelectCell(col) {
    if (col === "Encounter.locationID") {
      return this._validLocationIDs.map((id) => ({
        value: id,
        label: id,
      }));
    } else if (col === "Encounter.genus") {
      return this._validspecies.map((species) => ({
        value: species,
        label: species,
      }));
    } else if (col === "Encounter.country") {
      return this._validCountryIDs.map((id) => ({
        value: id,
        label: id,
      }));
    } else if (col === "Encounter.livingStatus") {
      return this._validLivingStatus.map((status) => ({
        value: status,
        label: status,
      }));
    } else if (col === "Encounter.lifeStage") {
      return this._validLifeStages.map((stage) => ({
        value: stage,
        label: stage,
      }));
    } else if (col === "Encounter.sex") {
      return this._validSex.map((data) => ({ value: data, label: data }));
    } else if (col === "Encounter.behavior") {
      return this._validBehavior.map((data) => ({
        value: data,
        label: data,
      }));
    } else if (col === "Encounter.state") {
      return this._validState.map((state) => ({
        value: state,
        label: state,
      }));
    }
    return [];
  }

  setImagePreview(preview, action = "add") {
    if (action === "remove") {
      this._imagePreview = this._imagePreview.filter(
        (p) => p.fileName !== preview,
      );
    } else if (action === "update") {
      this._imagePreview = this._imagePreview.map((p) =>
        p.fileName === preview.fileName ? { ...p, ...preview } : p,
      );
    } else if (action === "replace") {
      this._imagePreview = preview;
    } else {
      this._imagePreview = [...this._imagePreview, preview];
    }
  }

  setImageSectionFileNames(fileNames, action = "add") {
    if (action === "remove") {
      this._imageSectionFileNames = this._imageSectionFileNames.filter(
        (name) => name !== fileNames,
      );
    } else {
      this._imageSectionFileNames = Array.isArray(fileNames)
        ? fileNames
        : [...this._imageSectionFileNames, fileNames];
    }
  }

  setSubmissionId(submissionId) {
    this._submissionId = submissionId;
  }

  initializeFlow(fileInputRef) {
    const submissionId = this._submissionId || uuidv4();
    this._submissionId = submissionId;
    const flowInstance = new Flow({
      target: "/ResumableUpload",
      forceChunkSize: true,
      testChunks: false,
      allowFolderDragAndDrop: true,
      maxChunkRetries: 10,
      chunkRetryInterval: 2000,
      simultaneousUploads: 6,
      chunkSize: 5 * 1024 * 1024,
      query: () => ({ submissionId: this._submissionId }),
    });

    flowInstance.opts.generateUniqueIdentifier = (file) =>
      `${file.name}-${file.size}-${file.lastModified}-${Math.random().toString(36).slice(2)}`;

    flowInstance.assignBrowse(fileInputRef);
    let hasShownImageLimitAlert = false;
    flowInstance.on("fileAdded", (file) => {
      const currentCount = this._imagePreview.length;
      const totalCount = currentCount + 1;
      const maxSizeMB = this._maxImageSizeMB;
      const isTooLarge = file.size > maxSizeMB * 1024 * 1024;

      if (isTooLarge) {
        this._notifyTooLarge(file);
        return false;
      }

      if (totalCount > this._maxImageCount) {
        if (!hasShownImageLimitAlert) {
          alert(`You can only upload up to ${this._maxImageCount} images.`);
          hasShownImageLimitAlert = true;

          setTimeout(() => {
            hasShownImageLimitAlert = false;
          }, 3000);
        }

        return false;
      }

      this._imageFileMap.set(file.name, file.file);

      this._imagePreview.push({
        src: null,
        fileName: file.name,
        fileSize: file.size,
        progress: 0,
        showThumbnail: false,
      });
      this._imageSectionFileNames.push(file.name);
    });

    flowInstance.opts.createXhr = () => {
      const xhr = new XMLHttpRequest();
      xhr.timeout = 30_000;
      xhr.ontimeout = () => {
        console.warn("XHR timeout, retrying...");
        this._flow.retry();
      };
      return xhr;
    };

    flowInstance.on("fileRetry", (file, chunk) => {
      console.warn(
        `file ${file.name} chunk #${chunk.offset} is retrying # ${chunk.retries} `,
      );
    });

    flowInstance.on("fileProgress", (file) => {
      const percent = Math.floor(file.progress() * 100);

      this._imagePreview = this._imagePreview.map((f) =>
        f.fileName === file.name ? { ...f, progress: percent } : f,
      );
    });

    flowInstance.on("fileSuccess", (file) => {
      runInAction(() => {
        this._imagePreview = this._imagePreview.map((f) =>
          f.fileName === file.name ? { ...f, progress: 100 } : f,
        );
        this._uploadedImages.push(file.name);
        this.dropImageIssues(file.name);
      });
    });

    window.addEventListener("offline", () => {
      console.warn("no internet connection, pausing upload");
      flowInstance.pause();
    });

    window.addEventListener("online", async () => {
      alert("Internet restored, checking upload status...");

      this._flow?.resume();

      const resp = await fetch(
        `/api/v3/bulk-import/${this._submissionId}/files`,
      );
      if (!resp.ok) return;

      const serverFiles = await resp.json();

      const uploadedMap = new Map(
        serverFiles.files.map(([name, size]) => [name.toLowerCase(), size]),
      );

      this._flow.files.forEach((file) => {
        const uploadedSize = uploadedMap.get(file.name.toLowerCase());

        if (uploadedSize === file.size) {
          console.info(`Skipping already-uploaded file: ${file.name}`);
          file.cancel();
        } else {
          console.info(`Uploading remaining file: ${file.name}`);
          this._flow.upload(file);
        }
      });
    });

    flowInstance.on("fileError", (file, chunk) => {
      console.error(`Upload failed: ${file.name}, chunk: ${chunk.offset}`);
      this._imagePreview = this._imagePreview.map((f) =>
        f.fileName === file.name ? { ...f, error: true, progress: 0 } : f,
      );

      this.setFailedImages(file.name);
    });

    this._flow = flowInstance;
  }

  _notifyTooLarge(file) {
    const maxSizeMB = this._maxImageSizeMB;
    this._rejectedTooLarge.push(file.name);

    if (this._rejectedToastTimer) return;

    this._rejectedToastTimer = setTimeout(() => {
      const names = this._rejectedTooLarge;
      this._rejectedTooLarge = [];
      this._rejectedToastTimer = null;

      const firstFew = names.slice(0, 5).join(", ");
      const more = names.length > 5 ? ` (+${names.length - 5} more)` : "";

      toast.error(
        `Some files exceed the ${maxSizeMB}MB limit: ${firstFew}${more}`,
        { autoClose: 6000 },
      );
    }, 3000);
  }

  generateThumbnailsForFirst50() {
    const previews = this._imagePreview;
    if (previews.length > this._imageCountGenerateThumbnail)
      return Promise.resolve();

    return new Promise((resolve) => {
      let index = 0;
      const next = () => {
        if (index >= previews.length) return resolve();

        const item = previews[index];
        index++;

        if (item.src) {
          next();
          return;
        }

        const file = this._imageFileMap.get(item.fileName);
        if (!file) {
          next();
          return;
        }

        const reader = new FileReader();
        reader.onload = () => {
          const img = new Image();
          img.onload = () => {
            const canvas = document.createElement("canvas");
            const ctx = canvas.getContext("2d");
            const MAX = 150;
            let [w, h] = [img.width, img.height];

            if (w > h) {
              if (w > MAX) {
                h *= MAX / w;
                w = MAX;
              }
            } else {
              if (h > MAX) {
                w *= MAX / h;
                h = MAX;
              }
            }

            canvas.width = w;
            canvas.height = h;
            ctx.drawImage(img, 0, 0, w, h);
            const thumb = canvas.toDataURL("image/jpeg", 0.7);

            runInAction(() => {
              this._imagePreview[index - 1] = {
                ...item,
                src: thumb,
                showThumbnail: true,
              };
            });

            setTimeout(next, 5);
          };
          img.src = reader.result;
        };
        reader.readAsDataURL(file);
      };

      next();
    });
  }

  uploadFilteredFiles() {
    if (!this._flow) {
      console.warn("Flow instance not initialized.");
      return;
    }
    const maxSize = this._maxImageSizeMB;

    const validFiles = this._flow.files.filter(
      (file) => file.size <= maxSize * 1024 * 1024,
    );

    if (validFiles.length === 0) {
      return;
    }

    const currentSubmissionId = this._submissionId || uuidv4();
    if (!this._submissionId) {
      this._submissionId = currentSubmissionId;
    }
    this._flow.opts.query.submissionId = currentSubmissionId;

    validFiles.forEach((file) => {
      this._flow.upload(file);
    });
  }

  traverseFileTree(entry) {
    this._incrementPending();

    if (entry.isDirectory) {
      const reader = entry.createReader();
      reader.readEntries((entries) => {
        entries.forEach((ent) => this.traverseFileTree(ent));
        this._decrementPending();
      });
    } else if (entry.isFile) {
      entry.file((file) => {
        const supportedTypes = [
          "image/jpeg",
          "image/jpg",
          "image/png",
          // "image/bmp",
        ];
        const isValid = supportedTypes.includes(file.type);

        const maxSizeMB = this._maxImageSizeMB;
        const isTooLarge = file.size > maxSizeMB * 1024 * 1024;

        if (isTooLarge) {
          this._notifyTooLarge({ name: file.name, size: file.size });
          this._decrementPending();
          return;
        }

        if (isValid && !this._imageSectionFileNames.includes(file.name)) {
          this._collectedValidFiles.push(file);
          this._pendingDropFileCount++;
        } else {
          console.warn("Skipped duplicate during folder scan:", file.name);
        }

        this._decrementPending();
      });
    } else {
      this._decrementPending();
    }
  }

  _incrementPending() {
    this._pendingReadCount++;
  }

  _decrementPending() {
    this._pendingReadCount--;
    if (this._pendingReadCount === 0) {
      this._onAllFilesParsed();
    }
  }

  triggerUploadAfterFileInput() {
    if (this._imagePreview.length > 0) {
      this._onAllFilesParsed();
    }
  }

  // apply-to-all: commits the value in every row, then drops the stale server issues and
  // validates once. The issue mapping and its context are read once, before the edits:
  // each edit invalidates the grid they are built from
  applyToAllRows(col, value) {
    const mapping = this.serverIssueMapping ?? null;
    const bulk = {
      mapping,
      context: this.serverIssueContext,
      drop: new Set(),
    };
    this._rawData.forEach((_, rowIndex) =>
      this.updateCellValue(rowIndex, col, value, bulk),
    );
    this.dropSubmissionIssues(bulk.drop);
    this.revalidate();
  }

  _onAllFilesParsed() {
    runInAction(() => {
      if (this._pendingDropFileCount > this._maxImageCount) {
        alert(
          `You can only upload a maximum of ${this._maxImageCount} images.`,
        );
        this._collectedValidFiles = [];
        this._pendingDropFileCount = 0;
        this.setFilesParsed(true);
        return;
      }

      this._collectedValidFiles.forEach((file) => {
        this._imageFileMap.set(file.name, file);
        this.flow.addFile(file);
      });

      this._collectedValidFiles = [];

      this.setFilesParsed(true);
      this.flow.upload();

      if (this._imagePreview.length <= this._imageCountGenerateThumbnail) {
        this.generateThumbnailsForFirst50();
      }
    });
  }

  // a fixed or minimal field, or the group key: known to both recognizers
  isFixedColumn(col) {
    return (
      col in this._minimalFields ||
      extraStringCols.includes(col) ||
      allColumns.includes(col) ||
      col === GROUP_KEY
    );
  }

  // the page's recognition of a numbered column on an ungrouped row (as before group keys):
  // the numbered person, project, keyword and photo fields
  isLegacyNumberedColumn(col) {
    if (this.isBoxedSheet && (isPhotoSlotColumn(col) || boxSuffixOf(col))) {
      return true;
    }
    const mediaAssetMatch = col.match(/^Encounter\.mediaAsset(\d+)\.(\w+)$/);
    if (mediaAssetMatch) {
      const suffix = mediaAssetMatch[2];
      return (
        suffix === "keywords" ||
        this._labeledKeywordAllowedKeys.includes(suffix)
      );
    }
    return (
      /^Encounter\.keyword\d+$/.test(col) ||
      PERSON_FIELD_RE.test(col) ||
      /^Encounter\.project\d+\.(projectIdPrefix|researchProjectName|ownerUsername)$/.test(
        col,
      )
    );
  }

  // a column the server accepts on a grouped row: a fixed or minimal field (measurements
  // included), a numbered field of the site's indexable list (index at most MAX_INDEX) or a
  // labeled photo keyword (the whole suffix one of the site's labels). Box columns count
  // only on a boxed sheet.
  isKnownColumn(col) {
    return this.isFixedColumn(col) || this.isIndexedColumn(col);
  }

  isIndexedColumn(col) {
    const box = boxSuffixOf(col);
    if (box) return this.isBoxedSheet;
    const indexed = (this._indexableFields || []).some((template) => {
      const pattern = escapeRegex(template).replace("#", "(\\d+)");
      const m = new RegExp(`^${pattern}$`).exec(col);
      return !!m && Number(m[1]) <= MAX_INDEX;
    });
    if (indexed) return true;
    // (measurement spellings and their protocols are minimal fields)
    const labeled = labeledKeywordOf(col, this._labeledKeywordAllowedKeys);
    return !!labeled && labeled.index <= MAX_INDEX;
  }

  applyDynamicValidationRules() {
    const isEmail = (val) => {
      if (!val) return true;
      const re =
        /^[a-zA-Z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\.[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)*$/;
      return re.test(val);
    };

    const isString = (val) => {
      return typeof val === "string" || val instanceof String;
    };

    const isInLabeledKeywordAllowedValues = (col, val) => {
      const allowedValues = this._labeledKeywordAllowedPairs[col];
      return Array.isArray(allowedValues) && allowedValues.includes(val);
    };

    const boxed = this.isBoxedSheet;
    const boxRules = {
      bbox: { validate: isValidBbox, message: "BULKIMPORT_ERROR_INVALID_BBOX" },
      theta: {
        validate: isValidTheta,
        message: "BULKIMPORT_ERROR_INVALID_THETA",
      },
      viewpoint: {
        validate: (val) =>
          !javaTrim(val) ||
          this._validViewpoints.length === 0 ||
          this._validViewpoints.includes(javaTrim(val)),
        message: "BULKIMPORT_ERROR_INVALID_VIEWPOINT",
      },
    };

    this._columnsDef.forEach((col) => {
      if (this.keepsPhotoSlots && isPhotoSlotColumn(col)) {
        this._validationRules[col] =
          this._validationRules["Encounter.mediaAsset0"];
      }
      const suffix = boxed ? boxSuffixOf(col) : null;
      if (suffix) {
        if (boxRules[suffix]) {
          this._validationRules[col] = { required: false, ...boxRules[suffix] };
        } else {
          delete this._validationRules[col]; // e.g. a rule left by an earlier un-boxed sheet
        }
        return;
      }

      if (/^Encounter\.keyword\d+$/.test(col)) {
        this._validationRules[col] = {
          required: false,
          validate: isString,
          message: "invalid value. must be a string",
        };
      }

      if (/^Encounter\.mediaAsset\d+\.keywords$/.test(col)) {
        this._validationRules[col] = {
          required: false,
          validate: isString,
          message: "invalid value. must be a string",
        };
      }

      const mediaAssetLabeledMatch = col.match(
        /^Encounter\.mediaAsset\d+\.(\w+)$/,
      );
      if (mediaAssetLabeledMatch) {
        const field = mediaAssetLabeledMatch[1];
        if (field !== "keywords") {
          this._validationRules[col] = {
            required: false,
            validate: (val) => isInLabeledKeywordAllowedValues(col, val),
            message: "invalid value. must match an allowed label",
          };
        }
      }

      const personFieldMatch = PERSON_FIELD_RE.exec(col);
      if (personFieldMatch) {
        const fieldType = personFieldMatch[2];
        if (fieldType === "emailAddress") {
          this._validationRules[col] = {
            required: false,
            validate: isEmail,
            message: "invalid email address",
          };
        } else {
          this._validationRules[col] = {
            required: false,
            validate: isString,
            message: "invalid value. must be a string",
          };
        }
      }
    });
  }

  // the raw cells a grid column writes: its own cell, or the parts a combined cell shows
  componentsOf(rowIndex, col) {
    const prefix = this.dateDisplayMap[col];
    if (prefix) return DATE_PARTS.map((part) => `${prefix}.${part}`);
    if (col === GENUS) return [GENUS, EPITHET];
    const lon = this.longitudeOf[col];
    if (lon) return [col, lon];
    if (col === PHOTO0 && !this.keepsPhotoSlots) {
      return Object.keys(this._rawData[rowIndex] || {}).filter(
        isPhotoSlotColumn,
      );
    }
    return [col];
  }

  // what the grid's formatter (displayCell) needs from the sheet
  get displayContext() {
    return {
      dateDisplayMap: this.dateDisplayMap,
      longitudeOf: this.longitudeOf,
      commaPhotos: !this.keepsPhotoSlots,
    };
  }

  // what the grid shows for a column: the one formatter over the effective row
  displayFromRaw(rowIndex, col) {
    return displayCell(
      this.effectiveRow(rowIndex) || {},
      col,
      this.displayContext,
    );
  }

  // nonblank text a cell's raw parts cannot hold: date text that does not parse, or
  // coordinate text that is not a pair of numbers. On a grouped row a coordinate side may
  // be empty (another member can supply it) and each side is read as Java reads it; the
  // group checks then judge the merged pair. Only a cell blank as Java trims clears a
  // grouped coordinate; any other text needs exactly two sides
  cannotHold(rowIndex, col, text) {
    const groupedCoordinate =
      this.longitudeOf[col] && groupKeyOf(this._rawData[rowIndex]) !== null;
    if (groupedCoordinate ? isBlank(text) : !isNonEmpty(text)) return false;
    if (this.dateDisplayMap[col]) return !FLEXIBLE_DATE_RE.test(text.trim());
    if (!this.longitudeOf[col]) return false;
    if (!groupedCoordinate) return !LATLONG_PAIR_RE.test(text);
    // exactly two sides, before any side is left to the server
    const parts = coordinateParts(text);
    if (parts.length !== 2) return true;
    const sides = parts.map(javaTrim).filter((side) => side !== "");
    return (
      sides.length === 0 ||
      sides.some((side) => javaDoubleToken(side) === "invalid")
    );
  }

  holdsSpecies(rowIndex, text) {
    const row = this.effectiveRow(rowIndex) || {};
    const { genus, epithet } = speciesParts(text);
    return (
      String(row[GENUS] ?? "") === genus &&
      String(row[EPITHET] ?? "") === epithet
    );
  }

  // the text a cell shows in place of its derived value; null removes it
  setDisplayOverride(rowIndex, col, text) {
    const row = this._displayOverrides[rowIndex] || {};
    if (text === null) delete row[col];
    else row[col] = text;
    if (Object.keys(row).length > 0) this._displayOverrides[rowIndex] = row;
    else delete this._displayOverrides[rowIndex];
    this.invalidateValidation();
  }

  // The commit of a cell edit (a changed blur or Enter, apply-to-all, a select): writes the
  // raw components, which the grid shows. Returns false, and writes no raw cell, for a
  // read-only cell, an unchanged value, or text the raw parts cannot hold (cannotHold): that
  // text is shown as typed (a display override) and validateSpreadsheet reports it.
  // Apply to All passes `bulk`: the issue mapping (with its placed cell entries), the
  // placement context it read once, and the set the stale issues are collected into (it drops them after the last row).
  updateCellValue(rowIndex, col, value, bulk = null) {
    if (!this.isCellEditable(col) || !this._rawData[rowIndex]) {
      return false;
    }
    const text = String(value ?? "");
    // picking the species already shown still rewrites raw cells that do not hold it
    // cleanly (stray spaces, or both names in the genus)
    const unchanged =
      text === String(this.displayFromRaw(rowIndex, col)) &&
      !(
        col === GENUS &&
        isNonEmpty(text) &&
        !this.holdsSpecies(rowIndex, text)
      );
    if (unchanged || this.cannotHold(rowIndex, col, text)) {
      this.setDisplayOverride(rowIndex, col, unchanged ? null : text);
      return false;
    }
    this.setDisplayOverride(rowIndex, col, null);
    const raw = this._rawData[rowIndex];
    // the rejected files (filename-only issues) the edited row's photo list names, for an
    // edit that can change it: a photo slot, or the key (which decides how the row's photo
    // cells are read)
    const rejected = new Set(
      this._submissionErrors
        .filter((i) => typeof i.rowNumber !== "number" && i.filename)
        .map((i) => i.filename),
    );
    const namedFiles =
      col === GROUP_KEY ||
      this.componentsOf(rowIndex, col).some(isPhotoSlotColumn)
        ? new Set(
            this.photoListOf(rowIndex)
              .map(({ name }) => name)
              .filter((name) => rejected.has(name)),
          )
        : null;
    const before = {
      oldKey: groupKeyOf(raw),
      oldId: ID_COLUMNS.includes(col) ? raw[col] : null,
      mapping: bulk ? bulk.mapping : (this.serverIssueMapping ?? null),
      context: bulk?.context ?? null,
      namedFiles,
    };
    // the parser's blank rule (Java trim): a non-breaking space is a key
    if (
      col === GROUP_KEY &&
      groupKeyOf({ [GROUP_KEY]: value }) !== null &&
      !this.keepsPhotoSlots
    ) {
      this.rebuildPhotoSlotsFromRaw();
    }
    this.writeRawComponents(rowIndex, col, value);
    const stale = this.staleServerIssuesForCell(rowIndex, col, before);
    if (bulk) stale.forEach((issue) => bulk.drop.add(issue));
    else this.dropSubmissionIssues(stale);
    // a row entering a group reads coordinate text as a grouped row does: its pending
    // coordinate edits are committed again
    if (
      col === GROUP_KEY &&
      before.oldKey === null &&
      groupKeyOf(raw) !== null
    ) {
      Object.entries(this._displayOverrides[rowIndex] || {})
        .filter(([c]) => this.longitudeOf[c])
        .forEach(([c, pending]) =>
          this.updateCellValue(rowIndex, c, pending, bulk),
        );
    }
    this.invalidateValidation();
    return true;
  }

  // The fields a display column stands for, with their alias-row and same-target partners
  // (e.g. Encounter.behavior and Sighting.groupBehavior), as display columns of a row.
  familyColumnsOf(rowIndex, col, ctx) {
    const { aliases, sameTarget } = this._groupTables;
    const fields = new Set(this.componentsOf(rowIndex, col));
    let grew = true;
    while (grew) {
      grew = false;
      [...aliases, ...sameTarget].forEach((tableRow) => {
        if (tableRow.some((f) => fields.has(f))) {
          tableRow.forEach((f) => {
            if (!fields.has(f)) {
              fields.add(f);
              grew = true;
            }
          });
        }
      });
    }
    return (row) => {
      const shown = new Set([col]);
      fields.forEach((f) => {
        const display = displayColumnFor(f, ctx, row);
        if (display) shown.add(display);
      });
      return shown;
    };
  }

  // The server issues an edit of (rowIndex, col) makes stale. Works only from what
  // updateCellValue captured before the write (the mapping and its context, the row's key,
  // an edited ID's old value, the named files). The cell rules (a, b, c, d) read the captured mapping;
  // the group, slot, date, species and filename rules go through the issue list itself. A
  // filename-only issue (INVALID_IMAGE) is dropped only by rule (h).
  staleServerIssuesForCell(rowIndex, col, before) {
    const mapping = before?.mapping;
    const drop = new Set();
    if (!mapping || this._submissionErrors.length === 0) return drop;
    const issues = this._submissionErrors;
    // [row, col, issue] for every placed issue
    const { cellEntries } = mapping;
    const hasRow = (issue) => typeof issue.rowNumber === "number";
    const oldKey = before.oldKey == null ? null : foldGroupKey(before.oldKey);
    const inGroup = (issue) =>
      oldKey !== null &&
      issue.groupKey != null &&
      foldGroupKey(javaTrim(String(issue.groupKey))) === oldKey;
    // the group's issues, or on an ungrouped row that row's own
    const ofThisEncounter = (issue) =>
      oldKey !== null ? inGroup(issue) : issue.rowNumber === rowIndex;
    const fieldOf = (issue) => normalizeHeader(String(issue.fieldName ?? ""));

    // (a) every row-addressed issue shown on the edited cell
    cellEntries.forEach(([row, c, issue]) => {
      if (row === rowIndex && c === col && hasRow(issue)) drop.add(issue);
    });

    // (f) a key edit. The same folded key (G1 -> g1) changes no membership: nothing else
    // goes. Otherwise, in the old and the new group: conflicts, required-once issues and
    // issues on photo or per-photo fields (read-only cells), plus every issue of the
    // edited row; the rest (e.g. another row's ID_UNAVAILABLE) stays
    if (col === GROUP_KEY) {
      const newKey = groupKeyOf(this._rawData[rowIndex]);
      const folded = newKey == null ? null : foldGroupKey(newKey);
      if (folded === oldKey) return drop;
      const keys = new Set([oldKey, folded].filter((k) => k !== null));
      issues.forEach((issue) => {
        if (issue.rowNumber === rowIndex) {
          drop.add(issue);
          return;
        }
        if (
          issue.groupKey == null ||
          !keys.has(foldGroupKey(javaTrim(String(issue.groupKey))))
        ) {
          return;
        }
        if (
          ["GROUP_CONFLICT", "REQUIRED_VALUE"].includes(issue.type) ||
          isPerPhotoColumn(fieldOf(issue))
        ) {
          drop.add(issue);
        }
      });
    }

    // (i) a compound family (submitter#.*, photographer#.*, informOther#.*, project#.*,
    // name#.*): an edit of any of its columns drops the encounter's issues on every column
    // of that family, at any index and on any member (the server may report the cause on
    // another slot or member, e.g. a shared email on another submitter's name)
    const editedFamily = compoundFamilyOf(col);
    if (editedFamily) {
      issues.forEach((issue) => {
        if (
          compoundFamilyOf(fieldOf(issue)) === editedFamily &&
          ofThisEncounter(issue)
        ) {
          drop.add(issue);
        }
      });
    }

    // (b, c) the group's conflicts and required-once issues on the field's family
    if (oldKey !== null) {
      const family = this.familyColumnsOf(
        rowIndex,
        col,
        before.context ?? this.serverIssueContext,
      );
      const familyByRow = new Map();
      cellEntries.forEach(([row, c, issue]) => {
        if (!["GROUP_CONFLICT", "REQUIRED_VALUE"].includes(issue.type)) return;
        if (!inGroup(issue)) return;
        if (!familyByRow.has(row)) familyByRow.set(row, family(row));
        if (familyByRow.get(row).has(c)) drop.add(issue);
      });
    }

    // (d) an ID cell: its own ID_UNAVAILABLE went with (a); a cross-group collision is
    // fixed from either side, so conflicts on ID cells that still hold the old ID go too
    if (ID_COLUMNS.includes(col)) {
      const oldId = javaTrim(String(before.oldId ?? "")).toLowerCase();
      if (oldId !== "") {
        cellEntries.forEach(([row, c, issue]) => {
          if (issue.type !== "GROUP_CONFLICT" || !ID_COLUMNS.includes(c))
            return;
          const held = javaTrim(String(this._rawData[row]?.[c] ?? ""));
          if (held.toLowerCase() === oldId) drop.add(issue);
        });
      }
    }

    // (e) a date cell: the server may report a dependent date failure on another row's
    // year, so the encounter's invalid/required date issues of either prefix go
    if (this.dateDisplayMap[col]) {
      const dateFields = new Set([
        ...["Encounter", "Sighting"].flatMap((prefix) =>
          DATE_PARTS.map((part) => `${prefix}.${part}`),
        ),
        ...MILLIS_COLUMNS,
        ...this._groupTables.millis,
      ]);
      issues.forEach((issue) => {
        if (
          ["INVALID_VALUE", "REQUIRED_VALUE"].includes(issue.type) &&
          dateFields.has(fieldOf(issue)) &&
          ofThisEncounter(issue)
        ) {
          drop.add(issue);
        }
      });
    }

    // (g) the species cell writes genus and epithet: an invalid pair is reported on both
    if (col === GENUS) {
      issues.forEach((issue) => {
        if (
          issue.type === "INVALID_VALUE" &&
          [GENUS, EPITHET].includes(fieldOf(issue)) &&
          ofThisEncounter(issue)
        ) {
          drop.add(issue);
        }
      });
    }

    // (h) a rejected file (filename-only issue) the edited row named before the edit: gone
    // once no row's photo list names it any more, rather than moving to the unplaced list
    if (before.namedFiles) {
      const namedBefore = before.namedFiles;
      const namedAfter = this.photoFilesNamed(namedBefore);
      issues.forEach((issue) => {
        if (hasRow(issue) || !namedBefore.has(issue.filename)) return;
        if (!namedAfter.has(issue.filename)) drop.add(issue);
      });
    }

    return drop;
  }

  // removes these issue objects from the server's list (a new array; identity kept)
  dropSubmissionIssues(drop) {
    if (drop.size === 0) return;
    this._submissionErrors = this._submissionErrors.filter((i) => !drop.has(i));
  }

  // Writes a committed grid value into the raw row: the parts of a combined cell, else the
  // cell itself. A blank value is written only over a cell the row or the headers already
  // have, so an edit never adds an empty column; rawColumns never changes.
  writeRawComponents(rowIndex, col, value) {
    const raw = this._rawData[rowIndex];
    if (!raw) return;
    // every raw cell the edit replaces loses its typed text: the edit is the value
    const dropLiteral = (key) => {
      const literal = this._rawLiteral[rowIndex];
      if (!literal || !(key in literal)) return;
      delete literal[key];
      if (Object.keys(literal).length === 0) delete this._rawLiteral[rowIndex];
    };
    const put = (key, v) => {
      dropLiteral(key);
      if (isNonEmpty(v) || key in raw || this._rawColumns.includes(key)) {
        raw[key] = v;
      }
    };
    const text = String(value ?? "");
    const prefix = this.dateDisplayMap[col];
    if (prefix) {
      const parts = DATE_PARTS.map((part) => `${prefix}.${part}`);
      parts.forEach((key) => put(key, "")); // an explicit clear first
      if (isNonEmpty(text)) {
        const parsed = {};
        parseEncounterDateString(prefix, text, parsed);
        parts.forEach((key) => put(key, parsed[key] ?? ""));
      }
      return;
    }
    if (col === GENUS) {
      const { genus, epithet } = speciesParts(text);
      put(GENUS, genus);
      put(EPITHET, epithet);
      return;
    }
    const lon = this.longitudeOf[col];
    if (lon) {
      // the split cannotHold checked; a grouped row's sides are trimmed as Java trims
      const [lat, ...rest] = coordinateParts(text);
      const trim = groupKeyOf(raw) === null ? (side) => side.trim() : javaTrim;
      put(col, trim(lat));
      put(lon, trim(rest.join(",")));
      return;
    }
    if (col === PHOTO0 && !this.keepsPhotoSlots) {
      Object.keys(raw)
        .filter(isPhotoSlotColumn)
        .forEach((key) => {
          delete raw[key];
          dropLiteral(key);
        });
      this.photoNames(text, rowIndex).forEach((name, i) =>
        put(`Encounter.mediaAsset${i}`, name),
      );
      return;
    }
    put(col, value);
  }

  // A comma-joined sheet whose row gets its first group key: the photo cell becomes the
  // raw slot columns (uploaded or written by an edit), each row showing its raw cells.
  // Raw data is not touched, and the sheet never goes back.
  rebuildPhotoSlotsFromRaw() {
    const columns = new Set(this._rawColumns);
    this._rawData.forEach((row) =>
      Object.keys(row || {}).forEach((col) => {
        if (isNonEmpty(row[col])) columns.add(col);
      }),
    );
    const slots = [...columns].filter(isPhotoSlotColumn).sort(byIndex);
    const perPhoto = [...columns].filter(
      (col) =>
        !isPhotoSlotColumn(col) &&
        isPerPhotoColumn(col) &&
        !this._columnsDef.includes(col),
    );
    const at = this._columnsDef.indexOf(PHOTO0);
    const rest = this._columnsDef.filter((col) => !isPhotoSlotColumn(col));
    const insertAt =
      at === -1
        ? 0
        : this._columnsDef.slice(0, at).filter((c) => !isPhotoSlotColumn(c))
            .length;
    this._photoSlotsKept = true;
    this._columnsDef = [
      ...rest.slice(0, insertAt),
      ...slots,
      ...rest.slice(insertAt),
      ...perPhoto,
    ];
    this.applyDynamicValidationRules();
    this.revalidate();
  }

  validateSpreadsheet() {
    if (this._cachedValidation) {
      return this._cachedValidation;
    }
    this.applyDynamicValidationRules();
    const errors = {};
    const warnings = {};
    // a column's recognition: the fixed fields, once, then on a grouped row the server's
    // lookup, on an ungrouped row the page's (as before group keys) plus the bare photo
    // slots of a sheet that keeps them
    const fixedCache = {};
    const knownCache = { grouped: {}, ungrouped: {} };
    const isKnownOn = (col, grouped) => {
      const cache = grouped ? knownCache.grouped : knownCache.ungrouped;
      if (!(col in cache)) {
        if (!(col in fixedCache)) fixedCache[col] = this.isFixedColumn(col);
        cache[col] =
          fixedCache[col] ||
          (grouped
            ? this.isIndexedColumn(col)
            : this.isLegacyNumberedColumn(col) ||
              (this.keepsPhotoSlots && isPhotoSlotColumn(col)));
      }
      return cache[col];
    };
    const groups = this.groups;
    const { keyOfRow } = groups;
    const anyGrouped = keyOfRow.some((key) => key !== null);
    const dateColumns = Object.keys(this.dateDisplayMap);
    // on a grouped row these cells are checked on the group's merged values instead
    const groupChecked = new Set([
      GENUS,
      ...Object.keys(this.longitudeOf),
      ...dateColumns,
    ]);
    const grid = this.spreadsheetData;
    grid.forEach((row, rowIndex) => {
      const grouped = keyOfRow[rowIndex] != null;
      this._columnsDef.forEach((col) => {
        const text = String(row[col] ?? "");

        // text the raw parts do not hold (a display override): an error on every pass,
        // grouped or not, so Next stays disabled while it is shown
        if (this._displayOverrides[rowIndex]?.[col] !== undefined) {
          if (!errors[rowIndex]) errors[rowIndex] = {};
          errors[rowIndex][col] = this.dateDisplayMap[col]
            ? "BULKIMPORT_ERROR_INVALID_DATEFORMAT"
            : latlongRule.message;
          return;
        }
        // a blank cell on a grouped row abstains, as on the server (header checks still run)
        const abstains = grouped && javaTrim(text) === "";

        const boxSuffix = this.isBoxedSheet ? boxSuffixOf(col) : null;
        const labeled =
          !abstains && !boxSuffix
            ? labeledKeywordOf(col, this._labeledKeywordAllowedKeys)
            : null;
        if (labeled) {
          const allowed =
            this._labeledKeywordAllowedPairs?.[labeled.label] || [];
          // the server compares the value's text (value.toString()); 0 is a value
          if (text !== "" && !allowed.includes(text)) {
            if (!errors[rowIndex]) errors[rowIndex] = {};
            errors[rowIndex][col] = {
              id: "BULKIMPORT_ERROR_INVALID_LABELEDKEYWORDINVALIDVALUE",
              values: {
                col: col,
                allowedValues: allowed.join(", "),
              },
            };
          }
          return;
        }

        const isKnown = isKnownOn(col, grouped);
        const value = text;
        const rules = this._validationRules[col];

        if (!isKnown) {
          // a filled unknown cell on a grouped row is an error (the group checks report it)
          if (!grouped || javaTrim(this.effectiveRow(rowIndex)?.[col]) === "") {
            if (!warnings[rowIndex]) warnings[rowIndex] = {};
            warnings[rowIndex][col] = "BULKIMPORT_ERROR_INVALID_UNKNOWNCOLUMN";
          }
          return;
        }
        if (abstains) return;

        if (boxSuffix === "iaClass") {
          const allowed =
            this._matchableClasses?.[javaTrim(row["Encounter.genus"])];
          const iaClass = javaTrim(value);
          if (
            iaClass &&
            Array.isArray(allowed) &&
            !allowed.includes(iaClass) &&
            !this._skipDetection &&
            !this._skipIdentification
          ) {
            if (!warnings[rowIndex]) warnings[rowIndex] = {};
            warnings[rowIndex][col] = {
              id: "BULKIMPORT_WARNING_IACLASS_NOT_MATCHABLE",
              values: { allowed: allowed.join(", ") },
            };
          }
          return;
        }

        if (!rules) return;
        if (grouped && groupChecked.has(col)) return;

        // a grouped row's numbers are read as Java reads them: Java-only forms (1e3, 1d,
        // NaN, +5) and non-ASCII digits are left to the server
        // (rules are observable copies: matched by their message, not identity)
        const isInt = rules.message === intRule.message;
        const groupedNumber =
          grouped && (isInt || rules.message === doubleRule.message);
        let error = "";
        if (!grouped && rules.required && !value.trim()) {
          error = "BULKIMPORT_ERROR_INVALID_REQUIREDFIELD";
        } else if (groupedNumber) {
          // Integer.valueOf takes the cell as sent; Double.valueOf trims it
          const token = isInt
            ? javaIntToken(value, { exact: true })
            : javaDoubleToken(value);
          if (token === "invalid") error = rules.message;
        } else if (rules.validate && !rules.validate(value, rowIndex)) {
          error =
            typeof rules.message === "function"
              ? rules.message(value, rowIndex)
              : rules.message || "Invalid format";
        }

        if (error) {
          if (!errors[rowIndex]) errors[rowIndex] = {};
          errors[rowIndex][col] = error;
        }
      });
    });

    // grouped rows: the server's group checks on the raw cells; a group error replaces the
    // cell's own error, except on a display override, which the raw cells lack
    if (anyGrouped) {
      const groupErrors = checkGroups(this.effectiveRows, {
        groups,
        tables: this._groupTables,
        types: this.groupTypes,
        measurementNames: this._groupTables.measurementNames,
        knownColumn: (col) => isKnownOn(col, true),
        columnsDef: this._columnsDef,
        keepsPhotoSlots: this.keepsPhotoSlots,
        exactSlotMode: this.isBoxedSheet,
        dateDisplayColumnFor: (field) => this.dateDisplayColumnFor(field),
        photoDisplayColumnFor: (r, field) =>
          this.photoDisplayColumnFor(r, field),
        coordinatePairs: this.longitudeOf,
        labeledKeywordLabels: this._labeledKeywordAllowedKeys,
        photoColumns: this.photoColumns,
        validSpecies: this._validspecies,
        requiredColumns: this.requiredColumns,
        now: new Date(),
      });
      Object.entries(groupErrors).forEach(([rowIndex, byCol]) => {
        Object.entries(byCol).forEach(([col, error]) => {
          if (this._displayOverrides[rowIndex]?.[col] !== undefined) return;
          if (!errors[rowIndex]) errors[rowIndex] = {};
          errors[rowIndex][col] = error;
        });
      });
    }

    // synonym columns: each conflicting column is marked, in every row, on the cell that
    // shows it (a longitude on its latitude cell). A longitude does not replace the
    // latitudes' own conflict there; the review step lists every conflict
    const ctx = this.serverIssueContext;
    this.synonymConflicts.forEach(({ group, present }) => {
      const cells = new Map(); // cell -> whether it stands in for a hidden column
      present.forEach((col) => {
        const cell = displayColumnFor(col, ctx) ?? col;
        const standsIn = cell !== col && datePrefixOf(col) === null;
        cells.set(cell, standsIn && cells.get(cell) !== false);
      });
      this._rawData.forEach((_, rowIndex) => {
        if (!errors[rowIndex]) errors[rowIndex] = {};
        cells.forEach((standsIn, cell) => {
          if (standsIn && errors[rowIndex][cell]?.id === SYNONYM_ERROR) return;
          errors[rowIndex][cell] = {
            id: SYNONYM_ERROR,
            values: { list: group.join(", ") },
          };
        });
      });
    });

    // project prefix/name pairs on ungrouped rows (a grouped row's pairs are the group
    // checks', which pair indices as numbers, as the server does)
    const firstUngrouped = keyOfRow.findIndex((key) => key === null);
    const prefixRe = /^Encounter\.project(\d+)\.projectIdPrefix$/;
    const nameRe = /^Encounter\.project(\d+)\.researchProjectName$/;

    const prefixIdx = new Set();
    const nameIdx = new Set();

    this._columnsDef.forEach((col) => {
      let m = prefixRe.exec(col);
      if (m) prefixIdx.add(m[1]);

      m = nameRe.exec(col);
      if (m) nameIdx.add(m[1]);
    });

    const allIdx = new Set([...prefixIdx, ...nameIdx]);

    const ensureRowErrorMap = (rowIndex) => {
      if (!errors[rowIndex]) errors[rowIndex] = {};
      return errors[rowIndex];
    };

    allIdx.forEach((idx) => {
      const hasPrefixCol = prefixIdx.has(idx);
      const hasNameCol = nameIdx.has(idx);

      if (hasPrefixCol === hasNameCol || firstUngrouped === -1) return;

      const prefixKey = `Encounter.project${idx}.projectIdPrefix`;
      const nameKey = `Encounter.project${idx}.researchProjectName`;

      const row0 = ensureRowErrorMap(firstUngrouped);

      if (!hasPrefixCol && hasNameCol) {
        row0[nameKey] = "BULKIMPORT_ERROR_REQUIRE_PREFIX";
      }

      if (hasPrefixCol && !hasNameCol) {
        row0[prefixKey] = "BULKIMPORT_ERROR_REQUIRE_NAME";
      }
    });

    grid.forEach((row, rowIndex) => {
      if (keyOfRow[rowIndex] != null) return;
      allIdx.forEach((idx) => {
        if (!prefixIdx.has(idx) || !nameIdx.has(idx)) return;

        const prefixKey = `Encounter.project${idx}.projectIdPrefix`;
        const nameKey = `Encounter.project${idx}.researchProjectName`;

        const norm = (v) => String(v ?? "").trim();

        const prefixVal = norm(row[prefixKey]);
        const nameVal = norm(row[nameKey]);

        const hasPrefixVal = prefixVal !== "";
        const hasNameVal = nameVal !== "";

        if (hasPrefixVal !== hasNameVal) {
          const rowErr = ensureRowErrorMap(rowIndex);

          if (!hasPrefixVal && hasNameVal) {
            rowErr[nameKey] = "BULKIMPORT_ERROR_REQUIRE_PREFIX";
          }

          if (hasPrefixVal && !hasNameVal) {
            rowErr[prefixKey] = "BULKIMPORT_ERROR_REQUIRE_NAME";
          }
        }
      });
    });

    this._cachedValidation = { errors, warnings };
    return this._cachedValidation;
  }

  invalidateValidation() {
    this._cachedValidation = null;
  }

  removePreview(fileName) {
    this._imagePreview = this._imagePreview.filter(
      (f) => f.fileName !== fileName,
    );
    this._imageSectionFileNames = this._imageSectionFileNames.filter(
      (n) => n !== fileName,
    );
    const file = this._flow.files.find((f) => f.name === fileName);
    const savedFile = this._uploadedImages.find((f) => f === fileName);
    if (file || savedFile) {
      this._flow.removeFile(file);
      this.setImagePreview(fileName, "remove");
      this.setImageSectionFileNames(fileName, "remove");
      runInAction(() => {
        this._uploadedImages = this._uploadedImages.filter(
          (n) => n !== fileName,
        );
      });
    }
  }
}

export default BulkImportStore;
