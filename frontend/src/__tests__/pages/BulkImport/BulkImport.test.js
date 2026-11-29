import React from "react";
import { act, render, screen, waitFor } from "@testing-library/react";
import "@testing-library/jest-dom";
import BulkImport from "../../../pages/BulkImport/BulkImport";
import BulkImportStore from "../../../pages/BulkImport/BulkImportStore";
import useGetBulkImportTask from "../../../models/bulkImport/useGetBulkImportTask";
import { useSiteSettings } from "../../../SiteSettingsContext";
import { GROUP_KEY } from "../../../pages/BulkImport/bulkImportGroups";
import { isReadyToImport } from "../../../pages/BulkImport/bulkImportReady";
import {
  INDEXABLE,
  groupSiteData,
} from "../../../__fixtures__/bulkImportGroupSettings";

jest.mock("../../../pages/BulkImport/BulkImportImageUpload", () => ({
  BulkImportImageUpload: () => <div data-testid="image-upload" />,
}));
jest.mock("../../../pages/BulkImport/BulkImportUploadProgress", () => ({
  BulkImportUploadProgress: () => <div data-testid="upload-progress" />,
}));
jest.mock("../../../pages/BulkImport/BulkImportSpreadsheet", () => ({
  BulkImportSpreadsheet: () => <div data-testid="spreadsheet" />,
}));
jest.mock("../../../pages/BulkImport/BulkImportTableReview", () => ({
  BulkImportTableReview: () => <div data-testid="table-review" />,
}));
jest.mock("../../../pages/BulkImport/BulkImportSetLocation", () => ({
  BulkImportSetLocation: () => <div data-testid="set-location" />,
}));
jest.mock("../../../pages/BulkImport/BulkImportContinueModal", () => ({
  BulkImportContinueModal: () => <div data-testid="continue-modal" />,
}));
jest.mock("../../../pages/BulkImport/BulkImportUnfinishedTaskModal", () => ({
  BulkImportUnfinishedTaskModal: () => <div data-testid="unfinished-modal" />,
}));

jest.mock("../../../pages/BulkImport/BulkImportInstructionsModal", () => {
  const MockInstructionsModal = () => <div data-testid="instructions-modal" />;
  MockInstructionsModal.displayName = "BulkImportInstructionsModal";
  return MockInstructionsModal;
});
jest.mock("../../../pages/BulkImport/BulkImportDraftSavedIndicator", () => {
  const MockDraftIndicator = () => <div data-testid="draft-indicator" />;
  MockDraftIndicator.displayName = "DraftSaveIndicator";
  return MockDraftIndicator;
});

jest.mock("../../../pages/BulkImport/BulkImportStore");
jest.mock("../../../models/bulkImport/useGetBulkImportTask");
jest.mock("../../../SiteSettingsContext", () => ({
  useSiteSettings: jest.fn(),
}));

describe("BulkImport Component", () => {
  let storeMock;

  beforeEach(() => {
    localStorage.clear();
    jest.clearAllMocks();

    storeMock = {
      activeStep: 0,
      uploadedImages: [],
      spreadsheetData: [],
      submissionId: null,
      saveState: jest.fn(),
      setIndexableFields: jest.fn(),
      setMinimalFields: jest.fn(),
      setGroupTables: jest.fn(),
      rawData: [],
      setValidLocationIDs: jest.fn(),
      setLocationIDOptions: jest.fn(),
      revalidate: jest.fn(),
      setValidSubmitterIDs: jest.fn(),
      setValidSpecies: jest.fn(),
      setValidCountryIDs: jest.fn(),
      setValidStates: jest.fn(),
      setSynonymFields: jest.fn(),
      setValidSex: jest.fn(),
      setValidLifeStages: jest.fn(),
      setValidLivingStatus: jest.fn(),
      setValidBehavior: jest.fn(),
      setLabeledKeywordAllowedKeys: jest.fn(),
      setLabeledKeywordAllowedPairs: jest.fn(),
      setValidViewpoints: jest.fn(),
      setMatchableClasses: jest.fn(),
    };
    BulkImportStore.mockImplementation(() => storeMock);
    useSiteSettings.mockReturnValue({ data: {} });

    useGetBulkImportTask.mockReturnValue({ task: null });
  });

  const renderComponent = () => render(<BulkImport />);

  it("gives the store the site's field types before any parse", () => {
    renderComponent();
    expect(storeMock.setMinimalFields).toHaveBeenCalledWith({});
    expect(storeMock.setGroupTables).toHaveBeenCalledTimes(1);
    expect(storeMock.setIndexableFields).toHaveBeenCalledWith([]);
  });

  it("publishes the location tree before the settings that allow a parse, and revalidates a sheet once when it changes", () => {
    const site = (locationID) => ({ data: { locationData: { locationID } } });
    useSiteSettings.mockReturnValue(
      site([{ id: "L1", locationID: [{ id: "L1a" }] }]),
    );
    storeMock.rawData = [{ "Encounter.locationID": "L1a" }];
    const view = renderComponent();
    expect(storeMock.setLocationIDOptions).toHaveBeenCalledTimes(1);
    expect(storeMock.setLocationIDOptions).toHaveBeenCalledWith([
      {
        title: "L1",
        value: "L1",
        children: [{ title: "L1a", value: "L1a", children: [] }],
      },
    ]);
    expect(storeMock.setValidLocationIDs).toHaveBeenCalledWith(["L1", "L1a"]);
    // once, after every setting is published
    expect(storeMock.revalidate).toHaveBeenCalledTimes(1);
    const order = (fn) => fn.mock.invocationCallOrder[0];
    expect(order(storeMock.setLocationIDOptions)).toBeLessThan(
      order(storeMock.setIndexableFields),
    );
    expect(order(storeMock.setIndexableFields)).toBeLessThan(
      order(storeMock.revalidate),
    );
    // a re-render with the same locations publishes nothing; new locations do (a new
    // prop gets past the observer's memo, as a settings update would)
    view.rerender(<BulkImport render={1} />);
    expect(storeMock.setLocationIDOptions).toHaveBeenCalledTimes(1);
    useSiteSettings.mockReturnValue(site([{ id: "L2" }]));
    view.rerender(<BulkImport render={2} />);
    expect(storeMock.setValidLocationIDs).toHaveBeenLastCalledWith(["L2"]);
    expect(storeMock.setLocationIDOptions).toHaveBeenCalledTimes(2);
    // new settings: the sheet is checked once more
    expect(storeMock.revalidate).toHaveBeenCalledTimes(2);
  });

  it("publishes the site's settings once per change, in one action, and revalidates a sheet once after the last of them", () => {
    const settings = {
      data: {
        users: [{ username: "u1" }],
        siteTaxonomies: [{ scientificName: "Panthera leo" }],
        sex: ["female"],
        labeledKeywordAllowedValues: { side: ["left"] },
      },
    };
    useSiteSettings.mockReturnValue(settings);
    storeMock.rawData = [{ "Encounter.genus": "Panthera" }];
    const view = renderComponent();
    expect(storeMock.setValidSpecies).toHaveBeenCalledTimes(1);
    expect(storeMock.setValidSpecies).toHaveBeenCalledWith(["Panthera leo"]);
    expect(storeMock.setValidSubmitterIDs).toHaveBeenCalledWith(["u1"]);
    expect(storeMock.setValidSex).toHaveBeenCalledWith(["female"]);
    expect(storeMock.setLabeledKeywordAllowedKeys).toHaveBeenCalledWith([
      "side",
    ]);
    const order = (fn) => fn.mock.invocationCallOrder[0];
    expect(order(storeMock.setMatchableClasses)).toBeLessThan(
      order(storeMock.setIndexableFields),
    );
    // one check of the sheet, after the field tables and templates are published
    expect(storeMock.revalidate).toHaveBeenCalledTimes(1);
    [
      storeMock.setMinimalFields,
      storeMock.setGroupTables,
      storeMock.setIndexableFields,
    ].forEach((setter) =>
      expect(order(setter)).toBeLessThan(order(storeMock.revalidate)),
    );
    // the same settings on a re-render publish nothing and check nothing
    const species = storeMock.setValidSpecies.mock.calls[0][0];
    const revalidated = storeMock.revalidate.mock.calls.length;
    view.rerender(<BulkImport render={1} />);
    view.rerender(<BulkImport render={2} />);
    expect(storeMock.setValidSpecies).toHaveBeenCalledTimes(1);
    expect(storeMock.setMatchableClasses).toHaveBeenCalledTimes(1);
    expect(storeMock.revalidate).toHaveBeenCalledTimes(revalidated);
    expect(storeMock.setValidSpecies.mock.calls[0][0]).toBe(species);
    // changed settings publish once and check the sheet once
    useSiteSettings.mockReturnValue({
      data: { ...settings.data, siteTaxonomies: [{ scientificName: "Lynx" }] },
    });
    view.rerender(<BulkImport render={3} />);
    expect(storeMock.setValidSpecies).toHaveBeenCalledTimes(2);
    expect(storeMock.setValidSpecies).toHaveBeenLastCalledWith(["Lynx"]);
    expect(storeMock.revalidate).toHaveBeenCalledTimes(revalidated + 1);
  });

  // a settings refresh that changes what a sheet is checked against, on a real store: the
  // page validates the sheet once, after the field tables and templates are published, so
  // the readiness Next and Start Import read follows the new settings both ways
  it("a settings refresh revalidates a sheet against the published templates, both ways", () => {
    const QUALITY = "Encounter.quality0";
    const columns = [
      GROUP_KEY,
      "Encounter.year",
      "Encounter.genus",
      "Encounter.specificEpithet",
      "Encounter.locationID",
      "Encounter.mediaAsset0",
      QUALITY,
    ];
    const RealStore = jest.requireActual(
      "../../../pages/BulkImport/BulkImportStore",
    ).default;
    const store = new RealStore();
    BulkImportStore.mockImplementationOnce(() => store);
    useSiteSettings.mockReturnValue({ data: groupSiteData() });
    const view = renderComponent();
    act(() => {
      store._uploadedImages = ["a.jpg"];
      store.setParsedSheet({
        rawData: [
          {
            [GROUP_KEY]: "G1",
            "Encounter.year": 2020,
            "Encounter.genus": "Megaptera",
            "Encounter.specificEpithet": "novaeangliae",
            "Encounter.locationID": "L1",
            "Encounter.mediaAsset0": "a.jpg",
            [QUALITY]: "0.5",
          },
        ],
        rawLiteral: {},
        rawColumns: columns,
        columnsDef: columns,
        photoSlotsKept: true,
      });
      store.revalidate();
    });
    expect(store.validationErrors).toEqual({});
    expect(isReadyToImport(store)).toBe(true);

    // the quality template is removed from the site's indexable fields
    useSiteSettings.mockReturnValue({
      data: groupSiteData({
        bulkImportIndexableFields: INDEXABLE.filter(
          (f) => f !== "Encounter.quality#",
        ),
      }),
    });
    view.rerender(<BulkImport refresh={1} />);
    expect(store.validationErrors[0]?.[QUALITY]).toEqual(
      expect.objectContaining({ id: "BULKIMPORT_ERROR_GROUP_UNKNOWN_COLUMN" }),
    );
    expect(isReadyToImport(store)).toBe(false);

    // and added back
    useSiteSettings.mockReturnValue({ data: groupSiteData() });
    view.rerender(<BulkImport refresh={2} />);
    expect(store.validationErrors).toEqual({});
    expect(isReadyToImport(store)).toBe(true);
  });

  it("renders header and fixed child components", () => {
    renderComponent();
    expect(
      screen.getByRole("heading", { name: /BULK_IMPORT/i }),
    ).toBeInTheDocument();
    expect(screen.getByTestId("upload-progress")).toBeInTheDocument();
    expect(screen.getByTestId("draft-indicator")).toBeInTheDocument();
    expect(screen.getByTestId("instructions-modal")).toBeInTheDocument();
  });

  it("shows only the image‐upload step when activeStep is 0", () => {
    storeMock.activeStep = 0;
    renderComponent();
    expect(screen.getByTestId("image-upload")).toBeVisible();
    expect(screen.queryByTestId("spreadsheet")).toBeNull();
    expect(screen.queryByTestId("table-review")).toBeNull();
    expect(screen.queryByTestId("set-location")).toBeNull();
  });

  it("shows the spreadsheet step when activeStep is 1", async () => {
    storeMock.activeStep = 1;
    renderComponent();
    await waitFor(() => {
      expect(screen.getByTestId("spreadsheet")).toBeVisible();
    });
    expect(screen.queryByTestId("image-upload")).not.toBeVisible();
  });

  it("shows table‐review at step 2 and set‐location at step 3", async () => {
    storeMock.activeStep = 2;
    renderComponent();
    await waitFor(() => {
      expect(screen.getByTestId("table-review")).toBeVisible();
    });

    jest.clearAllMocks();
    storeMock.activeStep = 3;
    renderComponent();
    await waitFor(() => {
      expect(screen.getByTestId("set-location")).toBeVisible();
    });
  });

  it("displays ContinueModal when there is a saved submissionId", () => {
    localStorage.setItem(
      "BulkImportStore",
      JSON.stringify({ submissionId: "abc123" }),
    );
    renderComponent();
    expect(screen.getByTestId("continue-modal")).toBeInTheDocument();
  });

  it("shows UnfinishedTaskModal for an in‐progress task", () => {
    localStorage.setItem("lastBulkImportTask", "task-xyz");
    useGetBulkImportTask.mockReturnValue({
      task: {
        status: "processing",
        sourceName: "file1",
        dateCreated: "2025-07-02",
      },
    });
    renderComponent();
    expect(screen.getByTestId("unfinished-modal")).toBeInTheDocument();
  });

  it("does not show UnfinishedTaskModal when task is complete", () => {
    localStorage.setItem("lastBulkImportTask", "task-xyz");
    useGetBulkImportTask.mockReturnValue({
      task: {
        status: "complete",
        sourceName: "file1",
        dateCreated: "2025-07-02",
      },
    });
    renderComponent();
    expect(screen.queryByTestId("unfinished-modal")).toBeNull();
  });
});
