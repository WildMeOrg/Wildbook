import React from "react";
import { render, screen, fireEvent, waitFor, cleanup, act } from "@testing-library/react";
import { IntlProvider } from "react-intl";
import ExportDialog from "../../pages/SearchPages/components/ExportModal";
import messages from "../../locale/en.json";

jest.unmock("react-intl");

const dialog = (open = true, searchQueryId = "saved-search") => (
  <IntlProvider locale="en" messages={messages}>
    <ExportDialog open={open} setOpen={() => {}} searchQueryId={searchQueryId} />
  </IntlProvider>
);
const renderExport = () => render(dialog());
const jobId = "01721c0b-d6f5-4df6-807d-407cd5fae464";
const exporterEmail = "publisher+packs@example.org";
const acknowledgement = (email = exporterEmail, limit = 6) =>
  screen.getByRole("checkbox", { name: messages.MOBILE_PACK_PUBLIC_CONFIRM.replace("{email}", email).replace("{limit}", limit) });
const packSection = () => screen.getByRole("region", { name: messages.MOBILE_PACKS });
const packLink = () => screen.getByRole("link", { name: messages.MOBILE_PACKS });

function expectNoPackSection() {
  expect(screen.queryAllByText(messages.MOBILE_PACKS)).toHaveLength(0);
  expect(screen.queryByText(messages.MOBILE_PACK_TITLE)).toBeNull();
  expect(screen.queryByText(messages.MOBILE_PACK_UNAVAILABLE)).toBeNull();
  expect(screen.getByRole("link", { name: messages.ENCOUNTER_RECORDS })).toHaveClass("active");
}

const response = (body, status = 200) => Promise.resolve({ ok: status < 400, status, json: async () => body });
const configuration = { enabled: true, exporterEmail, maxReferencePhotos: 6, profiles: [{ taxonomy: "Equus caballus", species: "horse", featureClass: "horse+face", label: "Equus caballus — horse+face" }] };
const incomplete = { label: "Equus grevyi — zebra", fields: ["mobileDetector.configUrl"] };

const published = { displayName: "Local horses", species: "horse", featureClass: "horse+face",
  code: "ABCD2345", packId: "pk-test_123", revision: 3 };
const updateButton = () => screen.queryByRole("button", { name: messages.MOBILE_PACK_UPDATE });
async function openLookup(value = "") {
  fireEvent.click(await screen.findByRole("radio", { name: messages.MOBILE_PACK_EXISTING }));
  const input = screen.getByLabelText(messages.MOBILE_PACK_LOOKUP);
  fireEvent.keyDown(input, { key: "ArrowDown" });
  if (value) fireEvent.change(input, { target: { value } });
  return input;
}

async function publish() {
  const button = await screen.findByRole("button", { name: messages.MOBILE_PACK_PUBLISH });
  fireEvent.change(screen.getByLabelText(messages.MOBILE_PACK_NAME), { target: { value: "Test pack" } });
  fireEvent.change(screen.getByLabelText(messages.MOBILE_PACK_PIPELINE), { target: { value: "0" } });
  fireEvent.click(acknowledgement());
  fireEvent.click(button);
}

afterEach(() => { cleanup(); jest.restoreAllMocks(); });

it("places Mobile Packs after Mark Recapture Data and jumps there without resetting the form", async () => {
  global.fetch = jest.fn(() => response(configuration));
  renderExport();
  const section = await screen.findByRole("region", { name: messages.MOBILE_PACKS });
  const link = packLink();
  const sections = ["encounters", "gis", "markrecapture", "mobile-packs"];
  const regions = screen.getAllByRole("region");
  expect(regions.map((item) => item.id)).toEqual(sections);
  const links = screen.getAllByRole("link");
  expect(links.map((item) => item.hash)).toEqual(sections.map((id) => `#${id}`));
  expect(links[0]).toHaveClass("active");
  expect(section).toContainElement(screen.getByLabelText(messages.MOBILE_PACK_NAME));

  section.scrollIntoView = jest.fn();
  fireEvent.click(link);
  expect(link).toHaveClass("active");
  expect(section).toHaveFocus();
  expect(section.scrollIntoView).toHaveBeenCalledWith({ behavior: "smooth", block: "start" });
  fireEvent.change(screen.getByLabelText(messages.MOBILE_PACK_NAME), { target: { value: "My pack" } });
  regions[2].scrollIntoView = jest.fn();
  fireEvent.click(links[2]);
  expect(links[2]).toHaveClass("active");
  fireEvent.click(link);
  expect(screen.getByLabelText(messages.MOBILE_PACK_NAME)).toHaveValue("My pack");
  expect(global.fetch).toHaveBeenCalledTimes(1);
});

it("checks capability only when opened and rechecks it on reopening", async () => {
  const denied = response({ enabled: false });
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => denied);
  const view = render(dialog(false));
  expect(global.fetch).not.toHaveBeenCalled();
  view.rerender(dialog());
  await screen.findByRole("region", { name: messages.MOBILE_PACKS });
  view.rerender(dialog(false));
  await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
  view.rerender(dialog());
  await act(async () => { await denied; });
  expect(global.fetch).toHaveBeenCalledTimes(2);
  expectNoPackSection();
});

it("keeps an ordinary download in progress across closing and reopening", async () => {
  let finish;
  jest.spyOn(console, "error").mockImplementation(() => {});
  global.fetch = jest.fn((url) => url === "/api/v3/mobile-packs" ? response({ enabled: false })
    : new Promise((resolve) => { finish = resolve; }));
  const view = renderExport();
  fireEvent.click(screen.getAllByRole("button", { name: messages.EXPORT_EXCEL_FILE })[0]);
  view.rerender(dialog(false));
  await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
  view.rerender(dialog());
  expect(screen.getByRole("button", { name: messages.EXPORTING })).toBeDisabled();
  await act(async () => { finish(await response({}, 500)); });
  expect(screen.getByRole("alert")).toHaveTextContent("Download failed");
});

it("does not carry consent or a pack ID to another encounter search", async () => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ packs: [published] }))
    .mockImplementationOnce(() => response(configuration));
  const view = renderExport();
  await openLookup("pk-test");
  fireEvent.click(await screen.findByText(/Local horses/));
  fireEvent.click(acknowledgement());
  view.rerender(dialog(true, "other-search"));
  await screen.findByRole("region", { name: messages.MOBILE_PACKS });
  expect(screen.queryByLabelText(messages.MOBILE_PACK_LOOKUP)).toBeNull();
  expect(acknowledgement()).not.toBeChecked();
});

it.each([200, 403, 404])("hides the whole panel without admin capability (%i)", async (status) => {
  const result = response({ enabled: false }, status);
  global.fetch = jest.fn(() => result);
  renderExport();
  await act(async () => { await result; });
  expectNoPackSection();
});

it("explains missing site settings to administrators without offering publication", async () => {
  global.fetch = jest.fn(() => response({ enabled: false, setupIssues: ["mobilePackPublisherToken"] }));
  renderExport();
  expect(await screen.findByText(messages.MOBILE_PACK_UNAVAILABLE)).toBeVisible();
  expect(packLink()).toBeVisible();
  expect(packSection()).toContainElement(screen.getByText(messages.MOBILE_PACK_UNAVAILABLE));
  expect(screen.getByText(/mobilePackPublisherToken.*apiAccessKeys.properties/)).toBeVisible();
  expect(screen.queryByRole("button", { name: messages.MOBILE_PACK_PUBLISH })).toBeNull();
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
    .mockImplementationOnce(() => response({ jobId, packId: "pk-one" }, 202));
  renderExport();
  const button = await screen.findByRole("button", { name: messages.MOBILE_PACK_PUBLISH });
  expect(button.disabled).toBe(true);
  const inputs = screen.getAllByRole("textbox");
  fireEvent.change(inputs[0], { target: { value: "Example horses" } });
  fireEvent.change(screen.getByRole("combobox"), { target: { value: "0" } });
  expect(button.disabled).toBe(true);
  fireEvent.click(acknowledgement());
  fireEvent.click(button);
  await waitFor(() => expect(global.fetch).toHaveBeenCalledTimes(2));
  const [, options] = global.fetch.mock.calls[1];
  expect(options.headers["X-Requested-With"]).toBe("XMLHttpRequest");
  expect(JSON.parse(options.body)).toEqual({ searchQueryId: "saved-search", displayName: "Example horses",
    taxonomy: "Equus caballus", featureClass: "horse+face", confirmPublic: true, confirmedExporterEmail: exporterEmail, confirmedReferenceLimit: 6 });
});

it("disables publishing when the account has no publishable address", async () => {
  global.fetch = jest.fn(() => response({ ...configuration, exporterEmail: undefined }));
  renderExport();
  expect(await screen.findByText(messages.MOBILE_PACK_EMAIL_REQUIRED)).toBeVisible();
  fireEvent.change(screen.getByLabelText(messages.MOBILE_PACK_NAME), { target: { value: "Horses" } });
  fireEvent.change(screen.getByLabelText(messages.MOBILE_PACK_PIPELINE), { target: { value: "0" } });
  expect(screen.getByRole("button", { name: messages.MOBILE_PACK_PUBLISH })).toBeDisabled();
  expect(global.fetch).toHaveBeenCalledTimes(1);
});

it("requires new consent if the signed-in account email changes", async () => {
  const nextEmail = "next@example.org";
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ error: "confirmExporterEmail" }, 409))
    .mockImplementationOnce(() => response({ ...configuration, exporterEmail: nextEmail }));
  renderExport();
  await publish();
  expect(await screen.findByText(messages.MOBILE_PACK_CHANGED)).toBeVisible();
  expect(acknowledgement(nextEmail)).not.toBeChecked();
  expect(screen.getByRole("button", { name: messages.MOBILE_PACK_PUBLISH })).toBeDisabled();
  expect(screen.queryByText(exporterEmail, { exact: false })).toBeNull();
});

it("requires fresh consent if the server changes the reference photo limit", async () => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ error: "confirmReferenceLimit" }, 409))
    .mockImplementationOnce(() => response({ ...configuration, maxReferencePhotos: 4 }));
  renderExport();
  await publish();
  expect(await screen.findByText(messages.MOBILE_PACK_CHANGED)).toBeVisible();
  expect(acknowledgement(exporterEmail, 4)).not.toBeChecked();
  expect(screen.getByRole("button", { name: messages.MOBILE_PACK_PUBLISH })).toBeDisabled();
});

it("cannot publish if an older server omits the limit", async () => {
  global.fetch = jest.fn(() => response({ ...configuration, maxReferencePhotos: undefined }));
  renderExport();
  expect(await screen.findByText(messages.MOBILE_PACK_RELOAD_CONSENT)).toBeVisible();
  expect(screen.getByRole("button", { name: messages.MOBILE_PACK_PUBLISH })).toBeDisabled();
});

it.each(["de", "en", "es", "fr", "it"])("includes the account email and photo limit in the %s consent text", (locale) => {
  const translation = require(`../../locale/${locale}.json`);
  expect(translation.MOBILE_PACK_PUBLIC_CONFIRM).toContain("{email}");
  expect(translation.MOBILE_PACK_PUBLIC_CONFIRM).toContain("{limit}");
  for (const id of ["SEARCH_REQUIRED", "REJECTED", "QUEUE_ERROR", "SUBMIT_UNKNOWN", "STATUS_ERROR", "JOB_FAILED"]) {
    expect(translation[`MOBILE_PACK_${id}`]).toBeTruthy();
  }
  expect(translation.MOBILE_PACK_JOB_LINK).toContain("{id}");
});

it.each(["I agree.", "Publish {limit} photos.", "Publish photos and {email}."])("rejects stale consent text %s", async (text) => {
  global.fetch = jest.fn(() => response({ ...configuration, exporterEmail: "publisher6@example.org" }));
  render(<IntlProvider locale="en" messages={{ ...messages, MOBILE_PACK_PUBLIC_CONFIRM: text }}>
    <ExportDialog open setOpen={() => {}} searchQueryId="saved-search" />
  </IntlProvider>);
  expect(await screen.findByText(messages.MOBILE_PACK_RELOAD_CONSENT)).toBeVisible();
  expect(screen.getByRole("button", { name: messages.MOBILE_PACK_PUBLISH })).toBeDisabled();
});

it.each(["", "ab", " abcd-2345 ", "pk-test", "pk-test_123"])(
  "resolves the site picker or prefix %s to the same update target", async (prefix) => {
    global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
      .mockImplementationOnce(() => response({ packs: [published] }))
      .mockImplementationOnce(() => response({ jobId, packId: published.packId }, 202));
    renderExport();
    await openLookup(prefix);
    const choice = await screen.findByRole("option", { name: /Local horses/ });
    const [url, lookup] = global.fetch.mock.calls[1];
    expect(url).toBe("/api/v3/mobile-packs");
    expect(lookup.headers["X-Requested-With"]).toBe("XMLHttpRequest");
    expect(JSON.parse(lookup.body)).toEqual({ action: "lookup", prefix: prefix.trim() || "pk-" });
    expect(choice).toHaveTextContent(published.code);
    expect(updateButton()).toBeNull();
    fireEvent.click(choice);
    expect(screen.getByLabelText(messages.MOBILE_PACK_NAME)).toHaveValue(published.displayName);
    expect(screen.getByLabelText(messages.MOBILE_PACK_PIPELINE)).toHaveValue("0");
    expect(updateButton()).toBeDisabled();
    fireEvent.click(acknowledgement());
    fireEvent.click(updateButton());
    await waitFor(() => expect(global.fetch).toHaveBeenCalledTimes(3));
    expect(JSON.parse(global.fetch.mock.calls[2][1].body)).toMatchObject({
      packId: published.packId, expectedCode: published.code, expectedRevision: published.revision,
      confirmPublic: true, confirmedExporterEmail: exporterEmail, confirmedReferenceLimit: 6, searchQueryId: "saved-search", taxonomy: "Equus caballus",
    });
  }
);

it("forgets the target and consent when typing again and never creates a pack from an unknown code", async () => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ packs: [published] }))
    .mockImplementationOnce(() => response({ packs: [] }));
  renderExport();
  const input = await openLookup("AB");
  fireEvent.click(await screen.findByText(/Local horses/));
  fireEvent.click(acknowledgement());
  expect(updateButton()).toBeEnabled();
  fireEvent.change(input, { target: { value: "XXXX3333" } });
  expect(updateButton()).toBeNull();
  expect(await screen.findByText(messages.MOBILE_PACK_NO_MATCH)).toBeVisible();
  expect(screen.queryByRole("button", { name: messages.MOBILE_PACK_PUBLISH })).toBeNull();
  fireEvent.click(screen.getByRole("radio", { name: messages.MOBILE_PACK_NEW }));
  expect(screen.getByLabelText(messages.MOBILE_PACK_NAME)).toHaveValue("");
  expect(acknowledgement()).not.toBeChecked();
});

it("ignores a slow response for another prefix", async () => {
  let stale;
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => new Promise((resolve) => { stale = resolve; }))
    .mockImplementationOnce(() => response({ packs: [] }));
  renderExport();
  const input = await openLookup("AB");
  await waitFor(() => expect(global.fetch).toHaveBeenCalledTimes(2));
  fireEvent.change(input, { target: { value: "XY" } });
  expect(await screen.findByText(messages.MOBILE_PACK_NO_MATCH)).toBeVisible();
  await act(async () => { stale(await response({ packs: [published] })); });
  expect(screen.queryByText(/Local horses/)).toBeNull();
  expect(updateButton()).toBeNull();
});

it("keeps the default list when Backspace clears an already empty picker", async () => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ packs: [published] }));
  renderExport();
  const input = await openLookup();
  await screen.findByRole("option", { name: /Local horses/ });
  fireEvent.keyDown(input, { key: "Backspace" });
  expect(screen.getByRole("option", { name: /Local horses/ })).toBeVisible();
  expect(global.fetch).toHaveBeenCalledTimes(2);
});

it("offers retry if lookup fails and refuses packs without a compatible profile", async () => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({}, 502))
    .mockImplementationOnce(() => response({ packs: [{ ...published, species: "zebra" }] }));
  renderExport();
  const input = await openLookup();
  await screen.findByRole("button", { name: messages.RETRY });
  fireEvent.keyDown(input, { key: "Delete" });
  fireEvent.click(screen.getByRole("button", { name: messages.RETRY }));
  fireEvent.keyDown(input, { key: "ArrowDown" });
  fireEvent.click(await screen.findByText(/Local horses/));
  expect(screen.getByText(/no matching profile for zebra/)).toBeVisible();
  expect(updateButton()).toBeNull();
});

it("removes the section and link if access is lost during lookup", async () => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({}, 403));
  renderExport();
  await openLookup("AB");
  await waitFor(() => expectNoPackSection());
});

it("clears the selection and public acknowledgement if a profile is removed before submission", async () => {
  const other = { taxonomy: "Giraffa giraffa giraffa", featureClass: "giraffe", label: "Giraffa giraffa giraffa — giraffe" };
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ enabled: true, profiles: [other], maxReferencePhotos: 6 }, 422));
  renderExport();
  await publish();
  expect(await screen.findByText(messages.MOBILE_PACK_CHANGED)).toBeVisible();
  expect(screen.getByRole("combobox")).toHaveValue("");
  expect(acknowledgement()).not.toBeChecked();
  expect(screen.getByRole("button", { name: messages.MOBILE_PACK_PUBLISH })).toBeDisabled();
  expect(screen.queryByRole("img")).toBeNull();
});

it("clears the acknowledgement if the admin changes the species or region", async () => {
  global.fetch = jest.fn(() => response({ ...configuration, profiles: [
    ...configuration.profiles, { taxonomy: "Equus grevyi", featureClass: "zebra", label: "Equus grevyi — zebra" },
  ] }));
  renderExport();
  const select = await screen.findByRole("combobox");
  fireEvent.change(select, { target: { value: "0" } });
  fireEvent.click(acknowledgement());
  fireEvent.change(select, { target: { value: "1" } });
  expect(screen.queryByLabelText(messages.MOBILE_PACK_LOOKUP)).toBeNull();
  expect(acknowledgement()).not.toBeChecked();
  expect(screen.getByRole("button", { name: messages.MOBILE_PACK_PUBLISH })).toBeDisabled();
});

it.each([403, 200])("stops polling on denial or a login redirect (%i)", async (status) => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ jobId, packId: "pk-one" }, 202))
    .mockResolvedValueOnce({ status, ok: status === 200, redirected: status === 200,
      headers: { get: () => "text/html" } });
  renderExport();
  await publish();
  await waitFor(() => expectNoPackSection(), { timeout: 3000 });
});

it("replaces the form with setup instructions if publication becomes unavailable", async () => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ enabled: false, setupIssues: ["IA.json"] }, 503));
  renderExport();
  await publish();
  expect(await screen.findByText(messages.MOBILE_PACK_SETUP_IA)).toBeVisible();
  expect(screen.getByText(messages.MOBILE_PACK_CHANGED)).toBeVisible();
  expect(screen.queryByRole("button", { name: messages.MOBILE_PACK_PUBLISH })).toBeNull();
});

it("hides cached admin diagnostics if permission is denied after opening Export", async () => {
  let deny;
  global.fetch = jest.fn().mockImplementationOnce(() => response({ ...configuration, unavailableProfiles: [incomplete] }))
    .mockImplementationOnce(() => new Promise((resolve) => { deny = resolve; }));
  renderExport();
  await publish();
  packSection().scrollIntoView = jest.fn();
  fireEvent.click(packLink());
  await act(async () => { deny(await response({}, 403)); });
  expectNoPackSection();
});

it("requires a fresh acknowledgement and removes a previous QR when the next attempt fails", async () => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ jobId, packId: "pk-one" }, 202))
    .mockImplementationOnce(() => response({ jobId, packId: "pk-one", status: "ready", pendingReviewCount: 2, skippedCount: 0,
      publication: { revision: 2, code: "ABCD2345", url: "/test", qrUrl: "/test-qr" } }))
    .mockImplementationOnce(() => response({ enabled: true, profiles: [], unavailableProfiles: [incomplete] }, 422));
  renderExport();
  await publish();
  screen.getByRole("region", { name: messages.GIS_DATA }).scrollIntoView = jest.fn();
  fireEvent.click(screen.getByRole("link", { name: messages.GIS_DATA }));
  expect(await screen.findByRole("img", { name: messages.MOBILE_PACK_QR }, { timeout: 3000 })).toBeVisible();
  const result = screen.getByRole("alert");
  expect(result).toHaveTextContent(messages.MOBILE_PACK_ID);
  expect(result).toHaveTextContent("pk-one");
  const setup = screen.getByText(messages.MOBILE_PACK_SERVER_DETAILS).closest("details");
  expect(setup).not.toHaveAttribute("open");
  expect(setup).toHaveTextContent(messages.MOBILE_PACK_UPLOAD_RELEASE);
  expect(setup).toHaveTextContent(jobId);
  expect(setup).not.toHaveTextContent("ABCD2345");
  expect(result).toHaveTextContent(messages.MOBILE_PACK_CODE);
  expect(result).toHaveTextContent("ABCD2345");
  expect(result).toHaveTextContent("Skipped 2 mobile encounters awaiting approval.");
  expect(packSection()).toContainElement(result);
  fireEvent.click(screen.getByRole("button", { name: messages.MOBILE_PACK_UPDATE_THIS }));
  expect(screen.getByRole("radio", { name: messages.MOBILE_PACK_EXISTING })).toBeChecked();
  expect(acknowledgement()).not.toBeChecked();
  fireEvent.click(acknowledgement());
  fireEvent.click(screen.getByRole("button", { name: messages.MOBILE_PACK_UPDATE }));
  expect(await screen.findByText("mobileDetector.configUrl")).toBeVisible();
  expect(screen.queryByRole("img")).toBeNull();
});

it.each([
  [{ failedArtifact: "detectorConfig" }, messages.MOBILE_PACK_CONFIG_ERROR],
  [{ failedArtifact: "detectorJson" }, messages.MOBILE_PACK_YOLO_ERROR],
  [{ referencesChanged: true }, messages.MOBILE_PACK_REFERENCES_CHANGED],
])("displays the %j error without a QR code or private details", async (failure, message) => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ jobId, packId: "pk-one" }, 202))
    .mockImplementationOnce(() => response({ jobId, packId: "pk-one", status: "failed",
      ...failure, message: "private detail" }));
  renderExport();
  await publish();
  expect(await screen.findByText(message, {}, { timeout: 3000 })).toBeVisible();
  expect(screen.queryByText("private detail")).toBeNull();
  expect(screen.queryByRole("img")).toBeNull();
});

it("links the exporter to each animal needing a reference before retrying", async () => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ jobId, packId: "pk-one" }, 202))
    .mockImplementationOnce(() => response({ jobId, packId: "pk-one", status: "failed",
      missingReferences: [
        { individualId: "A&#1", displayName: "Pinchy" },
        { individualId: "B", displayName: "B" },
      ], message: "private detail" }));
  renderExport();
  await publish();
  expect(await screen.findByText(messages.MOBILE_PACK_MISSING_REFERENCES, {}, { timeout: 3000 })).toBeVisible();
  expect(screen.getByRole("link", { name: /Pinchy\s*A&#1/ })).toHaveAttribute("href", "/individuals.jsp?id=A%26%231");
  expect(screen.getByRole("link", { name: "B" })).toHaveAttribute("href", "/individuals.jsp?id=B");
  expect(screen.queryByText("private detail")).toBeNull();
  expect(screen.queryByRole("img")).toBeNull();
  expect(acknowledgement()).not.toBeChecked();
});

it("contains a rejected configuration request", async () => {
  global.fetch = jest.fn().mockRejectedValue(new Error("offline"));
  renderExport();
  await waitFor(() => expect(global.fetch).toHaveBeenCalled());
  expectNoPackSection();
});

it("won’t submit before the search has an ID", async () => {
  global.fetch = jest.fn(() => response(configuration));
  render(dialog(true, ""));
  expect(await screen.findByText(messages.MOBILE_PACK_SEARCH_REQUIRED)).toBeVisible();
  expect(screen.getByRole("button", { name: messages.MOBILE_PACK_PUBLISH })).toBeDisabled();
  expect(global.fetch).toHaveBeenCalledTimes(1);
});

it.each([400, 413, 503])("identifies a rejected submission (HTTP %s)", async (http) => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ error: "queueUnavailable", message: "private detail" }, http));
  renderExport();
  await publish();
  const msg = http === 503 ? messages.MOBILE_PACK_QUEUE_ERROR : messages.MOBILE_PACK_REJECTED;
  expect(await screen.findByText(msg)).toHaveTextContent(`HTTP ${http}`);
  expect(acknowledgement()).toBeEnabled();
  expect(acknowledgement()).not.toBeChecked();
  expect(screen.queryByText("private detail")).toBeNull();
});

it("does not mistake a failed refresh after consent rejection for a lost submission", async () => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(() => response({ error: "confirmReferenceLimit" }, 409))
    .mockRejectedValueOnce(new Error("private detail"));
  renderExport();
  await publish();
  expect(await screen.findByText(messages.MOBILE_PACK_REJECTED)).toHaveTextContent("HTTP 409");
  expect(acknowledgement()).not.toBeChecked();
  expect(screen.queryByText("private detail")).toBeNull();
});

it.each([
  ["lost connection", () => Promise.reject(new Error("private detail"))],
  ["unknown server failure", () => response({ message: "private detail" }, 500)],
  ["proxy response", () => Promise.resolve({ status: 503, json: async () => { throw new Error("private detail"); } })],
  ["missing job ID", () => response({ packId: "pk-one" }, 202)],
  ["invalid job ID", () => response({ jobId: "private detail", packId: "pk-one" }, 202)],
  ["invalid pack ID", () => response({ jobId, packId: 1234 }, 202)],
])("blocks a duplicate request after %s", async (_, submit) => {
  global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
    .mockImplementationOnce(submit);
  renderExport();
  await publish();
  expect(await screen.findByText(messages.MOBILE_PACK_SUBMIT_UNKNOWN)).toBeVisible();
  expect(screen.queryByText("private detail")).toBeNull();
  expect(acknowledgement()).toBeDisabled();
  expect(screen.getByRole("combobox")).toBeDisabled();
  expect(screen.getByRole("radio", { name: messages.MOBILE_PACK_EXISTING })).toBeDisabled();
  const button = screen.getByRole("button", { name: messages.MOBILE_PACK_PUBLISH });
  expect(button).toBeDisabled();
  fireEvent.click(button);
  expect(global.fetch).toHaveBeenCalledTimes(2);
});

it.each([
  ["missing job", () => response({}, 404)],
  ["server error", () => response({}, 500)],
  ["lost connection", () => Promise.reject(new Error("private detail"))],
  ["wrong job", () => response({ jobId: "wrong", packId: "pk-one", status: "failed" })],
  ["incomplete result", () => response({ jobId, packId: "pk-one", status: "ready" })],
])("retries only the original job’s status after %s", async (_, poll) => {
  jest.useFakeTimers();
  try {
    global.fetch = jest.fn().mockImplementationOnce(() => response(configuration))
      .mockImplementationOnce(() => response({ jobId, packId: "pk-one" }, 202))
      .mockImplementationOnce(poll)
      .mockImplementationOnce(() => response({ jobId, packId: "pk-one", status: "ready", skippedCount: 0,
        publication: { revision: 1, code: "ABCD2345", url: "/test", qrUrl: "/test-qr" } }));
    renderExport();
    await publish();
    await act(async () => {});
    await act(async () => { jest.advanceTimersByTime(1000); });
    expect(screen.getByText(messages.MOBILE_PACK_STATUS_ERROR)).toBeVisible();
    const url = `/api/v3/mobile-packs?jobId=${jobId}`;
    expect(screen.getByRole("link", { name: messages.MOBILE_PACK_JOB_LINK.replace("{id}", jobId) }))
      .toHaveAttribute("href", url);
    expect(screen.getByRole("button", { name: messages.MOBILE_PACK_PUBLISH })).toBeDisabled();
    await act(async () => { jest.advanceTimersByTime(3000); });
    expect(screen.queryByText(messages.MOBILE_PACK_STATUS_ERROR)).toBeNull();
    expect(screen.getByRole("img", { name: messages.MOBILE_PACK_QR })).toBeVisible();
    expect(global.fetch.mock.calls.slice(2).map(([endpoint]) => endpoint)).toEqual([url, url]);
    expect(global.fetch.mock.calls.filter(([, options]) => options?.method === "POST")).toHaveLength(1);
  } finally {
    jest.useRealTimers();
  }
});
