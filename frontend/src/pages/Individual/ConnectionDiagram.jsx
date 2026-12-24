import React, { useId, useMemo, useState } from "react";
import { Button, ButtonGroup, Form } from "react-bootstrap";
import {
  individualUrl,
  sexLabel,
  useLabels,
} from "../RecordDetail/RecordLayout";
import useCompactDiagram from "./useCompactDiagram";

const sexOf = (node) =>
  ["female", "male"].includes(node.sex?.toLowerCase())
    ? node.sex.toLowerCase()
    : "unknown";
const symbol = { male: "♂", female: "♀", unknown: "?" };
const short = (label, n) =>
  label?.length > n ? label.slice(0, n - 1) + "…" : label;
const isFamily = (rel) =>
  ["family", "familial", "maternal", "paternal"].includes(
    rel.type?.toLowerCase(),
  ) ||
  [rel.role, rel.partnerRole].some((role) =>
    ["mother", "father", "calf"].includes(role?.toLowerCase()),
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

function Canvas({
  data,
  shown,
  together,
  zoom,
  choose,
  focused,
  highlight,
  max,
}) {
  const t = useLabels();
  const id = useId().replace(/:/g, "");
  const compact = useCompactDiagram();
  const height = compact
    ? 90 + shown.length * 64
    : Math.max(220, Math.ceil(shown.length / 2) * 68 + 30);
  const y0 = compact ? 40 : height / 2;
  return (
    <div className="record-plot-frame connection-frame">
      <svg
        className="connection-canvas"
        viewBox={`0 0 ${compact ? 308 : 820} ${height}`}
        style={{
          width: `${zoom * 100}%`,
          maxWidth: compact ? 400 * zoom : undefined,
        }}
        role="group"
        aria-label={t("IND_DIAGRAM")}
      >
        <defs>
          <marker
            id={id}
            viewBox="0 0 10 10"
            refX="8"
            refY="5"
            markerWidth="5"
            markerHeight="5"
            orient="auto-start-reverse"
          >
            <path d="M0 0 L10 5 L0 10 Z" fill="var(--record-link)" />
          </marker>
        </defs>
        {shown.map((peer, i) => {
          const left = i % 2 === 0;
          const sideCount = left
            ? Math.ceil(shown.length / 2)
            : Math.floor(shown.length / 2);
          const y = compact
            ? 112 + i * 64
            : y0 + (Math.floor(i / 2) - (sideCount - 1) / 2) * 68;
          const x = compact ? 88 : left ? 218 : 602;
          const origin = compact ? 80 : left ? 336 : 484;
          const bend = compact
            ? 34 - (48 * i) / shown.length
            : left
              ? 277
              : 543;
          const stroke = together ? 1 + (5 * peer.sightings.length) / max : 2;
          const unit = !together && !peer.relations.length;
          const arrows = together ? [] : peer.relations.map((r) => r.direction);
          const detail = together
            ? t("IND_SHARED_LABEL", { count: peer.sightings.length })
            : (unit
                ? Array.from(peer.groups)
                : peer.relations.map((r) => r.type)
              ).join(", ");
          const selected = focused === peer.id;
          const emphasis = highlight && peer.family;
          return (
            <g key={peer.id}>
              <path
                d={`M${origin},${y0} C${bend},${y0} ${bend},${y} ${x},${y}`}
                className={
                  "connection-edge" +
                  (unit ? " unit" : "") +
                  (selected ? " active" : "")
                }
                strokeWidth={stroke}
                markerStart={arrows.includes("in") ? `url(#${id})` : undefined}
                markerEnd={arrows.includes("out") ? `url(#${id})` : undefined}
              />
              <g
                role="button"
                tabIndex="0"
                aria-pressed={selected}
                aria-label={peer.name + " · " + detail + " · " + peer.id}
                className={"connection-node" + (emphasis ? " emphasis" : "")}
                transform={`translate(${compact ? x : left ? 18 : 602},${y - 25})`}
                onClick={() => choose(selected ? null : peer.id)}
                onKeyDown={(e) => {
                  if (e.key === "Enter" || e.key === " ") {
                    e.preventDefault();
                    choose(selected ? null : peer.id);
                  }
                }}
              >
                <title>
                  {peer.name} · {peer.id} · {detail}
                </title>
                <rect width="200" height="50" rx="10" />
                <circle cx="24" cy="25" r="14" className={sexOf(peer)} />
                <text
                  textAnchor="middle"
                  x="24"
                  y="31"
                  fontSize="17"
                  fill="white"
                >
                  {symbol[sexOf(peer)]}
                </text>
                <text x="46" y="21" className="connection-name">
                  {short(peer.name, 18)}
                </text>
                <text x="46" y="39" className="connection-label">
                  {short(detail, 22)}
                </text>
              </g>
            </g>
          );
        })}
        <g
          transform={`translate(${compact ? 80 : 336},${y0 - 28})`}
          className="connection-focal"
          aria-label={data.displayName}
        >
          <rect width="148" height="56" rx="28" />
          <text textAnchor="middle" x="74" y="23" fill="white" fontSize="12">
            {t("RECORD_INDIVIDUAL")}
          </text>
          <text textAnchor="middle" x="74" y="42" fill="white" fontWeight="600">
            {short(data.displayName, 15)}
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
  const [limit, setLimit] = useState(12);
  const [zoom, setZoom] = useState(1);
  const [focused, choose] = useState(null);
  const all = ["", t("IND_ALL")];
  const reset = () => {
    setSex("");
    setRole("");
    setFamily("");
    setDirect("");
    setLimit(12);
    setZoom(1);
    choose(null);
  };
  if (!nodes.length)
    return <p className="text-secondary">{t("NO_MATCHING_RESULTS")}</p>;
  const filtered = nodes.filter(
    (n) =>
      (!sex || sex === sexOf(n)) &&
      (!role || (role === "?" ? !n.roles.size : n.roles.has(role.slice(1)))) &&
      (!direct || n.relations.length > 0) &&
      (family !== "only" || n.family) &&
      (family !== "hide" || !n.family),
  );
  const shown = filtered.slice(0, limit);
  const focus = shown.find((n) => n.id === focused);
  return (
    <>
      <div className="d-flex flex-wrap gap-3 align-items-end mb-3">
        <Menu
          label="SEX"
          value={sex}
          set={setSex}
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
              set={setRole}
              options={[
                all,
                ["?", t("UNKNOWN")],
                ...roles.map((r) => ["=" + r, r]),
              ]}
            />
            <Menu
              label="IND_FAMILY"
              value={family}
              set={setFamily}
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
            set={setDirect}
            options={[
              ["", t("IND_INCLUDE_MEMBERS")],
              ["direct", t("IND_DIRECT")],
            ]}
          />
        )}
        <label className="small">
          {t("IND_NODE_COUNT", { shown: shown.length, total: filtered.length })}
          <Form.Range
            value={shown.length || 1}
            min="1"
            max={Math.max(filtered.length, 1)}
            disabled={filtered.length < 2}
            onChange={(e) => setLimit(Number(e.target.value))}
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
      {shown.length ? (
        <Canvas
          data={data}
          max={together ? nodes[0].sightings.length : 1}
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
      <div className="d-flex flex-wrap gap-3 small mt-2">
        {Object.keys(symbol).map((k) => (
          <span key={k}>
            {symbol[k]} {sexLabel(k, t)}
          </span>
        ))}
        {!together && (
          <>
            <span className="edge-legend">{t("IND_DIRECT")}</span>
            <span className="edge-legend unit">{t("IND_SHARED_UNIT")}</span>
          </>
        )}
      </div>
      <div aria-live="polite">
        {focus && (
          <div className="connection-detail mt-3">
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
              <div>
                {t("IND_SHARED_LABEL", { count: focus.sightings.length })}
              </div>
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
