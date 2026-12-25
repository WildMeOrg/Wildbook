import {
  boxesIn,
  isDetecting,
  upright,
  selectedAnnotation,
} from "../../../pages/Occurrence/sightingPhotos";
import { locations, bounds } from "../../../pages/Occurrence/SightingMap";
import { dateRange } from "../../../pages/Occurrence/SightingSidebar";

test("portrait or resized masters still use upright source pixels", () => {
  const size = upright(
    { width: 1200, height: 800 },
    { width: 400, height: 600 },
  );
  expect(size).toEqual({ width: 800, height: 1200 });
  const box = { x: 5, y: 700, width: 500, height: 400, theta: 0.35 };
  expect(
    boxesIn(
      {
        boxes: [
          box,
          { ...box, x: -1 },
          { ...box, x: 1800 },
          { x: 0, y: 0, width: 800, height: 1200 },
          { ...box, theta: NaN },
        ],
      },
      size,
    ),
  ).toEqual([box, { ...box, x: -1 }]);
  const rotated = {
    x: -350,
    y: 450,
    width: 800,
    height: 100,
    theta: Math.PI / 2,
  };
  expect(boxesIn({ boxes: [rotated] }, size)).toEqual([rotated]);
  expect(upright({}, { width: 500, height: 500 })).toBeNull();
  expect(upright(size, { width: 500, height: 500 })).toBeNull();
});

test("bulk placeholders and live jobs use the Encounter status rules", () => {
  expect(isDetecting({ imported: true, boxes: [] })).toBe(true);
  expect(isDetecting({ imported: false, boxes: [] })).toBe(false);
  expect(isDetecting({ imported: true, boxes: [{}] })).toBe(false);
  expect(isDetecting({ detectionStatus: "initiated" })).toBe(true);
  for (const detectionStatus of [
    "complete-mlservice",
    "complete",
    "error",
    "pending",
  ]) {
    expect(isDetecting({ detectionStatus, imported: true, boxes: [] })).toBe(
      false,
    );
  }
});

test("sighting coordinates take precedence, keep zero, and otherwise label approximate sites", () => {
  const data = {
    latitude: 0,
    longitude: 0,
    encounters: [
      { point: { lat: 4, lng: 178 } },
      { point: { lat: 4, lng: 178 } },
      { point: { lat: 2, lng: -177, approximate: true }, locationId: "Atoll" },
      { point: { lat: 120, lng: 0 } },
    ],
  };
  expect(locations(data)).toEqual([{ lat: 0, lng: 0 }]);
  const sites = locations({ ...data, latitude: undefined });
  expect(sites).toHaveLength(2);
  expect(sites[1]).toMatchObject({ approximate: true, locationId: "Atoll" });
  expect(bounds(sites)).toEqual({ west: 178, east: -177, north: 4, south: 2 });
});

test("partial dates are not padded into an artificial range", () => {
  const t = (_, { start, end }) => start + " to " + end;
  const dates = [
    "2025",
    "2024-04",
    "2024-04-28",
    "2024-04-05 21:15",
    "2024-04",
  ].map((date) => ({ date }));
  expect(dateRange(dates, t)).toBe(
    "2024-04, 2025, 2024-04-05 21:15 to 2024-04-28",
  );
  expect(dateRange([{}], t)).toBe("");
});

test("a stale return link recovers a unique reassignment but never guesses among animals", () => {
  const photos = [{ assetId: 7, boxes: [{ id: "box", encounterId: "new" }] }];
  expect(selectedAnnotation(photos, "box", "old")).toEqual({
    key: 7,
    id: "new",
    boxId: "box",
  });
  photos[0].boxes.push({ id: "box", encounterId: "other" });
  expect(selectedAnnotation(photos, "box", "old")).toBeNull();
  expect(selectedAnnotation(photos, "box", "other").id).toBe("other");
});
