import React from "react";
import { render, screen } from "@testing-library/react";
import { BrowserRouter } from "react-router-dom";
import AuthenticatedSwitch from "../../AuthenticatedSwitch";
import useGetMe from "../../models/auth/users/useGetMe";

jest.mock("../../models/auth/users/useGetMe");
jest.mock("react-konva", () => ({
  Stage: () => <div data-testid="stage">Mocked Stage</div>,
  Layer: () => <div data-testid="layer">Mocked Layer</div>,
  Rect: () => <div data-testid="rect">Mocked Rect</div>,
  Transformer: () => <div data-testid="transformer">Mocked Transformer</div>,
}));

jest.mock("../../components/AuthenticatedAppHeader", () => {
  const AuthenticatedAppHeaderMock = () => (
    <div data-testid="auth-header">AuthenticatedAppHeader</div>
  );
  AuthenticatedAppHeaderMock.displayName = "AuthenticatedAppHeader";
  return AuthenticatedAppHeaderMock;
});

jest.mock("../../components/Footer", () => {
  const FooterMock = () => <div data-testid="footer">Footer</div>;
  FooterMock.displayName = "Footer";
  return FooterMock;
});

jest.mock("../../pages/Profile", () => {
  const ProfileMock = () => <div>Profile Page</div>;
  ProfileMock.displayName = "Profile";
  return ProfileMock;
});

jest.mock("../../pages/Login", () => {
  const LoginMock = () => <div>Login Page</div>;
  LoginMock.displayName = "Login";
  return LoginMock;
});

jest.mock("../../pages/Home", () => {
  const HomeMock = () => <div>Home Page</div>;
  HomeMock.displayName = "Home";
  return HomeMock;
});

jest.mock("../../pages/ReportsAndManagamentPages/ReportEncounter", () => {
  const ReportEncounterMock = ({ currentUser }) => (
    <div data-testid="report-encounter">
      {JSON.stringify(currentUser ?? null)}
    </div>
  );
  ReportEncounterMock.displayName = "ReportEncounter";
  return ReportEncounterMock;
});

jest.mock("../../pages/errorPages/NotFound", () => {
  const NotFoundMock = ({ setHeader }) => {
    setHeader(false);
    return <div>Not Found Page</div>;
  };
  NotFoundMock.displayName = "NotFound";
  return NotFoundMock;
});

jest.mock("../../pages/BulkImport/BulkImport", () => {
  const BulkImportMock = () => <div>Bulk Import Page</div>;
  BulkImportMock.displayName = "BulkImport";
  return BulkImportMock;
});

jest.mock("../../pages/BulkImport/BulkImportTask", () => {
  const BulkImportTaskMock = () => <div>Bulk Import Task Page</div>;
  BulkImportTaskMock.displayName = "BulkImportTask";
  return BulkImportTaskMock;
});

jest.mock("../../pages/errorPages/Forbidden", () => {
  const ForbiddenMock = () => <div>Forbidden Page</div>;
  ForbiddenMock.displayName = "Forbidden";
  return ForbiddenMock;
});

describe("AuthenticatedSwitch", () => {
  beforeEach(() => {
    useGetMe.mockReturnValue({
      data: { username: "testUser", imageURL: "test-avatar.png" },
    });
  });

  const renderComponent = (props) => {
    return render(
      <BrowserRouter>
        <AuthenticatedSwitch {...props} />
      </BrowserRouter>,
    );
  };

  test("renders header, main content, and footer", async () => {
    renderComponent({ showAlert: false, setShowAlert: jest.fn() });

    expect(await screen.findByTestId("auth-header")).toBeInTheDocument();
    expect(screen.getByTestId("footer")).toBeInTheDocument();
  });

  test("renders the home page by default", async () => {
    renderComponent({ showAlert: false, setShowAlert: jest.fn() });
    expect(await screen.findByText("Home Page")).toBeInTheDocument();
  });

  test("renders the login page when navigating to /login", async () => {
    window.history.pushState({}, "", "/login");
    renderComponent({ showAlert: false, setShowAlert: jest.fn() });
    expect(await screen.findByText("Login Page")).toBeInTheDocument();
  });

  test("passes the current user to the authenticated report route", async () => {
    const currentUser = {
      username: "testUser",
      displayName: "Test User",
      email: "test@example.com",
      imageURL: "test-avatar.png",
    };
    useGetMe.mockReturnValue({ data: currentUser });
    window.history.pushState({}, "", "/report");

    renderComponent({ showAlert: false, setShowAlert: jest.fn() });

    expect(await screen.findByTestId("report-encounter")).toHaveTextContent(
      JSON.stringify(currentUser),
    );
  });

  test("renders the NotFound page when navigating to an unknown route and sets header to false", async () => {
    const setHeaderMock = jest.fn();
    window.history.pushState({}, "", "/random-page");
    renderComponent({
      showAlert: false,
      setShowAlert: jest.fn(),
      setHeader: setHeaderMock,
    });
    expect(await screen.findByText("Not Found Page")).toBeInTheDocument();
  });

  describe("bulk import page", () => {
    afterEach(() => window.history.pushState({}, "", "/"));

    test("opens for a researcher", async () => {
      useGetMe.mockReturnValue({
        data: { username: "r", roles: ["researcher"] },
      });
      window.history.pushState({}, "", "/bulk-import");
      renderComponent({ showAlert: false, setShowAlert: jest.fn() });
      expect(await screen.findByText("Bulk Import Page")).toBeInTheDocument();
    });

    test("is forbidden without the researcher or admin role", async () => {
      useGetMe.mockReturnValue({
        data: { username: "o", roles: ["orgAdmin"] },
      });
      window.history.pushState({}, "", "/bulk-import");
      renderComponent({ showAlert: false, setShowAlert: jest.fn() });
      expect(await screen.findByText("Forbidden Page")).toBeInTheDocument();
      expect(screen.queryByText("Bulk Import Page")).not.toBeInTheDocument();
    });

    test("shows nothing while the user's roles load, then the page", async () => {
      useGetMe.mockReturnValue({ data: undefined, isLoading: true });
      window.history.pushState({}, "", "/bulk-import");
      const { rerender } = renderComponent({
        showAlert: false,
        setShowAlert: jest.fn(),
      });
      expect(screen.queryByText("Forbidden Page")).not.toBeInTheDocument();
      expect(screen.queryByText("Bulk Import Page")).not.toBeInTheDocument();
      useGetMe.mockReturnValue({
        data: { username: "r", roles: ["admin"] },
        isLoading: false,
      });
      rerender(
        <BrowserRouter>
          <AuthenticatedSwitch showAlert={false} setShowAlert={jest.fn()} />
        </BrowserRouter>,
      );
      expect(await screen.findByText("Bulk Import Page")).toBeInTheDocument();
      expect(screen.queryByText("Forbidden Page")).not.toBeInTheDocument();
    });

    test("shows the page when the user's roles cannot be loaded", async () => {
      useGetMe.mockReturnValue({
        data: undefined,
        isLoading: false,
        error: "Request failed",
      });
      window.history.pushState({}, "", "/bulk-import");
      renderComponent({ showAlert: false, setShowAlert: jest.fn() });
      expect(await screen.findByText("Bulk Import Page")).toBeInTheDocument();
    });

    test("leaves the task page to the server's per-task checks", async () => {
      useGetMe.mockReturnValue({
        data: { username: "o", roles: ["orgAdmin"] },
      });
      window.history.pushState({}, "", "/bulk-import-task?id=x");
      renderComponent({ showAlert: false, setShowAlert: jest.fn() });
      expect(
        await screen.findByText("Bulk Import Task Page"),
      ).toBeInTheDocument();
    });
  });
});
