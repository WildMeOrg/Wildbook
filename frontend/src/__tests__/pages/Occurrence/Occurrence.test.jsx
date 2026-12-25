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
  expect(await screen.findByRole("heading", { name: "occ+1" })).toBeVisible();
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
  fireEvent.click(screen.getByRole("button", { name: /Unidentified/ }));
  expect(within(screen.getByRole("table")).getAllByRole("row")).toHaveLength(2);
  expect(screen.getByText("South")).toBeVisible();
  expect(screen.queryByText("Leo")).not.toBeInTheDocument();
});

test("edit preserves unlisted choices and refreshes on success", async () => {
  axios.patch.mockResolvedValue({ data: { success: true } });
  show();
  fireEvent.click(await screen.findByRole("button", { name: "Edit Overview" }));
  const form = within(screen.getByRole("dialog"));
  expect(form.getByLabelText(messages.FILTER_GROUP_BEHAVIOR)).toHaveValue(
    "resting",
  );
  fireEvent.change(form.getByLabelText(messages.OCCURRENCE_ESTIMATE), {
    target: { value: "6" },
  });
  fireEvent.click(form.getByText(messages.SAVE));
  await waitFor(() =>
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument(),
  );
  expect(axios.get).toHaveBeenCalledTimes(2);
  expect(axios.patch).toHaveBeenCalledWith(
    "/api/v3/occurrences/info/detail",
    {
      operation: "group",
      version: 23,
      groupBehavior: "resting",
      individualCount: "6",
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
  expect(screen.getByLabelText(messages.LATITUDE)).toHaveValue(37.5);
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
