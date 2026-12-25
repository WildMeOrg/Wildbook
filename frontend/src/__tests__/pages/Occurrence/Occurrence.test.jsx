import React from "react";
import axios from "axios";
import {
  render,
  screen,
  fireEvent,
  within,
  waitFor,
} from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { QueryClient, QueryClientProvider } from "react-query";
import { IntlProvider } from "react-intl";
import messages from "../../../locale/en.json";
import Occurrence from "../../../pages/Occurrence/Occurrence";

jest.mock("axios");
// Keep the real status rules while shortening the two polling tests.
jest.mock("../../../pages/Encounter/pollingHelpers", () => ({
  ...jest.requireActual("../../../pages/Encounter/pollingHelpers"),
  POLL_INTERVAL_MS: 60,
  MAX_POLL_CYCLES: 2,
}));
jest.mock("../../../SiteSettingsContext", () => ({
  useSiteSettings: () => ({ data: {} }),
}));
jest.unmock("react-intl");

const data = {
  success: true,
  id: "occ+1",
  version: 23,
  editable: true,
  partial: false,
  individualCount: 4,
  numAdults: 0,
  groupBehavior: "resting",
  groupBehaviors: ["feeding"],
  visibilityEnabled: true,
  visibilityIndex: 0,
  visibilityOptions: ["0", "1"],
  latitude: 0,
  longitude: -20,
  surveyId: "S/1",
  surveyTrackId: "tr1",
  submitters: ["Alice"],
  contributors: ["Bob"],
  photos: [],
  properties: [],
  behaviors: [],
  species: [{ name: "Panthera leo" }],
  comments: "<p>History</p>",
  encounters: [
    {
      id: "e1",
      date: "2024",
      individualId: "mi&1",
      individualName: "Leo",
      haplotype: "H2",
    },
    { id: "e2", individualId: "mi&1", individualName: "Leo" },
    { id: "e3", sex: "female", verbatimLocality: "South" },
  ],
};

function show(query = "?number=occ%2B1") {
  return render(
    <MemoryRouter initialEntries={["/occurrence" + query]}>
      <QueryClientProvider client={new QueryClient()}>
        <IntlProvider locale="en" messages={messages}>
          <Occurrence />
        </IntlProvider>
      </QueryClientProvider>
    </MemoryRouter>,
  );
}

beforeEach(() => {
  jest.resetAllMocks();
  axios.get.mockResolvedValue({ data });
});

test("missing identifier never requests data", () => {
  show("");
  expect(axios.get).not.toHaveBeenCalled();
  expect(screen.getByRole("alert")).toHaveTextContent(
    messages.RECORD_MISSING_ID,
  );
});

test("counts distinct animals separately and filters encounter rows by identification", async () => {
  show();
  expect(
    await screen.findByRole("heading", { name: "Sighting from South" }),
  ).toBeVisible();
  expect(
    screen.getByRole("definition", { name: messages.OCCURRENCE_IDENTIFIED }),
  ).toHaveTextContent("1");
  expect(
    screen.getByRole("definition", { name: messages.OCCURRENCE_ADULTS }),
  ).toHaveTextContent("0");
  expect(screen.getByText("S/1")).toHaveAttribute(
    "href",
    "/surveys/survey.jsp?occID=occ%2B1&surveyID=S%2F1",
  );
  expect(screen.getAllByText("Leo")[0].getAttribute("href")).toMatch(
    /\?id=mi%261$/,
  );
  expect(screen.getByRole("link", { name: messages.MORE_DETAILS })).toHaveClass(
    "text-decoration-underline",
  );
  expect(screen.getByText("H2")).toBeVisible();
  fireEvent.click(
    screen.getByRole("button", { name: messages.OCCURRENCE_COLUMNS }),
  );
  fireEvent.click(screen.getByRole("button", { name: /Unidentified/ }));
  expect(within(screen.getByRole("table")).getAllByRole("row")).toHaveLength(2);
  expect(within(screen.getByRole("table")).getByText("South")).toBeVisible();
  expect(screen.queryByText("Leo")).not.toBeInTheDocument();
});

test("edit preserves unlisted choices and refreshes on success", async () => {
  axios.patch.mockResolvedValue({ data: { success: true } });
  show();
  fireEvent.click(await screen.findByRole("button", { name: "Edit Details" }));
  const form = within(screen.getByRole("form"));
  expect(form.getByLabelText(messages.FILTER_GROUP_BEHAVIOR)).toHaveValue(
    "resting",
  );
  fireEvent.change(form.getByLabelText(messages.OCCURRENCE_ESTIMATE), {
    target: { value: "6" },
  });
  fireEvent.click(form.getByText(messages.SAVE));
  await waitFor(() =>
    expect(screen.queryByRole("form")).not.toBeInTheDocument(),
  );
  expect(axios.get).toHaveBeenCalledTimes(2);
  expect(axios.patch).toHaveBeenCalledWith(
    "/api/v3/occurrences/info/detail",
    {
      operation: "group",
      version: 23,
      groupBehavior: "resting",
      individualCount: "6",
      numAdults: "0",
      visibilityIndex: "0",
    },
    { params: { number: "occ+1" } },
  );
});

test("failed edits retain the draft and never claim success", async () => {
  axios.patch.mockRejectedValue({ response: { status: 409 } });
  show();
  fireEvent.click(await screen.findByRole("button", { name: "Edit Location" }));
  fireEvent.change(screen.getByLabelText(messages.LATITUDE), {
    target: { value: "37.5" },
  });
  fireEvent.click(screen.getByText(messages.SAVE));
  expect(await screen.findByRole("alert")).toHaveTextContent(
    messages.RECORD_CONFLICT,
  );
  expect(
    screen.getByRole("spinbutton", { name: messages.LATITUDE }),
  ).toHaveValue(37.5);
  await waitFor(() => expect(screen.getByText(messages.CANCEL)).toBeEnabled());
  expect(screen.getByText(messages.SAVE)).toBeDisabled();
  expect(axios.get).toHaveBeenCalledTimes(2);
});

test("read-only sightings and disabled site fields render no editor", async () => {
  axios.get.mockResolvedValue({
    data: { ...data, editable: false, partial: true, visibilityEnabled: false },
  });
  show();
  expect(await screen.findByText(messages.RECORD_PARTIAL)).toBeVisible();
  expect(
    screen.queryByRole("button", { name: /Edit/ }),
  ).not.toBeInTheDocument();
  expect(
    screen.queryByText(messages.FILTER_VISIBILIY_INDEX),
  ).not.toBeInTheDocument();
});

test("duplicate observations allow correction without discarding the draft", async () => {
  axios.patch.mockRejectedValue({
    response: { status: 409, data: { error: "duplicate" } },
  });
  show();
  fireEvent.click(
    await screen.findByRole("button", {
      name: "Add " + messages.RECORD_PROPERTIES,
    }),
  );
  fireEvent.change(screen.getByLabelText(messages.FILTER_OBSERVATION_NAME), {
    target: { value: "Size" },
  });
  fireEvent.change(screen.getByLabelText(messages.FILTER_OBSERVATION_VALUE), {
    target: { value: "100" },
  });
  fireEvent.click(screen.getByText(messages.SAVE));
  expect(await screen.findByRole("alert")).toHaveTextContent(
    messages.RECORD_DUPLICATE,
  );
  expect(screen.getByText(messages.SAVE)).toBeEnabled();
  expect(axios.get).toHaveBeenCalledTimes(1);
});

const shared = {
  assetId: 42,
  width: 640,
  height: 480,
  url: "/transect.jpg",
  filename: "transect.jpg",
  keywords: ["Side: Left", "Colony"],
  canAnnotate: true,
  encounterId: "e1",
  encounterIds: ["e1", "e3"],
  boxes: [
    {
      id: "b1",
      x: 1,
      y: 3,
      width: 80,
      height: 40,
      theta: 0,
      encounterId: "e1",
    },
    {
      id: "b2",
      x: 200,
      y: 0,
      width: 120,
      height: 30,
      theta: 0.5,
      encounterId: "e3",
      iaClass: "50% red",
    },
  ],
};

test("boxes, selected rows, and editor links stay in sync on shared photos", async () => {
  axios.get.mockResolvedValue({ data: { ...data, photos: [shared] } });
  show();
  const painted = await screen.findAllByRole("button", {
    name: /^Annotations \d/,
  });
  // The last-painted rectangle receives pointer clicks when boxes overlap.
  expect(painted[1]).toHaveAttribute("width", "80");
  const tokens = [painted[1], painted[0]];
  expect(tokens[0]).toHaveAttribute("aria-pressed", "true");
  fireEvent.keyDown(tokens[1], { key: "Enter" });
  const row = screen.getByRole("row", { name: /\be3\b/ });
  expect(row).toHaveAttribute("aria-current", "true");
  expect(tokens[1]).toHaveAttribute("aria-pressed", "true");
  const params = new URL(
    screen.getByRole("link", { name: messages.EDIT_ANNOTATION }).href,
  ).searchParams;
  expect(params.get("encounterId")).toBe("e3");
  expect(params.get("annotationId")).toBe("b2");
  expect(JSON.parse(decodeURIComponent(params.get("annotation"))).iaClass).toBe(
    "50% red",
  );
  fireEvent.click(
    screen.getByRole("button", { name: "Show photo for encounter e1" }),
  );
  expect(tokens[0]).toHaveAttribute("aria-pressed", "true");
  fireEvent.click(
    screen.getByRole("button", { name: messages.SHOW_ANNOTATIONS }),
  );
  expect(
    screen.queryByRole("link", { name: messages.EDIT_ANNOTATION }),
  ).not.toBeInTheDocument();
  expect(
    screen.getByRole("link", { name: messages.ADD_ANNOTATION }),
  ).toHaveAttribute(
    "href",
    "/react/manual-annotation?encounterId=e1&assetId=42&occurrenceId=occ%2B1",
  );
  fireEvent.click(screen.getByText("2 keywords"));
  expect(screen.getByText("Side: Left")).toBeVisible();
  const keywords = screen.getByRole("list", { name: "2 keywords" });
  expect(keywords).toHaveAttribute("tabindex", "0");
  fireEvent.keyDown(keywords, { key: "Escape" });
  expect(screen.getByText("2 keywords")).toHaveFocus();
  expect(
    screen.getByRole("group", { name: messages.RECORD_COMMENTS }),
  ).toHaveAttribute("tabindex", "0");
});

test("the last of 695 photos can reveal its row on another page and clear a conflicting search", async () => {
  const encounters = Array.from({ length: 695 }, (_, i) => ({ id: "E-" + i }));
  const photos = encounters.map((e, i) => ({
    url: "/photos/" + i,
    assetId: i,
    encounterId: e.id,
  }));
  axios.get.mockResolvedValue({ data: { ...data, photos, encounters } });
  show();
  const search = await screen.findByRole("searchbox");
  expect(
    screen.getAllByRole("button", { name: /^Photo \d+ of 695$/ }),
  ).toHaveLength(8);
  fireEvent.change(search, { target: { value: "E-0" } });
  fireEvent.click(screen.getByRole("button", { name: "Previous Images" }));
  expect(search).toHaveValue("");
  expect(await screen.findByRole("row", { name: /\bE-694\b/ })).toHaveAttribute(
    "aria-current",
    "true",
  );
  expect(
    screen.getByRole("button", { name: "Photo 695 of 695" }),
  ).toHaveAttribute("aria-current", "true");
  expect(
    screen.getAllByRole("button", { name: /^Photo \d+ of 695$/ }).length,
  ).toBeLessThanOrEqual(8);
  const jump = screen.getByLabelText(messages.OCCURRENCE_JUMP);
  fireEvent.change(jump, { target: { value: "349" } });
  fireEvent.click(
    screen.getByRole("button", { name: messages.OCCURRENCE_JUMP }),
  );
  expect(await screen.findByRole("row", { name: /\bE-348\b/ })).toHaveAttribute(
    "aria-current",
    "true",
  );
});

test("a mixed-access shared asset never offers annotation tools", async () => {
  const only = {
    ...shared,
    canAnnotate: false,
    keywords: undefined,
    boxes: shared.boxes.slice(0, 1),
  };
  axios.get.mockResolvedValue({
    data: {
      ...data,
      photos: [only],
      partial: true,
      encounters: data.encounters.slice(0, 1),
    },
  });
  show();
  await screen.findByText(messages.RECORD_PARTIAL);
  expect(
    screen.queryByRole("link", { name: messages.EDIT_ANNOTATION }),
  ).toBeNull();
  expect(
    screen.queryByRole("link", { name: messages.ADD_ANNOTATION }),
  ).toBeNull();
  expect(screen.queryByRole("button", { name: "Edit Date" })).toBeNull();
  expect(screen.queryByRole("button", { name: "Edit Survey" })).toBeNull();
});

test("single date edit sends the exact encounter ID, both revisions and the recorded precision", async () => {
  axios.get.mockResolvedValue({
    data: {
      ...data,
      dateEditable: true,
      encounters: [{ id: "e1", date: "2020", version: 17 }],
    },
  });
  axios.patch.mockResolvedValue({ data: { success: true } });
  show();
  fireEvent.click(await screen.findByRole("button", { name: "Edit Date" }));
  expect(screen.getByLabelText(messages.FILTER_SIGHTING_DATE)).toHaveValue(
    "2020",
  );
  fireEvent.change(screen.getByLabelText(messages.FILTER_SIGHTING_DATE), {
    target: { value: "2020-02" },
  });
  fireEvent.change(screen.getByLabelText(messages.VERBATIM_EVENT_DATE), {
    target: { value: "Late winter" },
  });
  fireEvent.click(screen.getByText(messages.SAVE));
  await waitFor(() =>
    expect(axios.patch).toHaveBeenCalledWith(
      "/api/v3/occurrences/info/detail",
      {
        operation: "date",
        version: 23,
        encounterId: "e1",
        encounterVersion: 17,
        date: "2020-02",
        verbatimEventDate: "Late winter",
      },
      { params: { number: data.id } },
    ),
  );
});

test("observations submit only explicit changes in a single batch with an appended note", async () => {
  axios.patch.mockResolvedValue({ data: { success: true } });
  axios.get.mockResolvedValue({
    data: {
      ...data,
      propertyRevision: "children-v1",
      properties: [
        { id: "p1", name: "Visibility", value: "Clear" },
        { id: "p2", name: "Wave", value: "1" },
        { id: "p3", name: "Keep", value: "long text" },
      ],
    },
  });
  show();
  fireEvent.click(
    await screen.findByRole("button", { name: "Add Observations" }),
  );
  const change = (control, value) =>
    fireEvent.change(control, { target: { value } });
  change(
    screen.getAllByLabelText(messages.FILTER_OBSERVATION_NAME)[0],
    "Water",
  );
  fireEvent.click(screen.getByRole("button", { name: "Remove Wave" }));
  fireEvent.click(screen.getByRole("button", { name: "Add Observations" }));
  change(
    screen.getAllByLabelText(messages.FILTER_OBSERVATION_NAME).at(-1),
    "Cloud",
  );
  change(
    screen.getAllByLabelText(messages.FILTER_OBSERVATION_VALUE).at(-1),
    "None",
  );
  change(
    screen.getByLabelText(messages.OBSERVATION_COMMENTS),
    "Second transect",
  );
  fireEvent.click(screen.getByText(messages.SAVE));
  await waitFor(() =>
    expect(axios.patch.mock.calls[0][1]).toEqual({
      operation: "observations",
      version: 23,
      comment: "Second transect",
      propertyRevision: "children-v1",
      changes: [
        { id: "p1", name: "Water", value: "Clear" },
        { id: "p2", remove: true },
        { name: "Cloud", value: "None" },
      ],
    }),
  );
});

test("detection picks up newly linked encounters and stops polling when complete", async () => {
  axios.get
    .mockResolvedValueOnce({
      data: {
        ...data,
        encounters: [data.encounters[0]],
        photos: [
          {
            ...shared,
            detectionStatus: "initiated",
            boxes: [],
            encounterIds: ["e1"],
          },
        ],
      },
    })
    .mockResolvedValue({
      data: {
        ...data,
        photos: [{ ...shared, detectionStatus: "complete-mlservice" }],
      },
    });
  show();
  expect(await screen.findByText(messages.DETECTION_IN_PROGRESS)).toBeVisible();
  expect(await screen.findByRole("link", { name: "e3" })).toBeVisible();
  expect(screen.queryByText(messages.DETECTION_IN_PROGRESS)).toBeNull();
  expect(axios.get).toHaveBeenCalledTimes(2);
});

test("waiting for a safe display image has a retry limit and never links to an original", async () => {
  axios.get.mockResolvedValue({
    data: { ...data, photos: [{ ...shared, url: null, previewPending: true }] },
  });
  show();
  const retry = await screen.findByRole("button", {
    name: messages.RECORD_RETRY,
  });
  expect(axios.get).toHaveBeenCalledTimes(3);
  expect(
    screen.queryByRole("link", { name: messages.EDIT_ANNOTATION }),
  ).toBeNull();
  axios.get.mockResolvedValue({ data: { ...data, photos: [shared] } });
  fireEvent.click(retry);
  expect(
    await screen.findByRole("link", { name: messages.EDIT_ANNOTATION }),
  ).toBeVisible();
  expect(
    screen.queryByRole("button", { name: messages.RECORD_RETRY }),
  ).toBeNull();
});

test("a return link selects the saved annotation from the visible photos only", async () => {
  axios.get.mockResolvedValue({
    data: {
      ...data,
      photos: [{ url: "/first.jpg", assetId: 3, encounterId: "e2" }, shared],
    },
  });
  show("?number=occ%2B1&annotationId=b2");
  const row = await screen.findByRole("row", { name: /\be3\b/ });
  expect(row).toHaveAttribute("aria-current", "true");
  expect(screen.getByRole("button", { name: "Photo 2 of 2" })).toHaveAttribute(
    "aria-current",
    "true",
  );
  const url = new URL(
    screen.getByRole("link", { name: messages.EDIT_ANNOTATION }).href,
  );
  expect(url.searchParams.get("occurrenceId")).toBe("occ+1");
  expect(url.searchParams.get("annotationId")).toBe("b2");
});

test("arrow keys change photos immediately after the enlargement opens", async () => {
  const photos = [
    { assetId: 1, encounterId: "e1", url: "/a.jpg" },
    { assetId: 2, encounterId: "e3", url: "/b.jpg" },
  ];
  axios.get.mockResolvedValue({ data: { ...data, photos } });
  show();
  fireEvent.click(
    await screen.findByRole("button", { name: messages.RECORD_VIEW_IMAGE }),
  );
  const dialog = await screen.findByRole("dialog");
  fireEvent.keyDown(dialog, { key: "ArrowLeft" });
  expect(
    within(dialog).getByRole("button", { name: "Photo 2 of 2" }),
  ).toHaveAttribute("aria-current", "true");
});

test("a failed conflict refresh keeps the draft, then shows the saved values for comparison", async () => {
  axios.get
    .mockResolvedValueOnce({ data })
    .mockRejectedValueOnce({ response: { status: 503 } })
    .mockResolvedValueOnce({
      data: {
        ...data,
        version: 25,
        latitude: 12.4,
        partial: true,
        editable: true,
      },
    });
  axios.patch.mockRejectedValueOnce({ response: { status: 409 } });
  show();
  fireEvent.click(await screen.findByRole("button", { name: "Edit Location" }));
  fireEvent.change(screen.getByLabelText(messages.LATITUDE), {
    target: { value: "28.75" },
  });
  fireEvent.click(screen.getByText(messages.SAVE));
  expect(await screen.findByText(messages.RECORD_REFRESH_FAILED)).toBeVisible();
  expect(screen.getByLabelText(messages.LATITUDE)).toHaveValue(28.75);
  fireEvent.click(screen.getByText(messages.RECORD_RETRY));
  fireEvent.click(await screen.findByText(messages.OCCURRENCE_SAVED_VALUES));
  expect(
    screen.getByLabelText(messages.LATITUDE, { selector: "input" }),
  ).toHaveValue(28.75);
  expect(screen.getByText("12.4", { selector: "dd" })).toBeVisible();
  expect(axios.patch).toHaveBeenCalledTimes(1);
});

test("a temporarily empty calendar preserves the time and the legacy revision travels with the edit", async () => {
  axios.get.mockResolvedValue({
    data: {
      ...data,
      dateEditable: true,
      legacyRevision: "73/88",
      encounters: [{ id: "e1", date: "2021-01-02 14:30", version: 11 }],
    },
  });
  axios.patch.mockResolvedValue({ data: { success: true } });
  show();
  fireEvent.click(await screen.findByRole("button", { name: "Edit Date" }));
  fireEvent.click(
    screen.getByRole("button", { name: messages.OCCURRENCE_CALENDAR }),
  );
  const day = screen.getByLabelText(messages.OCCURRENCE_CALENDAR, {
    selector: "input",
  });
  fireEvent.change(day, { target: { value: "" } });
  fireEvent.change(day, { target: { value: "2021-01-12" } });
  fireEvent.click(screen.getByText(messages.SAVE));
  await waitFor(() =>
    expect(axios.patch).toHaveBeenCalledWith(
      expect.any(String),
      expect.objectContaining({
        legacyRevision: "73/88",
        date: "2021-01-12 14:30",
      }),
      expect.anything(),
    ),
  );
});

test("identical remarks keep both source links under a single note", async () => {
  axios.get.mockResolvedValue({
    data: {
      ...data,
      encounters: [
        { id: "first", remarks: "Spyhopping" },
        { id: "second", remarks: "Spyhopping" },
      ],
    },
  });
  show();
  expect(await screen.findByText("Spyhopping")).toBeVisible();
  for (const id of ["first", "second"]) {
    expect(
      screen.getByRole("link", {
        name: messages.OBSERVATION_COMMENTS + " · " + id,
      }),
    ).toHaveAttribute("href", "/react/encounter?number=" + id);
  }
});

test("detection retains the initial image and a table search when another photo arrives first", async () => {
  const rows = [
    ...data.encounters,
    ...Array.from({ length: 16 }, (_, i) => ({ id: "more" + i })),
  ];
  let complete;
  const finished = new Promise((resolve) => {
    complete = resolve;
  });
  axios.get
    .mockResolvedValueOnce({
      data: {
        ...data,
        encounters: rows,
        photos: [{ ...shared, detectionStatus: "initiated" }],
      },
    })
    .mockReturnValueOnce(finished);
  show();
  const search = await screen.findByRole("searchbox");
  fireEvent.change(search, { target: { value: "more9" } });
  await waitFor(() => expect(axios.get).toHaveBeenCalledTimes(2));
  complete({
    data: {
      ...data,
      encounters: rows,
      photos: [{ assetId: 9, encounterId: "e2", url: "/new.jpg" }, shared],
    },
  });
  expect(
    await screen.findByRole("button", { name: "Photo 2 of 2" }),
  ).toHaveAttribute("aria-current", "true");
  expect(search).toHaveValue("more9");
});

test("compact and expanded tables place the selected encounter on the same date-sorted page", async () => {
  const rows = [
    { id: "e1", date: "1999" },
    ...Array.from({ length: 20 }, (_, i) => ({
      id: "past" + i,
      date: String(2000 + i),
    })),
  ];
  axios.get.mockResolvedValue({
    data: { ...data, encounters: rows, photos: [{ ...shared, boxes: [] }] },
  });
  show();
  const row = await screen.findByRole("row", { name: /\be1\b/ });
  expect(row).toHaveAttribute("aria-current", "true");
  expect(screen.queryByText("past19")).toBeNull();
  fireEvent.click(
    screen.getByRole("button", { name: messages.OCCURRENCE_COLUMNS }),
  );
  expect(screen.getByRole("row", { name: /\be1\b/ })).toHaveAttribute(
    "aria-current",
    "true",
  );
});

test("revoked position editing closes the draft without revealing restricted saved values", async () => {
  show();
  fireEvent.click(await screen.findByRole("button", { name: "Edit Location" }));
  axios.patch.mockRejectedValueOnce({ response: { status: 403 } });
  axios.get.mockResolvedValueOnce({
    data: { ...data, editable: false, partial: true, detailsRestricted: true },
  });
  fireEvent.click(screen.getByText(messages.SAVE));
  expect(
    await screen.findByText(messages.OCCURRENCE_EDIT_CLOSED),
  ).toBeVisible();
  expect(screen.queryByText(messages.SAVE)).toBeNull();
  expect(screen.getByText(messages.OCCURRENCE_PARTIAL_DETAILS)).toBeVisible();
});

test("a position conflict shows the raw sighting fields even when a visible encounter has coordinates", async () => {
  show();
  fireEvent.click(await screen.findByRole("button", { name: "Edit Location" }));
  axios.patch.mockRejectedValueOnce({ response: { status: 409 } });
  axios.get.mockResolvedValueOnce({
    data: {
      ...data,
      version: 25,
      latitude: null,
      longitude: null,
      encounters: [{ id: "e1", point: { lat: 42, lng: 71 } }],
    },
  });
  fireEvent.click(screen.getByText(messages.SAVE));
  fireEvent.click(await screen.findByText(messages.OCCURRENCE_SAVED_VALUES));
  expect(
    screen.getByRole("definition", { name: messages.LATITUDE }),
  ).toHaveTextContent("—");
  expect(
    screen.getByRole("definition", { name: messages.LONGITUDE }),
  ).toHaveTextContent("—");
  expect(screen.queryByText(/42°/)).toBeNull();
});

test("missing dimensions explain why an unboxed image cannot be annotated", async () => {
  axios.get.mockResolvedValue({
    data: { ...data, photos: [{ ...shared, width: null, boxes: [] }] },
  });
  show();
  expect(
    await screen.findByText(messages.OCCURRENCE_UNKNOWN_SIZE),
  ).toBeVisible();
  expect(
    screen.queryByRole("link", { name: messages.ADD_ANNOTATION }),
  ).toBeNull();
});

test("paired return links select the correct encounter on a shared annotation", async () => {
  const boxes = shared.boxes.map((box) => ({ ...box, id: "same" }));
  axios.get.mockResolvedValue({
    data: { ...data, photos: [{ ...shared, boxes }] },
  });
  show("?number=occ%2B1&annotationId=same&encounterId=e3");
  expect(await screen.findByRole("row", { name: /\be3\b/ })).toHaveAttribute(
    "aria-current",
    "true",
  );
});

test.each([false, true])(
  "polling follows a reassigned box (deliberate selection %s)",
  async (deliberate) => {
    let finish;
    const pending = new Promise((resolve) => {
      finish = resolve;
    });
    axios.get
      .mockResolvedValueOnce({
        data: {
          ...data,
          photos: [{ ...shared, detectionStatus: "initiated" }],
        },
      })
      .mockReturnValueOnce(pending);
    show(
      deliberate
        ? "?number=occ%2B1&annotationId=b1&encounterId=e1"
        : "?number=occ%2B1&annotationId=b2&encounterId=e3",
    );
    const selected = await screen.findByRole("button", {
      name: /^Annotations 2/,
    });
    expect(selected).toHaveAttribute("aria-pressed", String(!deliberate));
    if (deliberate) fireEvent.click(selected);
    expect(selected).toHaveAttribute("aria-pressed", "true");
    await waitFor(() => expect(axios.get).toHaveBeenCalledTimes(2));
    finish({
      data: {
        ...data,
        photos: [
          {
            ...shared,
            encounterIds: ["e1", "e2"],
            boxes: [shared.boxes[0], { ...shared.boxes[1], encounterId: "e2" }],
          },
        ],
      },
    });
    await waitFor(() =>
      expect(screen.getByRole("row", { name: /e2/ })).toHaveAttribute(
        "aria-current",
        "true",
      ),
    );
    expect(
      screen.getByRole("button", { name: /^Annotations 2/ }),
    ).toHaveAttribute("aria-pressed", "true");
    expect(screen.queryByText(messages.OCCURRENCE_MISSING_BOX)).toBeNull();
  },
);
