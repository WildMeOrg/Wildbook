import { authenticatedMenu } from "../../constants/navMenu";

const submitHrefs = (canBulkImport) =>
  authenticatedMenu("someone", true, false, false, canBulkImport)
    .find((section) => section.Submit)
    .Submit.map((item) => item.href);

beforeAll(() => {
  process.env.PUBLIC_URL = "/react";
});

describe("authenticatedMenu Bulk Import item", () => {
  test("shown when the user can start a bulk import", () => {
    expect(submitHrefs(true)).toContain("/react/bulk-import");
  });

  test("hidden otherwise, and by default", () => {
    expect(submitHrefs(false)).not.toContain("/react/bulk-import");
    const byDefault = authenticatedMenu("someone", true, false, false)
      .find((section) => section.Submit)
      .Submit.map((item) => item.href);
    expect(byDefault).not.toContain("/react/bulk-import");
    expect(submitHrefs(false)).toContain("/react/report");
  });
});
