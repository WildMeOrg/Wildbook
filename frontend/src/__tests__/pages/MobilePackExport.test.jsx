import React from "react";
import { render, screen, fireEvent, waitFor, cleanup, act } from "@testing-library/react";
import { IntlProvider } from "react-intl";
import MobilePackExport from "../../pages/SearchPages/components/MobilePackExport";
import messages from "../../locale/en.json";

jest.unmock("react-intl");

const renderExport = () => render(<IntlProvider locale="en" messages={messages}>
  <MobilePackExport searchQueryId="saved-search" />
</IntlProvider>);
const response = (body, status = 200) => Promise.resolve({ ok: status < 400, status, json: async () => body });
const configuration = { enabled: true, profiles: [{ taxonomy: "Equus caballus", featureClass: "horse+face", label: "Equus caballus — horse+face" }] };
const incomplete = { label: "Equus grevyi — zebra", fields: ["mobileDetector.configUrl"] };

async function publish() {
  const button = await screen.findByRole("button", { name: messages.MOBILE_PACK_PUBLISH });
  fireEvent.change(screen.getByLabelText(messages.MOBILE_PACK_NAME), { target: { value: "Test pack" } });
  fireEvent.change(screen.getByLabelText(messages.MOBILE_PACK_PIPELINE), { target: { value: "0" } });
  fireEvent.click(screen.getByRole("checkbox"));
  fireEvent.click(button);
}

afterEach(() => { cleanup(); jest.restoreAllMocks(); });

it.each([200, 403, 404])("hides the whole panel without admin capability (%i)", async (status) => {
  const result = response({ enabled: false }, status);
  global.fetch = jest.fn(() => result);
  const view = renderExport();
  await act(async () => { await result; });
  expect(view.container).toBeEmptyDOMElement();
});

it("explains missing site settings to administrators without offering publication", async () => {
  global.fetch = jest.fn(() => response({ enabled: false, setupIssues: ["mobilePackPublisherToken"] }));
  renderExport();
  expect(await screen.findByText(messages.MOBILE_PACK_UNAVAILABLE)).toBeVisible();
  expect(screen.getByText(/mobilePackPublisherToken.*apiAccessKeys.properties/)).toBeVisible();
  expect(screen.queryByRole("button")).toBeNull();
});

it("explains how to configure the first species profile", async () => {
  global.fetch = jest.fn(() => response({ enabled: true, profiles: [], missingTaxonomies: ["Salamandra salamandra"] }));
  renderExport();
  expect(await screen.findByText(messages.MOBILE_PACK_ADD_PROFILE)).toBeVisible();
  expect(screen.getByText(messages.MOBILE_PACK_NO_PROFILES)).toBeVisible();
  expect(screen.getByText("Salamandra salamandra")).toBeVisible();
  expect(screen.queryByRole("combobox")).toBeNull();
});

it("names bad fields while keeping valid choices and missing species help available", async () => {
  global.fetch = jest.fn(() => response({ ...configuration,
    unavailableProfiles: [incomplete], missingTaxonomies: ["Salamandra salamandra"] }));
  renderExport();
  expect(await screen.findByText(incomplete.label)).toBeVisible();
  expect(screen.getByText("mobileDetector.configUrl")).toBeVisible();
  expect(screen.queryByRole("option", { name: incomplete.label })).toBeNull();
  expect(screen.getByRole("option", { name: configuration.profiles[0].label })).toBeEnabled();
  fireEvent.click(screen.getByText(messages.MOBILE_PACK_MISSING_CHOICE));
  expect(screen.getByText("Salamandra salamandra")).toBeVisible();
});

it("requires an explicit public-release acknowledgement and sends the saved search", async () => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ jobId: "job-one", packId: "pk-one" }));
  renderExport();
  const button = await screen.findByRole("button", { name: messages.MOBILE_PACK_PUBLISH });
  expect(button.disabled).toBe(true);
  const inputs = screen.getAllByRole("textbox");
  fireEvent.change(inputs[0], { target: { value: "Example horses" } });
  fireEvent.change(screen.getByRole("combobox"), { target: { value: "0" } });
  expect(button.disabled).toBe(true);
  fireEvent.click(screen.getByRole("checkbox"));
  fireEvent.click(button);
  await waitFor(() => expect(global.fetch).toHaveBeenCalledTimes(2));
  const [, options] = global.fetch.mock.calls[1];
  expect(options.headers["X-Requested-With"]).toBe("XMLHttpRequest");
  expect(JSON.parse(options.body)).toEqual({ searchQueryId: "saved-search", displayName: "Example horses",
    taxonomy: "Equus caballus", featureClass: "horse+face", confirmPublic: true });
});

it("clears the selection and public acknowledgement if a profile is removed before submission", async () => {
  const other = { taxonomy: "Giraffa giraffa giraffa", featureClass: "giraffe", label: "Giraffa giraffa giraffa — giraffe" };
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ enabled: true, profiles: [other] }, 422));
  renderExport();
  await publish();
  expect(await screen.findByText(messages.MOBILE_PACK_CHANGED)).toBeVisible();
  expect(screen.getByRole("combobox")).toHaveValue("");
  expect(screen.getByRole("checkbox")).not.toBeChecked();
  expect(screen.getByRole("button", { name: messages.MOBILE_PACK_PUBLISH })).toBeDisabled();
  expect(screen.queryByRole("img")).toBeNull();
});

it("clears the old pack ID and acknowledgement if the admin changes the species or region", async () => {
  global.fetch = jest.fn(() => response({ ...configuration, profiles: [
    ...configuration.profiles, { taxonomy: "Equus grevyi", featureClass: "zebra", label: "Equus grevyi — zebra" },
  ] }));
  renderExport();
  const select = await screen.findByRole("combobox");
  fireEvent.change(select, { target: { value: "0" } });
  fireEvent.change(screen.getByLabelText(messages.MOBILE_PACK_ID), { target: { value: "pk-one" } });
  fireEvent.click(screen.getByRole("checkbox"));
  fireEvent.change(select, { target: { value: "1" } });
  expect(screen.getByLabelText(messages.MOBILE_PACK_ID)).toHaveValue("");
  expect(screen.getByRole("checkbox")).not.toBeChecked();
  expect(screen.getByRole("button", { name: messages.MOBILE_PACK_PUBLISH })).toBeDisabled();
});

it.each([403, 200])("stops polling on denial or a login redirect (%i)", async (status) => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ jobId: "job-one", packId: "pk-one" }))
    .mockResolvedValueOnce({ status, ok: status === 200, redirected: status === 200,
      headers: { get: () => "text/html" } });
  const view = renderExport();
  await publish();
  await waitFor(() => expect(view.container).toBeEmptyDOMElement(), { timeout: 3000 });
});

it("replaces the form with setup instructions if publication becomes unavailable", async () => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ enabled: false, setupIssues: ["IA.json"] }, 503));
  renderExport();
  await publish();
  expect(await screen.findByText(messages.MOBILE_PACK_SETUP_IA)).toBeVisible();
  expect(screen.getByText(messages.MOBILE_PACK_CHANGED)).toBeVisible();
  expect(screen.queryByRole("button")).toBeNull();
});

it("hides cached admin diagnostics if permission is denied after opening Export", async () => {
  let deny;
  global.fetch = jest.fn().mockImplementationOnce(() => response({ ...configuration, unavailableProfiles: [incomplete] }))
    .mockImplementationOnce(() => new Promise((resolve) => { deny = resolve; }));
  const view = renderExport();
  await publish();
  await act(async () => { deny(await response({}, 403)); });
  expect(view.container).toBeEmptyDOMElement();
});

it("requires a fresh acknowledgement and removes a previous QR when the next attempt fails", async () => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ jobId: "job-one", packId: "pk-one" }))
    .mockImplementationOnce(() => response({ jobId: "job-one", status: "ready", skippedCount: 0,
      publication: { code: "TEST", url: "/test", qrUrl: "/test-qr" } }))
    .mockImplementationOnce(() => response({ enabled: true, profiles: [], unavailableProfiles: [incomplete] }, 422));
  renderExport();
  await publish();
  expect(await screen.findByRole("img", { name: messages.MOBILE_PACK_QR }, { timeout: 3000 })).toBeVisible();
  expect(screen.getByRole("checkbox")).not.toBeChecked();
  fireEvent.click(screen.getByRole("checkbox"));
  fireEvent.click(screen.getByRole("button", { name: messages.MOBILE_PACK_PUBLISH }));
  expect(await screen.findByText("mobileDetector.configUrl")).toBeVisible();
  expect(screen.queryByRole("img")).toBeNull();
});

it.each([
  ["detectorConfig", messages.MOBILE_PACK_CONFIG_ERROR],
  ["detectorJson", messages.MOBILE_PACK_YOLO_ERROR],
])("displays the %s error without a QR code or private details", async (artifact, message) => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ jobId: "job-one", packId: "pk-one" }))
    .mockImplementationOnce(() => response({ jobId: "job-one", status: "failed",
      failedArtifact: artifact, message: "private detail" }));
  renderExport();
  await publish();
  expect(await screen.findByText(message, {}, { timeout: 3000 })).toBeVisible();
  expect(screen.queryByText("private detail")).toBeNull();
  expect(screen.queryByRole("img")).toBeNull();
});

it("contains a rejected configuration request", async () => {
  global.fetch = jest.fn().mockRejectedValue(new Error("offline"));
  renderExport();
  await waitFor(() => expect(global.fetch).toHaveBeenCalled());
  expect(screen.queryByRole("button")).toBeNull();
});
