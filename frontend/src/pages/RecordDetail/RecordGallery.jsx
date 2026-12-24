import React, { useMemo, useState } from "react";
import { Modal } from "react-bootstrap";
import PropTypes from "prop-types";
import { Panel, encounterUrl, safeUrl, useLabels } from "./RecordLayout";

export default function RecordGallery({ photos = [], action }) {
  const t = useLabels();
  const [position, setPosition] = useState(0);
  const [expanded, setExpanded] = useState(false);
  const [broken, setBroken] = useState(() => new Set());
  const items = useMemo(
    () => photos.filter((item) => safeUrl(item.url) && !broken.has(item.url)),
    [photos, broken],
  );
  const index = Math.min(position, items.length - 1);
  const photo = items[index];
  const select = (offset) =>
    setPosition((index + items.length + offset) % items.length);
  function renderPhoto(large) {
    const label = t("RECORD_PHOTO", { number: index + 1, total: items.length });
    const img = (
      <img
        src={photo.url}
        key={photo.url}
        alt={label}
        onError={() => setBroken((prev) => new Set(prev).add(photo.url))}
      />
    );
    return (
      <figure
        className="m-0"
        onKeyDown={(event) => {
          if (event.key === "ArrowRight") select(1);
          if (event.key === "ArrowLeft") select(-1);
        }}
      >
        <div className={`record-photo ${large ? "record-photo-large" : ""}`}>
          {large ? (
            img
          ) : (
            <button
              type="button"
              className="record-enlarge"
              aria-label={t("RECORD_VIEW_IMAGE")}
              onClick={() => setExpanded(true)}
            >
              {img}
            </button>
          )}
          {items.length > 1 &&
            [-1, 1].map((step) => (
              <button
                key={step}
                type="button"
                className={`record-step ${step > 0 ? "end-0" : "start-0"}`}
                aria-label={t(step > 0 ? "NEXT" : "PREVIOUS")}
                onClick={() => select(step)}
              >
                <i
                  className={`bi bi-chevron-${step > 0 ? "right" : "left"}`}
                  aria-hidden="true"
                />
              </button>
            ))}
        </div>
        <figcaption
          className="mt-2 d-flex justify-content-between small"
          aria-live="polite"
        >
          {label}
          <a href={encounterUrl(photo.encounterId)}>
            {t("VIEW_ENCOUNTER")}{" "}
            <i className="bi bi-arrow-up-right" aria-hidden="true" />
          </a>
        </figcaption>
      </figure>
    );
  }
  return (
    <Panel title="IMAGES" icon="images" action={action}>
      {photo ? (
        <>
          {renderPhoto(false)}
          {expanded && (
            <Modal
              size="xl"
              show
              centered
              onHide={() => setExpanded(false)}
              aria-label={t("IMAGES")}
            >
              <Modal.Header closeButton closeLabel={t("CLOSE")}>
                {t("IMAGES")}
              </Modal.Header>
              <Modal.Body>{renderPhoto(true)}</Modal.Body>
            </Modal>
          )}
        </>
      ) : (
        <p className="text-secondary">{t("NO_IMAGE_AVAILABLE")}</p>
      )}
    </Panel>
  );
}
RecordGallery.propTypes = { photos: PropTypes.array, action: PropTypes.node };
