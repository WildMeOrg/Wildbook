import React, { useEffect, useRef } from "react";
import { FormattedMessage } from "react-intl";
import { encounterUrl, occurrenceUrl } from "../utils/recordUrls";

export default function AnnotationSuccessful({
  encounterId,
  rect,
  imageData,
  occurrenceId,
  annotationId,
}) {
  const canvasRef = useRef(null);
  const imgRef = useRef(null);

  useEffect(() => {
    const canvas = canvasRef.current;
    const img = imgRef.current;
    if (!canvas || !img || !rect) return;
    const draw = () => {
      if (!img.naturalWidth || !img.clientWidth || !img.clientHeight) return;
      const context = canvas.getContext("2d");
      if (!context) return;
      const scaleX = img.clientWidth / (imageData.width || img.naturalWidth);
      const scaleY = img.clientHeight / (imageData.height || img.naturalHeight);
      canvas.width = img.clientWidth;
      canvas.height = img.clientHeight;
      const width = rect.width * scaleX;
      const height = rect.height * scaleY;
      context.strokeStyle = "red";
      context.lineWidth = 2;
      context.translate(
        rect.x * scaleX + width / 2,
        rect.y * scaleY + height / 2,
      );
      context.rotate(rect.rotation || 0);
      context.strokeRect(-width / 2, -height / 2, width, height);
    };
    if (img.complete) draw();
    img.addEventListener("load", draw);
    return () => img.removeEventListener("load", draw);
  }, [rect, imageData]);

  return (
    <div className="annotation-successful mt-5">
      <h2>
        <FormattedMessage id="ANNOTATION_SAVED" />
      </h2>
      <div className="mt-3">
        <FormattedMessage id="ANNOTATION_SAVED_DESC" />
      </div>
      <div className="mt-3">
        <FormattedMessage id="ENCOUNTER_ID" />
        {": "}
        <a href={encounterUrl(encounterId)}>{encounterId}</a>
      </div>
      {occurrenceId && (
        <a
          className="d-inline-block mt-2"
          href={
            occurrenceUrl(occurrenceId) +
            (annotationId
              ? "&annotationId=" +
                encodeURIComponent(annotationId) +
                (encounterId
                  ? "&encounterId=" + encodeURIComponent(encounterId)
                  : "")
              : "")
          }
        >
          <FormattedMessage id="OCCURRENCE_VIEW" />
        </a>
      )}
      {imageData?.url ? (
        <div
          className="image-container mt-3 position-relative"
          style={{ width: "500px", maxWidth: "100%" }}
        >
          <img
            ref={imgRef}
            className="d-block w-100"
            src={imageData.url}
            alt={imageData.userFilename || encounterId}
          />
          <canvas
            aria-hidden="true"
            ref={canvasRef}
            className="position-absolute top-0 start-0 w-100 h-100"
            style={{ pointerEvents: "none" }}
          />
        </div>
      ) : (
        <p className="mt-3">
          <FormattedMessage id="NO_IMAGE_AVAILABLE" />
        </p>
      )}
      <div className="mt-3 mb-5">
        <FormattedMessage id="CONTACT_MESSAGE" />
        <a href="https://community.wildme.org/">community.wildme.org</a>
      </div>
    </div>
  );
}
