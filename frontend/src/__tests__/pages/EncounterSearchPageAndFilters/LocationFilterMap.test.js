import React from "react";
import {
  render,
  renderHook,
  screen,
  fireEvent,
  act,
} from "@testing-library/react";
import axios from "axios";
import { IntlProvider } from "react-intl";
import { observer } from "mobx-react-lite";
import LocationFilterMap from "../../../components/filterFields/LocationFilterMap";
import Chip from "../../../components/Chip";
import EncounterFormStore from "../../../pages/SearchPages/stores/EncounterFormStore";
import useFilterEncounters from "../../../models/encounters/useFilterEncounters";
import useFilterEncountersWithMediaAssets from "../../../models/encounters/useFilterEncountersWithMediaAssets";
import useFetch from "../../../hooks/useFetch";
import de from "../../../locale/de.json";
import en from "../../../locale/en.json";
import es from "../../../locale/es.json";
import fr from "../../../locale/fr.json";
import it from "../../../locale/it.json";

// Use real translations instead of the English mock in setupTests.js.
jest.mock("react-intl", () => jest.requireActual("react-intl"));
jest.mock("axios", () => ({
  __esModule: true,
  default: { request: jest.fn() },
}));
jest.mock("../../../components/Map", () => () => null);
jest.mock("../../../hooks/useFetch", () => ({
  __esModule: true,
  default: jest.fn(),
}));
jest.mock("../../../hooks/useFetchManual", () => ({
  useFetchManual: jest.fn(),
}));
jest.mock("../../../SiteSettingsContext", () => ({
  useSiteSettings: () => ({ data: {} }),
}));

const SITE_DATA = {
  locationData: { locationID: [{ id: "loc-1", name: "North Bay" }] },
};
const NO_LOCATION_ID_QUERY = {
  bool: {
    should: [
      { bool: { must_not: { exists: { field: "locationId" } } } },
      { term: { locationId: "" } },
    ],
    minimum_should_match: 1,
  },
};
const COUNTRY_QUERY = { terms: { country: ["Kenya"] } };
const MEDIA_QUERY = { range: { numberMediaAssets: { gte: 1 } } };
const GERMAN_LABEL = de.FILTER_NO_LOCATION_ID;

const AppliedChips = observer(({ store }) => (
  <div data-testid="summary">
    {store.appliedFilters.map((filter) => (
      <Chip key={filter.filterId}>{filter}</Chip>
    ))}
  </div>
));

const createStore = () => {
  const store = new EncounterFormStore();
  store.setSiteSettingsLoading(false);
  return store;
};

const renderInGerman = (children) =>
  render(
    <IntlProvider locale="de" messages={de} onError={() => {}}>
      {children}
    </IntlProvider>,
  );

const renderFilter = (store) =>
  renderInGerman(
    <>
      <LocationFilterMap data={SITE_DATA} store={store} />
      <AppliedChips store={store} />
    </>,
  );

const getCheckbox = () => screen.getByRole("checkbox");
const getSummary = () => screen.getByTestId("summary");

const selectNorthBay = () => {
  fireEvent.keyDown(screen.getByRole("combobox"), { key: "ArrowDown" });
  fireEvent.click(screen.getByText("North Bay"));
};

const locationFilters = (store) =>
  store.formFilters.filter((filter) => filter.filterId === "locationId");

describe("search for encounters without a location ID", () => {
  beforeEach(() => {
    sessionStorage.clear();
    useFetch.mockClear();
    axios.request.mockClear();
  });

  test("adds the missing-or-empty query and keeps other filters on uncheck", () => {
    const store = createStore();
    store.addFilter("country", "filter", COUNTRY_QUERY, "Country");
    renderFilter(store);
    expect(getCheckbox()).not.toBeChecked();
    expect(getCheckbox()).toHaveAccessibleName(GERMAN_LABEL);

    fireEvent.click(getCheckbox());

    expect(getCheckbox()).toBeChecked();
    expect(locationFilters(store)).toHaveLength(1);
    expect(locationFilters(store)[0]).toMatchObject({
      clause: "filter",
      query: NO_LOCATION_ID_QUERY,
    });

    fireEvent.click(getCheckbox());

    expect(getCheckbox()).not.toBeChecked();
    expect(store.formFilters.map((filter) => filter.filterId)).toEqual([
      "country",
    ]);
  });

  test("a selected location and the checkbox replace each other", () => {
    const store = createStore();
    renderFilter(store);

    selectNorthBay();
    expect(locationFilters(store)[0].query).toEqual({
      terms: { locationId: ["loc-1"] },
    });

    fireEvent.click(getCheckbox());
    expect(locationFilters(store)).toHaveLength(1);
    expect(locationFilters(store)[0].query).toEqual(NO_LOCATION_ID_QUERY);
    expect(screen.queryByText("North Bay")).not.toBeInTheDocument();

    selectNorthBay();
    expect(locationFilters(store)).toHaveLength(1);
    expect(locationFilters(store)[0].query).toEqual({
      terms: { locationId: ["loc-1"] },
    });
    expect(getCheckbox()).not.toBeChecked();
  });

  test("restores from session storage, and uncheck or reset clears the summary", () => {
    const original = createStore();
    const { unmount } = renderFilter(original);
    fireEvent.click(getCheckbox());
    act(() => original.applyFilters());
    expect(getSummary()).toHaveTextContent(GERMAN_LABEL);
    unmount();

    const restored = createStore();
    restored.getFiltersFromStorage();
    renderFilter(restored);
    expect(getCheckbox()).toBeChecked();
    expect(getSummary()).toHaveTextContent(GERMAN_LABEL);

    fireEvent.click(getCheckbox());
    act(() => restored.applyFilters());
    expect(getCheckbox()).not.toBeChecked();
    expect(getSummary()).not.toHaveTextContent(GERMAN_LABEL);
    expect(sessionStorage.getItem("formData")).toBeNull();

    fireEvent.click(getCheckbox());
    act(() => restored.applyFilters());
    expect(getSummary()).toHaveTextContent(GERMAN_LABEL);
    act(() => restored.resetFilters());
    expect(getCheckbox()).not.toBeChecked();
    expect(getSummary()).not.toHaveTextContent(GERMAN_LABEL);
  });

  test("does not treat another locationId bool query as the checkbox", () => {
    const store = createStore();
    store.addFilter(
      "locationId",
      "filter",
      { bool: { must: [{ term: { locationId: "loc-1" } }] } },
      "Location ID",
    );
    store.applyFilters();
    renderFilter(store);

    expect(getCheckbox()).not.toBeChecked();
    expect(getSummary()).not.toHaveTextContent(GERMAN_LABEL);
  });

  test("list and gallery send the query together with other filters", async () => {
    const store = createStore();
    store.addFilter("country", "filter", COUNTRY_QUERY, "Country");
    renderFilter(store);
    fireEvent.click(getCheckbox());
    act(() => store.applyFilters());

    renderHook(() => useFilterEncounters({ queries: store.appliedFilters }));

    expect(useFetch.mock.calls[0][0].data).toEqual({
      query: {
        bool: {
          filter: [COUNTRY_QUERY, NO_LOCATION_ID_QUERY],
          must_not: [],
          must: [],
        },
      },
    });

    const { result } = renderHook(() =>
      useFilterEncountersWithMediaAssets({
        queries: store.mediaAssetsSearchQuery,
      }),
    );
    await result.current.fetchMediaAssets();

    expect(axios.request.mock.calls[0][0].data).toEqual({
      query: {
        bool: {
          filter: [COUNTRY_QUERY, NO_LOCATION_ID_QUERY, MEDIA_QUERY],
          must_not: [],
          must: [],
        },
      },
    });
  });

  test("keeps the submitter summary unchanged", () => {
    renderInGerman(
      <Chip>
        {{
          filterId: "submitters",
          clause: "filter",
          filterKey: "Submitter",
          query: {
            bool: {
              should: [
                { wildcard: { photographers: "*ann*" } },
                { wildcard: { submitters: "*ann*" } },
              ],
            },
          },
        }}
      </Chip>,
    );

    expect(screen.getByText('Submitter matches "*ann*"')).toBeInTheDocument();
  });

  test.each(Object.entries({ de, en, es, fr, it }))(
    "%s has the checkbox label",
    (_, messages) => {
      expect(messages.FILTER_NO_LOCATION_ID).toBeTruthy();
    },
  );
});
