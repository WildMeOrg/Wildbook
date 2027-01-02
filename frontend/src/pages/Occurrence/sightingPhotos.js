import { isAssetActivelyAwaitingDetection } from "../Encounter/pollingHelpers";

export const parents = (photo) => photo.encounterIds || [photo.encounterId];
export const photoKey = (photo) => photo.assetId ?? photo.url;
export const isDetecting = (photo) =>
  isAssetActivelyAwaitingDetection(
    {
      detectionStatus: photo.detectionStatus,
      annotations: [{ trivial: !photo.boxes?.length }],
    },
    { importTaskId: photo.imported },
  );

// The stored dimensions can precede EXIF rotation or master-image resizing.
// Boxes are in upright source pixels, like the Encounter annotation editor.
export function upright(photo, natural) {
  let { width, height } = photo;
  // A resized derivative is not a reliable coordinate system for source pixels.
  if (![width, height].every((v) => Number.isFinite(v) && v > 0)) return null;
  if (natural) {
    const aspect = natural.width / natural.height;
    const error = (w, h) => Math.abs(Math.log(w / h / aspect));
    if (error(height, width) < error(width, height))
      [width, height] = [height, width];
    // An unrelated crop is unsafe to annotate.
    if (error(width, height) > 0.04) return null;
  }
  return { width, height };
}

// Test the two axes of each rectangle. Rotation can move an apparently
// out-of-bounds box entirely inside the photo. Clip it only when drawing.
function intersects({ x, y, width, height, theta = 0 }, size) {
  if (
    ![x, y, width, height, theta].every(Number.isFinite) ||
    width <= 0 ||
    height <= 0
  )
    return false;
  if (!x && !y && width === size.width && height === size.height && !theta)
    return false;
  const c = Math.cos(theta),
    s = Math.sin(theta);
  const dx = x + width / 2 - size.width / 2;
  const dy = y + height / 2 - size.height / 2;
  return [
    [1, 0],
    [0, 1],
    [c, s],
    [-s, c],
  ].every(([a, b]) => {
    const imageExtent = Math.abs(a) * size.width + Math.abs(b) * size.height;
    const boxExtent =
      Math.abs(a * c + b * s) * width + Math.abs(b * c - a * s) * height;
    return 2 * Math.abs(a * dx + b * dy) < imageExtent + boxExtent;
  });
}

export function boxesIn(photo, size) {
  return size ? (photo.boxes || []).filter((box) => intersects(box, size)) : [];
}

// Resolve a return link against the current, authorized photo set.
export function selectedAnnotation(photos, id, encounterId) {
  if (!id) return null;
  let fallback = null;
  let matches = 0;
  for (const photo of photos) {
    for (const box of photo.boxes || []) {
      if (box.id !== id) continue;
      const found = { key: photoKey(photo), id: box.encounterId, boxId: id };
      if (box.encounterId === encounterId) return found;
      matches++;
      fallback = found;
    }
  }
  // A reassigned annotation or old bookmark may lack the correct encounter.
  // Recover only an unambiguous visible match, never guess the animal.
  return matches === 1 ? fallback : null;
}

export function editUrl(photo, box, row, occurrenceId) {
  // EditAnnotation decodes once more after URLSearchParams. Protect literal
  // percent signs in taxonomy, class and viewpoint names from that second pass.
  const annotation = encodeURIComponent(
    JSON.stringify({
      ...box,
      encounterTaxonomy: row.taxonomy,
      annotationId: box.id,
    }),
  );
  return (
    "/react/edit-annotation?" +
    new URLSearchParams({
      assetId: photo.assetId,
      encounterId: box.encounterId,
      annotationId: box.id,
      annotation,
      occurrenceId,
    })
  );
}
