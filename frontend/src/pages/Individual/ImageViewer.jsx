import React, {
  useContext,
  useEffect,
  useId,
  useLayoutEffect,
  useRef,
  useState,
} from "react";
import { Button, Form, Modal } from "react-bootstrap";
import {
  DetailScope,
  encounterUrl,
  individualUrl,
  LoadState,
  RefreshWarning,
  temporaryFailure,
  occurrenceUrl,
  safeUrl,
  useDetail,
  useLabels,
} from "../RecordDetail/RecordLayout";
import { Icon, IconButton } from "./ViewSwitch";

// Keep the whole animal in a 4:3 thumbnail if a centered crop would
// clip its bounding box. A rotated box needs a larger enclosing rectangle.
function clipsAnnotation({ width, height, boxes }) {
  if (!boxes?.length || !(width > 0 && height > 0)) return false;
  const insetX = Math.max(0, (width - (height * 4) / 3) / 2);
  const insetY = Math.max(0, (height - (width * 3) / 4) / 2);
  return boxes.some((b) => {
    const cos = Math.abs(Math.cos(b.theta || 0)),
      sin = Math.abs(Math.sin(b.theta || 0));
    const halfW = (cos * b.width + sin * b.height) / 2;
    const halfH = (cos * b.height + sin * b.width) / 2;
    const x = b.x + b.width / 2,
      y = b.y + b.height / 2;
    return (
      x - halfW < insetX ||
      y - halfH < insetY ||
      x + halfW > width - insetX ||
      y + halfH > height - insetY
    );
  });
}

// The viewBox is in upright source pixels. Keep the SVG's aspect ratio
// and cropping identical to the image, including the letterboxing in the viewer.
export function Picture({ photo, boxes, crop = false, alt = "" }) {
  const t = useLabels();
  const src = safeUrl(photo.url);
  const cover = crop && !(boxes && clipsAnnotation(photo));
  const [broken, setBroken] = useState();
  if (!src || src === broken)
    return (
      <span
        className="picture-missing"
        role="img"
        aria-label={t("NO_IMAGE_AVAILABLE")}
      >
        <Icon name="image" />
      </span>
    );
  return (
    <>
      <img
        src={src}
        style={{ objectFit: cover ? "cover" : "contain" }}
        alt={alt}
        draggable={false}
        loading={crop ? "lazy" : "eager"}
        onError={() => setBroken(src)}
      />
      {boxes &&
        !!photo.boxes?.length &&
        photo.width > 0 &&
        photo.height > 0 && (
          <svg
            aria-hidden="true"
            className="individual-boxes"
            viewBox={"0 0 " + photo.width + " " + photo.height}
            preserveAspectRatio={"xMidYMid " + (cover ? "slice" : "meet")}
          >
            <svg width={photo.width} height={photo.height} overflow="hidden">
              {photo.boxes.map(({ x, y, width, height, theta }, i) => (
                <rect
                  key={i}
                  x={x}
                  y={y}
                  width={width}
                  height={height}
                  transform={
                    "rotate(" +
                    ((theta || 0) * 180) / Math.PI +
                    " " +
                    (x + width / 2) +
                    " " +
                    (y + height / 2) +
                    ")"
                  }
                  vectorEffect="non-scaling-stroke"
                />
              ))}
            </svg>
          </svg>
        )}
    </>
  );
}

function PhotoStage({ photo, boxes, zoom, title }) {
  const stage = useRef(null);
  useLayoutEffect(() => {
    const node = stage.current;
    node.scrollLeft = (node.scrollWidth - node.clientWidth) / 2;
    node.scrollTop = (node.scrollHeight - node.clientHeight) / 2;
  }, [zoom]);
  const move = (e) => {
    const el = e.currentTarget;
    if (el.hasPointerCapture(e.pointerId)) {
      el.scrollLeft -= e.movementX;
      el.scrollTop -= e.movementY;
    }
  };
  return (
    <div
      className={"image-stage" + (zoom > 1 ? " enlarged" : "")}
      ref={stage}
      onPointerDown={(e) => {
        if (zoom > 1 && e.pointerType === "mouse")
          e.currentTarget.setPointerCapture(e.pointerId);
      }}
      onPointerMove={move}
      tabIndex={zoom > 1 ? 0 : undefined}
    >
      <div style={{ width: zoom * 100 + "%", height: zoom * 100 + "%" }}>
        <Picture photo={photo} boxes={boxes} alt={title} />
      </div>
    </div>
  );
}

function Tags({ photo, save, busy, draft, edit }) {
  const t = useLabels();
  if (!photo.tags) return null;
  const update = (tag, add) => save(photo, { operation: "tag", tag, add });
  return (
    <>
      <div className="individual-tags">
        {photo.tags.map((tag) => (
          <span key={tag.name}>
            {tag.name}
            {tag.editable && (
              <IconButton
                icon="x-lg"
                disabled={busy}
                label={t("RECORD_REMOVE") + " " + tag.name}
                onClick={() => update(tag.name, false)}
              />
            )}
          </span>
        ))}
        {photo.editable && draft === null && (
          <button type="button" onClick={() => edit("")} disabled={busy}>
            <Icon name="plus-lg" /> {t("ADD_TAG")}
          </button>
        )}
      </div>
      {draft !== null && photo.editable && (
        <form
          onSubmit={async (e) => {
            e.preventDefault();
            if (draft.trim() && (await update(draft.trim(), true))) edit(null);
          }}
        >
          <Form.Control
            size="sm"
            required
            autoFocus
            maxLength={120}
            value={draft}
            readOnly={busy}
            aria-label={t("ADD_TAG")}
            onChange={(e) => edit(e.target.value)}
          />
          <div className="text-secondary small my-2">{t("IND_TAG_HELP")}</div>
          <Button
            size="sm"
            variant="outline-secondary"
            disabled={busy}
            onClick={() => edit(null)}
          >
            {t("CANCEL")}
          </Button>{" "}
          <Button size="sm" type="submit" disabled={busy || !draft.trim()}>
            {t("SAVE")}
          </Button>
        </form>
      )}
    </>
  );
}

function Identity({ name, id, href, image, encounter }) {
  const t = useLabels();
  const initials =
    name === t("UNKNOWN") ? "?" : name?.length <= 4 ? name : name?.slice(0, 2);
  return (
    <div className="image-identity">
      <span aria-hidden="true">
        {safeUrl(image) ? (
          <Picture photo={{ url: image }} crop />
        ) : (
          initials || <Icon name="question-lg" />
        )}
      </span>
      <div>
        {encounter ? (
          <strong>
            {t("IND_ENCOUNTER_OF", { name: name || t("UNKNOWN") })}
          </strong>
        ) : (
          <a href={href} title={id}>
            {name || id}
          </a>
        )}
        {encounter ? (
          <div>
            <a className="record-id" href={href}>
              {id}
            </a>
          </div>
        ) : (
          id !== name && <div className="record-id">{id}</div>
        )}
      </div>
    </div>
  );
}

function Details({
  tag,
  data,
  photo,
  boxes,
  showBoxes,
  save,
  busy,
  alert,
  visible,
}) {
  const t = useLabels();
  const field = useId();
  return (
    <aside
      hidden={!visible}
      className="image-details"
      aria-label={t("IND_IMAGE_DETAILS")}
    >
      <div className="image-facts">
        <h2>{t("IND_IMAGE_DETAILS")}</h2>
        <Identity
          encounter
          name={data.displayName}
          id={photo.encounterId}
          href={encounterUrl(photo.encounterId)}
          image={data.portrait?.url}
        />
        {alert}
        <Tags
          key={photo.assetId}
          photo={photo}
          save={save}
          busy={busy}
          {...tag}
        />
        {!!photo.boxes?.length && (
          <Form.Check
            type="switch"
            id={field}
            label={t("SHOW_ANNOTATIONS")}
            checked={boxes}
            onChange={(e) => showBoxes(e.target.checked)}
          />
        )}
        <dl className="individual-facts">
          {photo.locationId && (
            <div>
              <dt>{t("LOCATION_ID")}</dt>
              <dd>
                <a
                  href={
                    "/react/encounter-search?locationID=" +
                    encodeURIComponent(photo.locationId)
                  }
                >
                  {photo.locationId}
                </a>
              </dd>
            </div>
          )}
          <div>
            <dt>{t("FILTER_SIGHTING_DATE")}</dt>
            <dd>{photo.date || "—"}</dd>
          </div>
          {photo.verbatimEventDate && (
            <div>
              <dt>{t("VERBATIM_EVENT_DATE")}</dt>
              <dd>{photo.verbatimEventDate}</dd>
            </div>
          )}
        </dl>
        {!!photo.companions?.length && (
          <>
            <h3>{t("IND_COOCCURRENCES")}</h3>
            {photo.companions.map((p) => (
              <Identity
                key={p.id || p.encounterId}
                name={p.id ? p.name : t("UNKNOWN")}
                id={p.id || p.encounterId}
                href={p.id ? individualUrl(p.id) : encounterUrl(p.encounterId)}
                image={p.image}
              />
            ))}
          </>
        )}
      </div>
      <div className="image-links">
        <a href={encounterUrl(photo.encounterId)}>{t("IND_ENCOUNTER_LINK")}</a>
        {data.researcher && photo.occurrenceId && (
          <a href={occurrenceUrl(photo.occurrenceId)}>
            {t("IND_SIGHTING_LINK")}
          </a>
        )}
      </div>
    </aside>
  );
}

function Filmstrip({ photos, index, select, offset, total, busy }) {
  const t = useLabels();
  const active = useRef(null);
  useEffect(() => {
    active.current?.scrollIntoView?.({ inline: "center", block: "nearest" });
  }, [index, offset]);
  return (
    <div className="image-rail" role="group" aria-label={t("IMAGES")}>
      {photos.map((p, i) => (
        <button
          type="button"
          key={p.assetId}
          disabled={busy}
          ref={index === i ? active : null}
          onClick={() => select(i)}
          aria-pressed={index === i}
          aria-label={t("RECORD_PHOTO", { number: offset + i + 1, total })}
        >
          <Picture photo={p} crop />
        </button>
      ))}
    </div>
  );
}

export default function ImageViewer({
  data,
  endpoint,
  photos,
  index,
  offset,
  total,
  select,
  close,
  busy,
  save,
  alert,
  loading,
}) {
  const t = useLabels();
  const [details, showDetails] = useState(true);
  const [boxes, showBoxes] = useState(true);
  const [zoom, setZoom] = useState(1);
  const [copied, setCopied] = useState(null);
  const scope = useContext(DetailScope);
  const thumb = photos[index];
  const assetId = thumb?.assetId;
  const query = useDetail(
    endpoint,
    {
      id: data.id,
      section: "photo",
      encounterId: thumb?.encounterId,
      assetId,
      // If a directory refresh had to be retried, a newly loaded asset
      // revision also fetches its current tags without another save.
      version: thumb?.assetVersion,
    },
    !!thumb,
  );
  const photo = thumb && query.data?.photo;
  // A relocated asset can temporarily have no visible thumbnail. Keep its
  // unsaved tag through that lookup, scoped to the exact asset and editor.
  const [draft, setDraft] = useState(null);
  const tag = {
    draft: draft?.assetId === assetId ? (draft?.value ?? null) : null,
    edit: (value) => setDraft(value === null ? null : { assetId, value }),
  };
  useEffect(() => {
    if (
      (assetId != null && draft?.assetId !== assetId) ||
      (photo && !photo.editable) ||
      (query.isError && !temporaryFailure(query.error))
    )
      setDraft(null);
  }, [assetId, draft?.assetId, photo, query.isError, query.error]);
  const number = offset + index + 1;
  const title = thumb ? t("RECORD_PHOTO", { number, total }) : t("IMAGES");
  const previous = thumb && number > 1 && !busy;
  const next = thumb && number < total && !busy;
  const url = safeUrl(photo?.url);
  useEffect(() => {
    setZoom(1);
    setCopied(null);
  }, [assetId]);

  const copy = async () => {
    // Share a link that rechecks access; never copy an underlying media URL.
    const href = new URL(
      encounterUrl(photo.encounterId),
      window.location.origin,
    ).href;
    try {
      await navigator.clipboard.writeText(href);
      setCopied(t("IND_LINK_COPIED"));
    } catch {
      setCopied(href);
    }
  };
  useEffect(() => {
    // Initial focus is on the outer modal. Keep listening across filmstrip
    // page boundaries even if a focused thumbnail has just unmounted.
    function keyDown(e) {
      if (
        e.defaultPrevented ||
        e.target.closest?.(
          "input:not([type=checkbox]),textarea,select,.enlarged",
        ) ||
        e.altKey ||
        e.metaKey ||
        e.ctrlKey
      )
        return;
      if (e.key === "ArrowLeft" && previous) {
        e.preventDefault();
        select(index - 1);
      }
      if (e.key === "ArrowRight" && next) {
        e.preventDefault();
        select(index + 1);
      }
    }
    document.addEventListener("keydown", keyDown);
    return () => document.removeEventListener("keydown", keyDown);
  }, [previous, next, index, select]);

  return (
    <Modal
      show
      fullscreen
      onHide={close}
      className="individual-viewer"
      aria-label={title}
    >
      <div className="image-main">
        <div className="image-tools">
          <IconButton
            icon="zoom-in"
            label={t("ZOOM_IN")}
            disabled={!url || zoom >= 4}
            onClick={() => setZoom(zoom + 0.5)}
          />
          <IconButton
            icon="zoom-out"
            label={t("ZOOM_OUT")}
            disabled={zoom <= 1}
            onClick={() => setZoom(zoom - 0.5)}
          />
          {zoom > 1 && (
            <IconButton
              icon="arrows-angle-contract"
              label={t("RESET_ZOOM")}
              onClick={() => setZoom(1)}
            />
          )}
          {!data.anonymous && (
            <IconButton
              icon={boxes ? "eye" : "eye-slash"}
              aria-pressed={boxes}
              label={t("SHOW_ANNOTATIONS")}
              disabled={!photo?.boxes?.length}
              onClick={() => showBoxes(!boxes)}
            />
          )}
          <span aria-live="polite" aria-label={title}>
            {thumb && number + "/" + total}
          </span>
          {data.researcher && url && (
            <a
              className="individual-tool"
              href={url}
              download
              target="_blank"
              rel="noreferrer"
              aria-label={t("IND_DOWNLOAD")}
              title={t("IND_DOWNLOAD")}
            >
              <Icon name="download" />
            </a>
          )}
          <IconButton
            icon="box-arrow-up"
            label={t("IND_COPY_LINK")}
            disabled={!photo}
            onClick={copy}
          />
          <IconButton icon="x-lg" label={t("CLOSE")} onClick={close} />
          <IconButton
            icon="list"
            aria-expanded={details}
            label={t("IND_IMAGE_DETAILS")}
            onClick={() => showDetails(!details)}
          />
        </div>
        {copied && (
          <div role="status" className="image-message">
            {copied}
            <IconButton
              icon="x"
              label={t("CLOSE")}
              onClick={() => setCopied(null)}
            />
          </div>
        )}
        {scope?.profile && <RefreshWarning query={scope.profile} />}
        <RefreshWarning query={query} />
        {!details && alert}
        <div className="image-body">
          <IconButton
            icon="arrow-left"
            label={t("PREVIOUS")}
            aria-disabled={!previous}
            onClick={() => previous && select(index - 1)}
          />
          {photo ? (
            <PhotoStage photo={photo} boxes={boxes} zoom={zoom} title={title} />
          ) : (
            <div className="image-loading">
              {thumb ? (
                <LoadState query={query} />
              ) : (
                loading || t("NO_IMAGE_AVAILABLE")
              )}
            </div>
          )}
          <IconButton
            icon="arrow-right"
            label={t("NEXT")}
            aria-disabled={!next}
            onClick={() => next && select(index + 1)}
          />
        </div>
        <Filmstrip
          photos={photos}
          index={index}
          select={select}
          offset={offset}
          total={total}
          busy={busy}
        />
      </div>
      {/* Preserve an unfinished tag while the viewer hides the details panel. */}
      {photo ? (
        <Details
          tag={tag}
          visible={details}
          data={data}
          photo={photo}
          boxes={boxes}
          showBoxes={showBoxes}
          alert={alert}
          save={(asset, values) => save(asset, values, query.refetch)}
          busy={busy}
        />
      ) : (
        details && <aside className="image-details">{alert}</aside>
      )}
    </Modal>
  );
}
