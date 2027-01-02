import React from "react";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { IntlProvider } from "react-intl";
import { Loader } from "@googlemaps/js-api-loader";
import { MarkerClusterer } from "@googlemaps/markerclusterer";
import messages from "../../../locale/en.json";
import IndividualMap from "../../../pages/Individual/IndividualMap";

jest.unmock("react-intl");
jest.mock("@googlemaps/js-api-loader", () => ({ Loader: jest.fn() }));
jest.mock("@googlemaps/markerclusterer", () => ({
  MarkerClusterer: jest.fn(),
}));
jest.mock("../../../SiteSettingsContext", () => ({
  useSiteSettings: () => ({ data: { googleMapsKey: "test" } }),
}));

const entries = [
  { id: "a", date: "2021-01-01", point: { lat: 0, lng: 179 } },
  { id: "b", date: "2022", point: { lat: 0, lng: 179 } },
  { id: "c", date: "2023-01-01", point: { lat: 1, lng: -178 } },
];
function show(load) {
  Loader.mockImplementation(() => ({ load }));
  return render(
    <IntlProvider locale="en" messages={messages}>
      <IndividualMap encounters={entries} />
    </IntlProvider>,
  );
}

test("a failed map load leaves a working coordinate plot and encounter table", async () => {
  show(jest.fn().mockRejectedValue(new Error("Offline")));
  fireEvent.click(await screen.findByRole("button", { name: "0, 179" }));
  expect(screen.getByRole("link", { name: "a" })).toBeVisible();
  expect(screen.getByRole("link", { name: "b" })).toBeVisible();
  expect(screen.queryByRole("link", { name: "c" })).not.toBeInTheDocument();
});

test("clusters count encounters, fit the short side of the dateline, and clean up", async () => {
  const map = { fitBounds: jest.fn() };
  const line = { setMap: jest.fn() };
  const cluster = { clearMarkers: jest.fn(), setMap: jest.fn() };
  const maps = {
    Map: jest.fn(() => map),
    Marker: jest.fn((options) => ({ ...options, addListener: jest.fn() })),
    Polyline: jest.fn(() => line),
    SymbolPath: {},
    event: { clearInstanceListeners: jest.fn() },
  };
  MarkerClusterer.mockImplementation(() => cluster);
  const view = show(jest.fn().mockResolvedValue({ maps }));
  await waitFor(() =>
    expect(map.fitBounds).toHaveBeenCalledWith(
      { west: 179, east: -178, south: 0, north: 1 },
      42,
    ),
  );
  const { markers, renderer } = MarkerClusterer.mock.calls[0][0];
  expect(markers).toHaveLength(2);
  expect(markers[0].label.text).toBe("2");
  expect(renderer.render({ markers, position: {} }).label.text).toBe("3");
  expect(maps.Polyline).toHaveBeenCalledTimes(1);
  view.unmount();
  expect(cluster.setMap).toHaveBeenCalledWith(null);
  expect(line.setMap).toHaveBeenCalledWith(null);
  expect(maps.event.clearInstanceListeners).toHaveBeenCalledTimes(2);
});
