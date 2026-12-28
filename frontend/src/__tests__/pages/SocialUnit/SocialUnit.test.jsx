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
import queryKeys from "../../../constants/queryKeys";
import SocialUnit from "../../../pages/SocialUnit/SocialUnit";

jest.unmock("react-intl");
jest.mock("axios");

const name = "Pod A&B + #1 / 守 20%";
const animals = Array.from({ length: 23 }, (_, i) => ({
  id: "X/" + i,
  displayName: "Whale " + i,
  years: i === 0 ? [2001, 2019] : [2008],
  firstSeen: i === 0 ? "2001-02" : "2008",
  nickname: i === 0 ? "Star" : undefined,
  numberEncounters: 23 - i,
  numberLocations: 2,
  sex: i === 10 ? "male" : "female",
  periods:
    i === 0
      ? [
          { role: "Calf", startDate: "2001-03-12", endDate: "2008-10-02" },
          { role: "Mother", startDate: "2019-07-02" },
        ]
      : [{}],
}));

function respond(url, { params }) {
  const members = params.getAll("member");
  return Promise.resolve({
    data: {
      success: true,
      name: params.get("name"),
      ...(members.length
        ? {
            photos: members.map((id) => ({
              id,
              url:
                id === "X/1"
                  ? "data:text/html,invalid"
                  : "/photos/" + id + ".jpg",
            })),
          }
        : { members: animals, nicknames: true }),
    },
  });
}

function open(unit = name) {
  const client = new QueryClient();
  const dom = render(
    <QueryClientProvider client={client}>
      <IntlProvider locale="en" messages={messages}>
        <MemoryRouter
          initialEntries={["/social-unit?name=" + encodeURIComponent(unit)]}
        >
          <SocialUnit />
        </MemoryRouter>
      </IntlProvider>
    </QueryClientProvider>,
  );
  return { client, ...dom };
}

beforeEach(() => {
  axios.request
    .mockReset()
    .mockResolvedValue({ status: 200, data: { id: "anna" } });
  axios.get.mockReset().mockImplementation(respond);
});
const filter = (value) =>
  fireEvent.change(screen.getByLabelText("Filter members"), {
    target: { value },
  });
const table = () => screen.getByRole("table");
const pictures = () =>
  axios.get.mock.calls
    .map(([, o]) => o.params.getAll("member"))
    .filter((ids) => ids.length);

test("preserves the periods, legacy links and date precision with one metric per individual", async () => {
  open();
  const animal = await screen.findByText("Whale 0", { selector: "strong" });
  expect(animal.closest("a")).toHaveAttribute(
    "href",
    "/individuals.jsp?number=X%2F0",
  );
  expect(
    screen.getByText("Open in Individual Search").closest("a"),
  ).toHaveAttribute(
    "href",
    "/individualSearchResults.jsp?community=" + encodeURIComponent(name),
  );
  expect(axios.get.mock.calls[0][1].params.get("name")).toBe(name);
  const row = within(animal.closest("tbody"));
  expect(row.getByText("Mother")).toBeInTheDocument();
  expect(row.getByText("2019-07-02")).toBeInTheDocument();
  expect(row.getByText("2001-02").closest("small")).toHaveTextContent(
    "First seen 2001-02",
  );
  expect(row.getByText("18 years")).toBeInTheDocument();
  expect(
    row.getByRole("img", { name: /2001, 2019/ }).querySelectorAll("circle"),
  ).toHaveLength(2);
  expect(screen.getByText("276")).toBeInTheDocument();
  await waitFor(() =>
    expect(animal.closest("tbody").querySelector("img")).toHaveAttribute(
      "src",
      "/photos/X/0.jpg",
    ),
  );
  expect(pictures()).toHaveLength(1);
  expect(pictures()[0]).toHaveLength(10);
  expect(
    screen.getByText("Whale 1").closest("tbody").querySelector("img"),
  ).toBeNull();
});

test("searches every period, pages and sorts the full roster and resets the page with the year filter", async () => {
  open();
  await screen.findByText("Whale 0", { selector: "strong" });
  fireEvent.click(screen.getByRole("button", { name: "Next" }));
  fireEvent.click(screen.getByRole("button", { name: "Next" }));
  expect(screen.getByText("21–23 of 23")).toBeInTheDocument();
  expect(table()).toHaveFocus();
  const byYear = screen.getByLabelText("Members seen in year");
  fireEvent.change(byYear, { target: { value: "2019" } });
  expect(screen.getByText("1–1 of 1")).toBeInTheDocument();
  expect(screen.getByText("Calf")).toBeInTheDocument();
  expect(screen.getByText(/Showing members seen in 2019/)).toBeInTheDocument();
  expect(screen.getByText("276")).toBeInTheDocument();
  fireEvent.change(byYear, { target: { value: "" } });
  filter("mother");
  expect(
    screen.getByText("Whale 0", { selector: "strong" }),
  ).toBeInTheDocument();
  expect(screen.queryByText("Whale 2")).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole("button", { name: "Clear" }));
  expect(screen.getByLabelText("Filter members")).toHaveFocus();
  fireEvent.click(screen.getByRole("button", { name: "Count" }));
  expect(within(table()).getAllByRole("link")[0]).toHaveTextContent("Whale 22");
  filter("No such whale");
  expect(
    screen.getByText(messages.NO_RESULTS_FOR_SELECTED_VIEW),
  ).toBeInTheDocument();
});

test("rapid filtering does not resolve thumbnails for intermediate pages", async () => {
  open();
  await screen.findByText("Whale 0", { selector: "strong" });
  filter("Whale 1");
  filter("Whale 19");
  await waitFor(() => expect(pictures()).toEqual([["X/19"]]));
});

test("cannot restore the roster after a photo request reports lost access", async () => {
  axios.get
    .mockImplementationOnce(respond)
    .mockRejectedValue({ response: { status: 404 } });
  open();
  await screen.findByText("Whale 0", { selector: "strong" });
  await screen.findByText(messages.UNIT_UNAVAILABLE);
  expect(
    screen.queryByText("Whale 0", { selector: "strong" }),
  ).not.toBeInTheDocument();
  expect(screen.queryByRole("table")).not.toBeInTheDocument();
});

test("missing name does not start a roster request", async () => {
  open(" ");
  expect(
    await screen.findByText(messages.UNIT_UNAVAILABLE),
  ).toBeInTheDocument();
  expect(axios.get).not.toHaveBeenCalled();
});

test("an expired sign-in cannot start a roster request", async () => {
  axios.request.mockRejectedValue({ response: { status: 401 } });
  open();
  expect(await screen.findByText(messages.LOGIN_SIGN_IN)).toBeVisible();
  expect(axios.get).not.toHaveBeenCalled();
});

test("a 401 on account refresh hides the old roster even with a cached account", async () => {
  const { client } = open();
  await screen.findByText("Star");
  axios.request.mockRejectedValue({ response: { status: 401 } });
  await act(() => client.refetchQueries(queryKeys.me));
  expect(await screen.findByText(messages.LOGIN_SIGN_IN)).toBeVisible();
  expect(screen.queryByRole("table")).not.toBeInTheDocument();
  expect(screen.queryByText("Star")).not.toBeInTheDocument();
});

test("an expired session on the photo request clears the roster and offers sign-in", async () => {
  axios.get
    .mockImplementationOnce(respond)
    .mockRejectedValue({ response: { status: 401 } });
  open();
  await screen.findByText("Star");
  expect(
    await screen.findByRole("link", { name: messages.LOGIN_SIGN_IN }),
  ).toHaveAttribute("href", window.location.href);
  expect(screen.queryByRole("table")).not.toBeInTheDocument();
  expect(screen.queryByText("Star")).not.toBeInTheDocument();
});

test("unexpected HTML on the photo request rechecks roster access", async () => {
  axios.get
    .mockImplementationOnce(respond)
    .mockResolvedValueOnce({ data: "<html></html>" })
    .mockRejectedValueOnce({ response: { status: 401 } });
  open();
  await screen.findByText("Star");
  await screen.findByText(messages.LOGIN_SIGN_IN);
  expect(screen.queryByRole("table")).not.toBeInTheDocument();
  expect(screen.queryByText("Star")).not.toBeInTheDocument();
});

test("rejects malformed HTML success and allows retry", async () => {
  axios.get.mockResolvedValueOnce({ data: "<html></html>" });
  open();
  fireEvent.click(await screen.findByText("Retry"));
  expect(
    await screen.findByText("Whale 0", { selector: "strong" }),
  ).toBeInTheDocument();
});

test("filtering for male does not match female", async () => {
  open();
  await screen.findByText("Star");
  filter("mAle");
  expect(screen.getByText("Whale 10")).toBeInTheDocument();
  expect(screen.getByText("1–1 of 1")).toBeInTheDocument();
  filter("female");
  expect(screen.getByText("1–10 of 22")).toBeInTheDocument();
});

test("a missing photo followed by a reduced roster drops the member from the next batch", async () => {
  axios.get
    .mockImplementationOnce(respond)
    .mockRejectedValueOnce({ response: { status: 404 } })
    .mockResolvedValueOnce({
      data: { success: true, name, members: animals.slice(1), nicknames: true },
    });
  open();
  await screen.findByText("Star");
  await waitFor(() => expect(pictures()).toHaveLength(2));
  expect(pictures()[1]).not.toContain("X/0");
  expect(screen.queryByText("Star")).toBeNull();
  expect(screen.getByText("1–10 of 22")).toBeInTheDocument();
});

test("a failed recheck after photo access changes does not leave old names visible", async () => {
  axios.get
    .mockImplementationOnce(respond)
    .mockRejectedValueOnce({ response: { status: 403 } })
    .mockRejectedValueOnce(new Error("offline"));
  open();
  await screen.findByText("Star");
  await screen.findByText(messages.ROSTER_ERROR);
  expect(screen.queryByText("Star")).toBeNull();
  expect(screen.queryByRole("table")).toBeNull();
});

test("changing page aborts an outstanding photo request", async () => {
  let signal;
  axios.get
    .mockImplementationOnce(respond)
    .mockImplementationOnce((_, options) => {
      signal = options.signal;
      return new Promise(() => {});
    });
  open();
  await waitFor(() => expect(signal).toBeDefined());
  fireEvent.click(screen.getByRole("button", { name: "Next" }));
  expect(signal.aborted).toBe(true);
  await waitFor(() => expect(pictures()).toHaveLength(2));
});
