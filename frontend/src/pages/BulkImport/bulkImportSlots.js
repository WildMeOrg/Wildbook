// Bulk-import boxes (spec 4.1 / 4.6): which columns are photo slots and box columns, and the
// client-side checks for box values. Client checks never reject a value the server accepts.

export const BOX_SUFFIXES = [
  "bbox",
  "iaClass",
  "viewpoint",
  "theta",
  "bboxSource",
];
export const THETA_LIMIT = 6.2832;
const INT_MIN = -2147483648;
const INT_MAX = 2147483647;

const PHOTO_SLOT_RE = /^Encounter\.mediaAsset\d+$/;
// a per-photo column by its photo's ordinal (keyword3, quality0): [, kind, index]
export const ORDINAL_META_RE = /^Encounter\.(keyword|quality)(\d+)$/;
// a per-photo column of a numbered slot (box columns, keywords, labeled keywords):
// [, index, whole suffix after the slot]
export const SLOT_META_RE = /^Encounter\.mediaAsset(\d+)\.(.+)$/;
const SLOT_RE = /^Encounter\.mediaAsset\d+(\..+)?$/;
// a labeled photo keyword: the whole suffix after the photo slot is one of the site's labels
// ({ index, label }), else null; the one matcher for recognition and value checks
export const labeledKeywordOf = (col, labels) => {
  const m = SLOT_META_RE.exec(col);
  return m && (labels || []).includes(m[2])
    ? { index: Number(m[1]), label: m[2] }
    : null;
};
const BOX_RE = new RegExp(
  `^Encounter\\.mediaAsset\\d+\\.(${BOX_SUFFIXES.join("|")})$`,
);

export const isPhotoSlotColumn = (col) => PHOTO_SLOT_RE.test(col);

// a bare photo slot or any per-photo column (box columns, keywords, labeled keywords)
export const isSlotColumn = (col) => SLOT_RE.test(col);

export const boxSuffixOf = (col) => {
  const m = BOX_RE.exec(col);
  return m ? m[1] : null;
};

export const siteAcceptsBoxes = (indexableFields) =>
  Array.isArray(indexableFields) &&
  indexableFields.includes("Encounter.mediaAsset#.bbox");

export const hasBoxColumns = (cols, indexableFields) =>
  siteAcceptsBoxes(indexableFields) &&
  (cols || []).some((col) => boxSuffixOf(col) === "bbox");

// Java String.trim(): strips every leading/trailing character <= U+0020
export const javaTrim = (val) => {
  const text = String(val ?? "");
  let start = 0;
  let end = text.length;
  while (start < end && text.charCodeAt(start) <= 0x20) start++;
  while (end > start && text.charCodeAt(end - 1) <= 0x20) end--;
  return text.slice(start, end);
};

export const isBlank = (val) => javaTrim(val) === "";

// mirrors BulkValidator.parseBbox: four Java ints x,y,width,height with x,y >= 0, width,height >= 1
const hasNonAscii = (text) =>
  Array.from(String(text)).some((ch) => ch.charCodeAt(0) > 0x7f);

// mirrors Java Integer.parseInt on one token: "defer" when non-ASCII (the server decides).
// The token is trimmed first (the box parser trims its parts), unless exact: a grouped
// int cell is sent as it is, and Integer.valueOf does not trim
export const javaIntToken = (part, { exact = false } = {}) => {
  const text = exact ? String(part ?? "") : javaTrim(part);
  if (hasNonAscii(text)) return "defer";
  if (!/^[+-]?\d+$/.test(text)) return "invalid";
  const n = Number(text);
  return n < INT_MIN || n > INT_MAX ? "invalid" : "valid";
};

// the strings Java Double.valueOf reads (after its trim): decimals with an exponent, a
// float/double suffix, NaN, Infinity and hex floats
const JAVA_DOUBLE_RE =
  /^[+-]?(NaN|Infinity|(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?[fFdD]?|0[xX]([0-9a-fA-F]+\.?|[0-9a-fA-F]*\.[0-9a-fA-F]+)[pP][+-]?\d+[fFdD]?)$/;

// mirrors Java Double.valueOf on one value: "defer" when non-ASCII (the server decides)
export const javaDoubleToken = (value) => {
  const text = javaTrim(value);
  if (hasNonAscii(text)) return "defer";
  return JAVA_DOUBLE_RE.test(text) ? "valid" : "invalid";
};

export const isValidBbox = (val) => {
  if (isBlank(val)) return true;
  if (hasNonAscii(val)) return true; // e.g. full-width digits: the server decides
  const parts = String(val).split(",");
  if (parts.length !== 4) return false;
  const nums = [];
  for (const part of parts) {
    const kind = javaIntToken(part);
    if (kind === "invalid") return false;
    if (kind === "defer") return true;
    nums.push(Number(javaTrim(part)));
  }
  return nums[0] >= 0 && nums[1] >= 0 && nums[2] >= 1 && nums[3] >= 1;
};

// rejects only what is certainly invalid; Java-only number forms are left to the server
export const isValidTheta = (val) => {
  if (isBlank(val)) return true;
  const text = javaTrim(val);
  if (hasNonAscii(text)) return true;
  if (!/\d/.test(text)) return false;
  const n = Number(text);
  if (Number.isNaN(n)) return true;
  return Number.isFinite(n) && Math.abs(n) <= THETA_LIMIT;
};

// a draft saved before the page kept photo slots: its sheet had box columns, and other photo
// slots were merged into slot 0, so their identity cannot be recovered
export const isLegacyBoxedDraft = (saved) => {
  const columnsDef = saved?.columnsDef || [];
  const rawColumns = saved?.rawColumns || [];
  if (!columnsDef.some((col) => boxSuffixOf(col) === "bbox")) return false;
  return rawColumns.some(
    (col) => isPhotoSlotColumn(col) && !columnsDef.includes(col),
  );
};

// the saved-draft format: 2 = group keys read as text and raw cells written at edit
export const DRAFT_FORMAT = 2;
// bulkImportGroups' GROUP_KEY (not imported: that module imports this one)
const GROUP_KEY_COLUMN = "Encounter.groupKey";

// a draft that cannot be resumed as is: a legacy boxed draft, or a draft saved before group
// keys were read as text that has a groupKey column (its keys may already have been coerced
// to numbers, whatever their values) or whose rows cannot be aligned with the grid
export const needsSpreadsheetReupload = (saved) =>
  isLegacyBoxedDraft(saved) ||
  ((saved?.draftFormat ?? 1) < DRAFT_FORMAT &&
    ((saved?.rawColumns || []).includes(GROUP_KEY_COLUMN) ||
      (saved?.rawData?.length ?? 0) !== (saved?.spreadsheetData?.length ?? 0)));
