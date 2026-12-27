import React from "react";
import { render, screen } from "@testing-library/react";
import { IdentifySectionReview } from "../../../pages/Encounter/IdentifySectionReview";

jest.mock("mobx-react-lite", () => ({
  observer: (Comp) => Comp,
}));

jest.mock("react-intl", () => ({
  FormattedMessage: ({ id }) => <span>{id}</span>,
}));

jest.mock("../../../components/AttributesAndValueComponent", () => {
  const MockAttr = (props) => (
    <div data-testid={`attr-${props.attributeId}`}>
      <span data-testid={`id-${props.attributeId}`}>{props.attributeId}</span>
      <span data-testid={`val-${props.attributeId}`}>
        {String(props.value ?? "")}
      </span>
    </div>
  );
  MockAttr.displayName = "MockAttributesAndValueComponent";
  return { AttributesAndValueComponent: MockAttr };
});

const makeStore = (values = {}) => ({
  getFieldValue: jest.fn((section, key) => values?.[section]?.[key]),
});

describe("IdentifySectionReview", () => {
  test.each([
    ["name only", { individualDisplayName: "Flipper" }],
    ["ID only", { individualId: "one" }],
    ["neither name nor ID", {}],
  ])("links only the sighting with %s for the individual", (_, fields) => {
    const store = makeStore({
      identify: { occurrenceId: "occ-999", ...fields },
    });
    render(<IdentifySectionReview store={store} />);

    expect(screen.getByRole("link")).toHaveAccessibleName("occ-999");
  });

  test("renders identify fields and SIGHTING_ID link", () => {
    const store = makeStore({
      identify: {
        individualDisplayName: "Flipper",
        individualId: "one",
        identificationRemarks: "auto",
        otherCatalogNumbers: "ALT-123",
        occurrenceId: "occ-999",
      },
    });

    render(<IdentifySectionReview store={store} />);

    expect(screen.getByText("IDENTIFIED_AS")).toBeInTheDocument();
    expect(screen.getByTestId("attr-MATCHED_BY")).toBeInTheDocument();
    expect(screen.getByTestId("attr-ALTERNATE_ID")).toBeInTheDocument();

    expect(screen.getByRole("link", { name: "Flipper" })).toHaveAttribute(
      "href",
      "/individuals.jsp?id=one",
    );
    expect(screen.getByTestId("val-MATCHED_BY")).toHaveTextContent("auto");
    expect(screen.getByTestId("val-ALTERNATE_ID")).toHaveTextContent("ALT-123");

    expect(screen.getByText("SIGHTING_ID")).toBeInTheDocument();
    const link = screen.getByRole("link", { name: "occ-999" });
    expect(link).toHaveAttribute("href", "/react/occurrence?number=occ-999");
    expect(link).toHaveAttribute("target", "_blank");

    expect(store.getFieldValue).toHaveBeenCalledWith(
      "identify",
      "individualDisplayName",
    );
    expect(store.getFieldValue).toHaveBeenCalledWith(
      "identify",
      "identificationRemarks",
    );
    expect(store.getFieldValue).toHaveBeenCalledWith(
      "identify",
      "otherCatalogNumbers",
    );
    expect(store.getFieldValue).toHaveBeenCalledWith(
      "identify",
      "occurrenceId",
    );
  });

  test("renders empty strings when store values are missing", () => {
    const store = makeStore({ identify: {} });

    render(<IdentifySectionReview store={store} />);

    expect(screen.getByText("IDENTIFIED_AS")).toBeInTheDocument();
    expect(screen.queryByRole("link")).not.toBeInTheDocument();
    expect(screen.getByTestId("val-MATCHED_BY")).toHaveTextContent("");
    expect(screen.getByTestId("val-ALTERNATE_ID")).toHaveTextContent("");
  });
});
