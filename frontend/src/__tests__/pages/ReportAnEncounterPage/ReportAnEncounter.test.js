import React from "react";
import { screen, fireEvent, waitFor } from "@testing-library/react";
import { renderWithProviders } from "../../../utils/utils";
import ReportEncounter from "../../../pages/ReportsAndManagamentPages/ReportEncounter";
import { useSiteSettings } from "../../../SiteSettingsContext";
import { ReportEncounterStore } from "../../../pages/ReportsAndManagamentPages/ReportEncounterStore";

beforeEach(() => {
  jest.spyOn(Storage.prototype, "removeItem");
});

afterEach(() => {
  jest.restoreAllMocks();
});

jest.mock("../../../SiteSettingsContext", () => ({
  __esModule: true,
  useSiteSettings: jest.fn(),
}));

global.mockProCaptchaRender = jest.fn();
jest.mock(
  "https://js.prosopo.io/js/procaptcha.bundle.js",
  () => ({
    render: global.mockProCaptchaRender,
  }),
  { virtual: true },
);

jest.mock("../../../pages/ReportsAndManagamentPages/ImageSection", () => ({
  ImageSection: () => <div data-testid="image-section" />,
}));
jest.mock("../../../pages/ReportsAndManagamentPages/DateTimeSection", () => ({
  DateTimeSection: () => <div data-testid="date-time-section" />,
}));
jest.mock("../../../pages/ReportsAndManagamentPages/PlaceSection", () => ({
  PlaceSection: () => <div data-testid="place-section" />,
}));

jest.mock("../../../components/AdditionalCommentsSection", () => ({
  AdditionalCommentsSection: () => <div data-testid="comments-section" />,
}));

jest.mock("../../../pages/ReportsAndManagamentPages/SpeciesSection", () => ({
  ReportEncounterSpeciesSection: () => <div data-testid="species-section" />,
}));
jest.mock("../../../components/FollowUpSection", () => ({
  FollowUpSection: () => <div data-testid="followup-section" />,
}));

jest.mock(
  "../../../pages/ReportsAndManagamentPages/ReportEncounterStore",
  () => ({
    ReportEncounterStore: jest.fn().mockImplementation(() => ({
      setIsHumanLocal: jest.fn(),
      setShowSubmissionFailedAlert: jest.fn(),
      validateFields: jest.fn(() => true),
      submitReport: jest.fn().mockResolvedValue({ someKey: "someValue" }),
      finished: false,
      success: false,
      showSubmissionFailedAlert: false,
      isHumanLocal: false,
      error: null,
      setImageRequired: jest.fn(),
      prefillFollowUpContacts: jest.fn(),
    })),
  }),
);

const renderComponent = ({ currentUser, isLoggedIn = false } = {}) =>
  renderWithProviders(
    <ReportEncounter currentUser={currentUser} />,
    isLoggedIn,
  );

const signedInUser = {
  displayName: "Alex Doe",
  email: "alex@example.com",
};

describe("ReportEncounter Component", () => {
  beforeEach(() => {
    jest.clearAllMocks();
    useSiteSettings.mockReturnValue({
      data: { procaptchaSiteKey: "mock-key", isHuman: true },
      isLoading: false,
      error: null,
    });
  });

  test("renders component correctly", () => {
    renderComponent();

    expect(screen.getByText("REPORT_AN_ENCOUNTER")).toBeInTheDocument();
    expect(screen.getByTestId("image-section")).toBeInTheDocument();
    expect(screen.getByTestId("date-time-section")).toBeInTheDocument();
    expect(screen.getByTestId("place-section")).toBeInTheDocument();
    expect(screen.getByTestId("comments-section")).toBeInTheDocument();
    expect(screen.getByTestId("followup-section")).toBeInTheDocument();
    expect(screen.getByTestId("species-section")).toBeInTheDocument();
  });

  test("forwards the signed-in user to the store prefill method", async () => {
    const currentUser = {
      displayName: "Alex Doe",
      email: "alex@example.com",
    };

    renderComponent({ currentUser, isLoggedIn: true });
    const store = ReportEncounterStore.mock.results[0].value;

    await waitFor(() => {
      expect(store.prefillFollowUpContacts).toHaveBeenCalledWith(currentUser);
    });
  });

  test("prefills when the current user arrives after the first render", async () => {
    const currentUser = {
      displayName: "Alex Doe",
      email: "alex@example.com",
    };

    const DeferredCurrentUserReport = () => {
      const [loadedUser, setLoadedUser] = React.useState();

      return (
        <>
          <button type="button" onClick={() => setLoadedUser(currentUser)}>
            Load current user
          </button>
          <ReportEncounter currentUser={loadedUser} />
        </>
      );
    };

    renderWithProviders(<DeferredCurrentUserReport />, true);
    const store = ReportEncounterStore.mock.results[0].value;

    expect(store.prefillFollowUpContacts).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole("button", { name: "Load current user" }));

    await waitFor(() => {
      expect(store.prefillFollowUpContacts).toHaveBeenCalledWith(currentUser);
    });
  });

  test("does not prefill an anonymous report", () => {
    renderComponent();
    const store = ReportEncounterStore.mock.results[0].value;

    expect(store.prefillFollowUpContacts).not.toHaveBeenCalled();
  });

  test("displays missing required fields message on validation fail", async () => {
    ReportEncounterStore.mockImplementation(() => ({
      validateFields: jest.fn(() => false),
      showSubmissionFailedAlert: false,
      setShowSubmissionFailedAlert(show) {
        this.showSubmissionFailedAlert = show;
      },
      setIsHumanLocal: jest.fn(),
      submitReport: jest.fn().mockResolvedValue({ someKey: "someValue" }),
      finished: false,
      success: false,
      isHumanLocal: true,
      error: null,
      setImageRequired: jest.fn(),
      prefillFollowUpContacts: jest.fn(),
    }));

    renderComponent({ currentUser: signedInUser, isLoggedIn: true });

    const submitButton = screen.getByRole("button", {
      name: /SUBMIT_ENCOUNTER/i,
    });
    expect(screen.queryByRole("checkbox")).not.toBeInTheDocument();
    expect(submitButton).toBeEnabled();
    fireEvent.click(submitButton);

    await waitFor(() => {
      expect(screen.getByText("MISSING_REQUIRED_FIELDS")).toBeInTheDocument();
    });
  });

  test("submit report successfully", async () => {
    const mockSubmitReport = jest.fn().mockResolvedValue({ id: 123 });
    ReportEncounterStore.mockImplementation(() => ({
      submitReport: mockSubmitReport,
      finished: true,
      success: true,
      setIsHumanLocal: jest.fn(),
      setShowSubmissionFailedAlert(show) {
        this.showSubmissionFailedAlert = show;
      },
      validateFields: jest.fn(() => true),
      showSubmissionFailedAlert: false,
      isHumanLocal: true,
      error: null,
      setImageRequired: jest.fn(),
      prefillFollowUpContacts: jest.fn(),
    }));

    renderComponent({ currentUser: signedInUser, isLoggedIn: true });

    const submitButton = screen.getByRole("button", {
      name: /SUBMIT_ENCOUNTER/i,
    });
    expect(screen.queryByRole("checkbox")).not.toBeInTheDocument();
    expect(submitButton).toBeEnabled();
    fireEvent.click(submitButton);

    await waitFor(() => {
      expect(mockSubmitReport).toHaveBeenCalled();
    });
  });

  test("the signed-in result can open the returned sighting and cannot be submitted twice", async () => {
    const submitReport = jest.fn().mockResolvedValue({ id: "enc", occurrenceId: "s+1", assets: [] });
    ReportEncounterStore.mockImplementation(() => ({
      submitReport,
      finished: true,
      success: true,
      setIsHumanLocal: jest.fn(),
      validateFields: jest.fn(() => true),
      isHumanLocal: true,
      setImageRequired: jest.fn(),
    }));
    renderWithProviders(<ReportEncounter />, true);
    const button = screen.getByRole("button", { name: /SUBMIT_ENCOUNTER/i });
    fireEvent.click(button);
    expect(await screen.findByRole("link", { name: "View Sighting" }))
      .toHaveAttribute("href", "/react/occurrence?number=s%2B1");
    expect(button).toBeDisabled();
    fireEvent.click(button);
    expect(submitReport).toHaveBeenCalledTimes(1);
  });

  test("displays error message when submission fails", async () => {
    ReportEncounterStore.mockImplementation(() => ({
      validateFields: jest.fn(() => true),
      finished: true,
      success: false,
      setShowSubmissionFailedAlert(show) {
        this.showSubmissionFailedAlert = show;
      },
      showSubmissionFailedAlert: false,
      setIsHumanLocal: jest.fn(),
      submitReport: jest.fn().mockResolvedValue({ someKey: "someValue" }),
      isHumanLocal: true,
      error: null,
      setImageRequired: jest.fn(),
      prefillFollowUpContacts: jest.fn(),
    }));

    renderComponent({ currentUser: signedInUser, isLoggedIn: true });

    const submitButton = screen.getByRole("button", {
      name: /SUBMIT_ENCOUNTER/i,
    });
    expect(screen.queryByRole("checkbox")).not.toBeInTheDocument();
    expect(submitButton).toBeEnabled();
    fireEvent.click(submitButton);

    await waitFor(() => {
      expect(screen.getByText("SUBMISSION_FAILED")).toBeInTheDocument();
    });
  });

  test("anonymous visitors can submit after accepting the agreement", async () => {
    const mockSubmitReport = jest.fn().mockResolvedValue({ id: 123 });
    ReportEncounterStore.mockImplementation(() => ({
      submitReport: mockSubmitReport,
      finished: false,
      success: false,
      setIsHumanLocal: jest.fn(),
      setShowSubmissionFailedAlert: jest.fn(),
      validateFields: jest.fn(() => true),
      showSubmissionFailedAlert: false,
      isHumanLocal: true,
      error: null,
      setImageRequired: jest.fn(),
      prefillFollowUpContacts: jest.fn(),
    }));

    renderComponent();
    const store = ReportEncounterStore.mock.results[0].value;
    const submitButton = screen.getByRole("button", {
      name: /SUBMIT_ENCOUNTER/i,
    });

    expect(submitButton).toBeDisabled();
    expect(store.prefillFollowUpContacts).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole("checkbox"));

    expect(submitButton).toBeEnabled();
    fireEvent.click(submitButton);

    await waitFor(() => {
      expect(mockSubmitReport).toHaveBeenCalledTimes(1);
    });
    expect(store.prefillFollowUpContacts).not.toHaveBeenCalled();
  });

  test("does not render captcha when user is logged in", () => {
    ReportEncounterStore.mockImplementation(() => ({
      isHumanLocal: true,
      setIsHumanLocal: jest.fn(),
      validateFields: jest.fn(() => true),
      submitReport: jest.fn(),
      finished: false,
      success: false,
      setShowSubmissionFailedAlert: jest.fn(),
      showSubmissionFailedAlert: false,
      error: null,
      setImageRequired: jest.fn(),
    }));
    renderWithProviders(<ReportEncounter />, true);
    expect(screen.queryByRole("checkbox")).not.toBeInTheDocument();
    expect(
      screen.getByRole("button", { name: /SUBMIT_ENCOUNTER/i }),
    ).toBeEnabled();
    expect(
      document.getElementById("procaptcha-container"),
    ).not.toBeInTheDocument();
  });

  test("handles scrolling behavior", () => {
    renderComponent();

    fireEvent.scroll(window, { target: { scrollY: 200 } });

    expect(screen.getByText("REPORT_AN_ENCOUNTER")).toBeInTheDocument();
  });

  test("clicking menu item changes section", () => {
    Element.prototype.scrollIntoView = jest.fn();
    renderComponent();

    fireEvent.click(screen.getByText("DATETIME_SECTION"));

    expect(screen.getByText("DATETIME_SECTION")).toBeInTheDocument();
  });

  test("ensures localStorage values are set and cleared", () => {
    renderComponent();

    expect(localStorage.removeItem).toHaveBeenCalledWith("species");
    expect(localStorage.removeItem).toHaveBeenCalledWith(
      "followUpSection.submitter.name",
    );
    expect(localStorage.removeItem).toHaveBeenCalledWith(
      "followUpSection.submitter.email",
    );
  });

  test("restores a saved partial date at its own precision", () => {
    const setDateTimeSectionValue = jest.fn();
    ReportEncounterStore.mockImplementation(() => ({
      isHumanLocal: true,
      setIsHumanLocal: jest.fn(),
      setImageRequired: jest.fn(),
      setDateTimeSectionValue,
    }));
    localStorage.setItem("datetime", "2024-03");

    renderComponent();

    expect(setDateTimeSectionValue).toHaveBeenCalledWith("2024-03");
    expect(localStorage.getItem("datetime")).toBe(null);
  });

  test("renders CAPTCHA when user is not signed in", async () => {
    ReportEncounterStore.mockImplementation(() => ({
      isHumanLocal: false,
      setIsHumanLocal: jest.fn(),
      setImageRequired: jest.fn(),
      validateFields: jest.fn(() => true),
      submitReport: jest.fn(),
    }));

    renderComponent();

    await waitFor(() => {
      expect(screen.getByText("LOGIN_SIGN_IN")).toBeInTheDocument();
    });
  });
});
