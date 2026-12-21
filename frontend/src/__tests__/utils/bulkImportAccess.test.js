import { canStartBulkImport } from "../../utils/bulkImportAccess";

describe("canStartBulkImport", () => {
  test("researchers and admins can start a bulk import", () => {
    expect(canStartBulkImport(["researcher"])).toBe(true);
    expect(canStartBulkImport(["admin"])).toBe(true);
    expect(canStartBulkImport(["orgAdmin", "researcher"])).toBe(true);
  });

  test("anyone else cannot, including while roles are unknown", () => {
    expect(canStartBulkImport([])).toBe(false);
    expect(canStartBulkImport(["orgAdmin"])).toBe(false);
    expect(canStartBulkImport(undefined)).toBe(false);
    expect(canStartBulkImport(null)).toBe(false);
  });
});
