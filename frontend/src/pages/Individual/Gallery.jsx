import React, { useEffect, useRef, useState } from "react";
import { Button } from "react-bootstrap";
import {
  LoadState,
  RefreshWarning,
  useLabels,
  useDetail,
  safeUrl,
} from "../RecordDetail/RecordLayout";
import { patchDetail } from "../RecordDetail/EditDialog";
import { Icon, IconButton } from "./ViewSwitch";
import ImageViewer, { Picture } from "./ImageViewer";

function Star({ photo, busy, save }) {
  const t = useLabels();
  if (!photo.editable)
    return photo.representative ? (
      <span
        className="photo-star"
        role="img"
        aria-label={t("IND_REPRESENTATIVE")}
        title={t("IND_REPRESENTATIVE")}
      >
        <Icon name="star-fill" />
      </span>
    ) : null;
  return (
    <IconButton
      className="photo-star"
      aria-pressed={!!photo.representative}
      icon={photo.representative ? "star-fill" : "star"}
      label={t("IND_REPRESENTATIVE")}
      title={
        t(photo.representative ? "IND_UNSTAR" : "IND_STAR") +
        " · " +
        t("IND_STAR_HELP")
      }
      aria-disabled={busy}
      onClick={() =>
        save(photo, { operation: "representative", add: !photo.representative })
      }
    />
  );
}

export default function Gallery({
  data,
  endpoint,
  refetch,
  picking,
  endPick,
  table,
  initialPhoto = null,
  onCloseViewer,
}) {
  const t = useLabels();
  const [page, setRequestedPage] = useState(0);
  const [anchor, seek] = useState(() =>
    initialPhoto != null && !data.photos.some((p) => p.assetId === initialPhoto)
      ? initialPhoto
      : null,
  );
  const setPage = (target) => {
    seek(null);
    setRequestedPage(target);
  };
  const [cursor, setCursor] = useState(initialPhoto);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState();
  const [info, setInfo] = useState(false);
  const remote = page > 0 || anchor != null;
  const query = useDetail(
    endpoint,
    {
      id: data.id,
      section: "gallery",
      page,
      ...(anchor != null && { anchor }),
    },
    remote,
  );
  const result = remote ? query.data : data;
  const photos = result?.photos ?? [];
  const total = result?.photoCount ?? data.photoCount ?? data.photos.length;
  const size = result?.photoPageSize || data.photoPageSize || 24;
  const current = result?.photoPage ?? page;
  const offset = current * size;
  // Keep the selected ID through a refresh. Only a page crossing chooses
  // the first or last item by position on arrival.
  const position =
    cursor === "first"
      ? 0
      : cursor === "last"
        ? photos.length - 1
        : photos.findIndex((p) => p.assetId === cursor);
  const id = photos[position]?.assetId;
  useEffect(() => {
    if (id != null && (cursor === "first" || cursor === "last")) setCursor(id);
  }, [id, cursor]);
  useEffect(() => {
    if (
      result &&
      Number.isInteger(cursor) &&
      position < 0 &&
      anchor !== cursor
    ) {
      // Recheck live permission and find the page that now contains the asset.
      // Only the user's unsaved text survives the lookup, never a cached photo.
      seek(cursor);
    }
  }, [result, cursor, position, anchor]);

  const previousOrder = useRef(data.photoOrder);
  const [reordered, warn] = useState(false);
  const order = result?.photoOrder;
  useEffect(() => {
    if (!order || order === previousOrder.current || busy) return;
    previousOrder.current = order;
    warn(true);
    if (remote && order !== data.photoOrder) refetch({ cancelRefetch: false });
  }, [order, remote, data.photoOrder, refetch, busy]);
  const [jump, setJump] = useState(String(current + 1));
  useEffect(() => setJump(String(current + 1)), [current]);
  const currentTile = useRef(null);
  const heading = useRef(null);
  useEffect(() => {
    if (picking) heading.current?.focus();
  }, [picking]);
  const select = (index) => {
    setError(null);
    if (index < 0) {
      setPage(current - 1);
      setCursor("last");
    } else if (index >= photos.length) {
      setPage(current + 1);
      setCursor("first");
    } else setCursor(photos[index].assetId);
  };
  const save = async (photo, values, refreshPhoto) => {
    if (busy) return false;
    setBusy(true);
    setError(null);
    if (cursor !== null) setCursor(photo.assetId);
    // A shared asset may change without this individual's revision changing.
    // Refresh in place so a failed tag edit doesn't discard the open form.
    const refresh = async () => {
      const [profile, gallery] = await Promise.all([
        refetch({ cancelRefetch: true }),
        remote && query.refetch({ cancelRefetch: true }),
      ]);
      // A moved asset needs its new authorized encounter. Refetching the
      // obsolete pair in parallel can return 404 and discard the draft.
      // Changes to the pair or profile scope trigger their own photo query.
      const directory = remote ? gallery : profile;
      if (
        refreshPhoto &&
        profile.isSuccess &&
        directory.isSuccess &&
        profile.data.version === data.version &&
        profile.data.photoOrder === data.photoOrder &&
        profile.data.partial === data.partial &&
        profile.data.editable === data.editable &&
        directory.data.photos.some(
          (item) =>
            item.assetId === photo.assetId &&
            item.assetVersion === photos[position]?.assetVersion &&
            item.encounterId === photo.encounterId,
        )
      ) {
        await refreshPhoto({ cancelRefetch: false });
      }
    };
    try {
      await patchDetail(
        endpoint,
        { id: data.id },
        {
          version: data.version,
          assetId: photo.assetId,
          assetVersion: photo.assetVersion,
          encounterId: photo.encounterId,
          ...values,
        },
      );
      if (values.operation === "portrait") endPick();
      await refresh();
      return true;
    } catch (failure) {
      const code = failure.response?.status;
      setError(
        failure.response?.data?.error === "invalidTag"
          ? "IND_TAG_HELP"
          : code === 409
            ? "IND_IMAGE_CHANGED"
            : "RECORD_SAVE_FAILED",
      );
      if ([401, 403, 404, 409].includes(code)) {
        await refresh();
      }
      return false;
    } finally {
      setBusy(false);
    }
  };
  const step = (direction) => {
    if (
      busy ||
      (direction === -1
        ? current === 0
        : !result || offset + photos.length >= total)
    )
      return;
    setError(null);
    setPage(current + direction);
  };
  const pages = Math.ceil(total / size);
  const controls = pages > 1 && (
    <div className="image-pagination">
      <span aria-live="polite">
        {result &&
          t("RECORD_RANGE", {
            first: offset + 1,
            last: offset + photos.length,
            total,
          })}
      </span>
      {pages > 2 && (
        <form
          onSubmit={(e) => {
            e.preventDefault();
            const next = Number(e.currentTarget.elements.page.value);
            if (!busy && Number.isInteger(next) && next > 0 && next <= pages) {
              setError(null);
              setPage(next - 1);
            }
          }}
        >
          <label>
            {t("PAGE")}{" "}
            <input
              type="number"
              min={1}
              max={pages}
              required
              name="page"
              value={jump}
              onChange={(e) => setJump(e.target.value)}
              disabled={busy}
            />
          </label>
          <IconButton
            type="submit"
            icon="arrow-return-left"
            label={t("IND_GO_TO_PAGE")}
            disabled={busy}
          />
        </form>
      )}
      <IconButton
        label={t("PREVIOUS")}
        icon="chevron-left"
        aria-disabled={busy || current === 0}
        onClick={() => step(-1)}
      />
      <IconButton
        label={t("NEXT")}
        icon="chevron-right"
        aria-disabled={busy || !result || offset + photos.length >= total}
        onClick={() => step(1)}
      />
    </div>
  );
  const alert = (
    <>
      {remote && <RefreshWarning query={query} />}
      {reordered && (
        <p role="status" className="small my-2">
          {t("IND_GALLERY_CHANGED")}
        </p>
      )}
      {error && (
        <p role="alert" className="alert alert-warning my-2">
          {t(error)}
        </p>
      )}
    </>
  );
  const viewer = cursor !== null && (
    <ImageViewer
      data={data}
      endpoint={endpoint}
      photos={photos}
      index={position}
      offset={offset}
      total={total}
      select={select}
      close={() => {
        if (onCloseViewer) return onCloseViewer();
        const tile = currentTile.current || heading.current;
        setCursor(null);
        requestAnimationFrame(() => tile?.focus());
      }}
      busy={busy}
      save={save}
      alert={alert}
      loading={
        !result ? (
          <LoadState query={query} />
        ) : position < 0 && anchor === cursor ? (
          t("IND_PHOTO_UNAVAILABLE")
        ) : null
      }
    />
  );
  // A profile photo can be opened from any tab. Keep the underlying
  // view (including its current gallery page or table filters) intact.
  if (onCloseViewer) return viewer;
  return (
    <section className="individual-images" aria-label={t("IMAGES")}>
      <div className="image-heading">
        <h2 tabIndex={-1} ref={heading}>
          {t("IMAGES")}
        </h2>
        <IconButton
          icon="info-circle"
          aria-expanded={info}
          label={t("IND_IMAGE_HELP")}
          onClick={() => setInfo(!info)}
        />
        {controls}
      </div>
      {info && (
        <p className="text-secondary small">
          {t("IND_GALLERY_HELP")} {t("IND_STAR_HELP")}
        </p>
      )}
      {picking && (
        <div className="portrait-instruction">
          <strong>{t("IND_CHOOSE_PORTRAIT")}</strong>
          {data.pinned && (
            <Button
              size="sm"
              variant="outline-secondary"
              disabled={busy}
              onClick={() =>
                save({}, { operation: "portrait", automatic: true })
              }
            >
              {t("IND_AUTO_PORTRAIT")}
            </Button>
          )}
          <Button size="sm" variant="link" disabled={busy} onClick={endPick}>
            {t("CANCEL")}
          </Button>
        </div>
      )}
      {cursor === null && alert}
      {!result ? (
        <LoadState query={query} />
      ) : !photos.length ? (
        <div className="text-secondary p-3">
          {t("NO_IMAGE_AVAILABLE")}{" "}
          <Button size="sm" variant="outline-secondary" onClick={table}>
            {t("IND_TABLE")}
          </Button>
        </div>
      ) : (
        <div className="individual-gallery" aria-busy={busy}>
          {photos.map((photo, i) => {
            const label = t("RECORD_PHOTO", { number: offset + i + 1, total });
            return (
              <div
                className="individual-tile"
                key={photo.assetId}
                role="group"
                aria-label={label}
              >
                <button
                  type="button"
                  ref={i === position ? currentTile : undefined}
                  className="individual-image"
                  disabled={picking && !safeUrl(photo.url)}
                  aria-disabled={busy || undefined}
                  aria-label={label}
                  aria-pressed={
                    picking
                      ? data.portrait?.assetId === photo.assetId
                      : undefined
                  }
                  onClick={() =>
                    !busy &&
                    (picking
                      ? save(photo, { operation: "portrait" })
                      : select(i))
                  }
                >
                  <Picture photo={photo} boxes crop />
                </button>
                {!picking && <Star photo={photo} busy={busy} save={save} />}
              </div>
            );
          })}
        </div>
      )}
      {viewer}
    </section>
  );
}
