import React from "react";
import axios from "axios";
import userEvent from "@testing-library/user-event";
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
import { occurrenceUrl } from "../../../utils/recordUrls";
import Individual from "../../../pages/Individual/Individual";
import { annualCounts } from "../../../pages/Individual/EncounterHistory";
import { extent, observations } from "../../../pages/Individual/IndividualMap";
import {
  nodesFor,
  ringPoints,
  short,
  edgeType,
} from "../../../pages/Individual/ConnectionDiagram";

jest.unmock("react-intl");
jest.mock("axios");
jest.mock("../../../SiteSettingsContext", () => ({
  useSiteSettings: () => ({ data: {} }),
}));

const api = "/api/v3/individuals/info/detail";
const animal = {
  id: "isla",
  displayName: "Isla",
  version: 31,
  success: true,
  editable: true,
  researcher: true,
  partial: false,
  showComments: true,
  showSamples: true,
  allowNicknames: true,
  sex: "female",
  properties: [],
  photos: [],
  files: ["tag dates.csv"],
  names: [{ key: "*", values: ["Isla", "Island"] }],
  comments: "<p>Log entry</p>",
  taxonomy: {
    editable: true,
    derived: "Orcinus orca",
    options: [{ value: "Orcinus", label: "Orcinus" }],
  },
  encounters: [
    {
      id: "e1",
      date: "2022-02-01",
      occurrenceId: "s1",
      point: { lat: 0, lng: 179 },
    },
    {
      id: "e2",
      date: "2024-02-01",
      occurrenceId: "s2",
      point: { lat: 1, lng: -179 },
    },
    { id: "e3", date: "2024", occurrenceId: "s2" },
    { id: "e4" },
  ],
};
const lua = { name: "Lua", id: "p&1", sex: "female", editable: true };
const peers = [
  {
    ...lua,
    sightings: [
      { id: "s1", locations: ["Reef"] },
      { id: "s2", locations: ["Reef"] },
    ],
  },
  {
    name: "Lagoon",
    id: "p2",
    sex: "male",
    sightings: [{ id: "s1", locations: [] }],
  },
];
const network = {
  ...animal,
  roles: ["mother", "calf"],
  types: ["Family"],
  relationships: [
    {
      id: "9",
      role: "Mother",
      partnerRole: "Calf",
      partner: lua,
      direction: "in",
      type: "Family",
    },
  ],
  memberships: [
    {
      id: "u1",
      group: "South",
      members: [{ name: "Rio", id: "r1", role: "member" }],
    },
  ],
};
const samples = [
  {
    sampleId: "t1",
    encounterId: "e1",
    details: { tissue: "Skin" },
    analyses: [
      { type: "Microsatellite", loci: [{ name: "a", alleles: [101, 102] }] },
      { id: "m1", type: "MitochondrialDNA", haplotype: "B2" },
    ],
  },
];
const checkAccess = jest.fn();
const accessResult = (
  { id, partnerId },
  editable = true,
  partnerEditable = true,
) => ({
  data: { success: true, id, partnerId, editable, partnerEditable },
});

function show(search = "?id=isla", profile = animal, social = network) {
  axios.get.mockImplementation((_, { params }) =>
    params.section === "relationshipAccess"
      ? checkAccess(params)
      : Promise.resolve({
          data:
            {
              companions: { ...profile, companions: peers },
              network: social,
              memberships: {
                ...animal,
                memberships: network.memberships,
                roles: network.roles,
              },
              connections:
                params.id === "p&1"
                  ? {
                      id: lua.id,
                      success: true,
                      relationships: [
                        {
                          type: "Neighbor",
                          partner: { name: "Bay", id: "b1" },
                        },
                      ],
                    }
                  : social,
              samples: { ...profile, samples },
            }[params.section] || profile,
        }),
  );
  return render(
    <MemoryRouter initialEntries={["/individual" + search]}>
      <QueryClientProvider client={new QueryClient()}>
        <IntlProvider locale="en" messages={messages}>
          <Individual />
        </IntlProvider>
      </QueryClientProvider>
    </MemoryRouter>,
  );
}

const tab = async (name) =>
  userEvent.click(await screen.findByRole("tab", { name }));
const click = async (name) =>
  userEvent.click(await screen.findByRole("button", { name }));
beforeEach(() => {
  jest.resetAllMocks();
  checkAccess.mockImplementation(async (params) => accessResult(params));
});

test("missing identifier sends no request", () => {
  show("");
  expect(screen.getByRole("alert")).toHaveTextContent(
    messages.RECORD_MISSING_ID,
  );
  expect(axios.get).not.toHaveBeenCalled();
});

test("legacy numbers resolve before sections and encounter history filters by recorded year", async () => {
  show("?number=Mi%26a");
  const links = await screen.findAllByRole("link", { name: "Lua" });
  expect(links[0]).toHaveAttribute("href", "/react/individual?id=p%261");
  expect(axios.get.mock.calls[0][1].params).toEqual({ number: "Mi&a" });
  expect(axios.get.mock.calls[1][1].params).toMatchObject({
    section: "companions",
    id: "isla",
  });
  expect(axios.get).toHaveBeenCalledTimes(2);
  expect(
    screen.getByRole("definition", { name: "Linked sightings" }),
  ).toHaveTextContent("2");
  expect(
    screen.getByRole("columnheader", { name: messages.ENCOUNTER }),
  ).toBeVisible();
  expect(
    screen.queryByRole("columnheader", { name: messages.RECORD_HAPLOTYPE }),
  ).not.toBeInTheDocument();
  await userEvent.click(
    screen.getByRole("checkbox", { name: messages.IND_ALL_COLUMNS }),
  );
  expect(
    screen.getByRole("columnheader", { name: messages.RECORD_HAPLOTYPE }),
  ).toBeVisible();
  await click(messages.IND_YEAR_COUNTS);
  expect(screen.getByRole("button", { name: /2023 · 0/ })).toBeDisabled();
  fireEvent.click(screen.getByRole("button", { name: /2024 · 2/ }));
  expect(screen.getByRole("link", { name: "e3" })).toBeVisible();
  expect(screen.queryByRole("link", { name: "e1" })).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole("button", { name: /Undated · 1/ }));
  expect(screen.getByRole("link", { name: "e4" })).toBeVisible();
  expect(screen.queryByRole("link", { name: "e3" })).not.toBeInTheDocument();
});

test("anonymous profiles omit privileged sections and actions", async () => {
  show("?id=isla", {
    ...animal,
    anonymous: true,
    editable: false,
    partial: true,
    researcher: false,
    showSamples: false,
    taxonomy: { editable: false },
    encounters: [{ id: "public", date: "2020" }],
  });
  expect(await screen.findByText(messages.RECORD_PARTIAL)).toBeVisible();
  expect(screen.queryByRole("button", { name: "Map" })).not.toBeInTheDocument();
  expect(
    screen.queryByRole("tab", { name: "Social relationships" }),
  ).not.toBeInTheDocument();
  expect(
    screen.queryByText(messages.BIOLOGICAL_SAMPLES),
  ).not.toBeInTheDocument();
  expect(
    screen.queryByRole("button", { name: /Edit |Remove |Add / }),
  ).not.toBeInTheDocument();
  await click(messages.IND_RECORD_HISTORY);
  expect(await screen.findByText("Log entry")).toBeVisible();
  expect(screen.queryByText(messages.IND_FILES)).not.toBeInTheDocument();
  expect(
    screen.queryByRole("button", { name: "Add Comments" }),
  ).not.toBeInTheDocument();
  await click(messages.CLOSE);
  await tab(messages.FILTER_SOCIAL);
  expect(
    screen.queryByRole("button", { name: messages.IND_SOCIAL }),
  ).not.toBeInTheDocument();
  expect(
    screen.getByRole("button", { name: messages.IND_COOCCURRENCES }),
  ).toHaveAttribute("aria-pressed", "true");
  expect(axios.get).toHaveBeenCalledTimes(1);
});

test("a guest can follow a comment bookmark with a single public encounter", async () => {
  show("?number=Old#commentBoard", {
    ...animal,
    anonymous: true,
    editable: false,
    researcher: false,
    partial: true,
    showSamples: false,
    researchers: [],
    taxonomy: { editable: false },
    encounters: [{ id: "public" }],
  });
  expect(await screen.findByText("Log entry")).toBeVisible();
  expect(
    screen.getByRole("dialog", { name: messages.IND_RECORD_HISTORY }),
  ).toBeVisible();
});

test("a partial editor can read comments and sees the audience before posting", async () => {
  show("?id=isla", { ...animal, partial: true, files: undefined });
  await click(messages.IND_RECORD_HISTORY);
  expect(screen.getByText("Log entry")).toBeVisible();
  fireEvent.click(screen.getByRole("button", { name: "Add Comments" }));
  expect(await screen.findByText(messages.IND_COMMENT_AUDIENCE)).toBeVisible();
});

test("taxonomy editor requires a choice, writes the canonical ID and keeps failed drafts", async () => {
  show("?number=Old");
  fireEvent.click(await screen.findByRole("button", { name: "Edit Taxonomy" }));
  const dialog = within(await screen.findByRole("dialog"));
  const field = dialog.getByRole("combobox");
  expect(field).toHaveValue("");
  fireEvent.change(field, { target: { value: "__FROM_ENCOUNTERS__" } });
  axios.patch.mockRejectedValue({ response: { status: 409 } });
  fireEvent.click(dialog.getByText("Save"));
  expect(await dialog.findByRole("alert")).toHaveTextContent(
    messages.RECORD_CONFLICT,
  );
  expect(axios.patch).toHaveBeenCalledWith(
    api,
    { version: 31, operation: "taxonomy", taxonomy: "__FROM_ENCOUNTERS__" },
    { params: { id: "isla" } },
  );
  expect(field).toHaveValue("__FROM_ENCOUNTERS__");
});

test("name changes identify the prior context and value", async () => {
  show();
  axios.patch.mockResolvedValue({ data: { success: true } });
  await click(messages.IND_NAMES);
  fireEvent.click(await screen.findByRole("button", { name: "Edit Isla" }));
  const dialog = within(await screen.findByRole("dialog"));
  fireEvent.change(dialog.getByRole("textbox"), { target: { value: "Aster" } });
  fireEvent.click(dialog.getByText("Save"));
  await waitFor(() =>
    expect(axios.patch).toHaveBeenCalledWith(
      api,
      expect.objectContaining({
        operation: "name",
        key: "*",
        value: "Aster",
        oldKey: "*",
        oldValue: "Isla",
        version: 31,
      }),
      { params: { id: "isla" } },
    ),
  );
  expect(
    await screen.findByRole("button", { name: "Edit Isla" }),
  ).toBeVisible();
  await click(messages.CLOSE);
  await waitFor(() =>
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument(),
  );
});

test("sample details load only when selected and preserve alleles, haplotypes and the genetic search", async () => {
  show();
  await screen.findByRole("button", { name: messages.BIOLOGICAL_SAMPLES });
  expect(
    axios.get.mock.calls.some(([, opt]) => opt.params.section === "samples"),
  ).toBe(false);
  await click(messages.BIOLOGICAL_SAMPLES);
  expect(await screen.findByText("101 / 102")).toBeVisible();
  expect(screen.getByText("B2")).toBeVisible();
  expect(screen.getByRole("link", { name: "t1" })).toHaveAttribute(
    "href",
    "/encounters/biologicalSamples.jsp?number=e1#tissueSamples",
  );
  expect(
    within(screen.getByRole("dialog")).getByRole("link", { name: "e1" }),
  ).toHaveAttribute("href", "/react/encounter?number=e1");
  expect(
    screen.getByRole("link", { name: messages.IND_GENETIC_SEARCH }),
  ).toHaveAttribute(
    "href",
    "/individualSearch.jsp?individualDistanceSearch=isla",
  );
});

test("diagrams distinguish observed companions, direct ties and unit members", async () => {
  show();
  await tab(messages.FILTER_SOCIAL);
  await click(messages.IND_COOCCURRENCES);
  fireEvent.click(
    await screen.findByRole("button", { name: /Lua · 2 sightings/ }),
  );
  expect(screen.queryByRole("button", { name: /Rio/ })).not.toBeInTheDocument();
  // Arrowheads are visual SVG markers. Check that they belong to recorded ties only.
  const edge = (selector) => {
    const diagram = screen.getByRole("group", { name: messages.IND_DIAGRAM });
    // eslint-disable-next-line testing-library/no-node-access
    return diagram.querySelector(selector);
  };
  expect(edge(".connection-edge[marker-start]")).toBeNull();
  await click(messages.IND_TABLE);
  fireEvent.click(within(screen.getByRole("table")).getByText("2"));
  expect(await screen.findByRole("link", { name: "s1" })).toHaveAttribute(
    "href",
    occurrenceUrl("s1"),
  );
  await click(messages.IND_SOCIAL);
  expect(
    await screen.findByRole("button", { name: /Rio · South/ }),
  ).toBeVisible();
  fireEvent.change(screen.getByLabelText("Connections"), {
    target: { value: "direct" },
  });
  expect(
    screen.queryByRole("button", { name: /Rio · South/ }),
  ).not.toBeInTheDocument();
  expect(edge(".connection-edge.maternal[marker-start]")).toBeTruthy();
  await click(messages.IND_TABLE);
  expect(await screen.findByText(/Mother ← Calf/)).toBeVisible();
  fireEvent.click(screen.getByRole("button", { name: "Edit Lua" }));
  const dialog = within(await screen.findByRole("dialog"));
  expect(dialog.getByLabelText(messages.IND_FOCAL_ROLE)).toHaveValue("Mother");
  expect(dialog.getByLabelText(messages.IND_PARTNER_ROLE)).toHaveValue("Calf");
});

test.each(["focal", "partner"])(
  "a read-only %s profile leaves the relationship visible without edit or remove buttons",
  async (readOnly) => {
    const editable = readOnly !== "focal";
    const partner = { ...lua, editable: readOnly !== "partner" };
    show(
      "?id=isla#relationshipTable",
      { ...animal, editable },
      {
        ...network,
        editable,
        relationships: [{ ...network.relationships[0], partner }],
      },
    );
    expect(await screen.findByText(/Mother ← Calf/)).toBeVisible();
    expect(screen.queryByRole("button", { name: "Edit Lua" })).toBeNull();
    expect(screen.queryByRole("button", { name: "Remove Lua" })).toBeNull();
    expect(screen.getByRole("note")).toHaveTextContent(
      editable ? messages.IND_REL_ROWS : messages.IND_REL_PROFILE_READ_ONLY,
    );
    expect(screen.getByRole("note")).toHaveTextContent(
      messages.IND_PARTNER_HELP,
    );
  },
);

test("explains why a researcher can edit an otherwise non-removable relationship", async () => {
  show("?id=isla#relationshipTable", animal, {
    ...network,
    relationships: [{ ...network.relationships[0], removable: false }],
  });
  expect(await screen.findByRole("button", { name: "Edit Lua" })).toBeEnabled();
  expect(screen.queryByRole("button", { name: "Remove Lua" })).toBeNull();
  expect(screen.getByRole("note")).toHaveTextContent(messages.IND_REL_NOTES);
  expect(screen.getByRole("note")).not.toHaveTextContent(messages.IND_REL_ROWS);
});

async function newRelationship(profile = animal) {
  show("?id=" + profile.id + "#relationshipTable", profile);
  await click(messages.ADD + " " + messages.IND_RELATIONS);
  const form = within(await screen.findByRole("dialog"));
  await userEvent.selectOptions(
    form.getByLabelText(messages.IND_REL_TYPE),
    "Family",
  );
  await userEvent.selectOptions(
    form.getByLabelText(messages.IND_FOCAL_ROLE),
    "mother",
  );
  await userEvent.selectOptions(
    form.getByLabelText(messages.IND_PARTNER_ROLE),
    "calf",
  );
  axios.patch.mockResolvedValue({ data: { success: true } });
  return form;
}

async function saveRelationship(form) {
  const submit = form.getByRole("button", { name: messages.SAVE });
  await waitFor(() => expect(submit).toBeEnabled());
  await userEvent.click(submit);
}

test("warns about a read-only search match on selection and keeps the draft for another partner", async () => {
  const form = await newRelationship();
  const search = form.getByRole("combobox", { name: messages.IND_PARTNER });
  axios.post.mockResolvedValue({
    data: { hits: [{ id: "b", displayName: "Bay" }] },
  });
  checkAccess.mockImplementationOnce(async (params) =>
    accessResult(params, true, false),
  );
  await userEvent.type(search, "Bay");
  const option = await form.findByRole("option", { name: /Bay/ });
  expect(checkAccess).not.toHaveBeenCalled();
  await userEvent.click(option);
  expect(await form.findByRole("alert")).toHaveTextContent(
    messages.IND_REL_PARTNER,
  );
  expect(search).toHaveAttribute("aria-invalid", "true");
  expect(form.getByRole("button", { name: messages.SAVE })).toBeDisabled();
  fireEvent.submit(search.form);
  expect(axios.patch).not.toHaveBeenCalled();
  axios.post.mockResolvedValue({
    data: { hits: [{ id: "l", displayName: "Lagoon" }] },
  });
  await userEvent.type(search, "Lag");
  await userEvent.click(await form.findByRole("option", { name: /Lagoon/ }));
  expect(form.getByLabelText(messages.IND_FOCAL_ROLE)).toHaveValue("mother");
  await saveRelationship(form);
  expect(axios.patch).toHaveBeenCalledWith(
    api,
    expect.objectContaining({ partnerId: "l" }),
    expect.anything(),
  );
});

test("checks exact IDs after typing and offers a retry when access cannot be checked", async () => {
  const form = await newRelationship();
  checkAccess.mockRejectedValueOnce(new Error("offline"));
  await userEvent.click(
    form.getByRole("button", { name: messages.IND_PARTNER_EXACT }),
  );
  const input = form.getByRole("textbox", { name: messages.IND_PARTNER_ID });
  await userEvent.type(input, "isla");
  expect(form.getByRole("alert")).toHaveTextContent(messages.IND_REL_SELF);
  expect(checkAccess).not.toHaveBeenCalled();
  await userEvent.clear(input);
  await userEvent.type(input, "Old-ID");
  const save = form.getByRole("button", { name: messages.SAVE });
  expect(save).toBeDisabled();
  expect(await form.findByRole("alert")).toHaveTextContent(
    messages.IND_REL_CHECK_FAILED,
  );
  expect(checkAccess).toHaveBeenCalledTimes(1);
  expect(axios.patch).not.toHaveBeenCalled();
  let complete;
  checkAccess.mockImplementationOnce(
    (params) =>
      new Promise((resolve) => {
        complete = () => resolve(accessResult(params));
      }),
  );
  const feedback = document.getElementById(
    save.getAttribute("aria-describedby"),
  );
  await userEvent.click(
    form.getByRole("button", { name: messages.IND_REL_RECHECK }),
  );
  expect(feedback).toHaveFocus();
  expect(feedback).toHaveTextContent(messages.IND_REL_CHECKING);
  expect(save).toBeDisabled();
  await act(async () => complete());
  await waitFor(() => expect(save).toBeEnabled());
  expect(feedback).toHaveFocus();
  expect(within(feedback).getByRole("status")).toHaveTextContent(
    messages.IND_REL_OK,
  );
  expect(input).toHaveValue("Old-ID");
});

test("a late permission result from a previous ID cannot enable Save", async () => {
  const form = await newRelationship();
  let finish;
  checkAccess
    .mockImplementationOnce(
      (params) =>
        new Promise((resolve) => {
          finish = () => resolve(accessResult(params));
        }),
    )
    .mockImplementationOnce(async (params) =>
      accessResult(params, true, false),
    );
  await userEvent.click(
    form.getByRole("button", { name: messages.IND_PARTNER_EXACT }),
  );
  const input = form.getByLabelText(messages.IND_PARTNER_ID);
  fireEvent.change(input, { target: { value: "First" } });
  await waitFor(() => expect(checkAccess).toHaveBeenCalledTimes(1));
  fireEvent.change(input, { target: { value: "Next" } });
  expect(await form.findByRole("alert")).toHaveTextContent(
    messages.IND_REL_PARTNER,
  );
  await act(async () => finish());
  expect(form.getByRole("alert")).toHaveTextContent(messages.IND_REL_PARTNER);
  expect(form.getByRole("button", { name: messages.SAVE })).toBeDisabled();
  expect(axios.patch).not.toHaveBeenCalled();
});

test("checks the current profile again before offering to remove a relationship", async () => {
  checkAccess.mockImplementation(async (params) =>
    accessResult(params, false, false),
  );
  show("?id=isla#relationshipTable");
  await click("Remove Lua");
  const form = within(await screen.findByRole("dialog"));
  expect(await form.findByRole("alert")).toHaveTextContent(
    messages.IND_REL_FOCAL,
  );
  expect(
    form.getByRole("button", { name: messages.RECORD_REMOVE }),
  ).toBeDisabled();
  expect(axios.patch).not.toHaveBeenCalled();
});

test.each([
  ["relationshipFocal", "IND_REL_FOCAL"],
  ["relationshipPartner", "IND_REL_PARTNER"],
  ["relationshipNotes", "IND_REL_NOTES"],
  ["relationshipUnit", "IND_REL_UNIT"],
  [undefined, "IND_REL_FORBIDDEN"],
])("explains a %s refusal after the initial check", async (error, message) => {
  show("?id=isla#relationshipTable");
  await click("Edit Lua");
  const form = within(await screen.findByRole("dialog"));
  axios.patch.mockRejectedValue({ response: { status: 403, data: { error } } });
  await saveRelationship(form);
  expect(await form.findByRole("alert")).toHaveTextContent(messages[message]);
  expect(form.getByLabelText(messages.IND_PARTNER_ROLE)).toHaveValue("Calf");
  if (["relationshipFocal", "relationshipPartner"].includes(error)) {
    const save = form.getByRole("button", { name: messages.SAVE });
    expect(save).toBeDisabled();
    await userEvent.click(
      form.getByRole("button", { name: messages.IND_REL_RECHECK }),
    );
    await waitFor(() => expect(save).toBeEnabled());
    expect(form.queryByRole("alert")).toBeNull();
  }
});

async function expectEditorClosed() {
  const notice = await screen.findByText(messages.IND_EDIT_CLOSED, {
    exact: false,
  });
  expect(notice).toHaveAttribute("role", "alert");
  expect(notice).toBeVisible();
  // The effect moves focus after the modal unmounts and the notice renders.
  await waitFor(() => expect(notice).toHaveFocus());
  expect(screen.queryByRole("dialog")).toBeNull();
  return notice;
}

test("explains a closed relationship editor when the current individual loses edit access", async () => {
  show("?id=isla#relationshipTable");
  await click("Edit Lua");
  const form = within(await screen.findByRole("dialog"));
  await waitFor(() =>
    expect(form.getByRole("button", { name: messages.SAVE })).toBeEnabled(),
  );
  axios.patch.mockRejectedValueOnce({
    response: { status: 403, data: { error: "relationshipFocal" } },
  });
  axios.get.mockImplementation((_, { params }) =>
    Promise.resolve({
      data: {
        ...(params.section === "network" ? network : animal),
        editable: false,
      },
    }),
  );
  await saveRelationship(form);
  const notice = await expectEditorClosed();
  expect(notice).toHaveTextContent(messages.IND_PARTNER_HELP);
  expect(await screen.findByRole("note")).toHaveTextContent(
    messages.IND_PARTNER_HELP,
  );
});

test.each(["read-only", "guest", 403, 401])(
  "a profile recheck returning %s closes the private editor and warns before Save",
  async (result) => {
    const form = await newRelationship();
    await userEvent.click(
      form.getByRole("button", { name: messages.IND_PARTNER_EXACT }),
    );
    const draft = form.getByLabelText(messages.IND_FOCAL_DESC);
    fireEvent.change(draft, { target: { value: "private draft" } });
    axios.get.mockImplementation(async (_, { params }) => {
      if (params.section === "relationshipAccess")
        return accessResult(params, false, false);
      if (typeof result === "number") throw { response: { status: result } };
      return {
        data: {
          ...(params.section === "network" ? network : animal),
          editable: false,
          anonymous: result === "guest",
        },
      };
    });
    fireEvent.change(form.getByLabelText(messages.IND_PARTNER_ID), {
      target: { value: "p&1" },
    });
    await expectEditorClosed();
    expect(draft).not.toBeInTheDocument();
    expect(axios.patch).not.toHaveBeenCalled();
  },
);

test("refetches an existing partner’s permission even when the focal revision has not changed", async () => {
  const row = {
    ...network.relationships[0],
    partner: { ...lua, editable: false },
  };
  show("?id=isla#relationshipTable");
  const edit = await screen.findByRole("button", { name: "Edit Lua" });
  axios.get.mockImplementation(async (_, { params }) =>
    params.section === "network"
      ? { data: { ...network, relationships: [row] } }
      : accessResult(params, true, false),
  );
  await userEvent.click(edit);
  const form = within(await screen.findByRole("dialog"));
  expect(await form.findByRole("alert")).toHaveTextContent(
    messages.IND_REL_PARTNER,
  );
  await userEvent.click(form.getByRole("button", { name: messages.CANCEL }));
  expect(await screen.findByRole("note")).toHaveTextContent(
    messages.IND_REL_ROWS,
  );
  expect(screen.queryByRole("button", { name: "Edit Lua" })).toBeNull();
});

test("recognizes a new grant when the table loads after the profile", async () => {
  axios.get.mockResolvedValueOnce({ data: { ...animal, editable: false } });
  show("?id=isla#relationshipTable");
  await click("Edit Lua");
  const form = within(await screen.findByRole("dialog"));
  expect(await form.findByText(messages.IND_REL_OK)).toBeVisible();
  expect(
    screen.queryByText(messages.IND_EDIT_CLOSED, { exact: false }),
  ).toBeNull();
});

async function editWithNotes() {
  show("?id=isla#relationshipTable", animal, {
    ...network,
    relationships: [
      {
        ...network.relationships[0],
        partner: { ...lua, showNotes: true },
        comments: "Original notes",
      },
    ],
  });
  await click("Edit Lua");
  const form = within(await screen.findByRole("dialog"));
  const description = form.getByLabelText(messages.IND_FOCAL_DESC);
  const notes = form.getByLabelText(messages.RECORD_COMMENTS);
  fireEvent.change(description, { target: { value: "New detail" } });
  fireEvent.change(notes, { target: { value: "New notes" } });
  await waitFor(() =>
    expect(form.getByRole("button", { name: messages.SAVE })).toBeEnabled(),
  );
  axios.patch.mockRejectedValueOnce({
    response: { status: 403, data: { error: "relationshipNotes" } },
  });
  return { form, description, notes };
}

test("a narrower view of the current profile closes the editor even if it is still editable", async () => {
  const { form, description, notes } = await editWithNotes();
  axios.get.mockImplementation(async (_, { params }) => ({
    data: {
      ...(params.section === "network" ? network : animal),
      editable: true,
      partial: true,
    },
  }));
  await saveRelationship(form);
  const notice = await expectEditorClosed();
  expect(notice).toHaveTextContent(messages.IND_REL_NOTES);
  expect(notes).not.toBeInTheDocument();
  expect(description).not.toBeInTheDocument();
  expect(axios.patch).toHaveBeenCalledTimes(1);
});

test("a partner notes refusal allows a second save without touching the stored notes", async () => {
  const { form, description, notes } = await editWithNotes();
  axios.patch.mockResolvedValueOnce({ data: { success: true } });
  await saveRelationship(form);
  expect(await form.findByRole("alert")).toHaveTextContent(
    messages.IND_REL_NOTES_CHANGED,
  );
  expect(notes).not.toBeInTheDocument();
  expect(description).toHaveValue("New detail");
  await saveRelationship(form);
  const change = axios.patch.mock.calls[1][1];
  expect(change.descriptor).toBe("New detail");
  expect(change).not.toHaveProperty("comments");
});

test("00000003 can find 00000002 by catalog number and select its UUID with the keyboard", async () => {
  const id = "78282647-e79d-44d4-9a72-31581bd21ada";
  axios.post.mockResolvedValue({
    data: {
      hits: [
        {
          id,
          displayName: "00000002",
          names: ["00000002"],
          taxonomy: "Orcinus orca",
        },
      ],
    },
  });
  const form = await newRelationship({ ...animal, displayName: "00000003" });
  const search = form.getByRole("combobox", { name: messages.IND_PARTNER });
  await userEvent.type(search, "00000002");
  const option = await form.findByRole("option", { name: /00000002/ });
  expect(option).toHaveTextContent(id);
  expect(option).toHaveTextContent("Orcinus orca");
  expect(axios.post.mock.calls[0][1].query.bool.should).toContainEqual({
    constant_score: { filter: { term: { names: "00000002" } }, boost: 80 },
  });
  expect(axios.post.mock.calls[0][1].query.bool.must_not).toEqual({
    term: { id: animal.id },
  });
  await userEvent.keyboard("{ArrowDown}{Enter}{Enter}");
  expect(form.getByLabelText(messages.IND_DIRECTION)).toHaveDisplayValue(
    "00000003 ↔ 00000002",
  );
  expect(axios.patch).not.toHaveBeenCalled();
  await saveRelationship(form);
  expect(axios.patch).toHaveBeenCalledWith(
    api,
    expect.objectContaining({ operation: "relationship", partnerId: id }),
    { params: { id: "isla" } },
  );
});

test("a relationship search shows the matching alias and saves the selected animal's ID", async () => {
  const first = "2f487687-b949-41d9-96c1-408355f2a7ab";
  const second = "db458013-2f7e-41ee-8a6b-62324c01f752";
  axios.post.mockResolvedValue({
    data: {
      hits: [
        animal,
        { id: first, displayName: "5560", names: ["5560", "Pinchy"] },
        { id: second, displayName: "5560", names: ["5560", "Pinchy"] },
      ],
    },
  });
  const form = await newRelationship();
  const search = form.getByRole("combobox", { name: messages.IND_PARTNER });
  await userEvent.selectOptions(
    form.getByLabelText(messages.IND_DIRECTION),
    "out",
  );
  await userEvent.type(search, "pinch");
  const options = within(await form.findByRole("listbox"));
  const match = await options.findByText(second);
  expect(options.queryByText("Isla")).toBeNull();
  expect(options.getAllByText("5560 · Pinchy")).toHaveLength(2);
  expect(options.getByText(first)).toBeVisible();
  await userEvent.click(match);
  await saveRelationship(form);
  expect(axios.patch).toHaveBeenCalledWith(
    api,
    expect.objectContaining({
      operation: "relationship",
      partnerId: second,
      direction: "out",
    }),
    { params: { id: "isla" } },
  );
});

test("retry distinguishes an error from no matches and exact entry must be deliberate", async () => {
  axios.post
    .mockRejectedValueOnce(new Error("offline"))
    .mockResolvedValueOnce({ data: { hits: [] } })
    .mockResolvedValueOnce({
      data: { hits: [{ id: "different", displayName: "Old-ID" }] },
    });
  const form = await newRelationship();
  const search = form.getByRole("combobox", { name: messages.IND_PARTNER });
  await userEvent.type(search, "Old");
  await userEvent.keyboard("{Enter}");
  expect(await form.findByText(messages.IND_SEARCH_FAILED)).toBeVisible();
  await userEvent.keyboard("{Escape}");
  await userEvent.click(search);
  expect(await form.findByText(messages.NO_MATCHING_RESULTS)).toBeVisible();
  await userEvent.type(search, "-ID");
  expect(await form.findByText("different")).toBeVisible();
  await userEvent.tab();
  expect(search.form.checkValidity()).toBe(false);
  expect(new FormData(search.form).get("partnerId")).toBe("");
  const blocked = form.getByRole("button", { name: messages.SAVE });
  expect(blocked).toBeDisabled();
  expect(
    document.getElementById(blocked.getAttribute("aria-describedby")),
  ).toHaveTextContent(messages.IND_PARTNER_CHOOSE);
  await userEvent.click(
    form.getByRole("button", { name: messages.IND_PARTNER_EXACT }),
  );
  const exact = form.getByRole("textbox", { name: messages.IND_PARTNER_ID });
  expect(exact).toHaveValue("");
  await userEvent.type(exact, "\u00a0Old-ID\u00a0");
  await saveRelationship(form);
  expect(checkAccess).toHaveBeenCalledWith(
    expect.objectContaining({ partnerId: "Old-ID" }),
  );
  expect(axios.patch).toHaveBeenCalledWith(
    api,
    expect.objectContaining({ operation: "relationship", partnerId: "Old-ID" }),
    { params: { id: "isla" } },
  );
});

test("changing a chosen partner never submits the previous ID", async () => {
  axios.post
    .mockResolvedValueOnce({
      data: { hits: [{ id: "animal-2", displayName: "Indigo" }] },
    })
    .mockResolvedValueOnce({
      data: { hits: [{ id: "animal-3", displayName: "Q" }] },
    });
  const form = await newRelationship();
  const search = form.getByRole("combobox", { name: messages.IND_PARTNER });
  await userEvent.type(search, "Ind");
  await userEvent.click(await form.findByRole("option", { name: /Indigo/ }));
  const direction = form.getByLabelText(messages.IND_DIRECTION);
  await userEvent.selectOptions(direction, "in");
  await userEvent.type(search, "Q");
  expect(search.form.checkValidity()).toBe(false);
  expect(new FormData(search.form).get("partnerId")).toBe("");
  expect(direction).toHaveDisplayValue("Isla ← Other individual");
  await userEvent.click(await form.findByRole("option", { name: /animal-3/ }));
  expect(axios.post.mock.calls[1][1].query.bool.should).toEqual([
    { wildcard: { id: { value: "Q", case_insensitive: true, boost: 200 } } },
    { constant_score: { filter: { term: { names: "q" } }, boost: 80 } },
  ]);
  expect(direction).toHaveDisplayValue("Isla ← Q");
  expect(search.form.checkValidity()).toBe(true);
  await saveRelationship(form);
  expect(axios.patch).toHaveBeenCalledWith(
    api,
    expect.objectContaining({
      partnerId: "animal-3",
      direction: "in",
      role: "mother",
      partnerRole: "calf",
    }),
    { params: { id: "isla" } },
  );
});

test("a map bookmark skips the encounter table's companion request", async () => {
  show("?id=isla#individualMap");
  expect(await screen.findByRole("button", { name: "0, 179" })).toBeVisible();
  expect(
    axios.get.mock.calls.map(([, req]) => req.params.section),
  ).not.toContain("companions");
});

test("map selects the encounters at a point and retains zero coordinates", async () => {
  show();
  await click("Map");
  const button = await screen.findByRole("button", { name: "0, 179" });
  fireEvent.keyDown(button, { key: "Enter" });
  expect(screen.getByRole("link", { name: "e1" })).toBeVisible();
  expect(screen.queryByRole("link", { name: "e2" })).not.toBeInTheDocument();
});

test("file removals require confirmation and name the attached file", async () => {
  show("?id=isla#files");
  axios.patch.mockResolvedValue({ data: { success: true } });
  const link = await screen.findByRole("link", { name: "tag dates.csv" });
  expect(link.href).toContain(
    "/api/v3/individuals/info/file?id=isla&name=tag+dates.csv",
  );
  await click(messages.IND_ACTIONS + " tag dates.csv");
  fireEvent.click(screen.getByRole("button", { name: "Remove tag dates.csv" }));
  expect(axios.patch).not.toHaveBeenCalled();
  fireEvent.click(
    within(await screen.findByRole("dialog")).getByText("Remove"),
  );
  expect(axios.patch).toHaveBeenCalledWith(
    api,
    { operation: "removeFile", file: "tag dates.csv", version: 31 },
    { params: { id: "isla" } },
  );
  await waitFor(() =>
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument(),
  );
});

test("ambiguous dates break links, incomplete dates and approximate points never imply movement", () => {
  const row = (date, lng, approximate) => ({
    date,
    point: { lat: 0, lng, approximate },
  });
  const { groups, edges } = observations([
    row("2022-01-01", 179),
    row("2022-01-02", -179),
    row("2022-01-02", 177),
    row("2022-01-03", 175),
    row("2022-03-02", 176, true),
    row("2022", 177),
    row("2022-02-31", 177),
  ]);
  expect(edges).toHaveLength(0);
  expect(groups.filter((g) => g.first)).toHaveLength(1);
  expect(extent(groups)).toMatchObject({ west: 175, east: 181 });
  expect(annualCounts([{ date: "2020" }, { date: "2022-01" }, {}])).toEqual([
    { y: 2020, n: 1 },
    { y: 2021, n: 0 },
    { y: 2022, n: 1 },
    { y: null, n: 1 },
  ]);
});

test("different animals sharing a name remain separate and membership is never labeled family", () => {
  const nodes = nodesFor(network, [
    ...peers,
    { id: "r1", name: "Lua", sightings: [] },
  ]);
  expect(nodes.filter((n) => n.name === "Lua")).toHaveLength(2);
  expect(nodes.find((n) => n.id === "r1").family).toBe(false);
});

test("family roles count even when the relationship type comes from a local vocabulary", () => {
  expect(
    nodesFor({
      relationships: [{ ...network.relationships[0], type: "Association" }],
    })[0].family,
  ).toBe(true);
});

test("exploring another animal loads only its connections and returns to the original editor", async () => {
  show();
  await tab(messages.FILTER_SOCIAL);
  fireEvent.click(await screen.findByRole("button", { name: /Lua · Family/ }));
  fireEvent.click(
    screen.getByRole("button", { name: "Explore connections for Lua" }),
  );
  expect(
    await screen.findByRole("button", { name: /Bay · Neighbor/ }),
  ).toBeVisible();
  expect(axios.get).toHaveBeenCalledWith(
    api,
    expect.objectContaining({
      params: { id: "p&1", section: "connections" },
    }),
  );
  expect(
    screen.queryByRole("button", { name: "Edit Lua" }),
  ).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole("button", { name: "Isla" }));
  await click(messages.IND_TABLE);
  expect(await screen.findByRole("button", { name: "Edit Lua" })).toBeVisible();
});

test.each([
  ["relationshipTable", messages.IND_RELATIONS],
  ["cooccurrenceTable", messages.IND_COOCCURRENCES],
  ["socialGroups", messages.IND_MEMBERSHIPS],
])("legacy #%s selects the right table within Social", async (hash, name) => {
  show("?number=Old#" + hash);
  expect(await screen.findByRole("table", { name })).toBeVisible();
  expect(
    screen.getByRole("tab", { name: messages.FILTER_SOCIAL }),
  ).toHaveAttribute("aria-selected", "true");
});

test("diagram nodes do not collide at any supported page size", () => {
  for (const compact of [true, false]) {
    for (let count = 1; count <= (compact ? 8 : 24); count++) {
      const r = compact ? 32 : count > 16 ? 34 : 42;
      const points = ringPoints(
        count,
        compact ? 119 : 335,
        count <= 2 ? 57 : compact ? 119 : count > 16 ? 247 : 175,
      );
      points.forEach((p, i) => {
        expect(Math.hypot(p.x, p.y)).toBeGreaterThan(r + (compact ? 45 : 55));
        if (count < 2) return;
        const q = points[(i + 1) % count];
        expect(Math.hypot(p.x - q.x, p.y - q.y)).toBeGreaterThan(2 * r + 3);
      });
    }
  }
});

test("a group bookmark opens an editable membership table without requesting relationship histories", async () => {
  show("?id=isla#socialGroups");
  expect(await screen.findByRole("link", { name: "South" })).toHaveAttribute(
    "href",
    "/socialUnit.jsp?name=South",
  );
  const sections = axios.get.mock.calls.map(([, req]) => req.params.section);
  expect(sections).toContain("memberships");
  expect(sections).not.toContain("network");
  expect(sections).not.toContain("companions");
  fireEvent.click(screen.getByRole("button", { name: "Edit South" }));
  const modal = within(await screen.findByRole("dialog"));
  expect(modal.getByLabelText(messages.FILTER_SOCIAL_UNIT)).toHaveValue(
    "South",
  );
});

test("collection identifiers remain distinguishable and paired parents imply no lineage", () => {
  for (const length of [7, 10]) {
    expect(short("CRC-2019-001", length)).not.toBe(
      short("CRC-2019-002", length),
    );
    expect(short("CRC-2019-001", length)).toHaveLength(length);
  }
  const pair = { role: "Mother", partnerRole: "Father" };
  expect(edgeType({ relations: [pair] })).toBe("direct");
  expect(edgeType({ relations: [{ ...pair, type: "Paternal" }] })).toBe(
    "paternal",
  );
});

test("a change to partial visibility keeps an authorized comment draft", async () => {
  show();
  await click(messages.IND_RECORD_HISTORY);
  fireEvent.click(screen.getByRole("button", { name: "Add Comments" }));
  const modal = within(await screen.findByRole("dialog"));
  fireEvent.change(modal.getByRole("textbox"), {
    target: { value: "The second calf rejoined." },
  });
  axios.patch.mockRejectedValueOnce({ response: { status: 409 } });
  axios.get.mockResolvedValueOnce({
    data: { ...animal, version: 35, partial: true, files: undefined },
  });
  fireEvent.click(modal.getByText(messages.SAVE));
  await waitFor(() => expect(modal.getByText(messages.CANCEL)).toBeEnabled());
  expect(modal.getByRole("textbox")).toHaveValue("The second calf rejoined.");
  expect(modal.getByText(messages.SAVE)).toBeDisabled();
});
