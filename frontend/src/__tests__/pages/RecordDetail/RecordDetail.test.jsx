import React from "react";
import { fireEvent, render, screen, within } from "@testing-library/react";
import { IntlProvider } from "react-intl";
import messages from "../../../locale/en.json";
import {
  EncounterTable,
  RecordTable,
} from "../../../pages/RecordDetail/RecordTable";
import { Comments } from "../../../pages/RecordDetail/RecordLayout";
import RecordGallery from "../../../pages/RecordDetail/RecordGallery";

const show = (node) =>
  render(
    <IntlProvider locale="en" messages={messages}>
      {node}
    </IntlProvider>,
  );

test("table sorts partial dates, searches across pages and links to the exact encounter", () => {
  const rows = Array.from({ length: 17 }, (_, i) => ({
    id: "enc" + i,
    date: String(2000 + i),
  }));
  rows[1] = { id: "#1?&", date: "2016-03", hasTissue: true };
  show(<EncounterTable rows={rows} extraColumns={[]} />);
  const body = within(screen.getByRole("table"));
  expect(body.getAllByRole("row")).toHaveLength(16);
  expect(body.getAllByRole("row")[1]).toHaveTextContent("2016-03");
  expect(body.getByText("#1?&")).toHaveAttribute(
    "href",
    "/react/encounter?number=%231%3F%26",
  );
  fireEvent.click(screen.getByText(messages.NEXT));
  expect(body.getAllByRole("row")).toHaveLength(3);
  fireEvent.change(screen.getByRole("searchbox"), {
    target: { value: messages.BIOLOGICAL_SAMPLES },
  });
  expect(body.getAllByRole("row")).toHaveLength(2);
  expect(body.getByText("#1?&")).toBeVisible();
});

test("gallery skips unsafe or broken sources and supports keyboard navigation", () => {
  show(
    <RecordGallery
      photos={[
        { url: "data:text/html,external" },
        { url: "/a.jpg", encounterId: "one" },
        { url: "/b.jpg", encounterId: "two" },
      ]}
    />,
  );
  expect(screen.getByRole("img")).toHaveAttribute("src", "/a.jpg");
  fireEvent.keyDown(screen.getByLabelText(messages.RECORD_VIEW_IMAGE), {
    key: "ArrowRight",
  });
  expect(screen.getByRole("link")).toHaveAttribute(
    "href",
    "/react/encounter?number=two",
  );
  fireEvent.error(screen.getByRole("img"));
  expect(screen.getByRole("img")).toHaveAttribute("src", "/a.jpg");
  fireEvent.error(screen.getByRole("img"));
  expect(screen.getByText(messages.NO_IMAGE_AVAILABLE)).toBeVisible();
});

test("history keeps its paragraph structure without running or embedding supplied markup", () => {
  show(
    <Comments
      comments={
        '<p onclick="bad()"><em>Author</em><br/>Note<img src="/external"></p>'
      }
    />,
  );
  expect(screen.getByText("Author").tagName).toBe("EM");
  expect(screen.queryByRole("img")).not.toBeInTheDocument();
  expect(screen.getByText("Note")).not.toHaveAttribute("onclick");
});

test("negative coordinates sort numerically and missing readings stay last in either direction", () => {
  show(
    <RecordTable
      title="MAP"
      rows={[-2.5, -11.2, 0, null].map((n) => ({ n }))}
      columns={[{ label: "LATITUDE", value: (row) => row.n }]}
      sortBy="LATITUDE"
    />,
  );
  const readings = () =>
    screen.getAllByRole("cell").map((cell) => cell.textContent);
  expect(readings()).toEqual(["-11.2", "-2.5", "0", "—"]);
  fireEvent.click(screen.getByRole("button", { name: messages.LATITUDE }));
  expect(readings()).toEqual(["0", "-2.5", "-11.2", "—"]);
});
