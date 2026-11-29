// Bulk-import group keys (#1789): the checks the server runs on grouped rows (GroupCollapse,
// GroupPhotos, GroupCompound: C3-C8 plus the merged-row dependency checks), run on the raw cells
// so the page shows them before submit. When unsure (Java-only number forms, non-ASCII digits)
// a check stays silent: the page never rejects what the server accepts.
import {
  isBlank,
  javaTrim,
  javaIntToken,
  labeledKeywordOf,
  ORDINAL_META_RE,
  SLOT_META_RE,
} from "./bulkImportSlots";
import {
  DECIMAL_RE,
  GROUP_KEY,
  buildGroups,
  groupKeyOf,
  isPerPhotoColumn,
  sameValue,
  storedForm,
  sameCompoundSet,
  displayColumnFor,
} from "./bulkImportGroups";

const MAX_GROUP_PHOTOS = 200; // GroupCollapse maxPhotosPerGroup
const LIST_LIMIT = 3; // a conflict names at most this many values, then "and N more"
const DIFFERING_LIMIT = 5; // a compound conflict names at most this many columns
const VALUE_CLIP = 60;

const ID_FAMILY = "Encounter.id";
const INDIVIDUAL = "Encounter.individualID";
const NICKNAME = "MarkedIndividual.nickName";
const SOCIAL_UNIT = "SocialUnit.socialUnitName";
const ROLE = "Membership.role";
const YEAR = "Encounter.year";
// the largest hour and minutes value the server accepts (BulkValidator)
const TIME_PART_MAX = { hour: 23, minutes: 59 };
const MONTH = "Encounter.month";
const DAY = "Encounter.day";
const GENUS = "Encounter.genus";
const EPITHET = "Encounter.specificEpithet";
const LAT = "Encounter.decimalLatitude";
const LON = "Encounter.decimalLongitude";
const SAMPLE_ID = "TissueSample.sampleID";
const ALLELE_NAMES = "MicrosatelliteMarkersAnalysis.alleleNames";
const ALLELES = "MicrosatelliteMarkersAnalysis.alleles";
const PROTOCOL = ".samplingProtocol";

// accepted by validation but never imported (GroupCollapse.GROUP_IGNORED_FIELDS)
const GROUP_IGNORED_FIELDS = new Set([
  "Encounter.project",
  "MarkedIndividual.name",
  "Survey.type",
]);
// compare keys whose conflict uses the remarks message (GroupCollapse.REMARKS_FAMILIES;
// Survey.comments shares the Sighting.comments key through the same-target table)
const REMARKS_FAMILIES = new Set([
  "Encounter.researcherComments",
  "Encounter.identificationRemarks",
  "Encounter.sightingRemarks",
  "Sighting.comments",
]);
const CALENDAR_PARTS = new Set(["month", "day", "hour", "minutes"]);
// GroupCompound.SAMPLE_FIELDS / SAMPLE_IDS
const SAMPLE_FIELDS = new Set([
  SAMPLE_ID,
  "TissueSample.tissueType",
  "MicrosatelliteMarkersAnalysis.analysisID",
  ALLELE_NAMES,
  "SexAnalysis.processingLabTaskID",
  "SexAnalysis.sex",
  "MitochondrialDNAAnalysis.haplotype",
]);
const SAMPLE_IDS = new Set([
  SAMPLE_ID,
  "MicrosatelliteMarkersAnalysis.analysisID",
  "SexAnalysis.processingLabTaskID",
]);
// the numbered compound families (BulkValidator.FIELD_NAMES_INDEXABLE minus the per-photo ones)
const NUMBERED_COMPOUND_RE = new RegExp(
  "^(Encounter\\.project\\d+\\.(projectIdPrefix|researchProjectName|ownerUsername)" +
    "|Encounter\\.submitter\\d+\\.(affiliation|emailAddress|fullName)" +
    "|Encounter\\.(informOther|photographer)\\d+\\.emailAddress" +
    "|MicrosatelliteMarkersAnalysis\\.alleles\\d+" +
    "|MarkedIndividual\\.name\\d+\\.(label|value))$",
);
const UUID_RE =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const BARE_PHOTO_RE = /^Encounter\.mediaAsset(\d+)$/;
const ALLELE_RE = /^MicrosatelliteMarkersAnalysis\.alleles(\d+)$/;

const ALLELES_ONLY_TWO = `${ALLELES}0 and ${ALLELES}1 (only those two are imported)`;
const GENOTYPE_SHAPE =
  `${ALLELE_NAMES}, ${ALLELES}0 and ${ALLELES}1 listing the same loci, ` +
  "each with a name and two whole-number alleles";

const clip = (v) =>
  v.length <= VALUE_CLIP ? v : `${v.slice(0, VALUE_CLIP)}...`;

const firstFew = (items, limit) => {
  const shown = items.slice(0, limit).join(", ");
  return items.length > limit
    ? `${shown} and ${items.length - limit} more`
    : shown;
};

// the first member of the alias row the column belongs to, else the column
const aliasCanonical = (col, tables) => {
  const row = (tables?.aliases || []).find((r) => r.includes(col));
  return row ? row[0] : col;
};

// the key a scalar family is compared under: same-target columns share one key
const familyKey = (col, tables) => {
  const canonical = aliasCanonical(col, tables);
  const pair = (tables?.sameTarget || []).find((p) => p.includes(canonical));
  return pair ? pair[0] : canonical;
};

// BulkImportUtil.findMeasurementOffset / findMeasurementSamplingProtocolOffset
const measurementOffset = (col, names, suffix = "") =>
  (names || []).findIndex(
    (m, i) =>
      col === `Encounter.measurement${i}${suffix}` ||
      col === `Encounter.${m}${suffix}` ||
      col === `Encounter.measurement.${m}${suffix}`,
  );

const isCompound = (col, names) =>
  SAMPLE_FIELDS.has(col) ||
  measurementOffset(col, names) >= 0 ||
  measurementOffset(col, names, PROTOCOL) >= 0 ||
  NUMBERED_COMPOUND_RE.test(col);

const alleleIndex = (col) => {
  const m = ALLELE_RE.exec(col);
  return m ? Number(m[1]) : -1;
};

// columns of the set by index (BulkImportUtil.findIndexedFieldNames): a sparse array
const indexed = (keys, re) => {
  const out = [];
  for (const k of keys) {
    const m = re.exec(k);
    if (m) out[Number(m[1])] = k;
  }
  return out;
};

// the partner column of a numbered field, with the same index ("project0.x" -> "project0.y")
const partner = (field, suffix) =>
  `${field.slice(0, field.lastIndexOf(".") + 1)}${suffix}`;

// a plain decimal number, or null when Java might read the text differently
const plainNumber = (v) => {
  const t = javaTrim(String(v ?? ""));
  return DECIMAL_RE.test(t) ? Number(t) : null;
};

// a plain integer (Integer.valueOf on ASCII digits), or null when unsure
const plainInt = (v) => {
  const t = javaTrim(String(v ?? ""));
  return javaIntToken(t) === "valid" ? Number(t) : null;
};

const daysInMonth = (y, m) => new Date(Date.UTC(y, m, 0)).getUTCDate();

// Util.dateIsInFuture at Util.LATEST_CIVIL_OFFSET (UTC+14): future only at its own precision
const dateIsInFuture = (y, m, d, now) => {
  if (y == null) return false;
  const today = new Date(now.getTime() + 14 * 3600 * 1000);
  const nowY = today.getUTCFullYear();
  const nowM = today.getUTCMonth() + 1;
  const nowD = today.getUTCDate();
  if (y > nowY) return true;
  if (m == null) return false;
  if (y === nowY && m > nowM) return true;
  if (d == null) return false;
  return y === nowY && m === nowM && d > nowD;
};

/**
 * Per alias family, the one agreed non-blank raw value under the family's first name (the
 * server's merged raw row). A family whose members disagree is left out: its conflict is
 * reported on its cells. Per-photo columns and the group key are not merged.
 */
export const mergedGroupRaw = (rawRows, members, tables, types) => {
  const first = {};
  const conflicted = new Set();
  for (const r of members) {
    const row = rawRows[r] || {};
    for (const col of Object.keys(row)) {
      if (col === GROUP_KEY || isPerPhotoColumn(col) || isBlank(row[col]))
        continue;
      const fam = aliasCanonical(col, tables);
      if (!first[fam]) {
        first[fam] = { col, value: row[col] };
      } else if (
        !sameValue(first[fam].col, first[fam].value, col, row[col], types)
      ) {
        conflicted.add(fam);
      }
    }
  }
  const out = {};
  for (const [fam, { value }] of Object.entries(first)) {
    if (!conflicted.has(fam)) out[fam] = value;
  }
  return out;
};

/**
 * The server's group checks on the raw rows. Returns errors by grid row and display column:
 * { [row]: { [column]: { id, values } } }; a cell keeps the first error it is given.
 */
export const checkGroups = (rawRows, opts) => {
  const rows = rawRows || [];
  const o = opts || {};
  const tables = o.tables || {};
  const types = o.types || {};
  const names = o.measurementNames || [];
  const knownColumn = o.knownColumn || (() => true);
  const millisSet = new Set(tables.millis || []);
  const ctx = {
    columnsDef: o.columnsDef || [],
    keepsPhotoSlots: o.keepsPhotoSlots,
    dateDisplayColumnFor: o.dateDisplayColumnFor,
    photoDisplayColumnFor: o.photoDisplayColumnFor,
    coordinatePairs: o.coordinatePairs,
  };
  const errors = {};
  // an error on a field the grid does not show goes on the row's group-key cell (always
  // shown when rows are grouped), naming the field, so it never blocks Next unseen
  const add = (row, field, id, values) => {
    const shown = displayColumnFor(field, ctx, row);
    const onKey = !shown && ctx.columnsDef.includes(GROUP_KEY);
    const col = shown ?? (onKey ? GROUP_KEY : field);
    if (!errors[row]) errors[row] = {};
    if (!errors[row][col]) {
      errors[row][col] = onKey ? { id, values, field } : { id, values };
    }
  };
  // the store passes the membership it already built
  const { keyOfRow, membersByKey } = o.groups || buildGroups(rows);
  const groupIds = []; // { id, cells: [[row, col]] }

  for (const members of membersByKey.values()) {
    const keyOf = (r) => groupKeyOf(rows[r]);
    // the cells left after the header checks, by kind
    const families = new Map(); // compare key -> [{ row, col, value }]
    const compound = new Map(); // row -> { col: value }
    const supplied = new Set(); // alias families with a non-blank cell
    const photoRows = [];

    // C7 and the never-imported columns
    for (const r of members) {
      const row = rows[r] || {};
      const own = {};
      const photos = new Map(); // index -> column
      const meta = [];
      compound.set(r, own);
      for (const col of Object.keys(row).sort()) {
        if (col === GROUP_KEY || isBlank(row[col])) continue;
        const v = row[col];
        const key = keyOf(r);
        if (!knownColumn(col)) {
          add(r, col, "BULKIMPORT_ERROR_GROUP_UNKNOWN_COLUMN", { key });
        } else if (GROUP_IGNORED_FIELDS.has(col)) {
          add(r, col, "BULKIMPORT_ERROR_GROUP_NOT_IMPORTED", { key });
        } else if (
          !o.exactSlotMode &&
          labeledKeywordOf(col, o.labeledKeywordLabels)
        ) {
          add(r, col, "BULKIMPORT_ERROR_GROUP_NOT_IMPORTED", { key });
        } else if (BARE_PHOTO_RE.test(col)) {
          photos.set(Number(BARE_PHOTO_RE.exec(col)[1]), col);
        } else if (isPerPhotoColumn(col)) {
          meta.push(col);
        } else if (isCompound(col, names)) {
          own[col] = v;
        } else {
          supplied.add(aliasCanonical(col, tables));
          const fam = familyKey(col, tables);
          if (!families.has(fam)) families.set(fam, []);
          families.get(fam).push({ row: r, col, value: v });
        }
      }
      photoRows.push({ row: r, photos, meta });
    }

    // C7 orphans: metadata whose photo is blank, by ordinal for keyword/quality/keywords
    // columns on a sheet without boxes, by the same slot otherwise (GroupPhotos.resolvePhotos)
    for (const { row: r, photos, meta } of photoRows) {
      const byOrdinal = [...photos.keys()].sort((a, b) => a - b);
      for (const col of meta) {
        const om = ORDINAL_META_RE.exec(col);
        const sm = SLOT_META_RE.exec(col);
        const index = Number(om ? om[2] : sm[1]);
        const ordinal =
          !o.exactSlotMode && (om !== null || sm[2] === "keywords");
        const hasPhoto = ordinal ? index < byOrdinal.length : photos.has(index);
        if (!hasPhoto) {
          add(r, col, "BULKIMPORT_ERROR_GROUP_ORPHAN_PHOTO_FIELD", {
            key: keyOf(r),
          });
        }
      }
    }

    // C8: a photo on every row, each filename once, at most MAX_GROUP_PHOTOS packed
    const seen = new Map(); // filename -> row
    let slot = 0;
    for (const { row: r, photos } of photoRows) {
      if (photos.size === 0) {
        add(
          r,
          o.photoColumns?.[0] ?? "Encounter.mediaAsset0",
          "BULKIMPORT_ERROR_GROUP_ROW_NO_PHOTO",
          { key: keyOf(r) },
        );
      }
      for (const index of [...photos.keys()].sort((a, b) => a - b)) {
        const col = photos.get(index);
        const filename = String(rows[r][col]);
        if (seen.has(filename)) {
          add(r, col, "BULKIMPORT_ERROR_GROUP_REPEATED_PHOTO", {
            key: keyOf(r),
            row: seen.get(filename) + 1,
          });
        } else if (slot >= MAX_GROUP_PHOTOS) {
          add(r, col, "BULKIMPORT_ERROR_GROUP_TOO_MANY_PHOTOS", {
            key: keyOf(r),
            max: MAX_GROUP_PHOTOS,
          });
        } else {
          seen.set(filename, r);
          slot++;
        }
      }
    }

    // C5: epoch millis may not be combined with month, day, hour or minutes
    const millisCells = [];
    const partCells = [];
    for (const entries of families.values()) {
      for (const e of entries) {
        if (millisSet.has(e.col)) millisCells.push(e);
        const part =
          (tables.calendar || []).includes(e.col) && e.col.split(".")[1];
        if (part && CALENDAR_PARTS.has(part)) partCells.push(e);
      }
    }
    const dateMix = millisCells.length > 0 && partCells.length > 0;
    if (dateMix) {
      for (const e of [...millisCells, ...partCells]) {
        add(e.row, e.col, "BULKIMPORT_ERROR_GROUP_DATE_MIX", {
          key: keyOf(e.row),
        });
        families.delete(familyKey(e.col, tables));
      }
    }

    // C3: each scalar family agrees on its stored form; encounter IDs are full UUIDs
    const conflicted = new Set(); // compare keys that failed
    for (const [fam, entries] of families) {
      const isId = fam === ID_FAMILY;
      const valid = [];
      const distinct = [];
      for (const e of entries) {
        if (isId && !UUID_RE.test(javaTrim(String(e.value)))) {
          add(e.row, e.col, "BULKIMPORT_ERROR_GROUP_ID_FORMAT", {
            key: keyOf(e.row),
          });
          conflicted.add(fam);
          continue;
        }
        valid.push(e);
        if (
          !distinct.some((d) =>
            sameValue(d.col, d.value, e.col, e.value, types),
          )
        ) {
          distinct.push(e);
        }
      }
      if (distinct.length > 1) {
        conflicted.add(fam);
        const quoted = distinct.map((d) => `"${clip(String(d.value))}"`);
        for (const e of valid) {
          if (REMARKS_FAMILIES.has(fam)) {
            add(e.row, e.col, "BULKIMPORT_ERROR_GROUP_REMARKS_CONFLICT", {
              key: keyOf(e.row),
            });
          } else {
            add(e.row, e.col, "BULKIMPORT_ERROR_GROUP_CONFLICT", {
              key: keyOf(e.row),
              values: firstFew(quoted, LIST_LIMIT),
            });
          }
        }
      }
      if (isId && !conflicted.has(fam) && valid.length > 0) {
        groupIds.push({
          id: storedForm(ID_FAMILY, valid[0].value, types),
          cells: valid.map((e) => [e.row, e.col]),
        });
      }
    }
    const agreed = (fam) => families.has(fam) && !conflicted.has(fam);
    const noIndividual = !supplied.has(INDIVIDUAL);

    // values the importer drops without an individual, or without a social unit
    const requireOnSuppliers = (fam, field) => {
      for (const e of families.get(fam)) {
        add(e.row, e.col, "BULKIMPORT_ERROR_GROUP_INCOMPLETE", {
          key: keyOf(e.row),
          field,
        });
      }
    };
    let socialUnitDropped = false;
    if (noIndividual) {
      if (agreed(NICKNAME)) requireOnSuppliers(NICKNAME, INDIVIDUAL);
      if (agreed(SOCIAL_UNIT)) {
        requireOnSuppliers(SOCIAL_UNIT, INDIVIDUAL);
        socialUnitDropped = true;
      }
    }
    if (!socialUnitDropped && !supplied.has(SOCIAL_UNIT) && agreed(ROLE)) {
      requireOnSuppliers(ROLE, SOCIAL_UNIT);
    }

    checkCompound(members, compound, {
      add,
      keyOf,
      types,
      names,
      noIndividual,
    });

    checkDependencies(rows, members, {
      add,
      tables,
      types,
      o,
      families,
      supplied,
      dateMix,
      millisSet,
    });
  }

  // C6: a grouped encounter ID is used by one group only, and by no ungrouped row
  const ungroupedUse = new Map();
  keyOfRow.forEach((key, r) => {
    if (key !== null) return;
    const row = rows[r] || {};
    for (const col of Object.keys(row).sort()) {
      if (aliasCanonical(col, tables) !== ID_FAMILY || isBlank(row[col]))
        continue;
      const id = String(row[col]).toLowerCase();
      if (!ungroupedUse.has(id)) ungroupedUse.set(id, []);
      ungroupedUse.get(id).push([r, col]);
    }
  });
  const groupsUsing = new Map();
  for (const g of groupIds)
    groupsUsing.set(g.id, (groupsUsing.get(g.id) || 0) + 1);
  const shared = new Set();
  for (const g of groupIds) {
    if (groupsUsing.get(g.id) > 1 || ungroupedUse.has(g.id)) {
      shared.add(g.id);
      for (const [r, col] of g.cells)
        add(r, col, "BULKIMPORT_ERROR_GROUP_ID_SHARED", {});
    }
  }
  for (const id of shared) {
    for (const [r, col] of ungroupedUse.get(id) || []) {
      add(r, col, "BULKIMPORT_ERROR_GROUP_ID_SHARED", {});
    }
  }
  return errors;
};

// C4 (GroupCompound.merge): every row that gives compound data gives one identical set
function checkCompound(
  members,
  compound,
  { add, keyOf, types, names, noIndividual },
) {
  // within one row only: two columns for one measurement (or protocol) offset
  const failed = new Set();
  for (const r of members) {
    const seen = { m: new Map(), p: new Map() };
    for (const col of Object.keys(compound.get(r)).sort()) {
      let offset = measurementOffset(col, names);
      let kind = "m";
      if (offset < 0) {
        offset = measurementOffset(col, names, PROTOCOL);
        kind = "p";
      }
      if (offset < 0) continue;
      const earlier = seen[kind].get(offset);
      if (earlier) {
        add(r, col, "BULKIMPORT_ERROR_GROUP_MEASUREMENT_DUPLICATE", {
          key: keyOf(r),
          field: earlier,
        });
        failed.add(r);
      } else {
        seen[kind].set(offset, col);
      }
    }
  }
  const suppliers = members.filter(
    (r) => Object.keys(compound.get(r)).length > 0,
  );
  if (suppliers.length === 0) return;
  // a row whose compound data already failed is left out of the comparison
  const compared = suppliers.filter((r) => !failed.has(r));
  const distinct = [];
  for (const r of compared) {
    const set = compound.get(r);
    if (!distinct.some((d) => sameCompoundSet(d, set, types)))
      distinct.push(set);
  }
  if (distinct.length > 1) {
    const sets = compared.map((r) => compound.get(r));
    const differing = new Set();
    const firstValue = {};
    const count = {};
    for (const s of sets) {
      for (const [col, v] of Object.entries(s)) {
        count[col] = (count[col] || 0) + 1;
        if (!(col in firstValue)) firstValue[col] = v;
        else if (!sameValue(col, firstValue[col], col, v, types))
          differing.add(col);
      }
    }
    for (const [col, n] of Object.entries(count))
      if (n < sets.length) differing.add(col);
    const shown = [...differing].sort().map(clip);
    const values = firstFew(shown, DIFFERING_LIMIT);
    for (const r of compared) {
      for (const col of Object.keys(compound.get(r)).sort()) {
        add(r, col, "BULKIMPORT_ERROR_GROUP_CONFLICT", {
          key: keyOf(r),
          values,
        });
      }
    }
    return;
  }
  if (failed.size > 0) return;

  // completeness of the one agreed set; a failure goes on a column the set gives, on every
  // supplying row (the server names the missing column; the grid can only show a given one)
  const set = compound.get(suppliers[0]);
  const keys = Object.keys(set).sort();
  const failures = new Map(); // column -> [id, values]; the first failure per column wins
  const fail = (col, id, values) => {
    if (!failures.has(col)) failures.set(col, [id, values]);
  };
  const incomplete = (col, field) =>
    fail(col, "BULKIMPORT_ERROR_GROUP_INCOMPLETE", { field });
  const at = (list, i) => list[i] ?? null;

  // MarkedIndividual.name#: label and value in pairs, one value per label, an individual
  const labels = indexed(keys, /^MarkedIndividual\.name(\d+)\.label$/);
  const nameValues = indexed(keys, /^MarkedIndividual\.name(\d+)\.value$/);
  const valueByLabel = new Map();
  for (let i = 0; i < Math.max(labels.length, nameValues.length); i++) {
    const l = at(labels, i);
    const v = at(nameValues, i);
    if (l === null && v === null) continue;
    if (noIndividual) {
      if (l !== null) incomplete(l, INDIVIDUAL);
      if (v !== null) incomplete(v, INDIVIDUAL);
    }
    if (v === null) {
      incomplete(l, partner(l, "value"));
    } else if (l === null) {
      incomplete(v, partner(v, "label"));
    } else {
      const label = String(set[l]);
      const value = String(set[v]);
      if (!valueByLabel.has(label)) {
        valueByLabel.set(label, value);
      } else if (valueByLabel.get(label) !== value) {
        fail(v, "BULKIMPORT_ERROR_GROUP_CONFLICT", {
          values: `"${clip(valueByLabel.get(label))}", "${clip(value)}"`,
        });
      }
    }
  }

  // Encounter.submitter#: details need the email address the importer keys them by
  const emails = indexed(keys, /^Encounter\.submitter(\d+)\.emailAddress$/);
  const fullNames = indexed(keys, /^Encounter\.submitter(\d+)\.fullName$/);
  const affiliations = indexed(
    keys,
    /^Encounter\.submitter(\d+)\.affiliation$/,
  );
  const nSub = Math.max(emails.length, fullNames.length, affiliations.length);
  for (let i = 0; i < nSub; i++) {
    if (at(emails, i) !== null) continue;
    const present = at(fullNames, i) ?? at(affiliations, i);
    if (present !== null) incomplete(present, partner(present, "emailAddress"));
  }

  // Encounter.project#: prefix and name in pairs; an owner needs both
  const prefixes = indexed(keys, /^Encounter\.project(\d+)\.projectIdPrefix$/);
  const projectNames = indexed(
    keys,
    /^Encounter\.project(\d+)\.researchProjectName$/,
  );
  const owners = indexed(keys, /^Encounter\.project(\d+)\.ownerUsername$/);
  const nProj = Math.max(prefixes.length, projectNames.length, owners.length);
  for (let i = 0; i < nProj; i++) {
    const p = at(prefixes, i);
    const nm = at(projectNames, i);
    const ow = at(owners, i);
    if (p === null && nm === null) {
      if (ow !== null) {
        incomplete(
          ow,
          `${partner(ow, "projectIdPrefix")} and ${partner(ow, "researchProjectName")}`,
        );
      }
    } else if (nm === null) {
      incomplete(p, partner(p, "researchProjectName"));
    } else if (p === null) {
      incomplete(nm, partner(nm, "projectIdPrefix"));
    }
  }

  // a sampling protocol is imported only with its measurement
  const measured = new Set(
    keys.map((k) => measurementOffset(k, names)).filter((i) => i >= 0),
  );
  for (const k of keys) {
    const offset = measurementOffset(k, names, PROTOCOL);
    if (offset >= 0 && !measured.has(offset)) {
      incomplete(k, k.slice(0, k.length - PROTOCOL.length));
    }
  }

  // genetics need a sample ID; only alleles0 and alleles1 are imported
  let hasId = false;
  let genetic = null;
  for (const k of keys) {
    if (SAMPLE_IDS.has(k)) hasId = true;
    else if (genetic === null && (SAMPLE_FIELDS.has(k) || alleleIndex(k) >= 0))
      genetic = k;
    if (alleleIndex(k) >= 2) incomplete(k, ALLELES_ONLY_TWO);
  }
  if (genetic !== null && !hasId) incomplete(genetic, SAMPLE_ID);

  // the genotype: alleleNames, alleles0 and alleles1 together, one length, integer alleles
  const alleles = [null, null];
  for (const k of keys) {
    const i = alleleIndex(k);
    if (i === 0 || i === 1) alleles[i] = k;
  }
  const trio = [keys.includes(ALLELE_NAMES) ? ALLELE_NAMES : null, ...alleles];
  const literal = [ALLELE_NAMES, `${ALLELES}0`, `${ALLELES}1`];
  const present = trio.find((f) => f !== null) ?? null;
  if (present !== null) {
    const missing = literal.filter((_, i) => trio[i] === null);
    if (missing.length > 0) {
      incomplete(present, missing.join(" and "));
    } else {
      // split on every comma, keeping trailing empty tokens (Java split(",", -1))
      const tokens = trio.map((f) => String(set[f]).split(","));
      let problem =
        tokens[0].length !== tokens[1].length ||
        tokens[1].length !== tokens[2].length;
      for (let locus = 0; !problem && locus < tokens[0].length; locus++) {
        problem =
          javaTrim(tokens[0][locus]) === "" ||
          javaIntToken(tokens[1][locus]) === "invalid" ||
          javaIntToken(tokens[2][locus]) === "invalid";
      }
      if (problem) for (const f of trio) incomplete(f, GENOTYPE_SHAPE);
    }
  }

  for (const r of suppliers) {
    for (const [col, [id, values]] of failures)
      add(r, col, id, { key: keyOf(r), ...values });
  }
}

// the merged-row checks the server runs once per group (BulkImportUtil.validateDependent)
function checkDependencies(rows, members, ctx) {
  const { add, tables, types, o, families, supplied, dateMix, millisSet } = ctx;
  const merged = mergedGroupRaw(rows, members, tables, types);
  // the members' non-blank cells whose alias family is one of fams (the scalar cells the
  // group loop collected; these families share no same-target key)
  const cellsOf = (fams) =>
    fams.flatMap((f) =>
      (families.get(familyKey(f, tables)) || [])
        .filter((e) => aliasCanonical(e.col, tables) === f)
        .map((e) => [e.row, e.col]),
    );
  // a family whose cells disagree already carries its conflict
  const settled = (fams) => fams.every((f) => !supplied.has(f) || f in merged);

  // species: the merged genus and epithet name a known species
  const species = o.validSpecies || [];
  if (
    species.length > 0 &&
    settled([GENUS, EPITHET]) &&
    (GENUS in merged || EPITHET in merged)
  ) {
    // Shepherd.isValidTaxonomyName: underscores read as spaces on both sides
    const spaced = (text) => text.replace(/_/g, " ");
    const name = spaced(
      `${javaTrim(String(merged[GENUS] ?? ""))} ${javaTrim(String(merged[EPITHET] ?? ""))}`,
    );
    if (!species.some((s) => spaced(String(s)) === name)) {
      const blamed = new Set(cellsOf([GENUS, EPITHET]).map(([r]) => r));
      for (const r of blamed)
        add(r, GENUS, "BULKIMPORT_ERROR_INVALID_INVALIDSPECIES", {});
    }
  }

  // coordinates: both or neither, each in range
  if (settled([LAT, LON])) {
    const hasLat = LAT in merged;
    const hasLon = LON in merged;
    const lat = hasLat ? plainNumber(merged[LAT]) : null;
    const lon = hasLon ? plainNumber(merged[LON]) : null;
    const bad =
      hasLat !== hasLon ||
      (lat !== null && !(lat >= -90 && lat <= 90)) ||
      (lon !== null && !(lon >= -180 && lon <= 180));
    if (bad) {
      for (const [r, col] of cellsOf([LAT, LON])) {
        add(r, col, "BULKIMPORT_ERROR_INVALID_INVALIDLATLONG", {});
      }
    }
  }

  // each supplied calendar part is read with Integer.valueOf, which does not trim: a part
  // that is not an exact integer, or an hour outside 0-23 or minutes outside 0-59 (the
  // server's ranges), is an error on the date cell, before the merged date
  const calendar = new Set(tables.calendar || []);
  for (const r of members) {
    for (const [col, v] of Object.entries(rows[r] || {})) {
      if (!calendar.has(col) || isBlank(v)) continue;
      const token = javaIntToken(String(v), { exact: true });
      const max = TIME_PART_MAX[col.slice(col.lastIndexOf(".") + 1)];
      const n = Number(v);
      if (
        token === "invalid" ||
        (token === "valid" && max !== undefined && (n < 0 || n > max))
      ) {
        add(r, col, "BULKIMPORT_ERROR_INVALID_DATEFORMAT", {});
      }
    }
  }

  // date: the merged year, month and day form a real date that is not in the future
  const parts = [YEAR, MONTH, DAY];
  if (!dateMix && settled(parts) && parts.some((p) => p in merged)) {
    const read = (p) => (p in merged ? plainInt(merged[p]) : undefined);
    const [y, m, d] = parts.map(read);
    const unsure = [y, m, d].some((v) => v === null);
    if (!unsure) {
      const bad =
        (d !== undefined && m === undefined) ||
        (y !== undefined && y < 1000) ||
        (m !== undefined && (m < 1 || m > 12)) ||
        (d !== undefined && (d < 1 || d > 31)) ||
        (y !== undefined &&
          m !== undefined &&
          d !== undefined &&
          d > daysInMonth(y, m)) ||
        dateIsInFuture(y, m, d, o.now || new Date());
      if (bad) {
        for (const [r, col] of cellsOf(parts)) {
          add(r, col, "BULKIMPORT_ERROR_INVALID_DATEFORMAT", {});
        }
      }
    }
  }

  // required once per group: some member gives the column (a year also by epoch millis)
  const millisGiven = [...millisSet].some((col) =>
    supplied.has(aliasCanonical(col, tables)),
  );
  for (const req of o.requiredColumns || []) {
    const fam = aliasCanonical(req, tables);
    const given = supplied.has(fam) || (fam === YEAR && millisGiven);
    if (!given) {
      for (const r of members)
        add(r, req, "BULKIMPORT_ERROR_INVALID_REQUIREDFIELD", {});
    }
  }
}
