import React, { useEffect, useRef, useState } from "react";
import { Loader } from "@googlemaps/js-api-loader";
import { useSiteSettings } from "../../SiteSettingsContext";
import { useLabels } from "../RecordDetail/RecordLayout";

const land = (process.env.PUBLIC_URL || "") + "/images/land-110m.svg";

const valid = (point) =>
  Number.isFinite(point?.lat) &&
  Math.abs(point.lat) <= 90 &&
  Number.isFinite(point?.lng) &&
  Math.abs(point.lng) <= 180;

// An explicit sighting position takes precedence. Never average encounter
// coordinates or pass off a configured Location ID center as a GPS reading.
export function locations(data) {
  const point = { lat: data.latitude, lng: data.longitude };
  if (valid(point)) return [point];
  const found = new Map();
  for (const { point: pos, locationId } of data.encounters) {
    if (!valid(pos)) continue;
    const id = pos.approximate ? locationId : "";
    found.set([pos.lat, pos.lng, id].join(","), { ...pos, locationId: id });
  }
  return [...found.values()];
}

export function pointLabel(p, t) {
  return p.approximate
    ? t("OCCURRENCE_CENTER", { id: p.locationId })
    : p.lat + "°, " + p.lng + "°";
}

// Cut at the largest empty longitude gap. Sightings on either side of the
// antimeridian should appear next to each other, not on opposite map edges.
export function bounds(points) {
  const sorted = points.map((p) => p.lng).sort((a, b) => a - b);
  let west = sorted[0];
  let east = sorted.at(-1);
  let gap = west + 360 - east;
  for (let i = 1; i < sorted.length; i++) {
    if (sorted[i] - sorted[i - 1] > gap) {
      gap = sorted[i] - sorted[i - 1];
      west = sorted[i];
      east = sorted[i - 1];
    }
  }
  const south = points.reduce((v, p) => Math.min(v, p.lat), 90);
  const north = points.reduce((v, p) => Math.max(v, p.lat), -90);
  return { west, east, north, south };
}

function RegionalMap({ points, t }) {
  const { west, east, north, south } = bounds(points);
  const x = (lng) => 180 + lng + (lng < west ? 360 : 0);
  const y = (lat) => 90 - lat;
  const width = Math.min(
    360,
    Math.max(60, (x(east) - x(west)) * 1.2, (north - south) * 2.4),
  );
  const height = width / 2;
  const left = (x(east) + x(west) - width) / 2;
  const top = Math.max(
    0,
    Math.min(180 - height, (y(north) + y(south) - height) / 2),
  );
  return (
    <svg
      viewBox={[left, top, width, height].join(" ")}
      role="img"
      aria-label={t("OCCURRENCE_REGIONAL_MAP")}
    >
      {[-360, 0, 360].map((offset) => (
        <image
          key={offset}
          href={land}
          x={offset}
          y="0"
          width="360"
          height="180"
        />
      ))}
      {points.map((p, i) => (
        <circle
          key={i}
          cx={x(p.lng)}
          cy={y(p.lat)}
          r={width / 63}
          fill={p.approximate ? "white" : "#9e2447"}
          stroke={p.approximate ? "#453447" : "white"}
          strokeWidth="2"
          vectorEffect="non-scaling-stroke"
        >
          <title>{pointLabel(p, t)}</title>
        </circle>
      ))}
    </svg>
  );
}

function GooglePreview({ apiKey, points, onError, t }) {
  const element = useRef(null);
  // useLabels supplies a fresh callback on every render. Keep the map intact
  // while selecting an annotation or typing in a different sidebar card.
  const labels = useRef(t);
  labels.current = t;
  useEffect(() => {
    const node = element.current;
    let disposed = false;
    const markers = [];
    const load = async () => {
      try {
        const { maps } = await new Loader({ apiKey }).load();
        if (disposed) return;
        const map = new maps.Map(node, {
          center: points[0],
          zoom: points[0].approximate ? 7 : 10,
          mapTypeControl: false,
          streetViewControl: false,
          clickableIcons: false,
          gestureHandling: "cooperative",
          maxZoom: 15,
        });
        if (points.length > 1) map.fitBounds(bounds(points), 20);
        for (const p of points) {
          markers.push(
            new maps.Marker({
              position: p,
              map,
              title: pointLabel(p, labels.current),
              icon: {
                path: maps.SymbolPath.CIRCLE,
                scale: 6,
                strokeWeight: 2,
                fillOpacity: 1,
                fillColor: p.approximate ? "#fff" : "#9e2447",
                strokeColor: p.approximate ? "#453447" : "#fff",
              },
            }),
          );
        }
      } catch {
        if (!disposed) onError(true);
      }
    };
    load();
    return () => {
      disposed = true;
      markers.forEach((marker) => marker.setMap(null));
      node.replaceChildren();
    };
  }, [apiKey, points, onError]);
  return <div ref={element} className="h-100" aria-label={t("MAP")} />;
}

export default function SightingMap({ points }) {
  const t = useLabels();
  const { data: settings } = useSiteSettings();
  const [failed, setFailed] = useState(false);
  return (
    <div className="sighting-map">
      {settings?.googleMapsKey && !failed ? (
        <GooglePreview
          apiKey={settings.googleMapsKey}
          points={points}
          t={t}
          onError={setFailed}
        />
      ) : (
        <RegionalMap points={points} t={t} />
      )}
    </div>
  );
}
