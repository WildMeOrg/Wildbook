import React, { useId, useState } from "react";
import PropTypes from "prop-types";
import axios from "axios";
import { Alert, Button, Form, Modal } from "react-bootstrap";
import { Panel, useLabels } from "./RecordLayout";

export async function patchDetail(endpoint, params, edit) {
  const { data } = await axios.patch(endpoint, edit, { params });
  if (!data?.success) throw new Error();
}

export function Field({ field }) {
  const t = useLabels();
  const listId = useId();
  const { label, type = "text", options, suggestions, help, ...attrs } = field;
  return (
    <Form.Group controlId={listId + "-input"} className="mb-3">
      <Form.Label>{t(label)}</Form.Label>
      {options ? (
        <Form.Select {...attrs}>
          {attrs.defaultValue != null &&
            !options.some(
              (option) =>
                String(Array.isArray(option) ? option[0] : option) ===
                String(attrs.defaultValue),
            ) && (
              <option value={attrs.defaultValue}>{attrs.defaultValue}</option>
            )}
          {options.map((option) => {
            const [value, text] = Array.isArray(option)
              ? option
              : [option, option];
            return (
              <option key={value} value={value}>
                {text || "—"}
              </option>
            );
          })}
        </Form.Select>
      ) : type === "textarea" ? (
        <Form.Control as="textarea" rows={3} {...attrs} />
      ) : (
        <Form.Control
          type={type}
          list={suggestions?.length ? listId : undefined}
          {...attrs}
        />
      )}
      {suggestions?.length > 0 && (
        <datalist id={listId}>
          {suggestions.map((value) => (
            <option key={value} value={value} />
          ))}
        </datalist>
      )}
      {help && <Form.Text>{help}</Form.Text>}
    </Form.Group>
  );
}

// Mount a new dialog for each action so drafts live only as long as the form.
export function EditDialog({
  title,
  fields = [],
  onSave,
  onClose,
  onConflict,
  onFieldError,
  errorMessages = {},
  errorContext,
  blockedBy,
  remove = false,
  children,
}) {
  const t = useLabels();
  const labelId = useId();
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState(null);
  // A refusal for one partner does not apply to the next selection.
  // A version conflict still applies to the entire draft.
  const error =
    failure?.context === errorContext || failure?.message === "RECORD_CONFLICT"
      ? failure?.message
      : null;
  const submit = async (event) => {
    event.preventDefault();
    if (busy || blockedBy || error === "RECORD_CONFLICT") return;
    const values = Object.fromEntries(new FormData(event.currentTarget));
    setBusy(true);
    setFailure(null);
    try {
      await onSave(values);
      onClose();
    } catch (ex) {
      const status = ex.response?.status;
      const issue = ex.response?.data?.error;
      const message =
        errorMessages[issue] ||
        errorMessages[status] ||
        (issue === "duplicate" && "RECORD_DUPLICATE") ||
        {
          400: "RECORD_INVALID",
          401: "RECORD_SIGN_IN",
          403: "ACCESS_DENIED",
          404: "RECORD_NOT_FOUND",
          409: "RECORD_CONFLICT",
        }[status] ||
        "RECORD_SAVE_FAILED";
      if (!onFieldError?.(issue))
        setFailure({ message, context: errorContext });
      // Keep the draft and its original version until the user closes it.
      if (message === "RECORD_CONFLICT" || [401, 403, 404].includes(status))
        await onConflict?.({ cancelRefetch: true });
      setBusy(false);
    }
  };
  return (
    <Modal
      show
      centered
      onHide={() => !busy && onClose()}
      aria-labelledby={labelId}
    >
      <Form onSubmit={submit}>
        <Modal.Header closeButton={!busy} closeLabel={t("CLOSE")}>
          <Modal.Title id={labelId}>{t(title)}</Modal.Title>
        </Modal.Header>
        <Modal.Body>
          {remove && <p>{t("RECORD_CONFIRM_DELETE")}</p>}
          {fields.map((field) => (
            <Field key={field.name} field={field} />
          ))}
          {children}
          {error && (
            <Alert className="mb-0 mt-2" variant="danger" role="alert">
              {t(error)}
            </Alert>
          )}
        </Modal.Body>
        <Modal.Footer>
          <Button variant="outline-secondary" onClick={onClose} disabled={busy}>
            {t("CANCEL")}
          </Button>
          <Button
            type="submit"
            variant={remove ? "danger" : "primary"}
            disabled={busy || !!blockedBy || error === "RECORD_CONFLICT"}
            aria-describedby={blockedBy}
          >
            {t(remove ? "RECORD_REMOVE" : "SAVE")}
          </Button>
        </Modal.Footer>
      </Form>
    </Modal>
  );
}
EditDialog.propTypes = {
  title: PropTypes.string.isRequired,
  fields: PropTypes.array,
  onSave: PropTypes.func.isRequired,
  onClose: PropTypes.func.isRequired,
  onConflict: PropTypes.func,
  onFieldError: PropTypes.func,
  errorMessages: PropTypes.object,
  errorContext: PropTypes.string,
  blockedBy: PropTypes.string,
  remove: PropTypes.bool,
  children: PropTypes.node,
};

export function EditButton({ onClick, add = false, remove = false, context }) {
  const t = useLabels();
  const label = t(add ? "ADD" : remove ? "RECORD_REMOVE" : "RECORD_EDIT");
  return (
    <Button
      size="sm"
      variant="link"
      onClick={onClick}
      aria-label={context ? label + " " + context : label}
      className={`text-decoration-none p-1 ${remove ? "text-danger" : "record-edit"}`}
    >
      <i
        className={`bi bi-${add ? "plus-lg" : remove ? "trash" : "pencil"} me-1`}
        aria-hidden="true"
      />
      {label}
    </Button>
  );
}

export function Properties({
  properties = [],
  editable,
  openEdit,
  highlighted,
}) {
  const t = useLabels();
  const edit = (entry) =>
    openEdit({
      title: "RECORD_PROPERTIES",
      operation: "property",
      fields: [
        {
          name: "name",
          label: "FILTER_OBSERVATION_NAME",
          defaultValue: entry?.name,
          readOnly: !!entry,
          required: true,
        },
        {
          name: "value",
          label: "FILTER_OBSERVATION_VALUE",
          defaultValue: entry?.value,
          required: true,
        },
      ],
      values: { create: !entry },
    });
  return (
    <Panel
      title="RECORD_PROPERTIES"
      icon="list-ul"
      id="dynamicproperty"
      action={
        editable && (
          <EditButton
            add
            onClick={() => edit(null)}
            context={t("RECORD_PROPERTIES")}
          />
        )
      }
    >
      {!properties.length && (
        <span className="text-secondary">{t("NONE")}</span>
      )}
      {properties.map((item, i) => (
        <div
          key={i}
          className="d-flex justify-content-between flex-wrap gap-2 mb-1"
        >
          <div className="text-break">
            <strong
              className={item.name === highlighted ? "mark me-2" : "me-2"}
            >
              {item.name}
            </strong>
            {item.value}
          </div>
          {editable && (
            <div>
              <EditButton onClick={() => edit(item)} context={item.name} />
              <EditButton
                remove
                context={item.name}
                onClick={() =>
                  openEdit({
                    title: "RECORD_PROPERTIES",
                    operation: "property",
                    remove: true,
                    values: { name: item.name, value: "" },
                    children: item.name,
                  })
                }
              />
            </div>
          )}
        </div>
      ))}
    </Panel>
  );
}
