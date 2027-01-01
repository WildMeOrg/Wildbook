// OpenSearch refuses to fetch hits past index.max_result_window (a from + size
// ceiling), so pagination must only offer pages whose whole range stays inside that
// window even when the total hit count is larger. The backend reports the per-index
// ceiling via the X-Wildbook-Max-Result-Window response header; default to the
// OpenSearch default.
export const DEFAULT_MAX_RESULT_WINDOW = 10000;

function effectiveWindow(maxResultWindow) {
  return maxResultWindow > 0 ? maxResultWindow : DEFAULT_MAX_RESULT_WINDOW;
}

export function pageCount(totalItems, maxResultWindow, perPage) {
  if (!perPage || perPage < 1) return 0;
  const total = totalItems || 0;
  const windowLimit = effectiveWindow(maxResultWindow);

  // Even a partial last page requests perPage hits. Its full from + size
  // must fit in the window, regardless of how many hits exist.
  return Math.min(
    Math.ceil(total / perPage),
    Math.floor(windowLimit / perPage),
  );
}

export function browsableItemCount(totalItems, maxResultWindow, perPage) {
  const total = totalItems || 0;
  if (!perPage || perPage < 1) {
    return Math.min(total, effectiveWindow(maxResultWindow));
  }
  const pages = pageCount(total, maxResultWindow, perPage);
  return Math.min(total, pages * perPage);
}
