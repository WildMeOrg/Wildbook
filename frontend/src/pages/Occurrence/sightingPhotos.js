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
  if (!(width > 0 && height > 0)) return natural;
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

export function boxesIn(photo, size) {
  if (!size) return [];
  return (photo.boxes || []).filter(
    ({ x, y, width, height, theta = 0 }) =>
      [x, y, width, height, theta].every(Number.isFinite) &&
      x >= 0 &&
      y >= 0 &&
      width > 0 &&
      height > 0 &&
      x + width <= size.width + 1 &&
      y + height <= size.height + 1 &&
      !(
        x === 0 &&
        y === 0 &&
        width === size.width &&
        height === size.height &&
        !theta
      ),
  );
}

// Resolve a return link against the current, authorized photo set.
export function selectedAnnotation(photos, id) {
  if (!id) return null;
  for (const photo of photos) {
    const box = photo.boxes?.find((item) => item.id === id);
    if (box) return { key: photoKey(photo), id: box.encounterId, boxId: id };
  }
  return null;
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
