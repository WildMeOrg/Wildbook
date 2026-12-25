import React, { useEffect, useId, useRef, useState } from "react";
import { Modal } from "react-bootstrap";
import { safeUrl, useLabels } from "../RecordDetail/RecordLayout";
import {
  boxesIn,
  editUrl,
  isDetecting,
  photoKey,
  upright,
} from "./sightingPhotos";

const WINDOW = 8;

function Overlay({ size, boxes, active, select, rowById, thumbnail }) {
  const t = useLabels();
  if (!boxes.length) return null;
  return (
    <svg
      className="sighting-overlay"
      viewBox={"0 0 " + size.width + " " + size.height}
      role={thumbnail ? undefined : "group"}
      aria-hidden={thumbnail || undefined}
      aria-label={thumbnail ? undefined : t("ANNOTATIONS")}
    >
      <svg width={size.width} height={size.height} overflow="hidden">
        {boxes
          .map((box, i) => ({ box, i }))
          // Paint smaller animals last so a surrounding box cannot catch their clicks.
          .sort(
            (a, b) => b.box.width * b.box.height - a.box.width * a.box.height,
          )
          .map(({ box, i }) => {
            const { x, y, width, height, theta = 0, encounterId, id } = box;
            const selected =
              active?.id === id && active.encounterId === encounterId;
            const row = rowById.get(encounterId);
            const label = [
              row?.individualName || row?.individualId,
              encounterId,
            ]
              .filter(Boolean)
              .join(" · ");
            const choose = () => select(box);
            return (
              <rect
                key={id + "-" + encounterId}
                className={selected ? "selected-box" : ""}
                x={x}
                y={y}
                width={width}
                height={height}
                transform={
                  "rotate(" +
                  [(theta * 180) / Math.PI, x + width / 2, y + height / 2].join(
                    " ",
                  ) +
                  ")"
                }
                vectorEffect="non-scaling-stroke"
                {...(!thumbnail && {
                  role: "button",
                  tabIndex:
                    boxes.length <= WINDOW || selected || (!active && !i)
                      ? 0
                      : -1,
                  "aria-description":
                    boxes.length > WINDOW
                      ? t("OCCURRENCE_BOX_KEYS")
                      : undefined,
                  "data-index": i,
                  "aria-label":
                    t("ANNOTATIONS") + " " + (i + 1) + " · " + label,
                  "aria-pressed": selected,
                  onClick: choose,
                  onKeyDown: (event) => {
                    if (event.key === "Enter" || event.key === " ") {
                      event.preventDefault();
                      choose();
                    } else if (
                      event.key === "ArrowUp" ||
                      event.key === "ArrowDown"
                    ) {
                      event.preventDefault();
                      const next =
                        (i +
                          boxes.length +
                          (event.key === "ArrowUp" ? -1 : 1)) %
                        boxes.length;
                      event.currentTarget.parentNode
                        .querySelector('[data-index="' + next + '"]')
                        ?.focus();
                    }
                  },
                })}
              >
                {!thumbnail && <title>{label}</title>}
              </rect>
            );
          })}
      </svg>
    </svg>
  );
}

function Image({
  occurrenceId,
  photo,
  status,
  selection,
  rowById,
  select,
  show,
  thumbnail = false,
}) {
  const t = useLabels();
  const url = safeUrl(photo.url);
  const [natural, setNatural] = useState(null);
  const [failed, setFailed] = useState(false);
  const size = upright(photo, natural);
  const boxes = boxesIn(photo, size);
  const selected = boxes.filter((item) => item.encounterId === selection.id);
  const active =
    selected.find((item) => item.id === selection.boxId) || selected[0];
  const row = rowById.get(selection.id);
  const annotate =
    !thumbnail && photo.canAnnotate && row && !isDetecting(photo);
  if (!url || failed)
    return (
      <span className="sighting-missing-image">
        <i className="bi bi-image" aria-hidden="true" />
        {!thumbnail &&
          t(photo.previewPending ? "LOADING_IMAGE" : "NO_IMAGE_AVAILABLE")}
      </span>
    );
  return (
    <>
      <span className="sighting-image">
        <img
          src={url}
          alt={thumbnail ? "" : photo.filename || status}
          loading={thumbnail ? "lazy" : "eager"}
          decoding="async"
          onError={() => setFailed(true)}
          onLoad={(event) => {
            const { naturalWidth, naturalHeight } = event.currentTarget;
            if (naturalWidth && naturalHeight)
              setNatural({ width: naturalWidth, height: naturalHeight });
          }}
        />
        {show && (
          <Overlay
            size={size}
            boxes={boxes}
            thumbnail={thumbnail}
            rowById={rowById}
            active={active}
            select={select}
          />
        )}
      </span>
      {!thumbnail && !size && (annotate || (show && !!photo.boxes?.length)) && (
        <span className="sighting-unaligned" role="status">
          {t("OCCURRENCE_UNKNOWN_SIZE")}
        </span>
      )}
      {annotate && size && (
        <div className="sighting-annotate">
          {active && show && (
            <a
              href={editUrl(photo, active, row, occurrenceId)}
              title={t("EDIT_ANNOTATION")}
              aria-label={t("EDIT_ANNOTATION")}
            >
              <i className="bi bi-pencil" aria-hidden="true" />
            </a>
          )}
          <a
            href={
              "/react/manual-annotation?" +
              new URLSearchParams({
                encounterId: selection.id,
                assetId: photo.assetId,
                occurrenceId,
              })
            }
            title={t("ADD_ANNOTATION")}
            aria-label={t("ADD_ANNOTATION")}
          >
            <i className="bi bi-bounding-box" aria-hidden="true" />
          </a>
        </div>
      )}
    </>
  );
}

function PhotoNumber({ index, count, choose, status }) {
  const t = useLabels();
  const [draft, setDraft] = useState(null);
  useEffect(() => setDraft(null), [index]);
  if (count <= WINDOW)
    return (
      <span role="status" aria-label={status}>
        {index + 1}/{count}
      </span>
    );
  return (
    <form
      onSubmit={(event) => {
        event.preventDefault();
        const number = Number(draft);
        event.currentTarget.elements.photoNumber.focus();
        if (Number.isInteger(number) && number >= 1 && number <= count)
          choose(number - 1);
        setDraft(null);
      }}
      className="d-flex align-items-center gap-1"
    >
      <input
        type="number"
        name="photoNumber"
        className="form-control form-control-sm"
        min="1"
        max={count}
        required
        style={{ width: String(count).length + 6 + "ch" }}
        aria-label={t("OCCURRENCE_JUMP")}
        value={draft ?? index + 1}
        onFocus={(e) => e.target.select()}
        onChange={(e) => setDraft(e.target.value)}
      />
      <span aria-hidden="true">/{count}</span>
      <span role="status" className="visually-hidden">
        {status}
      </span>
      {draft !== null && (
        <button type="submit" aria-label={t("OCCURRENCE_JUMP")}>
          <i className="bi bi-check2" aria-hidden="true" />
        </button>
      )}
    </form>
  );
}

function Keywords({ keywords }) {
  const t = useLabels();
  if (!keywords?.length) return null;
  return (
    <details
      className="sighting-keywords"
      onBlur={(event) => {
        if (!event.currentTarget.contains(event.relatedTarget))
          event.currentTarget.open = false;
      }}
      onKeyDown={(event) => {
        if (event.key === "Escape" && event.currentTarget.open) {
          event.stopPropagation();
          event.currentTarget.querySelector("summary").focus();
          event.currentTarget.open = false;
        }
      }}
    >
      <summary>{t("OCCURRENCE_KEYWORDS", { count: keywords.length })}</summary>
      <ul
        tabIndex={0}
        aria-label={t("OCCURRENCE_KEYWORDS", { count: keywords.length })}
      >
        {keywords.map((label) => (
          <li key={label}>{label}</li>
        ))}
      </ul>
    </details>
  );
}

function Thumbnails({ index, photos, choose, rowById, selection, show }) {
  const t = useLabels();
  const start = index - (index % WINDOW);
  const strip = useRef();
  const moveFocus = useRef(false);
  useEffect(() => {
    const parent = strip.current;
    const item = parent?.querySelector("[aria-current=true]");
    if (item && moveFocus.current) {
      item.focus({ preventScroll: true });
      moveFocus.current = false;
    }
    if (item && parent.scrollWidth > parent.clientWidth)
      parent.scrollLeft =
        item.offsetLeft - (parent.clientWidth - item.offsetWidth) / 2;
  }, [index]);
  return (
    <div
      ref={strip}
      className="sighting-thumbs"
      onKeyDown={(event) => {
        moveFocus.current =
          !event.altKey &&
          !event.ctrlKey &&
          !event.metaKey &&
          (event.key === "ArrowLeft" || event.key === "ArrowRight");
      }}
    >
      {photos.slice(start, start + WINDOW).map((photo, j) => (
        <button
          type="button"
          key={photoKey(photo)}
          aria-current={start + j === index || undefined}
          aria-label={t("RECORD_PHOTO", {
            number: start + j + 1,
            total: photos.length,
          })}
          title={photo.filename}
          onClick={() => choose(start + j)}
        >
          <Image
            key={photo.url}
            thumbnail
            photo={photo}
            selection={selection}
            rowById={rowById}
            show={show}
          />
        </button>
      ))}
    </div>
  );
}

export default function SightingMedia({
  occurrenceId,
  index,
  photos,
  choose,
  select,
  rowById,
  selection,
}) {
  const t = useLabels();
  const [show, setShow] = useState(true);
  const [expanded, setExpanded] = useState(false);
  const labelId = useId();
  const count = photos.length;
  const photo = photos[index];
  const status = t("RECORD_PHOTO", { number: index + 1, total: count });
  const step = (delta) => choose((index + count + delta) % count);
  const keyboard = (event) => {
    if (
      count < 2 ||
      event.altKey ||
      event.ctrlKey ||
      event.metaKey ||
      event.target.closest("input")
    )
      return;
    if (event.key === "ArrowRight" || event.key === "ArrowLeft") {
      event.preventDefault();
      event.target.closest(".sighting-stage")?.focus({ preventScroll: true });
      step(event.key === "ArrowRight" ? 1 : -1);
    }
  };
  const render = (large) => (
    <div className={"sighting-media" + (large ? " sighting-large" : "")}>
      <div className="sighting-filename">
        <span>{photo.filename || status}</span>
        <Keywords key={photoKey(photo)} keywords={photo.keywords} />
      </div>
      <div
        className="sighting-stage"
        tabIndex={-1}
        role="group"
        aria-label={status}
      >
        <Image
          occurrenceId={occurrenceId}
          key={photoKey(photo) + ":" + photo.url}
          photo={photo}
          selection={selection}
          status={status}
          rowById={rowById}
          select={select}
          show={show}
        />
        <div className="sighting-tools">
          {!!photo.boxes?.length && (
            <button
              type="button"
              aria-pressed={show}
              aria-label={t("SHOW_ANNOTATIONS")}
              title={t("SHOW_ANNOTATIONS")}
              onClick={() => setShow(!show)}
            >
              <i
                className={show ? "bi bi-eye" : "bi bi-eye-slash"}
                aria-hidden="true"
              />
            </button>
          )}
          {!large && safeUrl(photo.url) && (
            <button
              type="button"
              aria-label={t("RECORD_VIEW_IMAGE")}
              title={t("RECORD_VIEW_IMAGE")}
              onClick={() => setExpanded(true)}
            >
              <i className="bi bi-arrows-fullscreen" aria-hidden="true" />
            </button>
          )}
        </div>
      </div>
      {count > 1 && (
        <div className="sighting-navigation" dir="ltr">
          <Thumbnails
            index={index}
            photos={photos}
            choose={choose}
            rowById={rowById}
            selection={selection}
            show={show}
          />
          <div className="sighting-pager">
            <button
              type="button"
              aria-label={t("PREVIOUS") + " " + t("IMAGES")}
              onClick={() => step(-1)}
            >
              <i className="bi bi-chevron-left" aria-hidden="true" />
            </button>
            <PhotoNumber
              index={index}
              count={count}
              choose={choose}
              status={status}
            />
            <button
              type="button"
              aria-label={t("NEXT") + " " + t("IMAGES")}
              onClick={() => step(1)}
            >
              <i className="bi bi-chevron-right" aria-hidden="true" />
            </button>
          </div>
        </div>
      )}
    </div>
  );
  // Dialog events bubble through the React portal. This also handles arrows
  // before the researcher has tabbed from the modal into the image controls.
  return (
    <div onKeyDown={keyboard}>
      {render(false)}
      {expanded && (
        <Modal
          show
          centered
          size="xl"
          fullscreen="sm-down"
          aria-labelledby={labelId}
          onHide={() => setExpanded(false)}
        >
          <Modal.Header closeButton closeLabel={t("CLOSE")}>
            <Modal.Title id={labelId}>{status}</Modal.Title>
          </Modal.Header>
          <Modal.Body>{render(true)}</Modal.Body>
        </Modal>
      )}
    </div>
  );
}
