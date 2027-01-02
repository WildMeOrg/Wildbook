import React from "react";
import { useLabels } from "../RecordDetail/RecordLayout";

export function Icon({ name }) {
  return <i className={"bi bi-" + name} aria-hidden="true" />;
}

export function IconButton({ icon, label, className = "", ...props }) {
  return (
    <button
      type="button"
      className={"individual-tool " + className}
      aria-label={label}
      title={label}
      {...props}
    >
      <Icon name={icon} />
    </button>
  );
}

const icons = {
  table: ["IND_TABLE", "table"],
  gallery: ["GALLERY_VIEW", "image"],
  map: ["MAP", "map"],
  diagram: ["IND_GRAPH", "diagram-3"],
};

export default function ViewSwitch({
  modes,
  view,
  choose,
  label,
  captions = false,
}) {
  const t = useLabels();
  return (
    <div className="individual-switch" role="group" aria-label={label}>
      {modes.map((mode) => {
        const [key, icon] = icons[mode];
        return (
          <button
            type="button"
            className="individual-tool"
            key={mode}
            aria-label={t(key)}
            title={t(key)}
            aria-pressed={view === mode}
            onClick={() => choose(mode)}
          >
            <Icon name={icon} />
            {captions && <span>{t(key)}</span>}
          </button>
        );
      })}
    </div>
  );
}
