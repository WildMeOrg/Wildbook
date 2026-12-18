import React from "react";
import { act, render, fireEvent, screen } from "@testing-library/react";
import SelectCell from "../../components/SelectCell";
import BulkImportStore from "../../pages/BulkImport/BulkImportStore";
import { setSheet } from "../../__fixtures__/bulkImportSheet";

jest.mock("react-select", () => {
  const MockSelect = ({ onChange, options, value }) => (
    <div>
      <span data-testid="selected">
        {value === null ? "no selection" : `selected ${value.label}`}
      </span>
      <button onClick={() => onChange({ value: "Giraffa giraffa" })}>
        pick
      </button>
      {(options || []).map((option) => (
        <button key={option.value} onClick={() => onChange(option)}>
          {`option ${option.label}`}
        </button>
      ))}
    </div>
  );
  MockSelect.displayName = "Select";
  return MockSelect;
});

const storeMock = () => ({
  getOptionsForSelectCell: jest.fn(() => []),
  spreadsheetData: [{}],
  updateCellValue: jest.fn(),
  revalidate: jest.fn(),
  setApplyToAllRowModalShow: jest.fn(),
});

const pick = (store, columnId) => {
  render(
    <SelectCell
      store={store}
      columnId={columnId}
      rowIndex={0}
      setColId={jest.fn()}
      setColValue={jest.fn()}
    />,
  );
  fireEvent.click(screen.getByText("pick"));
};

describe("SelectCell", () => {
  test("a numeric location 0 shows as selected; an empty cell has no selection", () => {
    const LOC = "Encounter.locationID";
    const store = storeMock();
    store.spreadsheetData = [{ [LOC]: 0 }, { [LOC]: "" }];
    [0, 1].forEach((rowIndex) =>
      render(
        <SelectCell
          store={store}
          columnId={LOC}
          rowIndex={rowIndex}
          setColId={jest.fn()}
          setColValue={jest.fn()}
        />,
      ),
    );
    expect(
      screen.getAllByTestId("selected").map((el) => el.textContent),
    ).toEqual(["selected 0", "no selection"]);
  });

  test("a species change revalidates the whole sheet", () => {
    const store = storeMock();
    pick(store, "Encounter.genus");
    expect(store.revalidate).toHaveBeenCalledTimes(1);
  });

  test("every other column revalidates the whole sheet too", () => {
    const store = storeMock();
    pick(store, "Encounter.sex");
    expect(store.updateCellValue).toHaveBeenCalledWith(
      0,
      "Encounter.sex",
      "Giraffa giraffa",
    );
    expect(store.revalidate).toHaveBeenCalledTimes(1);
  });

  test("a mounted editor offers a location list that changes after it opened", () => {
    const LOC = "Encounter.locationID";
    const store = new BulkImportStore();
    store.setValidLocationIDs(["L1"]);
    store._columnsDef = [LOC];
    setSheet(store, [{ [LOC]: "" }]);
    render(
      <SelectCell
        store={store}
        columnId={LOC}
        rowIndex={0}
        setColId={jest.fn()}
        setColValue={jest.fn()}
      />,
    );
    expect(screen.queryByText("option L2")).toBeNull();
    act(() => store.setValidLocationIDs(["L1", "L2"]));
    fireEvent.click(screen.getByText("option L2"));
    expect(store.spreadsheetData[0][LOC]).toBe("L2");
    expect(store.rawData[0][LOC]).toBe("L2");
  });
});
