import React from "react";
import { render, screen } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import AuthenticatedSwitch from "../../../AuthenticatedSwitch";
import { authenticatedMenu } from "../../../constants/navMenu";
import useGetMe from "../../../models/auth/users/useGetMe";

jest.mock("../../../models/auth/users/useGetMe");
jest.mock(
  "../../../components/AuthenticatedAppHeader",
  () =>
    function Header({ canManageOrganizations }) {
      return <span data-testid="header">{String(canManageOrganizations)}</span>;
    },
);
jest.mock("../../../components/Footer", () => () => null);
jest.mock(
  "../../../pages/Organizations/Organizations",
  () =>
    function Editor({ actorId, paused }) {
      return (
        <span>
          {paused ? "Paused" : "Editor"} for {actorId}
        </span>
      );
    },
);
jest.mock("../../../pages/errorPages/Forbidden", () => () => (
  <span>Forbidden</span>
));
jest.mock("../../../pages/errorPages/NotFound", () => () => (
  <span>Not found</span>
));

test.each([
  [true, ["admin"], false, true],
  [false, ["orgAdmin"], false, false],
  [false, ["admin"], false, false],
  [undefined, ["admin"], false, false],
  ["true", ["admin"], false, false],
  [true, ["admin"], true, false],
])(
  "both the route and the menu require a current site-admin capability",
  async (capability, roles, isError, allowed) => {
    useGetMe.mockReturnValue({
      data: { id: "actor", roles, canManageOrganizations: capability },
      isError,
    });
    render(
      <MemoryRouter initialEntries={["/admin/organizations"]}>
        <AuthenticatedSwitch showAlert={false} setShowAlert={jest.fn()} />
      </MemoryRouter>,
    );
    expect(
      await screen.findByText(allowed ? "Editor for actor" : "Forbidden"),
    ).toBeInTheDocument();
    expect(screen.getByTestId("header")).toHaveTextContent(String(allowed));
    const adminMenu = authenticatedMenu(
      "user",
      false,
      false,
      false,
      isError ? false : capability,
    ).find((section) => section.ADMINISTER).ADMINISTER;
    expect(
      adminMenu.some(({ href }) => href === "/react/admin/organizations"),
    ).toBe(allowed);
  },
);

test("the editor path uses the same letter case as the server rule", async () => {
  useGetMe.mockReturnValue({
    data: { id: "actor", canManageOrganizations: true },
  });
  render(
    <MemoryRouter initialEntries={["/Admin/Organizations"]}>
      <AuthenticatedSwitch />
    </MemoryRouter>,
  );
  expect(await screen.findByText("Not found")).toBeInTheDocument();
});

test("a transient failure pauses the existing editor; a denial unmounts it", async () => {
  const data = { id: "actor", canManageOrganizations: true };
  const route = () => (
    <MemoryRouter initialEntries={["/admin/organizations"]}>
      <AuthenticatedSwitch />
    </MemoryRouter>
  );
  useGetMe.mockReturnValue({ data });
  const { rerender } = render(route());
  const editor = await screen.findByText("Editor for actor");
  for (const errorStatusCode of [undefined, 408, 429, 503]) {
    useGetMe.mockReturnValue({
      data,
      isError: true,
      isRefetchError: true,
      errorStatusCode,
    });
    rerender(route());
    expect(screen.getByTestId("header")).toHaveTextContent("false");
    expect(editor).toHaveTextContent("Paused for actor");
  }
  useGetMe.mockReturnValue({
    data,
    isError: true,
    isRefetchError: true,
    errorStatusCode: 403,
  });
  rerender(route());
  await screen.findByText("Forbidden");
  expect(editor).not.toBeInTheDocument();
});
