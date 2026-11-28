import React from "react";
import Select from "react-select";
import { observer } from "mobx-react-lite";

const normalize = (str = "") =>
  str.replace(/[^\p{L}\p{N}]/gu, "").toLowerCase();

const filterOption = ({ label }, rawInput) => {
  return normalize(label).includes(normalize(rawInput));
};

const SelectCell = observer(
  ({ store, columnId, rowIndex, error, setColId, setColValue }) => {
    // read on every render, so a new list from site settings reaches a mounted editor
    const options = store.getOptionsForSelectCell(columnId);
    // the cell's text (a parsed 0 is a value); no selection when empty
    const text = String(store.spreadsheetData?.[rowIndex]?.[columnId] ?? "");

    return (
      <Select
        options={options}
        value={text === "" ? null : { value: text, label: text }}
        onChange={(sel) => {
          const newValue = sel ? sel.value : "";
          store.updateCellValue(rowIndex, columnId, newValue);
          // the whole sheet: other rows' checks (groups, box classes) can depend on it
          store.revalidate();

          if (columnId === "Encounter.locationID") {
            setColId(columnId);
            setColValue(newValue);
            store.setApplyToAllRowModalShow(true);
          }
        }}
        isClearable
        isSearchable
        menuPortalTarget={document.body}
        menuPosition="fixed"
        filterOption={filterOption}
        placeholder="searching"
        className={
          error ? "react-select-container is-invalid" : "react-select-container"
        }
        classNamePrefix="react-select"
        styles={{
          control: (base) => ({
            ...base,
            borderColor: error ? "red" : base.borderColor,
            boxShadow: error ? "0 0 0 1px red" : base.boxShadow,
          }),
          container: (base) => ({
            ...base,
            minWidth: "150px",
            maxWidth: "250px",
          }),
          menu: (base) => ({
            ...base,
            zIndex: 9999,
          }),
          menuPortal: (base) => ({ ...base, zIndex: 1060 }),
        }}
      />
    );
  },
);

export default SelectCell;
