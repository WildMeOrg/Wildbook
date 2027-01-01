import React from "react";
import { fireEvent, render, screen } from "@testing-library/react";
import { IntlProvider } from "react-intl";
import DataTable from "../../components/DataTable";
import messages from "../../locale/en.json";

jest.unmock("react-intl");
jest.mock("../../SiteSettingsContext", () => ({ useSiteSettings: () => ({}) }));
jest.mock(
  "../../pages/SearchPages/searchResultTabs/CalendarView",
  () => () => null,
);
jest.mock(
  "../../pages/SearchPages/searchResultTabs/GalleryView",
  () => () => null,
);

test("page links, Go to and the notice agree at the search window limit", () => {
  const onPageChange = jest.fn();
  render(
    <IntlProvider locale="en" messages={messages}>
      <DataTable
        store={{ activeStep: 0, selectedRows: [] }}
        tableData={[{ id: "encounter-1" }]}
        page={0}
        perPage={30}
        totalItems={10000}
        maxResultWindow={10000}
        onPageChange={onPageChange}
      />
    </IntlProvider>,
  );

  expect(screen.getByText("333")).toBeInTheDocument();
  expect(screen.queryByText("334")).not.toBeInTheDocument();
  expect(screen.getByText(/Only the first 9990 of 10000/)).toBeInTheDocument();

  const goTo = (value) => {
    fireEvent.change(screen.getByLabelText("Go to"), { target: { value } });
    fireEvent.click(screen.getByRole("button", { name: "Go" }));
  };
  goTo("334");
  goTo("333.5");
  expect(onPageChange).not.toHaveBeenCalled();

  goTo("333");
  expect(onPageChange).toHaveBeenCalledWith(332); // zero-based page index
});
