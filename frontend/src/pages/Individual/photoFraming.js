// Gallery rectangles use upright source pixels and radians about the box center.
export function annotationBounds({ x, y, width, height, theta = 0 }) {
  const cos = Math.abs(Math.cos(theta));
  const sin = Math.abs(Math.sin(theta));
  const halfW = (cos * width + sin * height) / 2;
  const halfH = (cos * height + sin * width) / 2;
  return {
    left: x + width / 2 - halfW,
    right: x + width / 2 + halfW,
    top: y + height / 2 - halfH,
    bottom: y + height / 2 + halfH,
  };
}

function visibleBounds(box, width, height) {
  if (
    !box ||
    ![box.x, box.y, box.width, box.height, box.theta ?? 0].every(
      Number.isFinite,
    ) ||
    box.width <= 0 ||
    box.height <= 0
  )
    return null;
  const bounds = annotationBounds(box);
  const x = Math.max(0, bounds.left);
  const y = Math.max(0, bounds.top);
  const w = Math.min(width, bounds.right) - x;
  const h = Math.min(height, bounds.bottom) - y;
  return w > 0 && h > 0 ? { x, y, width: w, height: h } : null;
}

// A resized preview may differ by a pixel after rounding. A different aspect
// ratio (e.g. a legacy sideways derivative) cannot safely carry these boxes.
export function portraitFrame(photo, preview, anonymous) {
  const { width, height } = photo;
  const mapped =
    Number.isFinite(width) &&
    width > 0 &&
    Number.isFinite(height) &&
    height > 0 &&
    (!preview ||
      Math.abs(preview.width / preview.height / (width / height) - 1) < 0.01);
  const boxes =
    mapped && !anonymous && Array.isArray(photo.boxes) ? photo.boxes : [];
  const bounds = boxes.map((box) => visibleBounds(box, width, height));
  // Multiple marks can be inspected together. Never pick an arbitrary animal.
  const focus = bounds.length === 1 ? bounds[0] : null;
  const source = mapped ? { width, height } : preview;
  const subject = focus || source;
  const ratio = subject ? subject.width / subject.height : 1;
  return {
    shape: ratio < 0.84 ? "tall" : ratio > 2.25 ? "panorama" : "split",
    source,
    focus,
    canOutline: bounds.length > 0 && bounds.every(Boolean),
  };
}

// Center the mark, stopping at the nearest image edge. If the image is
// narrower than the frame, center the entire image along that axis.
function offset(frame, drawn, center) {
  const gap = frame - drawn;
  return gap > 0 ? gap / 2 : Math.max(gap, Math.min(0, frame / 2 - center));
}

export function photoPosition({ focus, source }, frame, preview) {
  if (!focus || !frame?.width || !frame.height) return undefined;
  const fit = Math.min(
    frame.width / source.width,
    frame.height / source.height,
  );
  // Leave 9% breathing room on both sides. Limit extra magnification of small
  // previews while keeping at least the same scale as the uncropped photo.
  const scale = Math.min(
    frame.width / Math.min(source.width, focus.width * 1.18),
    frame.height / Math.min(source.height, focus.height * 1.18),
    Math.max(fit, (2 * (preview?.width ?? source.width)) / source.width),
  );
  const width = source.width * scale;
  const height = source.height * scale;
  return {
    width,
    height,
    left: offset(frame.width, width, (focus.x + focus.width / 2) * scale),
    top: offset(frame.height, height, (focus.y + focus.height / 2) * scale),
  };
}
