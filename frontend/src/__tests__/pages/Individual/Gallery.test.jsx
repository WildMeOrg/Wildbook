import React from "react";
import axios from "axios";
import userEvent from "@testing-library/user-event";
import {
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
import { occurrenceUrl } from "../../../utils/recordUrls";
import Individual from "../../../pages/Individual/Individual";
import { helperFunction } from "../../../pages/SearchPages/getAllSearchParamsAndParse";

jest.unmock("react-intl");
jest.mock("axios");

const api = "/api/v3/individuals/info/detail";
function show(total = 25, portraitIndex = 1, overrides = {}) {
  const images = Array.from({ length: total }, (_, i) => ({
    assetId: i + 9,
    encounterId: "e&" + i,
    url: "/test-" + i + ".jpg",
    width: 500,
    height: 300,
    boxes: [{ x: 10, y: 50, width: 280, height: 160, theta: Math.PI / 2 }],
    representative: i === 1,
    editable: i !== 1,
    assetVersion: 39,
  }));
  const profile = {
    id: "isla",
    displayName: "Isla",
    version: 90,
    success: true,
    editable: true,
    researcher: true,
    showComments: true,
    sex: "female",
    livingStatus: "alive",
    scars: ["Notch"],
    properties: [],
    names: [],
    encounters: [],
    photos: images.slice(0, 24),
    photoCount: total,
    photoPageSize: 24,
    photoPage: 0,
    photoOrder: "original",
    portrait: images[portraitIndex],
    canPickPortrait: true,
    pinned: true,
    ...overrides,
  };
  const details = {
    date: "2025-02",
    locationId: "Bay & reef",
    verbatimEventDate: "After rain",
    occurrenceId: "s&1",
    companions: [{ id: "lua", name: "Lua" }, { encounterId: "unassigned" }],
    tags: [],
  };
  axios.get.mockImplementation((_, { params }) => {
    if (params.section === "gallery") {
      const anchor = images.findIndex((p) => p.assetId === params.anchor);
      const page = anchor >= 0 ? Math.floor(anchor / 24) : params.page;
      return Promise.resolve({
        data: {
          ...profile,
          photos: images.slice(24 * page, 24 * (page + 1)),
          photoPage: page,
        },
      });
    }
    if (params.section === "photo")
      return Promise.resolve({
        data: {
          ...profile,
          photo: {
            ...images.find((p) => p.assetId === params.assetId),
            ...details,
          },
        },
      });
    return Promise.resolve({ data: { ...profile } });
  });
  render(
    <MemoryRouter initialEntries={["/individual?number=old"]}>
      <QueryClientProvider client={new QueryClient()}>
        <IntlProvider locale="en" messages={messages}>
          <Individual />
        </IntlProvider>
      </QueryClientProvider>
    </MemoryRouter>,
  );
  return { profile, details, images };
}
const button = (name) => screen.getByRole("button", { name });
const dialogButton = (name) =>
  within(screen.getByRole("dialog")).getByRole("button", { name });
// Geometry is intentionally hidden from the accessibility tree.
// eslint-disable-next-line testing-library/no-node-access
const overlay = (container, selector) => container.querySelector(selector);
beforeEach(() => jest.resetAllMocks());

test("opens the encounter table even with photos and can enter the profile photo picker", async () => {
  show(25, 1, { encounters: [{ id: "e&0", date: "2025-02" }] });
  expect(
    await screen.findByRole("tab", { name: messages.ENCOUNTERS }),
  ).toHaveAttribute("aria-selected", "true");
  expect(button(messages.IND_TABLE)).toHaveAttribute("aria-pressed", "true");
  expect(screen.getByRole("link", { name: "e&0" })).toHaveAttribute(
    "href",
    "/react/encounter?number=e%260",
  );
  expect(button("Profile photo of Isla")).toBeVisible();
  expect(button(messages.GALLERY_VIEW)).toHaveAttribute(
    "aria-pressed",
    "false",
  );
  expect(screen.queryByRole("button", { name: "Photo 1 of 25" })).toBeNull();

  await userEvent.click(button(messages.IND_CHOOSE_PORTRAIT));
  expect(button(messages.GALLERY_VIEW)).toHaveAttribute("aria-pressed", "true");
  expect(button("Photo 1 of 25")).toBeVisible();
});

test("opens the off-page profile photo from Social and returns to the same tab and button", async () => {
  show(25, 24);
  const tab = await screen.findByRole("tab", { name: messages.FILTER_SOCIAL });
  await userEvent.click(tab);
  const full = button(messages.IND_FULL_PHOTO);
  await userEvent.click(full);
  const modal = within(await screen.findByRole("dialog"));
  await modal.findByText("25/25");
  expect(
    axios.get.mock.calls.map(([, config]) => config.params),
  ).toContainEqual({
    id: "isla",
    section: "gallery",
    page: 0,
    anchor: 33,
  });
  expect(dialogButton(messages.NEXT)).toHaveAttribute("aria-disabled", "true");
  expect(
    await modal.findByRole("link", { name: messages.IND_ENCOUNTER_LINK }),
  ).toHaveAttribute("href", "/react/encounter?number=e%2624");
  await userEvent.keyboard("{ArrowLeft}");
  await modal.findByText("24/25");
  await userEvent.click(dialogButton(messages.CLOSE));
  await waitFor(() => expect(full).toHaveFocus());
  expect(tab).toHaveAttribute("aria-selected", "true");
});

test("a revoked off-page portrait never opens another animal's photo", async () => {
  const { images } = show(25, 24);
  const photo = await screen.findByRole("button", {
    name: "Profile photo of Isla",
  });
  images.pop();
  await userEvent.click(photo);
  const modal = within(await screen.findByRole("dialog"));
  await modal.findByText(messages.IND_PHOTO_UNAVAILABLE);
  expect(
    axios.get.mock.calls.some(
      ([, config]) => config.params.section === "photo",
    ),
  ).toBe(false);
});

test("a preview failure leaves Full photo available and offers to retry the preview", async () => {
  show();
  const photo = await screen.findByRole("button", {
    name: "Profile photo of Isla",
  });
  photo.focus();
  fireEvent.error(overlay(photo, "img"));
  expect(photo).not.toBeInTheDocument();
  expect(button(messages.IND_FULL_PHOTO)).toHaveFocus();
  await userEvent.click(button(messages.IND_FULL_PHOTO));
  await within(await screen.findByRole("dialog")).findByText("2/25");
  await userEvent.click(dialogButton(messages.CLOSE));
  await userEvent.click(button(messages.IND_RETRY_PHOTO));
  expect(button(messages.IND_FULL_PHOTO)).toHaveFocus();
  expect(button("Profile photo of Isla")).toBeVisible();
});

test("when the preview fails behind the viewer, closing it focuses Full photo", async () => {
  show();
  const photo = await screen.findByRole("button", {
    name: "Profile photo of Isla",
  });
  await userEvent.click(photo);
  await within(await screen.findByRole("dialog")).findByText("2/25");
  const close = dialogButton(messages.CLOSE);
  close.focus();
  fireEvent.error(overlay(photo, "img"));
  expect(close).toHaveFocus();
  await userEvent.click(close);
  await waitFor(() => expect(button(messages.IND_FULL_PHOTO)).toHaveFocus());
});

test("loading a tall guest photo preserves focus and never exposes outlines or location", async () => {
  show(1, 0, {
    portrait: { assetId: 9, url: "/upright.jpg" },
    anonymous: true,
    editable: false,
    encounters: [{ id: "e1", date: "2021", locationId: "Restricted" }],
  });
  const photo = await screen.findByRole("button", {
    name: "Profile photo of Isla",
  });
  photo.focus();
  const img = overlay(photo, "img");
  Object.defineProperties(img, {
    naturalWidth: { value: 600 },
    naturalHeight: { value: 1000 },
  });
  fireEvent.load(img);
  expect(photo).toHaveFocus();
  expect(button(messages.IND_MOVE_RIGHT)).toBeVisible();
  expect(
    screen.queryByRole("button", { name: messages.IND_OUTLINE }),
  ).toBeNull();
  expect(screen.queryByText(/Restricted/)).toBeNull();
});

test("outline and side are local viewing controls, and latest encounter uses recorded precision", async () => {
  show(25, 1, {
    allowNicknames: true,
    names: [{ key: "Nickname", values: ["Isla", "Dove"] }],
    encounters: [{ id: "e#3", date: "2025-02", locationId: "Coast" }],
  });
  const photo = await screen.findByRole("button", {
    name: "Profile photo of Isla",
  });
  expect(screen.getByText("Dove")).toBeVisible();
  expect(screen.getByRole("link", { name: "2025-02 · Coast" })).toHaveAttribute(
    "href",
    "/react/encounter?number=e%233",
  );
  const outline = button(messages.IND_OUTLINE);
  expect(outline).toHaveAttribute("aria-pressed", "false");
  await userEvent.click(outline);
  await userEvent.click(button(messages.IND_MOVE_RIGHT));
  expect(button(messages.IND_MOVE_LEFT)).toHaveFocus();
  expect(overlay(photo, "rect")).toHaveAttribute(
    "transform",
    "rotate(90 150 130)",
  );
  expect(axios.patch).not.toHaveBeenCalled();
});

async function showGallery(total) {
  const state = show(total);
  await userEvent.click(
    await screen.findByRole("button", { name: messages.GALLERY_VIEW }),
  );
  return state;
}

test("gallery starts with all 24 thumbnails, hides read-only controls, and lazily opens the viewer", async () => {
  await showGallery();
  const first = await screen.findByRole("button", { name: "Photo 1 of 25" });
  expect(axios.get).toHaveBeenCalledTimes(1);
  expect(overlay(first, "svg")).toHaveAttribute(
    "preserveAspectRatio",
    "xMidYMid meet",
  );
  expect(
    screen.getAllByRole("button", { name: /Photo \d+ of 25/ }),
  ).toHaveLength(24);
  expect(overlay(first, "rect")).toHaveAttribute(
    "transform",
    "rotate(90 150 130)",
  );
  expect(screen.getByText("Notch")).toBeVisible();
  expect(screen.getByText(messages.IND_ALIVE)).toBeVisible();
  const second = screen.getByRole("group", { name: "Photo 2 of 25" });
  expect(
    within(second).queryByRole("button", {
      name: messages.IND_REPRESENTATIVE,
    }),
  ).toBeNull();
  await userEvent.click(first);
  const dialog = await screen.findByRole("dialog");
  const modal = within(dialog);
  const location = await modal.findByRole("link", { name: "Bay & reef" });
  expect(axios.get.mock.calls[1][1].params).toEqual({
    id: "isla",
    section: "photo",
    encounterId: "e&0",
    assetId: 9,
    version: 39,
  });
  expect(location).toHaveAttribute(
    "href",
    "/react/encounter-search?locationID=Bay%20%26%20reef",
  );
  const store = { addFilter: jest.fn(), applyFilters: jest.fn() };
  await helperFunction(new URL(location.href).searchParams, store, jest.fn());
  expect(store.addFilter).toHaveBeenCalledWith(
    "locationId",
    "filter",
    { terms: { locationId: ["Bay & reef"] } },
    "Location ID",
  );
  expect(modal.getByRole("link", { name: "Lua" })).toHaveAttribute(
    "href",
    "/react/individual?id=lua",
  );
  expect(modal.getByRole("link", { name: "Unknown" })).toHaveAttribute(
    "href",
    "/react/encounter?number=unassigned",
  );
  expect(
    modal.getByRole("link", { name: messages.IND_SIGHTING_LINK }),
  ).toHaveAttribute("href", occurrenceUrl("s&1"));
  expect(overlay(dialog, "svg")).toHaveAttribute(
    "preserveAspectRatio",
    "xMidYMid meet",
  );
  await userEvent.click(dialogButton(messages.IND_IMAGE_DETAILS));
  expect(overlay(dialog, "rect")).toBeVisible();
  await userEvent.click(dialogButton(messages.SHOW_ANNOTATIONS));
  expect(overlay(dialog, "rect")).toBeNull();
  await userEvent.click(dialogButton(messages.IND_IMAGE_DETAILS));
  expect(
    modal.getByLabelText(messages.SHOW_ANNOTATIONS, { selector: "input" }),
  ).not.toBeChecked();
  await userEvent.click(
    modal.getByLabelText(messages.SHOW_ANNOTATIONS, { selector: "input" }),
  );
  expect(overlay(dialog, "rect")).toBeVisible();
});

test("arrow keys traverse a page boundary in both directions and preserve the selected tile on close", async () => {
  await showGallery();
  await userEvent.click(
    await screen.findByRole("button", { name: "Photo 24 of 25" }),
  );
  const modal = within(await screen.findByRole("dialog"));
  await modal.findByRole("link", { name: messages.IND_ENCOUNTER_LINK });
  await userEvent.keyboard("{ArrowRight}");
  await waitFor(() =>
    expect(
      modal.getByRole("link", { name: messages.IND_ENCOUNTER_LINK }),
    ).toHaveAttribute("href", "/react/encounter?number=e%2624"),
  );
  expect(dialogButton(messages.NEXT)).toHaveAttribute("aria-disabled", "true");
  expect(
    axios.get.mock.calls.some(
      ([, req]) => req.params.section === "gallery" && req.params.page === 1,
    ),
  ).toBe(true);
  await userEvent.keyboard("{ArrowLeft}");
  await waitFor(() =>
    expect(
      modal.getByRole("link", { name: messages.IND_ENCOUNTER_LINK }),
    ).toHaveAttribute("href", "/react/encounter?number=e%2623"),
  );
  await userEvent.keyboard("{ArrowLeft}");
  await modal.findByText("23/25");
  await userEvent.click(dialogButton(messages.CLOSE));
  await waitFor(() => expect(button("Photo 23 of 25")).toHaveFocus());
});

test("a conflicting tag edit refreshes the asset and preserves the draft, even if the individual version did not change", async () => {
  const { images, details } = await showGallery();
  await userEvent.click(
    await screen.findByRole("button", { name: "Photo 1 of 25" }),
  );
  const modal = within(await screen.findByRole("dialog"));
  await userEvent.click(
    await modal.findByRole("button", { name: messages.ADD_TAG }),
  );
  await userEvent.type(modal.getByRole("textbox"), "Fluke{ArrowLeft}");
  await userEvent.click(dialogButton(messages.IND_IMAGE_DETAILS));
  expect(modal.queryByRole("textbox")).toBeNull();
  await userEvent.click(dialogButton(messages.IND_IMAGE_DETAILS));
  expect(modal.getByRole("textbox")).toHaveValue("Fluke");
  images[0] = { ...images[0], assetVersion: 40 };
  axios.patch.mockRejectedValueOnce({ response: { status: 409 } });
  await userEvent.click(dialogButton(messages.SAVE));
  expect(await modal.findByRole("alert")).toHaveTextContent(
    messages.IND_IMAGE_CHANGED,
  );
  await waitFor(() => expect(dialogButton(messages.SAVE)).toBeEnabled());
  expect(modal.getByRole("textbox")).toHaveValue("Fluke");
  axios.patch.mockImplementationOnce(() => {
    details.tags = [{ name: "Fluke", editable: true }];
    return Promise.resolve({ data: { success: true } });
  });
  await userEvent.click(dialogButton(messages.SAVE));
  expect(await modal.findByText("Fluke")).toBeVisible();
  expect(axios.patch).toHaveBeenLastCalledWith(
    api,
    {
      version: 90,
      assetId: 9,
      assetVersion: 40,
      encounterId: "e&0",
      operation: "tag",
      add: true,
      tag: "Fluke",
    },
    { params: { id: "isla" } },
  );
});

test("stars are asset-wide and profile selection has its own operation, including automatic selection", async () => {
  await showGallery();
  axios.patch.mockResolvedValue({ data: { success: true } });
  const tile = await screen.findByRole("button", { name: "Photo 1 of 25" });
  await userEvent.click(
    within(screen.getByRole("group", { name: "Photo 1 of 25" })).getByRole(
      "button",
      { name: messages.IND_REPRESENTATIVE },
    ),
  );
  await waitFor(() => expect(tile).toBeEnabled());
  expect(axios.patch.mock.calls[0][1]).toMatchObject({
    assetVersion: 39,
    operation: "representative",
    add: true,
  });
  await userEvent.click(button(messages.IND_CHOOSE_PORTRAIT));
  await userEvent.click(tile);
  expect(axios.patch.mock.calls[1][1]).toMatchObject({
    operation: "portrait",
    assetId: 9,
  });
  await waitFor(() => expect(tile).toBeEnabled());
  await userEvent.click(button(messages.IND_CHOOSE_PORTRAIT));
  await userEvent.click(button(messages.IND_AUTO_PORTRAIT));
  expect(axios.patch.mock.calls[2][1]).toMatchObject({
    operation: "portrait",
    automatic: true,
  });
});

test("a long photo history can jump directly to the final page without fetching intervening pages", async () => {
  await showGallery(695);
  const input = await screen.findByRole("spinbutton", { name: messages.PAGE });
  await userEvent.clear(input);
  await userEvent.type(input, "29");
  await userEvent.click(button(messages.IND_GO_TO_PAGE));
  expect(
    await screen.findByRole("button", { name: "Photo 695 of 695" }),
  ).toBeVisible();
  expect(axios.get).toHaveBeenCalledTimes(2);
  expect(axios.get.mock.calls[1][1].params).toMatchObject({
    section: "gallery",
    page: 28,
  });
});

test("a conflict can move the open photo onto another page without losing the tag", async () => {
  const { images, profile } = await showGallery();
  await userEvent.click(
    await screen.findByRole("button", { name: "Photo 24 of 25" }),
  );
  const modal = within(await screen.findByRole("dialog"));
  await userEvent.click(
    await modal.findByRole("button", { name: messages.ADD_TAG }),
  );
  await userEvent.type(modal.getByRole("textbox"), "Dorsal");
  const original = images[23];
  images.unshift({ ...images[0], assetId: 910, encounterId: "new" });
  profile.photos = images.slice(0, 24);
  profile.photoOrder = "new-order";
  profile.photoCount = 26;
  profile.version = 93;
  axios.patch.mockRejectedValueOnce({ response: { status: 409 } });
  await userEvent.click(dialogButton(messages.SAVE));
  expect(await modal.findByText("25/26")).toBeVisible();
  expect(await modal.findByRole("textbox")).toHaveValue("Dorsal");
  expect(await modal.findByText(messages.IND_GALLERY_CHANGED)).toBeVisible();
  expect(
    modal.getByRole("link", { name: messages.IND_ENCOUNTER_LINK }),
  ).toHaveAttribute("href", "/react/encounter?number=e%2623");
  expect(axios.get).toHaveBeenCalledWith(
    api,
    expect.objectContaining({
      params: expect.objectContaining({ anchor: original.assetId }),
    }),
  );
  axios.patch.mockResolvedValue({ data: { success: true } });
  await userEvent.click(dialogButton(messages.SAVE));
  expect(axios.patch).toHaveBeenLastCalledWith(
    api,
    expect.objectContaining({
      assetId: original.assetId,
      version: 93,
      tag: "Dorsal",
    }),
    expect.anything(),
  );
});

test("an asset removed during a conflict is never restored from a thumbnail or edited through a replacement", async () => {
  const { images, profile } = await showGallery();
  await userEvent.click(
    await screen.findByRole("button", { name: "Photo 1 of 25" }),
  );
  const modal = within(await screen.findByRole("dialog"));
  await userEvent.click(
    await modal.findByRole("button", { name: messages.ADD_TAG }),
  );
  await userEvent.type(modal.getByRole("textbox"), "Spot");
  images.shift();
  profile.photos = images.slice();
  profile.photoCount = 24;
  profile.photoOrder = "removed";
  axios.patch.mockRejectedValueOnce({ response: { status: 403 } });
  await userEvent.click(dialogButton(messages.SAVE));
  expect(await modal.findByText(messages.IND_PHOTO_UNAVAILABLE)).toBeVisible();
  expect(modal.queryByRole("textbox")).toBeNull();
  expect(
    modal.queryByRole("link", { name: messages.IND_ENCOUNTER_LINK }),
  ).toBeNull();
});

test.each([0, 24])(
  "reassignment of photo %i and a temporary error on its new parent keep the tag",
  async (index) => {
    const { images, profile } = await showGallery();
    if (index)
      await userEvent.click(
        await screen.findByRole("button", { name: messages.NEXT }),
      );
    await userEvent.click(
      await screen.findByRole("button", {
        name: "Photo " + (index + 1) + " of 25",
      }),
    );
    const modal = within(await screen.findByRole("dialog"));
    await userEvent.click(
      await modal.findByRole("button", { name: messages.ADD_TAG }),
    );
    await userEvent.type(modal.getByRole("textbox"), "Silver");
    const read = axios.get.getMockImplementation();
    let fail = true;
    const obsolete = jest.fn();
    axios.get.mockImplementation((url, options) => {
      if (
        options.params.section === "photo" &&
        options.params.encounterId !== "moved"
      ) {
        obsolete();
        return Promise.reject({ response: { status: 404 } });
      }
      if (
        fail &&
        options.params.section === "photo" &&
        options.params.encounterId === "moved"
      ) {
        fail = false;
        return Promise.reject({ response: { status: 503 } });
      }
      return read(url, options);
    });
    images[index] = { ...images[index], encounterId: "moved" };
    profile.photos = images.slice(0, 24);
    // A change to links on another server need not advance the individual version.
    axios.patch.mockRejectedValueOnce({ response: { status: 409 } });
    await userEvent.click(dialogButton(messages.SAVE));
    await userEvent.click(
      await modal.findByRole("button", { name: messages.RECORD_RETRY }),
    );
    expect(await modal.findByRole("textbox")).toHaveValue("Silver");
    expect(obsolete).not.toHaveBeenCalled();
    expect(
      modal.getByRole("link", { name: messages.IND_ENCOUNTER_LINK }),
    ).toHaveAttribute("href", "/react/encounter?number=moved");
  },
);

test("denial of a gallery page rechecks the main profile", async () => {
  await showGallery();
  await screen.findByRole("button", { name: "Photo 1 of 25" });
  axios.get.mockRejectedValue({ response: { status: 403 } });
  await userEvent.click(button(messages.NEXT));
  await waitFor(() =>
    expect(screen.queryByRole("heading", { name: "Isla" })).toBeNull(),
  );
  expect(screen.getByRole("alert")).toHaveTextContent(messages.ACCESS_DENIED);
});

test("after a committed tag and a failed profile read the viewer can refresh without saving twice", async () => {
  const { images, profile, details } = await showGallery();
  await userEvent.click(
    await screen.findByRole("button", { name: "Photo 1 of 25" }),
  );
  const modal = within(await screen.findByRole("dialog"));
  await userEvent.click(
    await modal.findByRole("button", { name: messages.ADD_TAG }),
  );
  await userEvent.type(modal.getByRole("textbox"), "Notch");
  axios.patch.mockResolvedValueOnce({ data: { success: true } });
  axios.get.mockRejectedValueOnce({ response: { status: 503 } });
  await userEvent.click(dialogButton(messages.SAVE));
  const retry = await modal.findByRole("button", {
    name: messages.RECORD_RETRY,
  });
  images[0] = { ...images[0], assetVersion: 41 };
  profile.photos = images.slice(0, 24);
  details.tags = [{ name: "Notch", editable: true }];
  await userEvent.click(retry);
  expect(await modal.findByText("Notch")).toBeVisible();
  expect(axios.patch).toHaveBeenCalledTimes(1);
});

test("a gallery retry loads another editor's tags without losing the draft on page two", async () => {
  const { images, details } = await showGallery();
  await userEvent.click(
    await screen.findByRole("button", { name: messages.NEXT }),
  );
  await userEvent.click(
    await screen.findByRole("button", { name: "Photo 25 of 25" }),
  );
  const viewer = within(await screen.findByRole("dialog"));
  await userEvent.click(
    await viewer.findByRole("button", { name: messages.ADD_TAG }),
  );
  await userEvent.type(viewer.getByRole("textbox"), "Silver");

  // A shared image changed without a change to the individual's revision.
  images[24] = { ...images[24], assetVersion: 42 };
  details.tags = [{ name: "Notch", editable: true }];
  const read = axios.get.getMockImplementation();
  let offline = true;
  let finishPhoto;
  axios.get.mockImplementation((url, options) => {
    const { section, version } = options.params;
    if (section === "gallery" && offline)
      return Promise.reject({ response: { status: 503 } });
    if (section === "photo" && version === 42)
      return new Promise((resolve) => {
        finishPhoto = () => resolve(read(url, options));
      });
    return read(url, options);
  });
  axios.patch.mockRejectedValueOnce({ response: { status: 409 } });
  await userEvent.click(dialogButton(messages.SAVE));
  const retry = await viewer.findByRole("button", {
    name: messages.RECORD_RETRY,
  });
  offline = false;
  await userEvent.click(retry);
  await waitFor(() => expect(finishPhoto).toBeDefined());
  finishPhoto();
  expect(await viewer.findByText("Notch")).toBeVisible();
  expect(viewer.getByRole("textbox")).toHaveValue("Silver");
  expect(axios.patch).toHaveBeenCalledTimes(1);
});
