import React from "react";
import { FormattedMessage } from "react-intl";
import { toast } from "react-toastify";

// Tells the user a new version is waiting (issue #1759). The message is rendered inside the
// ToastContainer so it follows the chosen language without being announced again.
export function announceUpdate() {
  toast.info(
    <FormattedMessage
      id="APP_UPDATE_AVAILABLE"
      defaultMessage="A new version of Wildbook is available. Close all Wildbook tabs when convenient to start using it."
    />,
    // no time-out: the update stays pending for as long as the tabs stay open
    { toastId: "wildbook-sw-update", autoClose: false },
  );
}
