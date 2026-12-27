import React, { useContext, useEffect, useMemo, useState } from "react";
import axios from "axios";
import { Button, Form } from "react-bootstrap";
import { useQuery } from "react-query";
import Select, { components } from "react-select";
import ThemeColorContext from "../../ThemeColorProvider";
import usePostHeaderQuickSearch from "../../models/usePostHeaderQuickSearch";
import { DetailScope, useLabels } from "../RecordDetail/RecordLayout";

// Check only the selected ID. Search hits can be stale and say nothing about
// edit access. An exact ID can be pasted even when search is unavailable.
export function useRelationshipAccess(id, partnerId, manual) {
  const scope = useContext(DetailScope);
  const [settled, settle] = useState("");
  const [refusal, refuse] = useState(null);
  useEffect(() => {
    if (!manual || !partnerId) return;
    const timer = setTimeout(() => settle(partnerId), 400);
    return () => clearTimeout(timer);
  }, [manual, partnerId]);
  const waiting = manual && settled !== partnerId;
  const check = useQuery(
    ["relationshipAccess", id, partnerId, scope?.revision],
    async ({ signal }) => {
      const { data } = await axios.get("/api/v3/individuals/info/detail", {
        params: { id, partnerId, section: "relationshipAccess" },
        signal,
        timeout: 15000,
      });
      return data;
    },
    {
      enabled: !!partnerId && partnerId !== id && !waiting,
      cacheTime: 0,
      retry: false,
      refetchOnWindowFocus: false,
      onSuccess: (data) => {
        if (data?.success === true && data.id === id && data.editable === false)
          scope?.recheck({ cancelRefetch: false });
      },
      onError: (error) => {
        if ([401, 403].includes(error?.response?.status))
          scope?.recheck({ cancelRefetch: false });
      },
    },
  );
  if (!partnerId) return {};
  if (partnerId === id) return { message: "IND_REL_SELF", invalid: true };
  if (waiting || check.isLoading || check.isFetching)
    return { message: "IND_REL_CHECKING", pending: true };
  const retry = () => {
    refuse(null);
    check.refetch();
  };
  const result = check.data;
  if (
    !check.isSuccess ||
    result?.success !== true ||
    result.id !== id ||
    result.partnerId !== partnerId ||
    typeof result.editable !== "boolean" ||
    typeof result.partnerEditable !== "boolean"
  ) {
    const status = check.error?.response?.status;
    return {
      message:
        status === 401
          ? "RECORD_SIGN_IN"
          : status === 403
            ? "IND_REL_FORBIDDEN"
            : "IND_REL_CHECK_FAILED",
      retry,
    };
  }
  // A refusal at save time supersedes the check for this selection.
  // Discard it only on a new check or when a different result arrives.
  const issue = refusal?.result === result ? refusal.issue : null;
  if (!result.editable || issue === "relationshipFocal")
    return { message: "IND_REL_FOCAL", retry };
  if (!result.partnerEditable || issue === "relationshipPartner")
    return { message: "IND_REL_PARTNER", invalid: true, retry };
  return {
    allowed: true,
    onFieldError: (issue) => {
      if (!["relationshipFocal", "relationshipPartner"].includes(issue))
        return false;
      refuse({ result, issue });
      return true;
    },
  };
}

function option(animal, term) {
  const names = [animal.displayName, ...(animal.names || [])].filter(
    (name) => name && name !== animal.id,
  );
  const query = term.toLowerCase();
  const match =
    names.find((name) => name.toLowerCase() === query) ||
    names.find((name) => name.toLowerCase().includes(query));
  const title = [...new Set([names[0], match])].filter(Boolean).join(" · ");
  return {
    value: animal.id,
    title,
    taxonomy: animal.taxonomy,
    label: [title, animal.taxonomy, animal.id].filter(Boolean).join(" · "),
  };
}

function formatOption({ title, taxonomy, value }) {
  return (
    <div className="text-wrap text-break">
      <div className="d-flex flex-wrap align-items-baseline column-gap-2">
        {title && <span className="fw-semibold">{title}</span>}
        {taxonomy && <i className="small">{taxonomy}</i>}
      </div>
      <span className="font-monospace small">{value}</span>
    </div>
  );
}

// Keep this notice with the matches. An open menu covers the help text below.
function Menu(props) {
  const t = useLabels();
  return (
    <components.Menu {...props}>
      {props.options.length === 10 && (
        <div className="small px-3 py-2 border-bottom" role="status">
          {t("IND_PARTNER_LIMIT")}
        </div>
      )}
      {props.children}
    </components.Menu>
  );
}

function Search({ id, animalId, picked, choose, invalid }) {
  const t = useLabels();
  const { primaryColors, grayColors } = useContext(ThemeColorContext);
  const [text, setText] = useState("");
  const term = text.trim();
  const { searchResults, loading, error, retry } = usePostHeaderQuickSearch(
    term,
    animalId,
  );
  const options = useMemo(
    () =>
      searchResults
        .filter((animal) => animal?.id && animal.id !== animalId)
        .map((animal) => option(animal, term)),
    [searchResults, animalId, term],
  );
  const empty = t(
    error
      ? "IND_SEARCH_FAILED"
      : !term
        ? "IND_PARTNER_SEARCH"
        : term.length === 1
          ? "IND_PARTNER_SHORT"
          : "NO_MATCHING_RESULTS",
  );
  return (
    <Select
      inputId={id}
      name="partnerId"
      aria-invalid={invalid || undefined}
      aria-errormessage={invalid ? id + "-notice" : undefined}
      components={{ Menu }}
      theme={(theme) => ({
        ...theme,
        spacing: { ...theme.spacing, menuGutter: 4 },
        colors: {
          ...theme.colors,
          primary: primaryColors.primary700,
          primary25: primaryColors.primary50,
          neutral50: grayColors.gray600,
        },
      })}
      required
      isClearable
      tabSelectsValue={false}
      placeholder={t("IND_PARTNER_SEARCH")}
      inputValue={text}
      value={picked}
      onInputChange={(next, { action }) => {
        if (action !== "input-change") return;
        choose(null);
        setText(next);
      }}
      onChange={(animal) => {
        choose(animal);
        setText("");
      }}
      onKeyDown={(event) => {
        // Enter selects a highlighted match only. Never submit the form
        // from this field, including during the debounce or after a choice.
        if (
          event.key === "Enter" &&
          (!options.length ||
            event.target.getAttribute("aria-expanded") !== "true")
        )
          event.preventDefault();
      }}
      // A second filter on the display name or UUID can hide alias matches.
      options={options}
      filterOption={null}
      formatOptionLabel={formatOption}
      isLoading={loading}
      loadingMessage={() => <span role="status">{t("LOADING")}</span>}
      noOptionsMessage={() => <span role="status">{empty}</span>}
      onMenuOpen={() => {
        if (error) retry();
      }}
      ariaLiveMessages={{
        guidance: ({ context, isInitialFocus }) =>
          context === "menu"
            ? t("IND_PARTNER_KEYS")
            : isInitialFocus
              ? t("IND_PARTNER_CHOOSE")
              : "",
        onFilter: () => t("IND_PARTNER_MATCHES", { count: options.length }),
        onChange: ({ action, label, labels }) =>
          action === "clear" ? t("CLEAR") : label || labels.join(", "),
        onFocus: ({ isAppleDevice, label }) => (isAppleDevice ? label : ""),
      }}
    />
  );
}

// A catalog name can also be a different animal's stored ID. Never turn an
// unselected name into a partner ID. Support exact entry even without an index.
export default function PartnerPicker({
  id,
  animalId,
  picked,
  choose,
  notice,
  invalid,
}) {
  const t = useLabels();
  const [manual, setManual] = useState(false);
  return (
    <Form.Group
      className="mb-4"
      controlId={id}
      onInvalid={(event) => {
        if (!manual) event.target.setCustomValidity(t("IND_PARTNER_CHOOSE"));
      }}
    >
      <div className="d-flex align-items-baseline justify-content-between flex-wrap">
        <Form.Label>{t(manual ? "IND_PARTNER_ID" : "IND_PARTNER")}</Form.Label>
        <Button
          type="button"
          variant="link"
          size="sm"
          className="p-0 mb-2"
          onClick={() => {
            setManual(!manual);
            choose(null);
          }}
        >
          {t(manual ? "SEARCH_INDIVIDUALS" : "IND_PARTNER_EXACT")}
        </Button>
      </div>
      {manual ? (
        <Form.Control
          name="partnerId"
          required
          autoComplete="off"
          onChange={(event) =>
            choose({ value: event.target.value.trim(), manual: true })
          }
          aria-describedby={id + "-help" + (notice ? " " + id + "-notice" : "")}
          aria-invalid={invalid || undefined}
        />
      ) : (
        <Search
          id={id}
          animalId={animalId}
          picked={picked}
          choose={choose}
          invalid={invalid}
        />
      )}
      <Form.Text className="d-block mt-2" id={id + "-help"}>
        {(manual || !picked) &&
          t(manual ? "IND_PARTNER_ID_HELP" : "IND_PARTNER_CHOOSE") + " "}
        {t("IND_PARTNER_HELP")}
      </Form.Text>
      {notice}
    </Form.Group>
  );
}
