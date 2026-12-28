import React from "react";
import axios from "axios";
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { QueryClient, QueryClientProvider } from "react-query";
import { IntlProvider } from "react-intl";
import messages from "../../../locale/en.json";
import AuthenticatedSwitch from "../../../AuthenticatedSwitch";
import queryKeys from "../../../constants/queryKeys";
import Organizations from "../../../pages/Organizations/Organizations";

jest.unmock("react-intl");
jest.mock("axios");
jest.mock("../../../components/AuthenticatedAppHeader", () => () => null);
jest.mock("../../../components/Footer", () => () => null);
jest.mock("../../../pages/errorPages/Forbidden", () => () => (
  <span>Forbidden</span>
));

const endpoint = "/api/v3/organizations/memberships";
const bay = { name: "Bay Lab", id: "b" };
const reef = { name: "Reef & Sea", id: "r" };
const manager = {
  username: "anna",
  id: "01",
  orgAdmin: true,
  fullName: "Anna Day",
};
const visitor = {
  username: "anne",
  id: "02",
  orgAdmin: false,
  fullName: "Anne Ray",
};
const service = { id: "03", username: "api-user", serviceAccount: true };
const scope = { actorId: "admin-id", context: "context0" };
const result = (data) => ({ data: { success: true, ...scope, ...data } });
let organizations, members;

const read = (url, { params }) => {
  if (url !== endpoint) throw new Error("Unexpected URL");
  if (params.q) return Promise.resolve(result({ users: [manager, visitor] }));
  if (params.id)
    return Promise.resolve(
      result({
        members,
        organization: organizations.find((o) => o.id === params.id),
      }),
    );
  return Promise.resolve(result({ organizations }));
};

beforeEach(() => {
  organizations = [reef, bay];
  members = [manager, service];
  axios.get.mockReset().mockImplementation(read);
  axios.post.mockReset();
});

function open(query = "") {
  const client = new QueryClient();
  const page = (paused) => (
    <QueryClientProvider client={client}>
      <IntlProvider locale="en" messages={messages}>
        <MemoryRouter initialEntries={["/admin/organizations" + query]}>
          <Organizations actorId={scope.actorId} paused={paused} />
        </MemoryRouter>
      </IntlProvider>
    </QueryClientProvider>
  );
  const { rerender } = render(page(false));
  return (paused) => rerender(page(paused));
}

const dialog = () => within(screen.getByRole("dialog"));
const button = (name) => dialog().getByRole("button", { name });
const fill = (element, value) =>
  fireEvent.change(element, { target: { value } });
async function removeAnna() {
  fireEvent.click(await screen.findByRole("button", { name: "Remove anna" }));
  fireEvent.click(button("Remove member"));
}

test("bookmark filters without writing, and removing a manager requires explicit confirmation", async () => {
  open(
    "?review=1&organization=Reef+%26+Sea&remove=1&username=anna&commit=true",
  );
  const remove = await screen.findByRole("button", { name: "Remove anna" });
  expect(screen.getByLabelText(messages.ROSTER_FIND)).toHaveValue("anna");
  expect(screen.getByText(messages.ORG_BOOKMARK)).toBeInTheDocument();
  expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  fireEvent.click(remove);
  expect(
    dialog().getByText("Remove anna from Reef & Sea?"),
  ).toBeInTheDocument();
  expect(dialog().getByText(messages.ORG_IS_MANAGER)).toBeInTheDocument();
  expect(dialog().getByText(messages.ORG_ONLY_MANAGER)).toBeInTheDocument();
  expect(dialog().getByText(messages.ORG_REMOVE_EFFECT)).toBeInTheDocument();
  expect(axios.post).not.toHaveBeenCalled();
  axios.post.mockImplementation(() => {
    members = [service];
    return Promise.resolve(
      result({ userId: "01", organization: reef, changed: true }),
    );
  });
  fireEvent.click(button("Remove member"));
  expect(axios.post).toHaveBeenCalledWith(
    endpoint,
    {
      ...scope,
      action: "remove",
      organizationId: "r",
      name: "Reef & Sea",
      userId: "01",
      username: "anna",
      orgAdmin: true,
    },
    expect.objectContaining({
      headers: {
        "Content-Type": "application/json",
        "X-Requested-With": "XMLHttpRequest",
      },
    }),
  );
  const status = await screen.findByText(messages.ORG_REMOVED);
  expect(status).toHaveFocus();
  await waitFor(() =>
    expect(screen.queryByText("Anna Day")).not.toBeInTheDocument(),
  );
  fireEvent.click(screen.getByText(messages.ORG_CREATE));
  expect(screen.queryByText(messages.ORG_REMOVED)).not.toBeInTheDocument();
});

test("add chooses an account from search, excludes existing members and saves only once", async () => {
  open();
  await screen.findByText("Anna Day");
  expect(
    screen.queryByRole("button", { name: "Remove api-user" }),
  ).not.toBeInTheDocument();
  expect(screen.getByText(messages.ORG_MANAGED)).toBeInTheDocument();
  fireEvent.click(screen.getByText(messages.ORG_ADD));
  expect(dialog().getByRole("group", { name: "User" })).toBeVisible();
  fill(dialog().getByLabelText(messages.ORG_USER_SEARCH), "ann");
  const match = await dialog().findByRole("radio", { name: /anne/i });
  expect(dialog().getByRole("radio", { name: /anna/i })).toBeDisabled();
  fireEvent.click(match);
  fireEvent.click(button(messages.ORG_REVIEW));
  expect(dialog().getByText("Add anne to Bay Lab?")).toBeInTheDocument();
  fireEvent.click(button(messages.PREVIOUS));
  expect(dialog().getByLabelText(messages.ORG_USER_SEARCH)).toHaveFocus();
  expect(button(messages.ORG_REVIEW)).toBeDisabled();
  fireEvent.click(await dialog().findByRole("radio", { name: /anne/i }));
  fireEvent.click(button(messages.ORG_REVIEW));
  expect(axios.post).not.toHaveBeenCalled();
  axios.post.mockImplementation(() => {
    members = [...members, visitor];
    return Promise.resolve(
      result({ userId: "02", organization: bay, changed: true }),
    );
  });
  const save = button(messages.ORG_ADD);
  fireEvent.click(save);
  fireEvent.click(save);
  expect(axios.post).toHaveBeenCalledTimes(1);
  expect(await screen.findByText(messages.ORG_ADDED)).toBeInTheDocument();
  expect(
    await screen.findByRole("button", { name: "Remove anne" }),
  ).toBeInTheDocument();
});

test("create starts with a user and selects the newly created organization", async () => {
  organizations = [];
  open("?review=1&create=1&organization=Reef+%26+Sea&username=anna");
  fireEvent.click(await screen.findByText(messages.ORG_CREATE));
  expect(dialog().getByLabelText(messages.ORG_NAME)).toHaveValue(reef.name);
  expect(dialog().getByRole("group", { name: "Initial User" })).toBeVisible();
  expect(button(messages.ORG_REVIEW)).toBeDisabled();
  fireEvent.click(await dialog().findByRole("radio", { name: /anna/i }));
  fireEvent.click(button(messages.ORG_REVIEW));
  axios.post.mockImplementation(() => {
    organizations = [reef];
    return Promise.resolve(
      result({ userId: "01", organization: reef, changed: true }),
    );
  });
  fireEvent.click(button(messages.ORG_CREATE));
  expect(axios.post.mock.calls[0][1]).toEqual({
    ...scope,
    action: "create",
    name: reef.name,
    userId: "01",
    username: "anna",
    orgAdmin: true,
  });
  expect(await screen.findByText(messages.ORG_CREATED)).toBeInTheDocument();
  expect(await screen.findByText("Anna Day")).toBeInTheDocument();
  expect(screen.getByText(reef.name)).toBeInTheDocument();
});

test("an unconfirmed write and failed refresh retain the selected organization and warning", async () => {
  open();
  await screen.findByText("Anna Day");
  // Choose the second organization by keyboard, so a remount would visibly reset it.
  const select = screen.getByRole("combobox", { name: messages.ORG_NAME });
  for (const key of ["ArrowDown", "End", "Enter"])
    fireEvent.keyDown(select, { key });
  await screen.findByText(reef.name);
  axios.post.mockImplementation(() => {
    axios.get.mockRejectedValue(new Error("offline"));
    return Promise.reject(new Error("timeout"));
  });
  await removeAnna();
  expect(await screen.findByText(messages.ROSTER_ERROR)).toBeInTheDocument();
  expect(dialog().getByRole("alert")).toHaveTextContent(
    messages.ORG_SAVE_ERROR,
  );
  expect(dialog().getByRole("alert")).toHaveFocus();
  expect(
    dialog().queryByRole("button", { name: messages.ORG_REMOVE }),
  ).toBeNull();
  fireEvent.click(button(messages.CLOSE));
  expect(screen.getByText(messages.ORG_SAVE_ERROR)).toHaveFocus();
  axios.get.mockImplementation(read);
  fireEvent.click(screen.getByText(messages.RETRY));
  await screen.findByText("Anna Day");
  expect(screen.getByText(reef.name)).toBeInTheDocument();
  expect(axios.post).toHaveBeenCalledTimes(1);
});

test.each([
  [{ data: "<html>Sign in</html>" }],
  [
    result({
      context: "other",
      organization: bay,
      userId: "01",
      changed: true,
    }),
  ],
  [
    result({
      actorId: "other",
      organization: bay,
      userId: "01",
      changed: true,
    }),
  ],
])(
  "a changed session clears private data and the pending change",
  async (response) => {
    open();
    axios.post.mockResolvedValue(response);
    await removeAnna();
    expect(await screen.findByText(messages.ORG_DENIED)).toBeInTheDocument();
    expect(screen.queryByRole("table")).not.toBeInTheDocument();
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  },
);

test("a role change on the target account requires a new review", async () => {
  open();
  axios.post.mockRejectedValue({
    response: { status: 409, data: { error: "changed" } },
  });
  await removeAnna();
  expect(await screen.findByText(messages.ORG_CHANGED)).toBeInTheDocument();
  expect(
    dialog().queryByRole("button", { name: messages.ORG_REMOVE }),
  ).toBeNull();
});

test("ambiguous legacy names never select an arbitrary organization", async () => {
  organizations = [bay, { ...reef, name: bay.name }];
  open("?review=1&organization=Bay+Lab");
  expect(
    await screen.findByText(/single organization named Bay Lab/),
  ).toBeInTheDocument();
  expect(screen.queryByRole("table")).not.toBeInTheDocument();
  expect(axios.get).toHaveBeenCalledTimes(1);
  expect(axios.post).not.toHaveBeenCalled();
});

test("a user session refresh failure disables a pending edit until recovery", async () => {
  const pause = open();
  fireEvent.click(await screen.findByRole("button", { name: "Remove anna" }));
  const remove = button(messages.ORG_REMOVE);
  pause(true);
  expect(remove).toBeDisabled();
  expect(dialog().getByRole("alert")).toHaveTextContent(messages.ROSTER_ERROR);
  await act(async () => pause(false));
  expect(remove).toBeEnabled();
  expect(axios.post).not.toHaveBeenCalled();
});

test("real session refetch keeps a review through a server outage and discards it on denial", async () => {
  const client = new QueryClient();
  const me = {
    status: 200,
    data: { id: scope.actorId, canManageOrganizations: true },
  };
  axios.request.mockReset().mockResolvedValue(me);
  render(
    <QueryClientProvider client={client}>
      <IntlProvider locale="en" messages={messages}>
        <MemoryRouter initialEntries={["/admin/organizations"]}>
          <AuthenticatedSwitch />
        </MemoryRouter>
      </IntlProvider>
    </QueryClientProvider>,
  );
  fireEvent.click(await screen.findByRole("button", { name: "Remove anna" }));
  const confirm = button(messages.ORG_REMOVE);
  axios.request.mockRejectedValueOnce({ response: { status: 503 } });
  await act(async () => {
    await client.invalidateQueries(queryKeys.me);
  });
  expect(button(messages.ORG_REMOVE)).toBe(confirm);
  expect(confirm).toBeDisabled();
  fireEvent.click(button(messages.RETRY));
  await waitFor(() => expect(confirm).toBeEnabled());
  axios.request.mockRejectedValueOnce({ response: { status: 403 } });
  await act(async () => {
    await client.invalidateQueries(queryKeys.me);
  });
  await screen.findByText("Forbidden");
  expect(confirm).not.toBeInTheDocument();
  expect(axios.post).not.toHaveBeenCalled();
});

test("a filtered roster does not hide another manager from the removal check", async () => {
  members.push({ ...visitor, orgAdmin: true });
  open("?review=1&organization=Bay+Lab&remove=1&username=anna");
  fireEvent.click(await screen.findByRole("button", { name: "Remove anna" }));
  expect(dialog().queryByText(messages.ORG_ONLY_MANAGER)).toBeNull();
});
