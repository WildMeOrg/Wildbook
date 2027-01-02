import React from "react";
import { act, render, screen } from "@testing-library/react";
import { IntlProvider } from "react-intl";
import { QueryClient, QueryClientProvider } from "react-query";
import axios from "axios";
import LocationIDCheck from "../../pages/LocationIDCheck";
import { SiteSettingsProvider } from "../../SiteSettingsContext";
import queryKeys from "../../constants/queryKeys";
import de from "../../locale/de.json";
import en from "../../locale/en.json";
import es from "../../locale/es.json";
import fr from "../../locale/fr.json";
import it from "../../locale/it.json";

// setupTests.js replaces react-intl with a version that never interpolates
// values; use the real one so column numbers and translations are checked.
jest.mock("react-intl", () => jest.requireActual("react-intl"));
jest.mock("axios");
jest.mock("../../pages/errorPages/Forbidden", () => {
  const React = require("react");
  function Forbidden() {
    return React.createElement("div", null, "Forbidden page");
  }
  return { __esModule: true, default: Forbidden };
});
jest.mock("../../pages/errorPages/ServerError", () => {
  const React = require("react");
  function ServerError() {
    return React.createElement("div", null, "Server error page");
  }
  return { __esModule: true, default: ServerError };
});

const LOCALES = [
  ["en", en],
  ["de", de],
  ["es", es],
  ["fr", fr],
  ["it", it],
];

const node = (id, name, locationID = []) => ({ id, name, locationID });
const settings = (...locationID) => ({ locationData: { locationID } });

const threeOccurrences = settings(
  node("1", "One", [node("1a", "First")]),
  node("2", "Two", [node("2a", "Two A", [node("1a", "Second")])]),
  node("1a", "Third"),
  node("3", "Three A"),
  node("3", "Three B"),
);

const ok = (data) => () => Promise.resolve({ status: 200, data });
const fail = () => Promise.reject(new Error("Network Error"));
const never = () => new Promise(() => {});

const renderPage = ({
  user = ok({ username: "test", roles: ["admin"] }),
  siteSettings = ok(threeOccurrences),
  locale = "en",
  messages = en,
  client = new QueryClient(),
} = {}) => {
  axios.request.mockImplementation(({ url }) =>
    url === "/api/v3/user" ? user() : siteSettings(),
  );
  return render(
    <QueryClientProvider client={client}>
      <IntlProvider locale={locale} messages={messages}>
        <SiteSettingsProvider>
          <LocationIDCheck />
        </SiteSettingsProvider>
      </IntlProvider>
    </QueryClientProvider>,
  );
};

const cellTexts = () =>
  screen.getAllByRole("cell").map((cell) => cell.textContent);

const expectNoCleanResult = () =>
  expect(screen.queryByText(en.LOCATION_ID_CHECK_NONE)).not.toBeInTheDocument();

describe("LocationIDCheck results", () => {
  beforeEach(() => axios.request.mockReset());

  test("shows one name column per occurrence of the most repeated id", async () => {
    renderPage();

    expect(await screen.findByText("Third")).toBeInTheDocument();
    expect(screen.getByText("duplicate LocationID")).toBeInTheDocument();
    expect(screen.getByText("locationID name 1")).toBeInTheDocument();
    expect(screen.getByText("locationID name 2")).toBeInTheDocument();
    expect(screen.getByText("locationID name 3")).toBeInTheDocument();
    expect(screen.queryByText("locationID name 4")).not.toBeInTheDocument();
    expect(cellTexts()).toEqual([
      "1a",
      "First",
      "Second",
      "Third",
      "3",
      "Three A",
      "Three B",
      "",
    ]);
    expectNoCleanResult();
  });

  test("shows two name columns when no id occurs more than twice", async () => {
    renderPage({
      siteSettings: ok(settings(node("1a", "First"), node("1a", "Second"))),
    });

    expect(await screen.findByText("Second")).toBeInTheDocument();
    expect(screen.getByText("locationID name 2")).toBeInTheDocument();
    expect(screen.queryByText("locationID name 3")).not.toBeInTheDocument();
  });

  test("marks an occurrence that has no name", async () => {
    renderPage({
      siteSettings: ok(settings({ id: "1a" }, node("1a", "Second"))),
    });

    expect(await screen.findByText("Second")).toBeInTheDocument();
    expect(cellTexts()).toEqual(["1a", "(no name)", "Second"]);
  });

  test.each([
    ["every id is unique", settings(node("1", "One", [node("1a", "One A")]))],
    ["the location list is empty", settings()],
    [
      "some entries only group others and have no id",
      settings({ name: "Group", locationID: [node("1", "One")] }, { name: "A" }),
    ],
    ["different ids share a name", settings(node("1", "A"), node("2", "A"))],
  ])("shows the clean message when %s", async (_, data) => {
    renderPage({ siteSettings: ok(data) });

    expect(
      await screen.findByText("No duplicates to resolve"),
    ).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });
});

describe("LocationIDCheck table", () => {
  beforeEach(() => axios.request.mockReset());

  test("counts name columns across all pages", async () => {
    const pairs = Array.from({ length: 10 }, (_, index) => [
      node(`id-${index}`, `A${index}`),
      node(`id-${index}`, `B${index}`),
    ]).flat();
    const last = ["X", "Y", "Z"].map((name) => node("last", name));
    renderPage({ siteSettings: ok(settings(...pairs, ...last)) });

    expect(await screen.findByText("B9")).toBeInTheDocument();
    // the row that needs the third column is on the second page
    expect(screen.queryByText("last")).not.toBeInTheDocument();
    expect(screen.getByText("locationID name 3")).toBeInTheDocument();
  });

  test("lets long headers, ids and names wrap", async () => {
    renderPage();

    expect(await screen.findByText("Third")).toHaveStyle("white-space: normal");
    ["duplicate LocationID", "locationID name 3", "1a"].forEach((text) =>
      expect(screen.getByText(text)).toHaveStyle("white-space: normal"),
    );
  });
});

describe("LocationIDCheck without complete data", () => {
  beforeEach(() => axios.request.mockReset());

  test.each([
    ["the request fails", fail],
    // the server answers 200 without locationData when it cannot read the list
    ["the response has no location list", ok({ siteName: "Test" })],
    ["the location list is malformed", ok({ locationData: {} })],
  ])("shows an error, not a clean result, when %s", async (_, siteSettings) => {
    renderPage({ siteSettings });

    expect(
      await screen.findByText(en.LOCATION_ID_CHECK_UNAVAILABLE),
    ).toBeInTheDocument();
    expectNoCleanResult();
  });

  test("shows no result while the settings are loading", async () => {
    renderPage({ siteSettings: never });

    expect(
      await screen.findByText(en.LOCATION_ID_CHECK_TITLE),
    ).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
    expectNoCleanResult();
  });

  test("withdraws a clean result when a refresh fails", async () => {
    const client = new QueryClient();
    let respond = ok(settings(node("1", "One")));
    renderPage({ client, siteSettings: () => respond() });
    expect(
      await screen.findByText(en.LOCATION_ID_CHECK_NONE),
    ).toBeInTheDocument();

    respond = fail;
    await act(async () => {
      await client.refetchQueries(queryKeys.siteInfo);
    });

    expect(
      await screen.findByText(en.LOCATION_ID_CHECK_UNAVAILABLE),
    ).toBeInTheDocument();
    expectNoCleanResult();
  });

  test("warns instead of showing a clean result when an entry is malformed", async () => {
    renderPage({
      siteSettings: ok(settings(node("1", "One"), null)),
    });

    expect(await screen.findByRole("alert")).toHaveTextContent(
      "1 part of the location list is malformed and was not checked.",
    );
    expectNoCleanResult();
  });

  test("shows the duplicates it found together with the warning", async () => {
    renderPage({
      siteSettings: ok(
        settings(
          node("1a", "First"),
          node("1a", "Second", "not a list"),
          null,
        ),
      ),
    });

    expect(await screen.findByText("Second")).toBeInTheDocument();
    expect(screen.getByRole("alert")).toHaveTextContent(
      "2 parts of the location list are malformed and were not checked.",
    );
  });
});

describe("LocationIDCheck access", () => {
  beforeEach(() => axios.request.mockReset());

  test.each([
    ["researcher", ["researcher"]],
    ["orgAdmin", ["orgAdmin"]],
    ["no role", []],
    ["missing roles", undefined],
    ["a role that only contains the word admin", ["nonadmin"]],
    ["roles as text", "nonadmin"],
    ["roles as an object", { admin: true }],
  ])("refuses a user with %s", async (_, roles) => {
    renderPage({ user: ok({ username: "test", roles }) });

    expect(await screen.findByText("Forbidden page")).toBeInTheDocument();
    expect(
      screen.queryByText(en.LOCATION_ID_CHECK_TITLE),
    ).not.toBeInTheDocument();
  });

  test("shows an error page when the user cannot be loaded", async () => {
    renderPage({ user: fail });

    expect(await screen.findByText("Server error page")).toBeInTheDocument();
    expect(
      screen.queryByText(en.LOCATION_ID_CHECK_TITLE),
    ).not.toBeInTheDocument();
  });

  describe("with an admin already cached", () => {
    const cachedAdmin = () => {
      const client = new QueryClient();
      client.setQueryData(queryKeys.me, {
        status: 200,
        data: { username: "test", roles: ["admin"] },
      });
      return client;
    };

    test("waits for the fresh user", async () => {
      renderPage({ client: cachedAdmin(), user: never });
      await act(async () => {
        await new Promise((resolve) => setTimeout(resolve, 0));
      });

      expect(axios.request).toHaveBeenCalledWith(
        expect.objectContaining({ url: "/api/v3/user" }),
      );
      expect(
        screen.queryByText(en.LOCATION_ID_CHECK_TITLE),
      ).not.toBeInTheDocument();
    });

    test("shows an error page when the fresh user cannot be loaded", async () => {
      renderPage({ client: cachedAdmin(), user: fail });

      expect(await screen.findByText("Server error page")).toBeInTheDocument();
      expect(
        screen.queryByText(en.LOCATION_ID_CHECK_TITLE),
      ).not.toBeInTheDocument();
    });

    test("refuses a user who is no longer an admin", async () => {
      renderPage({
        client: cachedAdmin(),
        user: ok({ username: "test", roles: ["researcher"] }),
      });

      expect(await screen.findByText("Forbidden page")).toBeInTheDocument();
    });
  });

  test("shows nothing of the report while the user is loading", () => {
    renderPage({ user: never });

    expect(
      screen.queryByText(en.LOCATION_ID_CHECK_TITLE),
    ).not.toBeInTheDocument();
    expect(screen.queryByText("Forbidden page")).not.toBeInTheDocument();
  });
});

describe("LocationIDCheck translations", () => {
  beforeEach(() => axios.request.mockReset());

  const keysOf = (messages) =>
    Object.keys(messages)
      .filter((key) => key.startsWith("LOCATION_ID_CHECK_"))
      .sort();

  test.each(LOCALES)("%s has every message", (_, messages) => {
    expect(keysOf(messages)).toEqual(keysOf(en));
    keysOf(messages).forEach((key) => expect(messages[key]).toBeTruthy());
    expect(messages.LOCATION_ID_CHECK_NAME_COLUMN).toContain("{number}");
    expect(messages.LOCATION_ID_CHECK_INCOMPLETE).toContain("{count, plural,");
  });

  test.each(LOCALES)("%s words the warning by count", async (locale, messages) => {
    const { unmount } = renderPage({
      locale,
      messages,
      siteSettings: ok(settings(null)),
    });
    const one = (await screen.findByRole("alert")).textContent;
    unmount();

    renderPage({ locale, messages, siteSettings: ok(settings(null, null)) });
    const two = (await screen.findByRole("alert")).textContent;

    expect(one).toContain("1");
    expect(two).toContain("2");
    expect(two.replace("2", "1")).not.toBe(one);
    expect(one + two).not.toMatch(/[{}#]/);
  });

  test.each(LOCALES)("renders the report in %s", async (locale, messages) => {
    renderPage({ locale, messages });

    expect(await screen.findByText("Third")).toBeInTheDocument();
    expect(
      screen.getByText(messages.LOCATION_ID_CHECK_TITLE, { selector: "h1" }),
    ).toBeInTheDocument();
    expect(
      screen.getByText(
        messages.LOCATION_ID_CHECK_NAME_COLUMN.replace("{number}", "3"),
      ),
    ).toBeInTheDocument();
  });
});
