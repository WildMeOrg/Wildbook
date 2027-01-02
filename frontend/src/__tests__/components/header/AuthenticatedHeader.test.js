import React from "react";
import { fireEvent, screen } from "@testing-library/react";
import { renderWithProviders } from "../../../utils/utils";
import AuthenticatedAppHeader from "../../../components/AuthenticatedAppHeader";
import AuthContext from "../../../AuthProvider";
import FooterVisibilityContext from "../../../FooterVisibilityContext";
import LocaleContext from "../../../IntlProvider";

jest.mock("../../../components/svg/Logo", () => {
  const React = require("react");
  const mockLogo = () => React.createElement("div", { "data-testid": "logo" });
  mockLogo.displayName = "Logo";
  return mockLogo;
});

const renderComponent = (
  footerVisible = true,
  authContextValue = {},
  canManageOrganizations = false,
) => {
  const mockOnLocaleChange = jest.fn();
  return renderWithProviders(
    <FooterVisibilityContext.Provider value={{ visible: footerVisible }}>
      <AuthContext.Provider
        value={{
          count: 5,
          collaborationTitle: "Collaboration Test",
          collaborationData: [],
          mergeData: [],
          getAllNotifications: jest.fn(),
          ...authContextValue,
        }}
      >
        <LocaleContext.Provider value={{ onLocaleChange: mockOnLocaleChange }}>
          <AuthenticatedAppHeader
            username="testuser"
            canManageOrganizations={canManageOrganizations}
            avatar="test-avatar-url"
            showclassicsubmit={true}
            showClassicEncounterSearch={false}
          />
        </LocaleContext.Provider>
      </AuthContext.Provider>
    </FooterVisibilityContext.Provider>,
  );
};

describe("AuthenticatedAppHeader Component", () => {
  test.each([true, false])(
    "organization editor appears for site admins only",
    (allowed) => {
      const { container } = renderComponent(true, {}, allowed);
      const admin = screen.getByText(/administer/i).closest(".header-dropdown");
      fireEvent.mouseEnter(admin);
      const link = container.querySelector(
        'a[href="/react/admin/organizations"]',
      );
      if (allowed) expect(link).toBeInTheDocument();
      else expect(link).toBeNull();
    },
  );

  test("renders logo", () => {
    renderComponent(true);
    expect(screen.getByTestId("logo")).toBeInTheDocument();
  });

  test("renders site name", () => {
    renderComponent(true);
    expect(screen.getByText(`${process.env.SITE_NAME}`)).toBeInTheDocument();
  });

  test("does not render header when footer is not visible", () => {
    renderComponent(false);
    expect(screen.queryByTestId("logo")).not.toBeInTheDocument();
  });

  test("displays the correct avatar", () => {
    renderComponent(true);
    const img = screen.getAllByRole("img");
    const avatarImg = img.find((image) =>
      image.src.includes("test-avatar-url"),
    );
    expect(avatarImg).toBeInTheDocument();
  });

  test("renders notification button with correct count", () => {
    renderComponent(true, { count: 3 });
    expect(screen.getByText("3")).toBeInTheDocument();
  });

  test("renders multiLanguageDropdown", () => {
    renderComponent(true);
    expect(screen.getByTestId("language-dropdown")).toBeInTheDocument();
  });

  test("renders notification button", () => {
    renderComponent(true);
    expect(screen.getByTestId("notification-button")).toBeInTheDocument();
  });

  test("renders header-quick-search", () => {
    renderComponent(true);
    expect(screen.getByTestId("header-quick-search")).toBeInTheDocument();
  });

  test("renders submit menu", () => {
    renderComponent(true);
    expect(screen.getByText("SUBMIT")).toBeInTheDocument();
  });
});
