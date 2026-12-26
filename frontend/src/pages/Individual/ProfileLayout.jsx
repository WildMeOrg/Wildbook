import React, { useLayoutEffect, useRef, useState } from "react";
import PropTypes from "prop-types";
import { encounterUrl, safeUrl, useLabels } from "../RecordDetail/RecordLayout";
import { year } from "./EncounterHistory";
import Gallery from "./Gallery";
import { Picture } from "./ImageViewer";
import { photoPosition, portraitFrame } from "./photoFraming";
import { alternateNames } from "./Profile";
import { Icon, IconButton } from "./ViewSwitch";

function Portrait({
  photo,
  label,
  framing,
  outline,
  preview,
  loaded,
  view,
  focusFull,
}) {
  const frame = useRef(null);
  const [size, resize] = useState(null);
  useLayoutEffect(() => {
    const node = frame.current;
    if (!window.ResizeObserver) return;
    const observer = new window.ResizeObserver(([entry]) => {
      resize(entry.contentRect);
    });
    observer.observe(node);
    return () => observer.disconnect();
  }, []);
  return (
    <button
      ref={frame}
      className="individual-portrait"
      type="button"
      onClick={view}
      aria-label={label}
      aria-haspopup="dialog"
    >
      <span style={photoPosition(framing, size, preview)}>
        <Picture
          photo={photo}
          boxes={outline}
          onLoad={({ currentTarget }) =>
            loaded({
              width: currentTarget.naturalWidth,
              height: currentTarget.naturalHeight,
            })
          }
          onError={() => {
            if (document.activeElement === frame.current) focusFull();
            loaded({ failed: true });
          }}
        />
      </span>
    </button>
  );
}

function Identity({ data, name, open, featured, namesButton }) {
  const t = useLabels();
  const aliases = alternateNames(data);
  const nickname =
    data.allowNicknames &&
    data.names
      .find((item) => item.key === "Nickname")
      ?.values.find((v) => v && v !== name);
  const taxon = data.taxonomy?.value || data.taxonomy?.derived;
  return (
    <div className="individual-title">
      <div className="individual-heading">
        <h1>{name}</h1>
        {nickname && <span>{nickname}</span>}
      </div>
      {featured && taxon && <em>{taxon}</em>}
      <div className="individual-alias">
        {t(aliases.length ? "ALTERNATE_ID" : "INDIVIDUAL_ID")}
        {" · "}
        <button
          ref={namesButton}
          type="button"
          className="individual-link"
          onClick={() => open("names")}
          title={t("IND_NAMES")}
          aria-haspopup="dialog"
        >
          {aliases.length
            ? aliases.slice(0, 3).join(", ") + (aliases.length > 3 ? " …" : "")
            : data.id}
        </button>
      </div>
      {data.partial && (
        <div className="text-secondary small">{t("RECORD_PARTIAL")}</div>
      )}
    </div>
  );
}

function LatestEncounter({ data }) {
  const t = useLabels();
  // The profile returns visible encounters in descending date order. Use
  // the original precision, even when only the year was recorded.
  const latest = data.encounters.find((row) => row.id && year(row));
  if (!latest) return null;
  const location =
    !data.anonymous && !latest.positionRestricted && latest.locationId;
  return (
    <div className="individual-latest">
      <Icon name="calendar3" />
      <div>
        <small>{t("IND_LATEST_VISIBLE")}</small>
        <a href={encounterUrl(latest.id)} title={latest.date}>
          {latest.date.split(" ")[0]}
          {location ? " · " + location : ""}
        </a>
      </div>
    </div>
  );
}

// A tall portrait shares a column with Details so the table and diagrams
// can start near the top. Keep the active tab and sidebar mounted on flips.
export default function ProfileLayout({
  data,
  open,
  pick,
  endpoint,
  refetch,
  children,
}) {
  const t = useLabels();
  const name = data.displayName || data.id;
  const photo = data.portrait;
  const src = safeUrl(photo?.url);
  const fullPhoto = useRef(null);
  const namesButton = useRef(null);
  // All eligible photos can disappear during a permission recheck.
  const focusFull = () => (fullPhoto.current || namesButton.current)?.focus();
  const [viewing, view] = useState(null);
  const [image, loaded] = useState(null);
  const [marked, mark] = useState(null);
  const [right, move] = useState(false);
  const preview = image?.src === src ? image : null;
  const hasPhoto = photo?.assetId != null;
  const framing =
    src && !preview?.failed && hasPhoto
      ? portraitFrame(photo, preview, data.anonymous)
      : null;
  const tall = framing?.shape === "tall";
  const outlined = framing?.canOutline && marked === photo.assetId;
  const show = ({ currentTarget }) =>
    view({ id: photo.assetId, opener: currentTarget });
  const picture = framing && (
    <Portrait
      key={src}
      photo={photo}
      label={t("IND_PROFILE_PHOTO", { name })}
      framing={framing}
      outline={outlined}
      preview={preview}
      loaded={(size) => loaded({ ...size, src })}
      view={show}
      focusFull={focusFull}
    />
  );
  const moveLabel = t(right ? "IND_MOVE_LEFT" : "IND_MOVE_RIGHT");
  return (
    <div
      className="individual-layout"
      data-frame={framing?.shape || "empty"}
      data-right={tall && right}
    >
      <header className="individual-header">
        <div className="individual-overview">
          <Identity
            name={name}
            data={data}
            featured={hasPhoto}
            open={open}
            namesButton={namesButton}
          />
          <LatestEncounter data={data} />
          <div className="individual-photo-actions">
            {hasPhoto && (
              <button
                ref={fullPhoto}
                type="button"
                className="individual-tool"
                onClick={show}
                aria-haspopup="dialog"
              >
                <Icon name="arrows-angle-expand" />
                {t("IND_FULL_PHOTO")}
              </button>
            )}
            {hasPhoto && preview?.failed && (
              <button
                type="button"
                className="individual-tool"
                onClick={() => {
                  focusFull();
                  loaded(null);
                }}
              >
                <Icon name="arrow-clockwise" />
                {t("IND_RETRY_PHOTO")}
              </button>
            )}
            {framing?.canOutline && (
              <button
                type="button"
                className="individual-tool"
                aria-pressed={outlined}
                aria-label={t("IND_OUTLINE")}
                title={t("SHOW_ANNOTATIONS")}
                onClick={() => mark(outlined ? null : photo.assetId)}
              >
                <Icon name="bounding-box" />
                <span>{t("IND_OUTLINE")}</span>
              </button>
            )}
            {tall && (
              <button
                type="button"
                className="individual-tool"
                onClick={() => move(!right)}
                aria-label={moveLabel}
                title={moveLabel}
              >
                <Icon name="arrow-left-right" />
                <span>{moveLabel}</span>
              </button>
            )}
            {data.editable && data.canPickPortrait && (
              <IconButton
                icon="pencil-fill"
                label={t("IND_CHOOSE_PORTRAIT")}
                onClick={pick}
              />
            )}
            {data.showComments && (
              <IconButton
                icon="clock-history"
                label={t("IND_RECORD_HISTORY")}
                aria-haspopup="dialog"
                onClick={() => open("history")}
              />
            )}
          </div>
        </div>
        {picture}
      </header>
      {children}
      {viewing && (
        <Gallery
          endpoint={endpoint}
          data={data}
          refetch={refetch}
          initialPhoto={viewing.id}
          onCloseViewer={() => {
            view(null);
            // Bootstrap restores focus unless the preview failed or changed
            // behind the viewer and its button no longer exists.
            if (!viewing.opener.isConnected) requestAnimationFrame(focusFull);
          }}
        />
      )}
    </div>
  );
}

ProfileLayout.propTypes = {
  data: PropTypes.shape({
    id: PropTypes.string.isRequired,
    names: PropTypes.array.isRequired,
    encounters: PropTypes.array.isRequired,
    portrait: PropTypes.shape({
      assetId: PropTypes.number,
      url: PropTypes.string,
      width: PropTypes.number,
      height: PropTypes.number,
      boxes: PropTypes.array,
    }),
  }).isRequired,
  open: PropTypes.func.isRequired,
  pick: PropTypes.func.isRequired,
  endpoint: PropTypes.string.isRequired,
  refetch: PropTypes.func.isRequired,
  children: PropTypes.node,
};
