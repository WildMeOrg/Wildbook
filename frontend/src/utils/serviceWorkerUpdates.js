import React from "react";
import { FormattedMessage } from "react-intl";
import { toast } from "react-toastify";

/**
 * Service worker update policy (issue #1759).
 *
 * Wildbook never takes a new version live under a page that is already open: doing so
 * reloaded every open tab mid-work and threw away half-typed sign-ins and match selections.
 * A new version waits until no Wildbook React page is open, and until then the only thing
 * that happens is this notice.
 *
 * The trade-off is deliberate: a tab left open keeps running the release it loaded with.
 */
export function announceUpdate() {
  toast.info(
    // rendered inside the app's ToastContainer, so it follows the chosen language
    <FormattedMessage
      id="APP_UPDATE_AVAILABLE"
      defaultMessage="A new version of Wildbook is available. Close all Wildbook tabs when convenient to start using it."
    />,
    // the update stays pending until the tabs are closed, so this must not time out;
    // toastId keeps a second announcement from stacking a duplicate
    { toastId: "wildbook-sw-update", autoClose: false },
  );
}
