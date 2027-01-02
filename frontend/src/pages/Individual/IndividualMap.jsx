import React, { useEffect, useId, useMemo, useRef, useState } from "react";
import { Loader } from "@googlemaps/js-api-loader";
import { MarkerClusterer } from "@googlemaps/markerclusterer";
import { Button, Form } from "react-bootstrap";
import { useSiteSettings } from "../../SiteSettingsContext";
import {
  Panel,
  encounterUrl,
  sexLabel,
  useLabels,
} from "../RecordDetail/RecordLayout";
import { RecordTable } from "../RecordDetail/RecordTable";
import useCompactDiagram from "./useCompactDiagram";

const coordinate = (point) => `${point.lat}, ${point.lng}`;
function fullDate(date) {
  const day = date?.substring(0, 10);
  if (!day || !/^\d{4}-\d{2}-\d{2}$/.test(day)) return null;
  const epoch = Date.parse(day);
  return Number.isFinite(epoch) && new Date(epoch).toISOString().startsWith(day)
    ? day
    : null;
}

export function observations(rows) {
  const groups = new Map();
  const days = new Map();
  for (const row of rows) {
    const { point } = row;
    if (
      !point ||
      !Number.isFinite(point.lat) ||
      Math.abs(point.lat) > 90 ||
      !Number.isFinite(point.lng) ||
      Math.abs(point.lng) > 180
    )
      continue;
    const id = coordinate(point);
    if (!groups.has(id))
      groups.set(id, {
        id,
        lat: point.lat,
        lng: point.lng,
        rows: [],
        approximate: true,
      });
    const group = groups.get(id);
    group.rows.push(row);
    if (!point.approximate) group.approximate = false;
    const day = fullDate(row.date);
    if (!day || point.approximate) continue;
    if (!days.has(day)) days.set(day, new Set());
    days.get(day).add(group);
  }
  // A date with several distinct positions has no unique predecessor or successor.
  const edges = [];
  let previous;
  Array.from(days.keys())
    .sort()
    .forEach((day, i) => {
      const locations = days.get(day);
      if (!i)
        locations.forEach((group) => {
          group.first = true;
        });
      const next =
        locations.size === 1 ? locations.values().next().value : null;
      if (previous && next && previous !== next) edges.push([previous, next]);
      previous = next;
    });
  return { groups: Array.from(groups.values()), edges };
}

// Use the shortest longitude interval containing the observations, even across ±180°.
export function extent(groups) {
  const sorted = groups.map((g) => g.lng).sort((a, b) => a - b);
  let gap = -1,
    west = sorted[0];
  for (let i = 0; i < sorted.length; i++) {
    const next = sorted[(i + 1) % sorted.length];
    const diff = next - sorted[i] + (i === sorted.length - 1 ? 360 : 0);
    if (diff > gap) {
      gap = diff;
      west = next;
    }
  }
  return {
    west,
    east: west + 360 - gap,
    south: groups.reduce((a, p) => Math.min(a, p.lat), 90),
    north: groups.reduce((a, p) => Math.max(a, p.lat), -90),
  };
}
const wrap = (lng) => (lng > 180 ? lng - 360 : lng);

function Plot({ groups, edges, selected, choose, connect }) {
  const t = useLabels();
  const id = useId().replace(/:/g, "");
  const compact = useCompactDiagram();
  const box = extent(groups);
  const dense = groups.length > (compact ? 35 : 100);
  const xSpan = box.east - box.west;
  const ySpan = box.north - box.south;
  const x0 = compact ? 96 : 108;
  const width = compact ? 212 : 620;
  const x = (p) =>
    xSpan > 1e-9
      ? x0 +
        (width * ((p.lng < box.west ? p.lng + 360 : p.lng) - box.west)) / xSpan
      : x0 + width / 2;
  const y = (p) =>
    ySpan > 1e-9 ? 306 - (254 * (p.lat - box.south)) / ySpan : 179;
  const ticks = (span) => (span > 1e-9 ? [0, 0.25, 0.5, 0.75, 1] : [0.5]);
  const label = (n) => Number(n.toFixed(6)) + "°";
  return (
    <div className="record-plot-frame">
      <svg
        className={"position-plot" + (dense ? " dense" : "")}
        viewBox={`0 0 ${compact ? 360 : 800} 382`}
        role="group"
        aria-label={t("IND_PLOT")}
      >
        <defs>
          <marker
            id={id}
            markerWidth="9"
            markerHeight="9"
            refX="5"
            refY="5"
            orient="auto"
          >
            <path fill="var(--record-link)" d="M1,1 L8,5 L1,9 L3,5 Z" />
          </marker>
        </defs>
        <g className="position-axes">
          <text x="24" y="28">
            {t("LATITUDE")}
          </text>
          <text textAnchor="middle" x={x0 + width / 2} y="365">
            {t("LONGITUDE")}
          </text>
          {(compact && xSpan > 1e-9 ? [0, 0.5, 1] : ticks(xSpan)).map((f) => (
            <g key={f}>
              <line x1={x0 + width * f} x2={x0 + width * f} y1="46" y2="316" />
              <text x={x0 + width * f} y="338" textAnchor="middle">
                {label(wrap(box.west + xSpan * f))}
              </text>
            </g>
          ))}
          {ticks(ySpan).map((f) => (
            <g key={f}>
              <line
                x1={x0 - 8}
                x2={x0 + width + 12}
                y1={306 - 254 * f}
                y2={306 - 254 * f}
              />
              <text x={x0 - 20} y={311 - 254 * f} textAnchor="end">
                {label(box.south + ySpan * f)}
              </text>
            </g>
          ))}
        </g>
        {connect &&
          edges.map(([a, b], i) => (
            <polyline
              key={i}
              className="position-edge"
              markerMid={`url(#${id})`}
              points={`${x(a)},${y(a)} ${(x(a) + x(b)) / 2},${(y(a) + y(b)) / 2} ${x(b)},${y(b)}`}
            />
          ))}
        {groups.map((p) => (
          <g
            key={p.id}
            tabIndex="0"
            role="button"
            className="position-mark"
            aria-label={p.id}
            aria-pressed={selected === p.id}
            transform={`translate(${x(p)} ${y(p)})`}
            onClick={() => choose(p.id)}
            onKeyDown={(e) => {
              if (e.key === "Enter" || e.key === " ") {
                e.preventDefault();
                choose(p.id);
              }
            }}
          >
            <title>
              {p.id} · {p.rows.length}
            </title>
            <circle r={dense ? 7 : 17} className="position-halo" />
            <circle
              r={dense ? (p.first ? 7 : 4) : p.rows.length > 1 ? 13 : 8}
              className={
                p.first ? "first" : p.approximate ? "approximate" : "exact"
              }
            />
            {!dense && p.rows.length > 1 && (
              <text
                textAnchor="middle"
                y="4"
                fill={p.approximate ? "var(--record-ink)" : "white"}
              >
                {p.rows.length}
              </text>
            )}
          </g>
        ))}
      </svg>
    </div>
  );
}

const pointOf = (group) => ({ lat: group.lat, lng: group.lng });

function GeographicMap({ apiKey, groups, edges, connect, choose, setPlot }) {
  const host = useRef(null);
  const [api, setApi] = useState(null);
  const { lat, lng } = groups[0];
  useEffect(() => {
    let active = true;
    const fallback = () => {
      if (active) setPlot(true);
    };
    const timeout = setTimeout(fallback, 12000);
    async function load() {
      try {
        const { maps } = await new Loader({ apiKey }).load();
        if (!active) return;
        const map = new maps.Map(host.current, {
          center: { lat, lng },
          zoom: 9,
        });
        setApi({ map, maps });
      } catch {
        fallback();
      } finally {
        clearTimeout(timeout);
      }
    }
    load();
    return () => {
      active = false;
      clearTimeout(timeout);
    };
  }, [apiKey, lat, lng, setPlot]);
  useEffect(() => {
    if (!api) return;
    const { maps, map } = api;
    const counts = new Map();
    const markers = groups.map((g) => {
      const marker = new maps.Marker({
        position: pointOf(g),
        title: g.id,
        label:
          g.rows.length > 1
            ? {
                text: String(g.rows.length),
                color: g.approximate ? "#004b66" : "white",
                fontSize: "12px",
              }
            : null,
        icon: {
          path: maps.SymbolPath.CIRCLE,
          scale: g.rows.length > 1 ? 14 : 10,
          fillColor: g.first ? "#11765e" : g.approximate ? "white" : "#01688a",
          fillOpacity: 1,
          strokeWeight: 2,
          strokeColor: g.approximate ? "#01688a" : "white",
        },
      });
      counts.set(marker, g.rows.length);
      marker.addListener("click", () => choose(g.id));
      return marker;
    });
    // Cluster labels and point labels both count encounters, including overlaps.
    const renderer = {
      render({ position, markers: group }) {
        const n = group.reduce(
          (total, marker) => total + counts.get(marker),
          0,
        );
        return new maps.Marker({
          position,
          zIndex: 1001,
          label: { text: String(n), color: "white", fontSize: "13px" },
          icon: {
            path: maps.SymbolPath.CIRCLE,
            scale: 20,
            fillColor: "#004b66",
            fillOpacity: 1,
            strokeColor: "white",
            strokeWeight: 2,
          },
        });
      },
    };
    const clusterer = new MarkerClusterer({ map, markers, renderer });
    if (groups.length > 1) {
      const box = extent(groups);
      map.fitBounds({ ...box, east: wrap(box.east) }, 42);
    }
    return () => {
      clusterer.clearMarkers();
      clusterer.setMap(null);
      markers.forEach((m) => maps.event.clearInstanceListeners(m));
    };
  }, [api, groups, choose]);
  useEffect(() => {
    if (!api || !connect) return;
    const { maps, map } = api;
    const lines = edges.map(
      (pair) =>
        new maps.Polyline({
          path: pair.map(pointOf),
          geodesic: true,
          map,
          strokeColor: "#004b66",
          strokeOpacity: 0.65,
          strokeWeight: 2,
          icons: [
            {
              icon: { path: maps.SymbolPath.FORWARD_CLOSED_ARROW, scale: 3 },
              offset: "50%",
            },
          ],
        }),
    );
    return () => lines.forEach((line) => line.setMap(null));
  }, [api, edges, connect]);
  return <div className="individual-map" ref={host} />;
}

export default function IndividualMap({ encounters }) {
  const t = useLabels();
  const { data: settings } = useSiteSettings();
  const key = settings?.googleMapsKey;
  const [plot, setPlot] = useState(false);
  const [connect, setConnect] = useState(true);
  const [selected, choose] = useState(null);
  const { groups, edges } = useMemo(
    () => observations(encounters),
    [encounters],
  );
  const shown = groups.find((g) => g.id === selected);
  const props = { groups, edges, connect, choose, selected };
  const columns = [
    { label: "DATE", value: (r) => r.date },
    {
      label: "ENCOUNTER_ID",
      value: (r) => r.id,
      render: (r) => (
        <a className="record-id" href={encounterUrl(r.id)}>
          {r.id}
        </a>
      ),
    },
    { label: "LOCATION_ID", value: (r) => r.locationId },
    { label: "LATITUDE", value: (r) => r.point.lat },
    { label: "LONGITUDE", value: (r) => r.point.lng },
    {
      label: "IND_SOURCE",
      value: (r) => t(r.point.approximate ? "IND_APPROX" : "IND_COORDINATES"),
    },
    { label: "SEX", value: (r) => sexLabel(r.sex, t) },
    { label: "IND_SIZE", value: (r) => r.size },
  ];
  const total = groups.reduce((count, g) => count + g.rows.length, 0);
  const restricted = encounters.filter((r) => r.positionRestricted).length;
  const toggle = key && groups.length > 0 && (
    <Button
      size="sm"
      variant="outline-secondary"
      onClick={() => setPlot(!plot)}
    >
      {t(plot ? "MAP" : "IND_PLOT")}
    </Button>
  );
  return (
    <Panel title="MAP" icon="geo-alt" id="individualMap" action={toggle}>
      {!groups.length ? (
        <>
          <p className="text-secondary m-0">{t("IND_NO_POSITIONS")}</p>{" "}
          <p className="small text-secondary">
            {t("IND_MAPPED", {
              mapped: total,
              total: encounters.length,
              restricted,
            })}
          </p>
        </>
      ) : (
        <>
          {key && !plot ? (
            <GeographicMap {...props} apiKey={key} setPlot={setPlot} />
          ) : (
            <>
              <h3 className="h6">{t("IND_PLOT")}</h3>
              <Plot {...props} />
              <p className="small text-secondary mt-2">{t("IND_PLOT_SCALE")}</p>
            </>
          )}
          <div className="d-flex flex-wrap gap-3 mt-3 align-items-center">
            <span className="map-legend first">{t("IND_FIRST_POINT")}</span>
            <span className="map-legend exact">{t("IND_COORDINATES")}</span>
            <span className="map-legend approximate">{t("IND_APPROX")}</span>
            <Form.Check
              id="map-connect"
              checked={connect}
              disabled={!edges.length}
              onChange={(e) => setConnect(e.target.checked)}
              label={t("IND_CONNECT")}
            />
          </div>
          <p className="small text-secondary mt-2">
            {t("IND_MAPPED", {
              mapped: total,
              total: encounters.length,
              restricted,
            })}
          </p>
          <p className="small text-secondary mt-2">{t("IND_MAP_HELP")}</p>
          {shown && (
            <div className="d-flex align-items-center gap-2" role="status">
              <strong>{shown.id}</strong>
              <Button
                variant="outline-secondary"
                size="sm"
                onClick={() => choose(null)}
              >
                {t("RESET")}
              </Button>
            </div>
          )}
          <RecordTable
            title="MAP"
            rows={shown?.rows || groups.flatMap((g) => g.rows)}
            columns={columns}
            sortBy="DATE"
          />
        </>
      )}
    </Panel>
  );
}
