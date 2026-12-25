import React, { useEffect, useId, useMemo, useRef, useState } from "react";
import { Button, ButtonGroup, Form } from "react-bootstrap";
import {
  individualUrl,
  sexLabel,
  useLabels,
} from "../RecordDetail/RecordLayout";
import { SharedSightings } from "./EncounterHistory";
import useCompactDiagram from "./useCompactDiagram";

const sexOf = (node) =>
  ["female", "male"].includes(node.sex?.toLowerCase())
    ? node.sex.toLowerCase()
    : "unknown";
const symbol = { male: "♂", female: "♀", unknown: "?" };
// Collection IDs often share a site/year prefix. Retain the identifying
// suffix as well. Full names remain available on focus and in the table.
export const short = (label, n) =>
  label?.length > n
    ? label.slice(0, Math.floor((n - 1) / 2)) +
      "…" +
      label.slice(-Math.ceil((n - 1) / 2))
    : label;
const isFamily = (rel) =>
  ["family", "familial", "maternal", "paternal"].includes(
    rel.type?.toLowerCase(),
  ) ||
  [rel.role, rel.partnerRole].some((role) =>
    ["mother", "father", "calf", "maternal", "paternal"].includes(
      role?.toLowerCase(),
    ),
  );

// Index by ID. Animals can have the same display name, several relationships and
// several memberships. Neither a shared unit nor a sighting implies kinship.
export function nodesFor(network, companions) {
  const nodes = new Map();
  const add = (peer) => {
    if (!nodes.has(peer.id))
      nodes.set(peer.id, {
        ...peer,
        name: peer.name || peer.id,
        roles: new Set(),
        groups: new Set(),
        relations: [],
        family: false,
      });
    return nodes.get(peer.id);
  };
  companions?.forEach(add);
  network?.relationships?.forEach((rel) => {
    const node = add(rel.partner);
    node.relations.push(rel);
    if (rel.partnerRole) node.roles.add(rel.partnerRole);
    if (isFamily(rel)) node.family = true;
  });
  network?.memberships?.forEach((unit) =>
    unit.members.forEach((peer) => {
      const node = add(peer);
      node.groups.add(unit.group);
      if (peer.role) node.roles.add(peer.role);
    }),
  );
  return Array.from(nodes.values())
    .filter((n) => !companions || n.sightings)
    .sort(
      (a, b) =>
        (companions
          ? b.sightings.length - a.sightings.length
          : Number(!!b.relations.length) - Number(!!a.relations.length)) ||
        a.name.localeCompare(b.name),
    );
}

function Menu({ label, value, set, options }) {
  const t = useLabels();
  return (
    <label className="small">
      {t(label)}
      <Form.Select
        size="sm"
        value={value}
        onChange={(e) => set(e.target.value)}
      >
        {options.map(([key, name]) => (
          <option key={key} value={key}>
            {name}
          </option>
        ))}
      </Form.Select>
    </label>
  );
}

export function directionArrow(direction) {
  return direction === "out" ? "→" : direction === "in" ? "←" : "↔";
}

// Space names by arc length, not angle. Equal angles bunch up on the ends
// of an ellipse. The page limit keeps targets legible even on dense networks.
export function ringPoints(count, rx, ry) {
  const arc = [{ x: 0, y: -ry, length: 0 }];
  for (let i = 1; i <= 360; i++) {
    const angle = (i * Math.PI) / 180;
    const x = rx * Math.sin(angle);
    const y = -ry * Math.cos(angle);
    const prev = arc[i - 1];
    arc.push({
      x,
      y,
      length: prev.length + Math.hypot(x - prev.x, y - prev.y),
    });
  }
  let cursor = 0;
  return Array.from({ length: count }, (_, i) => {
    const target =
      ((i + (count <= 2 ? count / 4 : 0)) * arc[360].length) / count;
    while (arc[cursor].length < target) cursor++;
    return arc[cursor];
  });
}

export function edgeType(peer) {
  const types = new Set(
    peer.relations.map((r) => {
      const type = r.type?.toLowerCase();
      if (type === "maternal" || type === "paternal") return type;
      const roles = [r.role, r.partnerRole].map((s) => s?.toLowerCase());
      const mother = roles.includes("mother") || roles.includes("maternal");
      const father = roles.includes("father") || roles.includes("paternal");
      if (mother === father) return "direct";
      return mother ? "maternal" : "paternal";
    }),
  );
  return types.size === 1 ? [...types][0] : "direct";
}

function Canvas({
  data,
  shown,
  together,
  zoom,
  choose,
  focused,
  highlight,
  max,
  compact,
  mesh,
}) {
  const t = useLabels();
  const marker = useId().replace(/:/g, "");
  const r = compact ? 32 : shown.length > 16 ? 34 : 42;
  const focalRadius = compact ? 45 : 55;
  const rx = compact ? 119 : 335;
  const ry =
    shown.length <= 2 ? 57 : compact ? 119 : shown.length > 16 ? 247 : 175;
  const points = ringPoints(shown.length, rx, ry);
  const w = rx + r + 9,
    h = ry + r + 9;
  const x0 = -w,
    y0 = -h;
  return (
    <div className="record-plot-frame connection-frame">
      <svg
        className="connection-canvas"
        viewBox={[x0, y0, w * 2, h * 2].join(" ")}
        style={{
          width: zoom * 100 + "%",
          maxWidth: compact ? 440 * zoom : undefined,
        }}
        role="group"
        aria-label={t("IND_DIAGRAM")}
      >
        <defs>
          {["direct", "maternal", "paternal"].map((type) => (
            <marker
              key={type}
              id={marker + type}
              viewBox="0 0 10 10"
              refX="9"
              refY="5"
              markerWidth="5"
              markerHeight="5"
              orient="auto-start-reverse"
            >
              <path
                d="M0 0 L10 5 L0 10 Z"
                className={"connection-pointer " + type}
              />
            </marker>
          ))}
        </defs>
        {mesh &&
          shown.map((node, i) =>
            shown.slice(0, i).map((other, j) => {
              if (![...node.groups].some((group) => other.groups.has(group)))
                return null;
              return (
                <line
                  key={other.id}
                  className="connection-edge unit mesh"
                  x1={points[i].x}
                  y1={points[i].y}
                  x2={points[j].x}
                  y2={points[j].y}
                />
              );
            }),
          )}
        {shown.map((peer, i) => {
          const { x, y } = points[i];
          const length = Math.hypot(x, y);
          const start = (focalRadius + 3) / length,
            end = 1 - (r + 3) / length;
          const type = together
            ? "shared"
            : peer.relations.length
              ? edgeType(peer)
              : "unit";
          const arrows = together
            ? []
            : peer.relations.map((rel) => rel.direction);
          const tip = "url(#" + marker + type + ")";
          return (
            <line
              key={peer.id}
              x1={x * start}
              y1={y * start}
              x2={x * end}
              y2={y * end}
              strokeWidth={
                together
                  ? 1 + (6 * peer.sightings.length) / Math.max(1, max)
                  : 2.3
              }
              className={
                "connection-edge " +
                type +
                (focused === peer.id ? " active" : "")
              }
              markerStart={arrows.includes("in") ? tip : undefined}
              markerEnd={arrows.includes("out") ? tip : undefined}
            />
          );
        })}
        {shown.map((peer, i) => {
          const detail = together
            ? t("IND_SHARED_LABEL", { count: peer.sightings.length })
            : (peer.relations.length
                ? peer.relations.map((r) => r.type)
                : [...peer.groups]
              ).join(", ");
          const selected = focused === peer.id;
          const toggle = () => choose(selected ? null : peer.id);
          const sex = sexOf(peer);
          const alpha = [...peer.roles].some(
            (role) => role.toLowerCase() === "alpha",
          );
          return (
            <g
              key={peer.id}
              role="button"
              tabIndex="0"
              aria-pressed={selected}
              aria-label={[
                peer.name,
                detail,
                peer.id,
                sexLabel(sex, t),
                ...peer.roles,
              ].join(" · ")}
              transform={"translate(" + points[i].x + "," + points[i].y + ")"}
              className={
                "connection-node " +
                sex +
                (highlight && peer.family ? " emphasis" : "")
              }
              onClick={toggle}
              onKeyDown={(e) => {
                if (e.key === "Enter" || e.key === " ") {
                  e.preventDefault();
                  toggle();
                }
              }}
            >
              <title>
                {peer.name} · {peer.id} · {detail}
              </title>
              <circle r={r} />
              <text textAnchor="middle" y={-10} className="connection-sex">
                {symbol[sex]}
                {alpha && " α"}
              </text>
              <text
                textAnchor="middle"
                y={together ? 4 : 9}
                className="connection-name"
                textLength={
                  peer.name.length >= (r > 38 ? 8 : 6) ? 2 * r - 13 : undefined
                }
                lengthAdjust="spacingAndGlyphs"
              >
                {short(peer.name, r > 38 ? 10 : 7)}
              </text>
              {together && (
                <text textAnchor="middle" y={20} className="connection-count">
                  {peer.sightings.length}
                </text>
              )}
            </g>
          );
        })}
        <g className={"connection-focal " + sexOf(data)}>
          <circle r={focalRadius} />
          <text y="-10" textAnchor="middle">
            {symbol[sexOf(data)]}
          </text>
          <text
            y="12"
            textAnchor="middle"
            fontWeight="600"
            lengthAdjust="spacingAndGlyphs"
            textLength={
              data.displayName?.length >= (compact ? 8 : 9)
                ? 2 * focalRadius - 16
                : undefined
            }
          >
            {short(data.displayName, compact ? 9 : 11)}
          </text>
          <title>
            {data.displayName} · {data.id}
          </title>
        </g>
      </svg>
    </div>
  );
}

export default function ConnectionDiagram({
  data,
  network,
  companions,
  explore,
}) {
  const t = useLabels();
  const together = Boolean(companions);
  const nodes = useMemo(
    () => nodesFor(network, companions),
    [companions, network],
  );
  const roles = useMemo(
    () => Array.from(new Set(nodes.flatMap((node) => [...node.roles]))).sort(),
    [nodes],
  );
  const [sex, setSex] = useState("");
  const [role, setRole] = useState("");
  const [family, setFamily] = useState("");
  const [direct, setDirect] = useState("");
  const compact = useCompactDiagram();
  const capacity = compact ? 8 : 24;
  const [limit, setLimit] = useState(24);
  const [page, setPage] = useState(0);
  const [mesh, setMesh] = useState(null);
  const [filters, showFilters] = useState(false);
  const expanded = !compact || filters;
  const [search, setSearch] = useState("");
  const [legend, setLegend] = useState(true);
  const update = (setter) => (value) => {
    setter(value);
    setPage(0);
    choose(null);
  };
  const [zoom, setZoom] = useState(1);
  const [focused, choose] = useState(null);
  const all = ["", t("IND_ALL")];
  const reset = () => {
    setSex("");
    setRole("");
    setFamily("");
    setDirect("");
    setMesh(null);
    setPage(0);
    setLimit(24);
    setSearch("");
    setLegend(true);
    setZoom(1);
    choose(null);
  };
  const details = useRef(null);
  useEffect(() => {
    if (focused) details.current?.scrollIntoView?.({ block: "nearest" });
  }, [focused]);
  if (!nodes.length)
    return <p className="text-secondary">{t("NO_MATCHING_RESULTS")}</p>;
  const text = search.trim().toLowerCase();
  const filtered = nodes.filter(
    (n) =>
      (!text || (n.name + " " + n.id).toLowerCase().includes(text)) &&
      (!sex || sex === sexOf(n)) &&
      (!role || (role === "?" ? !n.roles.size : n.roles.has(role.slice(1)))) &&
      (!direct || n.relations.length > 0) &&
      (family !== "only" || n.family) &&
      (family !== "hide" || !n.family),
  );
  const size = Math.min(limit, capacity);
  const last = Math.max(0, Math.ceil(filtered.length / size) - 1);
  const current = Math.min(page, last);
  const shown = filtered.slice(current * size, current * size + size);
  const showMesh = !direct && !together && (mesh ?? shown.length <= 12);
  const alpha = roles.find((role) => role.toLowerCase() === "alpha");
  const focus = shown.find((n) => n.id === focused);
  return (
    <>
      <div className={"diagram-tools" + (expanded ? "" : " collapsed")}>
        {compact && (
          <Button
            size="sm"
            variant="outline-secondary"
            aria-expanded={filters}
            onClick={() => showFilters(!filters)}
          >
            <i className="bi bi-funnel me-1" aria-hidden="true" />
            {t("FILTERS")}
            {filtered.length !== nodes.length &&
              " (" + filtered.length + "/" + nodes.length + ")"}
          </Button>
        )}
        <Menu
          label="SEX"
          value={sex}
          set={update(setSex)}
          options={[
            all,
            ...Object.keys(symbol).map((s) => [s, sexLabel(s, t)]),
          ]}
        />
        {network && (
          <>
            <Menu
              label="IND_PARTNER_ROLE"
              value={role}
              set={update(setRole)}
              options={[
                all,
                ["?", t("UNKNOWN")],
                ...roles.map((r) => ["=" + r, r]),
              ]}
            />
            <Menu
              label="IND_FAMILY"
              value={family}
              set={update(setFamily)}
              options={[
                all,
                ["mark", t("IND_HIGHLIGHT")],
                ["only", t("IND_ONLY")],
                ["hide", t("IND_HIDE")],
              ]}
            />
          </>
        )}
        {!together && (
          <Menu
            label="IND_LINKS"
            value={direct}
            set={update(setDirect)}
            options={[
              ["", t("IND_INCLUDE_MEMBERS")],
              ["direct", t("IND_DIRECT")],
            ]}
          />
        )}
        {(search || nodes.length > capacity) && (
          <label className="small">
            {t("SEARCH")}
            <Form.Control
              size="sm"
              type="search"
              value={search}
              onChange={(e) => update(setSearch)(e.target.value)}
            />
          </label>
        )}
        <label className="small">
          {t("IND_NODE_COUNT", { shown: shown.length, total: filtered.length })}
          <Form.Range
            value={Math.min(size, filtered.length) || 1}
            min="1"
            max={Math.max(Math.min(filtered.length, capacity), 1)}
            disabled={filtered.length < 2}
            onChange={(e) => update(setLimit)(Number(e.target.value))}
          />
        </label>
        <ButtonGroup size="sm" className="ms-auto">
          <Button
            variant="outline-secondary"
            aria-label={t("ZOOM_OUT")}
            disabled={zoom <= 0.75}
            onClick={() => setZoom(zoom - 0.25)}
          >
            −
          </Button>
          <Button variant="outline-secondary" onClick={reset}>
            {t("RESET")}
          </Button>
          <Button
            variant="outline-secondary"
            aria-label={t("ZOOM_IN")}
            disabled={zoom >= 2}
            onClick={() => setZoom(zoom + 0.25)}
          >
            +
          </Button>
        </ButtonGroup>
      </div>
      {expanded &&
        !together &&
        !direct &&
        network?.memberships?.some((u) => u.members.length > 1) && (
          <label className="small mb-2">
            <input
              type="checkbox"
              className="form-check-input me-1"
              checked={showMesh}
              onChange={(e) => setMesh(e.target.checked)}
            />
            {t("IND_GROUP_LINKS")}
          </label>
        )}
      {last > 0 && (
        <div className="d-flex justify-content-end align-items-center gap-2 mb-2">
          <span className="small" role="status">
            {t("RECORD_RANGE", {
              first: current * size + 1,
              last: current * size + shown.length,
              total: filtered.length,
            })}
          </span>
          <Button
            size="sm"
            variant="outline-secondary"
            disabled={!current}
            onClick={() => {
              choose(null);
              setPage(current - 1);
            }}
          >
            {t("PREVIOUS")}
          </Button>
          <Button
            size="sm"
            variant="outline-secondary"
            disabled={current === last}
            onClick={() => {
              choose(null);
              setPage(current + 1);
            }}
          >
            {t("NEXT")}
          </Button>
        </div>
      )}
      {shown.length ? (
        <Canvas
          data={data}
          max={together ? nodes[0].sightings.length : 1}
          compact={compact}
          mesh={showMesh}
          shown={shown}
          together={together}
          zoom={zoom}
          focused={focused}
          choose={choose}
          highlight={family === "mark"}
        />
      ) : (
        <p>{t("NO_MATCHING_RESULTS")}</p>
      )}
      <button
        type="button"
        aria-expanded={legend}
        className="btn btn-sm btn-link px-0"
        onClick={() => setLegend(!legend)}
      >
        {t("IND_LEGEND")}
      </button>
      {legend && (
        <div className="d-flex flex-wrap gap-3 small connection-legend">
          {Object.keys(symbol).map((k) => (
            <span className={k} key={k}>
              {symbol[k]} {sexLabel(k, t)}
            </span>
          ))}
          {alpha && <span>α {alpha}</span>}
          {together ? (
            <span className="edge-legend">{t("IND_SHARED")}</span>
          ) : (
            <>
              <span className="edge-legend">{t("IND_DIRECT")}</span>
              {["maternal", "paternal"]
                .filter((type) => nodes.some((n) => edgeType(n) === type))
                .map((type) => (
                  <span key={type} className={"edge-legend " + type}>
                    {t(type === "maternal" ? "IND_MATERNAL" : "IND_PATERNAL")}
                  </span>
                ))}
              <span className="edge-legend unit">{t("IND_SHARED_UNIT")}</span>
            </>
          )}
        </div>
      )}
      <div aria-live="polite">
        {focus && (
          <div className="connection-detail mt-3" ref={details}>
            <a href={individualUrl(focus.id)} className="fw-semibold">
              {focus.name}
            </a>
            <span className="record-id ms-3">{focus.id}</span>
            {explore && (
              <Button
                size="sm"
                variant="link"
                className="record-edit"
                onClick={() => explore(focus)}
              >
                {t("IND_EXPLORE", { name: focus.name })}
              </Button>
            )}
            {together && (
              <SharedSightings
                key={focus.id}
                peer={focus}
                researcher={data.researcher}
                summary={t("IND_SHARED_LABEL", {
                  count: focus.sightings.length,
                })}
              />
            )}
            {focus.relations.map((r) => (
              <div key={r.id}>
                {r.type} · {r.role || data.displayName}{" "}
                {directionArrow(r.direction)} {r.partnerRole || focus.name}
              </div>
            ))}
            {focus.groups.size > 0 && (
              <div>
                {t("IND_SHARED_UNIT")} · {[...focus.groups].join(", ")}
              </div>
            )}
          </div>
        )}
      </div>
    </>
  );
}
