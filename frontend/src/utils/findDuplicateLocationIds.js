// A string or number as text, or "" when it is blank or of another type.
const toText = (value) => {
  if (typeof value === "number") return String(value);
  return typeof value === "string" && value.trim() ? value : "";
};

const isObject = (value) =>
  typeof value === "object" && value !== null && !Array.isArray(value);

// An entry may have no ID, for example when it only groups other entries.
const hasNoId = ({ id }) =>
  id === undefined ||
  id === null ||
  (typeof id === "string" && id.trim() === "");

/**
 * Finds every location ID used more than once in the `locationData` tree of
 * /site-settings, at any depth. IDs are compared as exact text, so 0 matches
 * "0" but not "00". Like the server's own lookups, this includes the root when
 * it has an ID, and skips an entry without an ID but still checks its children.
 *
 * Returns null when there is no tree to check, so that a caller cannot mistake
 * missing data for a clean result. Otherwise returns:
 * - duplicates: [{ id, names }] with one name per occurrence, in tree order
 *   ("" when that occurrence has no name)
 * - malformedCount: entries, IDs and child lists of an unusable type, which
 *   could hide further duplicates
 */
export default function findDuplicateLocationIds(locationData) {
  if (!Array.isArray(locationData?.locationID)) return null;

  const namesById = new Map();
  let malformedCount = 0;

  const visit = (location) => {
    if (!isObject(location)) {
      malformedCount += 1;
      return;
    }

    const id = toText(location.id);
    if (id) {
      if (!namesById.has(id)) namesById.set(id, []);
      namesById.get(id).push(toText(location.name));
    } else if (!hasNoId(location)) {
      malformedCount += 1;
    }

    const children = location.locationID;
    if (Array.isArray(children)) {
      children.forEach(visit);
    } else if (children !== undefined && children !== null) {
      malformedCount += 1;
    }
  };
  visit(locationData);

  const duplicates = [...namesById]
    .filter(([, names]) => names.length > 1)
    .map(([id, names]) => ({ id, names }));

  return { duplicates, malformedCount };
}
