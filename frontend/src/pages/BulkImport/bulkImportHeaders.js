// The page renames Occurrence -> Sighting in spreadsheet headers. No trimming.
export const normalizeHeader = (key) =>
  key.replace(/Occurrence/g, "Sighting").replace(/occurrence/g, "sighting");

// First pair (first-seen, later) of non-blank header cells that name the same
// field once renamed, or null.
export const findHeaderCollision = (headers) => {
  const seen = new Map();
  for (const h of headers || []) {
    if (h == null || String(h) === "") continue;
    const original = String(h);
    const name = normalizeHeader(original);
    if (seen.has(name)) return [seen.get(name), original];
    seen.set(name, original);
  }
  return null;
};

// a cell that is not empty or whitespace only
export const isNonEmpty = (v) => v != null && String(v).trim() !== "";

// A row with at least one non-blank cell.
export const hasAnyValue = (row) => Object.values(row).some(isNonEmpty);

export const DATE_PARTS = ["year", "month", "day", "hour", "minutes"];
// the calendar year columns; each is also the display column of its prefix's date
export const YEAR_COLUMNS = ["Encounter.year", "Sighting.year"];
const DATE_PART_RE = new RegExp(
  `^(Encounter|Sighting)\\.(${DATE_PARTS.join("|")})$`,
);

// The prefix of an Encounter.* / Sighting.* calendar date part (seconds excluded), else null.
export const datePrefixOf = (field) => {
  const m = DATE_PART_RE.exec(String(field ?? ""));
  return m ? m[1] : null;
};

// Which table column shows each prefix's date, derived from the source headers only:
// one prefix -> shown in Encounter.year; both -> Encounter.year and Sighting.year.
export const dateDisplayMapFor = (rawColumns) => {
  const prefixes = new Set((rawColumns || []).map(datePrefixOf));
  const hasEnc = prefixes.has("Encounter");
  const hasSig = prefixes.has("Sighting");
  if (hasEnc && hasSig) {
    return { "Encounter.year": "Encounter", "Sighting.year": "Sighting" };
  }
  if (hasEnc) return { "Encounter.year": "Encounter" };
  if (hasSig) return { "Encounter.year": "Sighting" };
  return {};
};

// The grid's combined cells, built the same way by the parser and the store
// (store.displayFromRaw), so an unchanged cell compares equal to what the grid shows.

// a prefix's date parts as one YYYY[-MM[-DD]][THH[:mm]] cell
export const formatDate = (year, month, day, hour, minute) => {
  const pad2 = (s) => (s != null && s !== "" ? String(s).padStart(2, "0") : "");

  const y = String(year);
  const m = pad2(month);
  const d = pad2(day);
  const hh = pad2(hour);
  const mm = pad2(minute);

  let result = y;

  if ((month != null && month !== "") || (day != null && day !== "")) {
    result += "-" + m;
    if (day != null && day !== "") {
      result += "-" + d;
    }
  }

  if ((hour != null && hour !== "") || (minute != null && minute !== "")) {
    result += "T" + hh;
    if (minute != null && minute !== "") {
      result += ":" + mm;
    }
  }

  return result;
};

// a coordinate pair as one "lat, lon" cell ("" when both are blank)
export const getLatLong = (lat, lon) => {
  const hasLat = lat !== undefined && lat !== null && lat !== "";
  const hasLon = lon !== undefined && lon !== null && lon !== "";

  if (hasLat && hasLon) {
    return `${lat}, ${lon}`;
  } else if (hasLat) {
    return `${lat}, `;
  } else if (hasLon) {
    return `, ${lon}`;
  } else {
    return "";
  }
};

// genus and epithet as one species cell ("" when both are blank)
export const speciesDisplay = (genus, epithet) =>
  [String(genus ?? "").trim(), String(epithet ?? "").trim()]
    .filter(Boolean)
    .join(" ");

// the inverse: the first word is the genus, the rest the epithet
export const speciesParts = (text) => {
  const val = String(text ?? "").trim();
  const i = val.indexOf(" ");
  return i === -1
    ? { genus: val, epithet: "" }
    : { genus: val.substring(0, i), epithet: val.substring(i + 1).trim() };
};

// the row's photo slots (in the given order) as one comma-joined cell
export const photoListDisplay = (row, cols) =>
  cols
    .filter((col) => row[col] != null && row[col] !== "")
    .map((col) => String(row[col]).trim())
    .filter((v) => v !== "")
    .join(", ");
