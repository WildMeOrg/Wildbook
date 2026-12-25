import React from "react";
import { IntlProvider } from "react-intl";
import { render, screen } from "@testing-library/react";
import { SuccessfulSighting } from "../../../pages/ReportsAndManagamentPages/ReportConfirm";
import messages from "../../../locale/en.json";

jest.unmock("react-intl");

test("signed-in confirmation links both encoded records, keeps file warnings and ignores unsafe URLs", () => {
  render(
    <IntlProvider locale="en" messages={messages}>
      <SuccessfulSighting
        responseData={{
          id: "one/1",
          occurrenceId: "A+B & C",
          assets: [
            { id: 1, filename: "kept.jpg", url: "/safe.jpg" },
            { id: 2, filename: "unavailable.jpg", url: "javascript:bad()" },
          ],
          invalidFiles: [{ filename: "rejected.png" }],
        }}
      />
    </IntlProvider>,
  );
  expect(
    screen.getByRole("dialog", { name: messages.SUBMISSION_SUCCESSFUL }),
  ).toBeVisible();
  expect(
    screen.getByRole("link", { name: messages.OCCURRENCE_VIEW }),
  ).toHaveAttribute("href", "/react/occurrence?number=A%2BB%20%26%20C");
  expect(
    screen.getByRole("link", { name: messages.VIEW_ENCOUNTER }),
  ).toHaveAttribute("href", "/react/encounter?number=one%2F1");
  expect(
    screen.getByRole("link", { name: messages.SUBMIT_NEXT_ENCOUNTER }),
  ).toHaveAttribute("href", "/react/report");
  expect(screen.getByText("rejected.png")).toBeVisible();
  expect(screen.getAllByRole("img")).toHaveLength(1);
  expect(screen.getByRole("img")).toHaveAttribute("alt", "kept.jpg");
});
