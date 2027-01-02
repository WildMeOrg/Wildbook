import {
  annotationBounds,
  portraitFrame,
  photoPosition,
} from "../../../pages/Individual/photoFraming";

const box = { x: 3000, y: 1000, width: 400, height: 800 };
const photo = { width: 4000, height: 3000, boxes: [box] };
const preview = { width: 1024, height: 768 };
const column = { width: 265, height: 378 };

test("chooses the shape of the upright mark, including its rotation", () => {
  const tall = portraitFrame(photo, preview);
  expect(tall.shape).toBe("tall");
  const position = photoPosition(tall, column, preview);
  expect(position.left).toBeCloseTo(-1149, 0);
  expect(position.top).toBeCloseTo(-372, 0);
  const turned = { ...box, theta: Math.PI / 2 };
  expect(annotationBounds(turned)).toEqual({
    left: 2800,
    right: 3600,
    top: 1200,
    bottom: 1600,
  });
  expect(portraitFrame({ ...photo, boxes: [turned] }).shape).toBe("split");
  expect(
    portraitFrame({ ...photo, boxes: [{ ...box, height: 125 }] }).shape,
  ).toBe("panorama");
});

test.each([
  [null, preview, false, false],
  [[box, { ...box, x: 200 }], preview, false, true],
  [[box], preview, true, false],
  [[box], { width: 768, height: 1024 }, false, false],
  [[{ ...box, width: 0 }], preview, false, false],
  [[{ ...box, theta: NaN }], preview, false, false],
  [[{ ...box, x: -900 }], preview, false, false],
  [[box, null], preview, false, false],
])(
  "keeps the full image if a single safe focus is unavailable (%#)",
  (boxes, natural, anonymous, outline) => {
    const framing = portraitFrame({ ...photo, boxes }, natural, anonymous);
    expect(framing.focus).toBeNull();
    expect(framing.canOutline).toBe(outline);
    expect(photoPosition(framing, column, natural)).toBeUndefined();
  },
);

test("falls back to the decoded image shape for a guest or a sideways derivative", () => {
  const upright = { width: 400, height: 800 };
  expect(portraitFrame({}, upright, true).shape).toBe("tall");
  expect(portraitFrame(photo, upright).shape).toBe("tall");
});

test("contains the visible part of a rotated, edge-touching box across frame sizes", () => {
  for (const x of [-100, 1800, 3700]) {
    for (const y of [-200, 900, 2590]) {
      const framing = portraitFrame({
        ...photo,
        boxes: [{ ...box, x, y, theta: -Math.PI / 9 }],
      });
      const mark = framing.focus;
      for (const frame of [
        column,
        { width: 115, height: 230 },
        { width: 950, height: 250 },
      ]) {
        const p = photoPosition(framing, frame, preview);
        const scale = p.width / photo.width;
        expect(p.height / photo.height).toBeCloseTo(scale);
        expect(mark.x * scale + p.left).toBeGreaterThanOrEqual(-0.01);
        expect(mark.y * scale + p.top).toBeGreaterThanOrEqual(-0.01);
        expect((mark.x + mark.width) * scale + p.left).toBeLessThanOrEqual(
          frame.width + 0.01,
        );
        expect((mark.y + mark.height) * scale + p.top).toBeLessThanOrEqual(
          frame.height + 0.01,
        );
      }
    }
  }
});

test("limits magnification of a tiny mark in a low-resolution preview", () => {
  const framing = portraitFrame({
    ...photo,
    boxes: [{ ...box, width: 12, height: 5 }],
  });
  const p = photoPosition(framing, column, { width: 320, height: 240 });
  expect(p.width).toBe(640);
});
