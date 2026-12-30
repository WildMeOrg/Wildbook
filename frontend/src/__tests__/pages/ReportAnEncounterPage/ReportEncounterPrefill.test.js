import React from "react";
import { fireEvent, screen } from "@testing-library/react";
import { renderWithProviders } from "../../../utils/utils";
import ReportEncounter from "../../../pages/ReportsAndManagamentPages/ReportEncounter";
import { useSiteSettings } from "../../../SiteSettingsContext";

jest.mock("../../../SiteSettingsContext", () => ({
  __esModule: true,
  useSiteSettings: jest.fn(),
}));

jest.mock("../../../pages/ReportsAndManagamentPages/ImageSection", () => ({
  ImageSection: () => null,
}));
jest.mock("../../../pages/ReportsAndManagamentPages/DateTimeSection", () => ({
  DateTimeSection: () => null,
}));
jest.mock("../../../pages/ReportsAndManagamentPages/PlaceSection", () => ({
  PlaceSection: () => null,
}));
jest.mock("../../../pages/ReportsAndManagamentPages/SpeciesSection", () => ({
  ReportEncounterSpeciesSection: () => null,
}));
jest.mock("../../../components/AdditionalCommentsSection", () => ({
  AdditionalCommentsSection: () => null,
}));

const currentUser = {
  displayName: "Alex Doe",
  email: "alex@example.com",
};

const saveContactValues = () => {
  localStorage.setItem("followUpSection.submitter.name", "Saved Submitter");
  localStorage.setItem(
    "followUpSection.photographer.email",
    "saved-photographer@example.com",
  );
};

const contactFields = () => {
  const [submitterName, submitterEmail, photographerName, photographerEmail] =
    screen.getAllByPlaceholderText("Type here");
  return { submitterName, submitterEmail, photographerName, photographerEmail };
};

const expectSavedContacts = () => {
  const fields = contactFields();
  expect(fields.submitterName).toHaveValue("Saved Submitter");
  expect(fields.submitterEmail).toHaveValue("");
  expect(fields.photographerName).toHaveValue("");
  expect(fields.photographerEmail).toHaveValue(
    "saved-photographer@example.com",
  );
};

const DeferredCurrentUserReport = () => {
  const [loadedUser, setLoadedUser] = React.useState();
  return (
    <>
      <button type="button" onClick={() => setLoadedUser({ ...currentUser })}>
        Load current user
      </button>
      <ReportEncounter currentUser={loadedUser} />
    </>
  );
};

const loadUser = () =>
  fireEvent.click(screen.getByRole("button", { name: "Load current user" }));

describe("report contact restoration and prefill", () => {
  beforeEach(() => {
    localStorage.clear();
    useSiteSettings.mockReturnValue({
      data: { isHuman: true },
      isLoading: false,
      error: null,
    });
  });

  afterEach(() => {
    localStorage.clear();
    jest.clearAllMocks();
  });

  test("restored values win when the signed-in user is available immediately", () => {
    saveContactValues();
    renderWithProviders(<ReportEncounter currentUser={currentUser} />, true);

    expectSavedContacts();
  });

  test("restored values win when the signed-in user arrives later", () => {
    saveContactValues();
    renderWithProviders(<DeferredCurrentUserReport />, true);
    expectSavedContacts();

    loadUser();
    expectSavedContacts();
  });

  test("a late profile fills only contacts the reporter has not started", () => {
    renderWithProviders(<DeferredCurrentUserReport />, true);
    const fields = contactFields();
    fireEvent.change(fields.photographerEmail, {
      target: { value: "other@example.com" },
    });

    loadUser();
    expect(fields.submitterName).toHaveValue(currentUser.displayName);
    expect(fields.submitterEmail).toHaveValue(currentUser.email);
    expect(fields.photographerName).toHaveValue("");
    expect(fields.photographerEmail).toHaveValue("other@example.com");
  });

  test("a profile refresh preserves edits and deliberately cleared contacts", () => {
    renderWithProviders(<DeferredCurrentUserReport />, true);
    loadUser();
    const fields = contactFields();
    expect(fields.photographerName).toHaveValue(currentUser.displayName);
    expect(fields.photographerEmail).toHaveValue(currentUser.email);
    fireEvent.change(fields.submitterName, { target: { value: "Edited" } });
    fireEvent.change(fields.photographerName, { target: { value: "" } });
    fireEvent.change(fields.photographerEmail, { target: { value: "" } });

    loadUser();
    expect(fields.submitterName).toHaveValue("Edited");
    expect(fields.photographerName).toHaveValue("");
    expect(fields.photographerEmail).toHaveValue("");
  });

  test("anonymous reports ignore a cached profile", () => {
    renderWithProviders(<ReportEncounter currentUser={currentUser} />, false);
    Object.values(contactFields()).forEach((field) =>
      expect(field).toHaveValue(""),
    );
  });
});
