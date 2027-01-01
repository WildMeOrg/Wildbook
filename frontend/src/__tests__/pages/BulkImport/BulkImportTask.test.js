import React from "react";
import { screen, fireEvent, waitFor } from "@testing-library/react";
import { renderWithProviders } from "../../../utils/utils";
import BulkImportTask, {
  detectionDone,
} from "../../../pages/BulkImport/BulkImportTask";
import axios from "axios";
import { useSiteSettings } from "../../../SiteSettingsContext";

jest.mock("antd/es/tree-select", () => ({
  __esModule: true,
  default: () => <div>TreeSelect</div>,
}));

jest.mock("../../../models/bulkImport/useGetBulkImportTask", () => jest.fn());
jest.mock("../../../SiteSettingsContext", () => ({
  useSiteSettings: jest.fn(),
}));
jest.mock("../../../components/InfoAccordion", () => ({
  __esModule: true,
  default: ({ title, data }) => {
    const renderedTitle =
      typeof title === "string"
        ? title.replace("{count}", data?.[0]?.value ?? "0")
        : title;
    return <div>{renderedTitle}</div>;
  },
}));

jest.mock("../../../components/InfoAccordion", () => ({
  __esModule: true,
  default: ({ title }) => <div>{title}</div>,
}));
jest.mock("../../../components/SimpleDataTable", () => ({
  __esModule: true,
  default: ({ columns = [], data = [] }) => (
    <table data-testid="simple-table">
      <thead>
        <tr>
          {columns.map((col) => (
            <th key={col.name}>{col.name}</th>
          ))}
        </tr>
      </thead>
      <tbody>
        {data.map((row, i) => (
          <tr key={i}>
            {columns.map((col) => (
              <td key={col.name}>
                {typeof col.cell === "function"
                  ? col.cell(row)
                  : row[col.selector?.(row)] || "-"}
              </td>
            ))}
          </tr>
        ))}
      </tbody>
    </table>
  ),
}));

const mockUseGetBulkImportTask = require("../../../models/bulkImport/useGetBulkImportTask");

const mockTask = {
  id: "12345",
  sourceName: "upload.xlsx",
  importPercent: 1,
  status: "complete",
  numberMarkedIndividuals: 5,
  iaSummary: {
    numberMediaAssets: 10,
    numberMediaAssetACMIds: 7,
    numberAnnotations: 3,
    numberMediaAssetValidIA: 5,
    detectionPercent: 1,
    detectionStatus: "Complete",
    identificationPercent: 0.5,
    identificationStatus: "In Progress",
  },
  encounters: [
    {
      id: "E123",
      date: "2023-01-01T10:00:00Z",
      submitter: { displayName: "John Doe" },
      occurrenceId: "O456",
      individualId: "I789",
      numberMediaAssets: 2,
      class: "Mammalia",
    },
  ],
};

describe("BulkImportTask", () => {
  beforeEach(() => {
    jest.clearAllMocks();
    useSiteSettings.mockReturnValue({
      data: {},
      isLoading: false,
      error: null,
    });
    delete window.location;
    window.location = new URL("http://localhost/react/?id=12345");
    axios.get.mockResolvedValue({ data: { roles: [] } });
  });

  test("displays spinner during loading", () => {
    mockUseGetBulkImportTask.mockReturnValue({
      isLoading: true,
      task: null,
      error: null,
    });

    renderWithProviders(<BulkImportTask />);
    expect(document.querySelector(".spinner-border")).toBeInTheDocument();
  });

  test("displays task data correctly", () => {
    mockUseGetBulkImportTask.mockReturnValue({
      isLoading: false,
      task: mockTask,
      error: null,
    });

    renderWithProviders(<BulkImportTask />);

    expect(screen.getByText("BULK_IMPORT_TASK")).toBeInTheDocument();
    expect(
      screen.getAllByText("BULK_IMPORT_TASK_STATUS_complete"),
    ).toHaveLength(2);
    expect(
      screen.getByText("BULK_IMPORT_TASK_STATUS_in_progress"),
    ).toBeInTheDocument();
    expect(screen.getByTestId("simple-table")).toBeInTheDocument();
    expect(screen.getByText("E123")).toBeInTheDocument();
  });

  test("displays modal on error", async () => {
    mockUseGetBulkImportTask.mockReturnValue({
      isLoading: false,
      task: null,
      error: { message: "Something went wrong" },
      refetch: jest.fn(),
    });

    renderWithProviders(<BulkImportTask />);
    expect(
      await screen.findByText("BULK_IMPORT_TASK_ERROR"),
    ).toBeInTheDocument();
    expect(screen.getByText("Something went wrong")).toBeInTheDocument();
  });

  test("a failed import shows as failed, with the errors saved on the task", async () => {
    mockUseGetBulkImportTask.mockReturnValue({
      isLoading: false,
      task: {
        id: "12345",
        status: "failed",
        importPercent: 1,
        encounters: [],
        errors: [{ type: "IMPORT_FAILED", details: "value is too long" }],
      },
      error: null,
      refetch: jest.fn(),
    });

    renderWithProviders(<BulkImportTask />);
    expect(await screen.findByText("BULK_IMPORT_FAILED")).toBeInTheDocument();
    expect(screen.getByText("value is too long")).toBeInTheDocument();
    expect(
      screen.getByText("BULK_IMPORT_TASK_STATUS_failed"),
    ).toBeInTheDocument();
    expect(
      screen.queryByText("BULK_IMPORT_TASK_STATUS_complete"),
    ).not.toBeInTheDocument();
    expect(
      screen.queryByText("BULK_IMPORT_TASK_STATUS_in_progress"),
    ).not.toBeInTheDocument();
  });

  test("a failed import without saved errors still opens the failure modal", async () => {
    mockUseGetBulkImportTask.mockReturnValue({
      isLoading: false,
      task: { id: "12345", status: "failed", importPercent: 0.45 },
      error: null,
      refetch: jest.fn(),
    });

    renderWithProviders(<BulkImportTask />);
    expect(await screen.findByText("BULK_IMPORT_FAILED")).toBeInTheDocument();
    expect(
      screen.getByText("BULK_IMPORT_TASK_STATUS_failed"),
    ).toBeInTheDocument();
  });

  test("retry button calls refetch", async () => {
    const refetchMock = jest.fn();
    mockUseGetBulkImportTask.mockReturnValue({
      isLoading: false,
      task: null,
      error: { message: "fail" },
      refetch: refetchMock,
    });

    renderWithProviders(<BulkImportTask />);
    fireEvent.click(screen.getByText("RETRY"));
    expect(refetchMock).toHaveBeenCalled();
  });

  test("delete task cancel does not proceed", () => {
    window.confirm = jest.fn(() => false);
    mockUseGetBulkImportTask.mockReturnValue({
      isLoading: false,
      task: mockTask,
      error: null,
    });

    renderWithProviders(<BulkImportTask />);
    fireEvent.click(screen.getByText("BULK_IMPORT_DELETE_TASK"));
    expect(window.confirm).toHaveBeenCalled();
  });

  test("delete task success alerts and redirects", async () => {
    window.confirm = jest.fn(() => true);
    window.alert = jest.fn();
    delete window.location;
    window.location = { href: "" };

    global.fetch = jest.fn(() =>
      Promise.resolve({
        ok: true,
        status: 200,
        text: () => Promise.resolve("OK"),
      }),
    );

    mockUseGetBulkImportTask.mockReturnValue({
      isLoading: false,
      task: mockTask,
      error: null,
    });

    renderWithProviders(<BulkImportTask />);
    fireEvent.click(screen.getByText("BULK_IMPORT_DELETE_TASK"));

    await waitFor(() => {
      expect(window.alert).toHaveBeenCalledWith(
        "Bulk import task deleted successfully.",
      );
      expect(window.location.href).toBe("/react/");
    });
  });

  test("delete task failure alerts error", async () => {
    window.confirm = jest.fn(() => true);
    window.alert = jest.fn();

    global.fetch = jest.fn(() =>
      Promise.resolve({
        ok: false,
        status: 500,
        text: () => Promise.resolve("Internal Error"),
      }),
    );

    mockUseGetBulkImportTask.mockReturnValue({
      isLoading: false,
      task: mockTask,
      error: null,
    });

    renderWithProviders(<BulkImportTask />);
    fireEvent.click(screen.getByText("BULK_IMPORT_DELETE_TASK"));

    await waitFor(() => {
      expect(window.alert).toHaveBeenCalledWith(
        expect.stringContaining("Failed to delete import task"),
      );
    });
  });

  test("deleting a running import says it is still running", async () => {
    window.confirm = jest.fn(() => true);
    const logged = jest.spyOn(console, "error").mockImplementation(() => {});
    window.alert = jest.fn();
    global.fetch = jest.fn(() =>
      Promise.resolve({
        ok: false,
        status: 409,
        text: () => Promise.resolve('{"success":false,"statusCode":409}'),
      }),
    );
    mockUseGetBulkImportTask.mockReturnValue({
      isLoading: false,
      task: mockTask,
      error: null,
    });

    renderWithProviders(<BulkImportTask />);
    fireEvent.click(screen.getByText("BULK_IMPORT_DELETE_TASK"));

    await waitFor(() => expect(window.alert).toHaveBeenCalledTimes(1));
    // the mocked intl leaves {error} as is, so read the message from the logged error
    expect(logged).toHaveBeenCalledWith(
      "Failed to delete import task:",
      expect.objectContaining({
        message: "the import is still running. You can delete it once it ends.",
      }),
    );
    logged.mockRestore();
  });

  test("renders table column headers", () => {
    mockUseGetBulkImportTask.mockReturnValue({
      isLoading: false,
      task: mockTask,
      error: null,
    });

    renderWithProviders(<BulkImportTask />);
    expect(screen.getByText("Encounter ID")).toBeInTheDocument();
    expect(screen.getByText("Encounter Date")).toBeInTheDocument();
    expect(screen.getByText("Sighting")).toBeInTheDocument();
  });

  test("renders encounter ID as link", () => {
    mockUseGetBulkImportTask.mockReturnValue({
      isLoading: false,
      task: mockTask,
      error: null,
    });

    renderWithProviders(<BulkImportTask />);
    const link = screen.getByText("E123").closest("a");
    expect(link).toHaveAttribute(
      "href",
      "/encounters/encounter.jsp?number=E123",
    );
  });
});

describe("detectionDone", () => {
  test("detection counts as done when complete or when boxes were supplied", () => {
    expect(detectionDone({ detectionStatus: "complete" })).toBe(true);
    expect(
      detectionDone({ detectionStatus: "skipped", annotationsImported: true }),
    ).toBe(true);
    expect(detectionDone({ detectionStatus: "skipped" })).toBe(false);
    expect(detectionDone({ detectionStatus: "sent" })).toBe(false);
    expect(detectionDone(undefined)).toBe(false);
  });
});

describe("BulkImportTask with supplied boxes", () => {
  const boxedTask = (annotationsImported) => ({
    ...mockTask,
    matchingLocations: ["Aachen"],
    iaSummary: {
      ...mockTask.iaSummary,
      detectionStatus: "skipped",
      detectionPercent: 1,
      identificationStatus: "complete",
      identificationPercent: 1,
      ...(annotationsImported ? { annotationsImported: true } : {}),
    },
  });

  beforeEach(() => {
    jest.clearAllMocks();
    useSiteSettings.mockReturnValue({
      data: { locationData: { locationID: [{ id: "Aachen" }] } },
      isLoading: false,
      error: null,
    });
    delete window.location;
    window.location = new URL("http://localhost/react/?id=12345");
    axios.get.mockResolvedValue({ data: { roles: ["admin"] } });
  });

  test("Send to Identification is enabled for an import with supplied boxes", async () => {
    mockUseGetBulkImportTask.mockReturnValue({
      isLoading: false,
      task: boxedTask(true),
      error: null,
    });
    renderWithProviders(<BulkImportTask />);
    await waitFor(() =>
      expect(document.querySelector("#re-id-button")).not.toBeDisabled(),
    );
    expect(
      screen.queryByText("BULK_IMPORT_SEND_TO_IDENTIFICATION_DISABLED_DESC"),
    ).toBeNull();
  });

  test("a plain skipped-detection import keeps the button disabled", async () => {
    mockUseGetBulkImportTask.mockReturnValue({
      isLoading: false,
      task: boxedTask(false),
      error: null,
    });
    renderWithProviders(<BulkImportTask />);
    await waitFor(() => expect(axios.get).toHaveBeenCalled());
    expect(document.querySelector("#re-id-button")).toBeDisabled();
    expect(
      screen.getByText("BULK_IMPORT_SEND_TO_IDENTIFICATION_DISABLED_DESC"),
    ).toBeInTheDocument();
  });
});
