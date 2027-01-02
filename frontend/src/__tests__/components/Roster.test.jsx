import React from "react";
import { act, renderHook } from "@testing-library/react";
import { IntlProvider } from "react-intl";
import { useRoster } from "../../components/roster/Roster";

jest.unmock("react-intl");

const wrapper = ({ children }) => (
  <IntlProvider locale="en">{children}</IntlProvider>
);

test("skips unsortable columns, compares numeric and date values and keeps unknowns last", () => {
  const rows = [
    { id: "unknown", value: null },
    { id: "b", value: 1.5, date: new Date("2024-08-09") },
    { id: "a", value: 1.25, date: new Date("2024-08-10") },
    { id: "c", value: -2, date: new Date("2024-08-11") },
  ];
  const columns = [
    { label: "Photo" },
    { label: "Number", value: (r) => r.value },
    { label: "Date", value: (r) => r.date },
  ];
  const { result } = renderHook(() => useRoster(rows, columns), { wrapper });
  const ids = () => result.current.rows.map((row) => row.id);
  expect(ids()).toEqual(["c", "a", "b", "unknown"]);
  act(() => result.current.sortBy("Number"));
  expect(ids()).toEqual(["b", "a", "c", "unknown"]);
  act(() => result.current.sortBy("Date"));
  expect(ids()).toEqual(["b", "a", "c", "unknown"]);
  expect(rows[0].id).toBe("unknown");
});
