import React from "react";
import axios from "axios";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "react-query";
import { IntlProvider } from "react-intl";
import messages from "../../../locale/en.json";
import {
  RefreshWarning,
  useDetail,
} from "../../../pages/RecordDetail/RecordLayout";

jest.mock("axios");
jest.unmock("react-intl");

function Record() {
  const query = useDetail("/detail", { id: "1" });
  return (
    <>
      <button onClick={() => query.refetch()}>Refresh</button>
      <RefreshWarning query={query} />
      {query.data && (
        <input aria-label="Draft" defaultValue={query.data.name} />
      )}
      {query.isError && <span>{query.error.response?.status}</span>}
    </>
  );
}

test("a temporary refresh keeps the draft, but a denial remains in force until a successful read", async () => {
  axios.get
    .mockResolvedValueOnce({ data: { success: true, id: "1", name: "First" } })
    .mockRejectedValueOnce({ response: { status: 502 } })
    .mockRejectedValueOnce({ response: { status: 403 } })
    .mockRejectedValueOnce({ response: { status: 503 } })
    .mockResolvedValueOnce({ data: { success: true, id: "1", name: "New" } });
  render(
    <QueryClientProvider client={new QueryClient()}>
      <IntlProvider locale="en" messages={messages}>
        <Record />
      </IntlProvider>
    </QueryClientProvider>,
  );
  const draft = await screen.findByRole("textbox");
  fireEvent.change(draft, { target: { value: "Unsaved text" } });
  fireEvent.click(screen.getByText("Refresh"));
  expect(await screen.findByRole("alert")).toHaveTextContent(
    messages.RECORD_REFRESH_FAILED,
  );
  expect(screen.getByRole("textbox")).toHaveValue("Unsaved text");
  fireEvent.click(screen.getByText(messages.RECORD_RETRY));
  await waitFor(() => expect(screen.queryByRole("textbox")).toBeNull());
  fireEvent.click(screen.getByText("Refresh"));
  expect(await screen.findByText("503")).toBeVisible();
  expect(screen.queryByRole("textbox")).toBeNull();
  expect(screen.queryByRole("alert")).toBeNull();
  fireEvent.click(screen.getByText("Refresh"));
  expect(await screen.findByRole("textbox")).toHaveValue("New");
});
