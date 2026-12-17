import React from "react";
import { observer } from "mobx-react-lite";
import Badge from "react-bootstrap/Badge";
import { FormattedMessage } from "react-intl";

const ErrorSummaryBar = observer(({ store }) => {
  // every cell with an error (local or the server's) counts once
  const missingField = store.requiredCellCount;
  const error = store.errorCellCount - missingField;

  return (
    <div className="d-flex gap-2 py-2" id="bulk-import-error-summary-bar">
      <Badge bg="danger">
        <FormattedMessage id="BULK_IMPORT_ERROR" /> {": "} {error}
      </Badge>

      <Badge bg="danger">
        <FormattedMessage id="BULK_IMPORT_MISSING_FIELD" /> {": "}{" "}
        {missingField}
      </Badge>

      <Badge bg="primary">
        <FormattedMessage id="BULK_IMPORT_EMPTY_FIELD" /> {": "}{" "}
        {store.emptyFieldCount}
      </Badge>
    </div>
  );
});

export default ErrorSummaryBar;
