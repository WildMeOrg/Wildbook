// Bulk-import group keys (#1789): which rows share an encounter, how the page compares their
// values (mirrors the server's GroupCollapse), and where server issues show in the grid.
import {
  javaTrim,
  isPhotoSlotColumn,
  isSlotColumn,
  javaIntToken,
  ORDINAL_META_RE,
} from "./bulkImportSlots";
import {
  DATE_PARTS,
  datePrefixOf,
  formatDate,
  getLatLong,
  normalizeHeader,
  photoListDisplay,
  speciesDisplay,
} from "./bulkImportHeaders";

export { javaIntToken };

export const GROUP_KEY = "Encounter.groupKey";
export const ID_COLUMNS = ["Encounter.id", "Encounter.catalogNumber"];
export const TEXT_KEY_COLUMNS = [GROUP_KEY, ...ID_COLUMNS];

// maps only A-Z to a-z (identical to the server's GroupCollapse.foldKey)
export const foldGroupKey = (text) =>
  String(text ?? "").replace(/[A-Z]/g, (ch) => ch.toLowerCase());

export const groupKeyOf = (row) => {
  const key = javaTrim(String(row?.[GROUP_KEY] ?? ""));
  return key === "" ? null : key;
};

// A row's cells as validated, shown and sent: a grouped row takes the CSV text as typed
// (literal) for each cell whose text differs from the parsed value; an ungrouped row is the
// parsed row itself. Follows membership: clearing a key gives back the parsed values.
export const effectiveRow = (raw, literal) =>
  raw && literal && groupKeyOf(raw) !== null ? { ...raw, ...literal } : raw;

// The one grid formatter: what a column shows for an (effective) row. A date, species,
// coordinate pair or comma-joined photo list is combined from its parts; any other column
// shows its cell as parsed (a number stays a number).
// ctx: { dateDisplayMap, longitudeOf, commaPhotos }
export const displayCell = (raw, col, ctx) => {
  const own = raw[col] ?? "";
  const prefix = ctx.dateDisplayMap[col];
  if (prefix) {
    return formatDate(
      ...DATE_PARTS.map((part) => raw[`${prefix}.${part}`] ?? ""),
    );
  }
  if (col === "Encounter.genus") {
    return speciesDisplay(raw[col], raw["Encounter.specificEpithet"]) || own;
  }
  const lon = ctx.longitudeOf[col];
  if (lon) return getLatLong(raw[col], raw[lon]) || own;
  if (col === "Encounter.mediaAsset0" && ctx.commaPhotos) {
    const slots = Object.keys(raw).filter(isPhotoSlotColumn);
    return photoListDisplay(raw, slots) || own;
  }
  return own;
};

// a grid row: the effective row with each shown column formatted
export const displayRow = (raw, columns, ctx) => {
  const row = { ...raw };
  columns.forEach((col) => {
    row[col] = displayCell(raw, col, ctx);
  });
  return row;
};

export const buildGroups = (rows) => {
  const keyOfRow = [];
  const membersByKey = new Map();
  (rows || []).forEach((row, i) => {
    const key = groupKeyOf(row);
    if (key === null) {
      keyOfRow.push(null);
      return;
    }
    const folded = foldGroupKey(key);
    keyOfRow.push(folded);
    if (!membersByKey.has(folded)) membersByKey.set(folded, []);
    membersByKey.get(folded).push(i);
  });
  return { keyOfRow, membersByKey };
};

export const isPerPhotoColumn = (col) =>
  isSlotColumn(col) || ORDINAL_META_RE.test(col);

// the exact coordinate spellings the backend accepts (BulkValidator)
const COORDINATE_FIELDS = new Set([
  "Encounter.decimalLatitude",
  "Encounter.decimalLongitude",
  "Encounter.latitude",
  "Encounter.longitude",
  "Sighting.decimalLatitude",
  "Sighting.decimalLongitude",
]);
// plain decimal numbers only; hex, Infinity and Java-only forms are left as text
export const DECIMAL_RE = /^[+-]?(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?$/;

const isCoordinate = (field) => COORDINATE_FIELDS.has(field);

// The text the server keeps for a cell, so equal stored forms mean equal values.
// A field is numeric (compared as its number) only when types[field] is "int", "long" or
// "double", or it is a coordinate field. Date parts, millis and measurement columns are numeric
// only through `types` (built from the site settings), never from hard-coded name patterns.
export const storedForm = (field, v, types) => {
  const text = String(v ?? "");
  if (isPhotoSlotColumn(field)) return text;
  if (ID_COLUMNS.includes(field)) return javaTrim(text).toLowerCase();
  const kind = types?.[field];
  if (
    kind === "int" ||
    kind === "long" ||
    kind === "double" ||
    isCoordinate(field)
  ) {
    const trimmed = javaTrim(text);
    // a whole long is compared exactly (Number loses digits past 2^53)
    if (kind === "long" && /^[+-]?\d+$/.test(trimmed)) {
      return String(BigInt(trimmed));
    }
    const n = Number(trimmed);
    return DECIMAL_RE.test(trimmed) && Number.isFinite(n) ? String(n) : trimmed;
  }
  return text;
};

// compared (and, on a grouped CSV row, parsed) as a number
export const isNumericField = (field, types) =>
  ["int", "long", "double"].includes(types?.[field]) ||
  COORDINATE_FIELDS.has(field);

// a non-blank value that is not a plain decimal number may still parse in Java (1d, NaN, hex
// floats): the server decides, so such a comparison abstains and counts as equal
const unsureNumber = (field, v, types) => {
  if (!isNumericField(field, types)) return false;
  const t = javaTrim(String(v ?? ""));
  return t !== "" && !DECIMAL_RE.test(t);
};

export const sameValue = (fieldA, a, fieldB, b, types) =>
  unsureNumber(fieldA, a, types) ||
  unsureNumber(fieldB, b, types) ||
  storedForm(fieldA, a, types) === storedForm(fieldB, b, types);

const nonBlankColumns = (row) =>
  Object.keys(row || {}).filter((col) => javaTrim(row[col]) !== "");

export const sameCompoundSet = (rowA, rowB, types) => {
  const a = nonBlankColumns(rowA);
  const b = nonBlankColumns(rowB);
  if (a.length !== b.length) return false;
  const inB = new Set(b);
  return a.every(
    (col) => inB.has(col) && sameValue(col, rowA[col], col, rowB[col], types),
  );
};

export const DISPLAY_COLUMN_OF = {
  "Encounter.specificEpithet": "Encounter.genus",
  "Encounter.decimalLongitude": "Encounter.decimalLatitude",
  "Encounter.longitude": "Encounter.latitude",
  "Sighting.decimalLongitude": "Sighting.decimalLatitude",
};

// each latitude display column and its own prefix's longitude column
export const LONGITUDE_OF = Object.fromEntries(
  Object.entries(DISPLAY_COLUMN_OF)
    .filter(([lon]) => isCoordinate(lon))
    .map(([lon, lat]) => [lat, lon]),
);

const COORDINATE_DISPLAY_COLUMNS = [
  "Encounter.decimalLatitude",
  "Encounter.latitude",
  "Sighting.decimalLatitude",
];

// The longitude column each latitude display column shows and writes, resolved once from the
// sheet's headers: its own prefix's when the sheet has that column, else a longitude column
// the sheet has that no latitude of its own prefix claims (e.g. Sighting.decimalLatitude
// with Encounter.decimalLongitude). A latitude the sheet lacks keeps its own longitude,
// unless another latitude took it (null: it shows no pair).
export const coordinatePairsFor = (columns) => {
  const has = new Set(columns || []);
  const own = (lat) => LONGITUDE_OF[lat];
  const unclaimed = COORDINATE_DISPLAY_COLUMNS.map(own).filter(
    (lon) => has.has(lon) && !has.has(DISPLAY_COLUMN_OF[lon]),
  );
  const pairs = {};
  COORDINATE_DISPLAY_COLUMNS.forEach((lat) => {
    pairs[lat] =
      has.has(lat) && !has.has(own(lat)) && unclaimed.length > 0
        ? unclaimed.shift()
        : own(lat);
  });
  const taken = COORDINATE_DISPLAY_COLUMNS.filter((lat) => has.has(lat)).map(
    (lat) => pairs[lat],
  );
  COORDINATE_DISPLAY_COLUMNS.forEach((lat) => {
    if (!has.has(lat) && taken.includes(pairs[lat])) pairs[lat] = null;
  });
  return pairs;
};

// the grid column that shows a field, or null when the grid shows nothing for it
export const displayColumnFor = (fieldName, ctx, rowNumber) => {
  if (fieldName == null) return null;
  const columnsDef = ctx?.columnsDef || [];
  const field = normalizeHeader(String(fieldName));
  // a photo field is placed by the row's photo list, which may show it in another slot
  if (isPerPhotoColumn(field) && ctx.photoDisplayColumnFor) {
    return ctx.photoDisplayColumnFor(rowNumber, field) ?? null;
  }
  if (datePrefixOf(field) !== null) {
    const col = ctx.dateDisplayColumnFor?.(field) ?? null;
    if (col) return col;
  }
  if (columnsDef.includes(field)) return field;
  // a longitude shows beside the latitude the sheet pairs it with
  const pairedLat = Object.entries(ctx.coordinatePairs || {}).find(
    ([lat, lon]) => lon === field && columnsDef.includes(lat),
  );
  if (pairedLat) return pairedLat[0];
  const candidates = [DISPLAY_COLUMN_OF[field]];
  if (isCoordinate(field)) candidates.push(...COORDINATE_DISPLAY_COLUMNS);
  const shown = candidates.find((c) => c && columnsDef.includes(c));
  if (shown) return shown;
  if (isPerPhotoColumn(field)) {
    return ctx.keepsPhotoSlots ? field : "Encounter.mediaAsset0";
  }
  return null;
};

const GENERIC_ID = "BULKIMPORT_SERVER_ERROR";

// Places server issues on grid cells. `issues` are the objects themselves (never indexes), so
// callers can filter their own array by reference. `cellEntries` lists each placement once,
// as [row, col, issue].
export const mapServerIssues = (issues, ctx) => {
  const cells = {};
  const cellEntries = [];
  const unplaced = [];
  const place = (row, col, issue) => {
    if (!cells[row]) cells[row] = {};
    if (!cells[row][col]) {
      cells[row][col] = { id: GENERIC_ID, values: {}, issues: [] };
    }
    const cell = cells[row][col];
    if (cell.issues.includes(issue)) return;
    cell.issues.push(issue);
    cellEntries.push([row, col, issue]);
  };
  for (const issue of issues || []) {
    let placed = false;
    const hasRow = typeof issue.rowNumber === "number";
    const fields = Array.isArray(issue.fieldNames)
      ? issue.fieldNames
      : issue.fieldName
        ? [issue.fieldName]
        : [];
    if (hasRow) {
      for (const f of fields) {
        const col = displayColumnFor(f, ctx, issue.rowNumber);
        if (col) {
          place(issue.rowNumber, col, issue);
          placed = true;
        }
      }
    }
    if (!placed && issue.filename) {
      const rowIdx = hasRow
        ? [issue.rowNumber]
        : (ctx.rows || []).map((_, i) => i);
      for (const r of rowIdx) {
        for (const col of ctx.photoColumns || []) {
          const names = ctx.photoNames(ctx.rows?.[r]?.[col], r) || [];
          if (names.includes(issue.filename)) {
            place(r, col, issue);
            placed = true;
          }
        }
      }
    }
    if (!placed) unplaced.push(issue);
  }
  for (const byCol of Object.values(cells)) {
    for (const cell of Object.values(byCol)) {
      const details = cell.issues.map((i) => i.details ?? "").join("; ");
      const withKey = cell.issues.find((i) => i.groupKey != null);
      cell.values = { details, groupKey: withKey?.groupKey ?? "none" };
    }
  }
  return { cells, cellEntries, unplaced };
};
