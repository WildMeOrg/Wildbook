import {
  DEFAULT_MAX_RESULT_WINDOW,
  browsableItemCount,
  pageCount,
} from "../../utils/resultWindow";

describe("pageCount", () => {
  it("computes pages over the browsable range only", () => {
    // 147k results at 20/page must offer 500 pages, not 7354
    expect(pageCount(147080, 10000, 20)).toBe(500);
  });

  it("never offers a final page that straddles the window", () => {
    // at 30/page, page 334 would request from=9990&size=30 (=10020 > 10000);
    // only 333 full pages fit inside the window
    expect(pageCount(147080, 10000, 30)).toBe(333);
  });

  it("keeps a partial last page when the full request fits", () => {
    expect(pageCount(45, 10000, 20)).toBe(3);
  });

  it("respects a per-index window larger than the default", () => {
    expect(pageCount(147080, 12004, 20)).toBe(600);
  });

  it("falls back to the default window when window is missing or invalid", () => {
    expect(pageCount(20000, undefined, 20)).toBe(500);
    expect(pageCount(20000, 0, 20)).toBe(500);
    expect(pageCount(20000, -1, 20)).toBe(500);
    expect(pageCount(20000, NaN, 20)).toBe(500);
  });

  it("returns 0 for invalid perPage", () => {
    expect(pageCount(100, 10000, 0)).toBe(0);
    expect(pageCount(100, 10000, undefined)).toBe(0);
  });
});

describe("pagination at the result window boundary", () => {
  it.each([
    // total, window, page size, reachable pages, reachable items
    [9989, 10000, 30, 333, 9989],
    [9990, 10000, 30, 333, 9990],
    [9991, 10000, 30, 333, 9990],
    [10000, 10000, 30, 333, 9990],
    [10000, 10000, 20, 500, 10000],
    [19, 19, 20, 0, 0],
  ])(
    "for %i hits with window %i and page size %i, offers %i pages and %i items",
    (total, limit, size, pages, items) => {
      expect(pageCount(total, limit, size)).toBe(pages);
      expect(browsableItemCount(total, limit, size)).toBe(items);
    },
  );

  it.each([10, 20, 30, 40, 50])(
    "keeps the last request within a custom window at %i per page",
    (size) => {
      const limit = 12004;
      for (const total of [limit - 1, limit, limit + 1]) {
        const pages = pageCount(total, limit, size);
        expect(pages * size).toBeLessThanOrEqual(limit);
        expect((pages + 1) * size).toBeGreaterThan(limit);
        expect(browsableItemCount(total, limit, size)).toBe(12000);
      }
    },
  );
});

describe("browsableItemCount", () => {
  it("returns totalItems when under the window", () => {
    expect(browsableItemCount(500, 10000, 20)).toBe(500);
  });

  it("reports the actually reachable item count when capped", () => {
    expect(browsableItemCount(147080, 10000, 20)).toBe(10000);
    // at 30/page only 333 pages x 30 = 9990 items are reachable
    expect(browsableItemCount(147080, 10000, 30)).toBe(9990);
  });

  it("respects a per-index window larger than the default", () => {
    expect(browsableItemCount(147080, 12004, 20)).toBe(12000);
  });

  it("tolerates missing totalItems and invalid perPage", () => {
    expect(browsableItemCount(undefined, 10000, 20)).toBe(0);
    expect(browsableItemCount(0, 10000, 20)).toBe(0);
    expect(browsableItemCount(20000, 10000, 0)).toBe(10000);
  });

  it("exports the OpenSearch default window", () => {
    expect(DEFAULT_MAX_RESULT_WINDOW).toBe(10000);
  });
});
