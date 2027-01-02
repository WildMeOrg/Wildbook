import React, { useMemo } from "react";
import { Alert, Container } from "react-bootstrap";
import { FormattedMessage, useIntl } from "react-intl";
import LoadingScreen from "../components/LoadingScreen";
import SimpleDataTable from "../components/SimpleDataTable";
import useGetMe from "../models/auth/users/useGetMe";
import { useSiteSettings } from "../SiteSettingsContext";
import findDuplicateLocationIds from "../utils/findDuplicateLocationIds";
import Forbidden from "./errorPages/Forbidden";
import ServerError from "./errorPages/ServerError";

// SimpleDataTable does not pass wrapping options on to the table, which cuts
// long text short, so wrap here. Otherwise the number that tells the name
// columns apart is the first thing to be lost.
function WrappedText({ children }) {
  return (
    <div style={{ whiteSpace: "normal", overflowWrap: "anywhere" }}>
      {children}
    </div>
  );
}

function DuplicateTable({ duplicates }) {
  const intl = useIntl();
  const nameColumnCount = Math.max(
    ...duplicates.map(({ names }) => names.length),
  );

  const nameCell = (names, index) => {
    if (index >= names.length) return "";
    return (
      names[index] || intl.formatMessage({ id: "LOCATION_ID_CHECK_UNNAMED" })
    );
  };

  const columns = [
    {
      name: (
        <WrappedText>
          <FormattedMessage id="LOCATION_ID_CHECK_ID_COLUMN" />
        </WrappedText>
      ),
      selector: (row) => row.id,
      cell: (row) => <WrappedText>{row.id}</WrappedText>,
    },
    ...Array.from({ length: nameColumnCount }, (_, index) => ({
      name: (
        <WrappedText>
          <FormattedMessage
            id="LOCATION_ID_CHECK_NAME_COLUMN"
            values={{ number: index + 1 }}
          />
        </WrappedText>
      ),
      selector: (row) => row.names[index] ?? "",
      cell: (row) => <WrappedText>{nameCell(row.names, index)}</WrappedText>,
    })),
  ];

  return (
    <SimpleDataTable
      columns={columns}
      data={duplicates}
      // the table shows this briefly before its first rows, so it must not
      // read as a result
      emptyMessage={<FormattedMessage id="LOADING" />}
    />
  );
}

function DuplicateReport() {
  const { data, isLoading, error } = useSiteSettings();
  const locationData = data?.locationData;
  const result = useMemo(
    () => findDuplicateLocationIds(locationData),
    [locationData],
  );

  if (isLoading) return <LoadingScreen />;

  // /site-settings answers 200 without locationData when the server could not
  // read the location list, so a missing list is a failure, not a clean result
  if (error || !result) {
    return (
      <Alert variant="danger">
        <FormattedMessage id="LOCATION_ID_CHECK_UNAVAILABLE" />
      </Alert>
    );
  }

  const { duplicates, malformedCount } = result;
  return (
    <>
      {malformedCount > 0 && (
        <Alert variant="warning">
          <FormattedMessage
            id="LOCATION_ID_CHECK_INCOMPLETE"
            values={{ count: malformedCount }}
          />
        </Alert>
      )}
      {duplicates.length > 0 && <DuplicateTable duplicates={duplicates} />}
      {duplicates.length === 0 && malformedCount === 0 && (
        <p role="status">
          <FormattedMessage id="LOCATION_ID_CHECK_NONE" />
        </p>
      )}
    </>
  );
}

export default function LocationIDCheck() {
  const { data: user, isLoading, isFetching, isError } = useGetMe();

  // The app has usually cached the user already, and opening this page fetches
  // it again. Wait for that answer, and do not fall back to the cached roles if
  // it fails. (useFetch updates its own `error` one render later than isError.)
  if (isLoading || isFetching) return <LoadingScreen />;
  if (isError || !user) return <ServerError />;
  if (!Array.isArray(user.roles) || !user.roles.includes("admin")) {
    return <Forbidden />;
  }

  return (
    <Container className="py-4">
      <h1 className="h2">
        <FormattedMessage id="LOCATION_ID_CHECK_TITLE" />
      </h1>
      <p>
        <FormattedMessage id="LOCATION_ID_CHECK_DESCRIPTION" />
      </p>
      <DuplicateReport />
    </Container>
  );
}
