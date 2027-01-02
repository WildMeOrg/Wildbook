import { renderHook, act } from "@testing-library/react";
import axios from "axios";
import usePostHeaderQuickSearch from "../../../models/usePostHeaderQuickSearch";

jest.mock("axios");

describe("usePostHeaderQuickSearch", () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  test("returns empty results when search value is empty", () => {
    const { result } = renderHook(() => usePostHeaderQuickSearch(""));

    expect(result.current.searchResults).toEqual([]);
    expect(result.current.loading).toBe(false);
  });

  test("fetches and updates search results", async () => {
    const mockData = { data: { hits: [{ id: "123", names: ["John Doe"] }] } };
    axios.post.mockResolvedValue(mockData);

    const { result } = renderHook(() => usePostHeaderQuickSearch("John"));

    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 300));
    });

    // No sort URL param: an explicit sort would replace relevance ranking
    // and the boosted should-clauses would have no effect on ordering.
    expect(axios.post).toHaveBeenCalledWith(
      "/api/v3/search/individual?size=10",
      expect.objectContaining({
        sort: [
          { _score: { order: "desc" } },
          { names: { order: "asc", unmapped_type: "keyword" } },
        ],
      }),
    );
    expect(result.current.searchResults).toEqual(mockData.data.hits);
    expect(result.current.loading).toBe(false);
  });

  test("handles API errors", async () => {
    axios.post.mockRejectedValue(new Error("API error"));

    const { result } = renderHook(() => usePostHeaderQuickSearch("John"));

    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 300));
    });

    expect(axios.post).toHaveBeenCalled();
    expect(result.current.searchResults).toEqual([]);
    expect(result.current.loading).toBe(false);
    expect(result.current.error).toBe(true);
  });

  test("a catalog fragment outranks incidental UUID and encounter fragments", async () => {
    axios.post.mockResolvedValue({ data: { hits: [] } });
    renderHook(() => usePostHeaderQuickSearch("002"));
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 300));
    });
    const { should } = axios.post.mock.calls[0][1].query.bool;
    const score = (field, value) =>
      should.find((c) => c.wildcard?.[field]?.value === value).wildcard[field]
        .boost;
    const fragments =
      score("id", "002*") +
      score("id", "*002*") +
      score("encounterIds", "*002*");
    const partialName = score("names", "*002*");
    const prefix = should.find((c) => c.prefix?.names).prefix.names.boost;
    const exactName = should.find(
      (c) => c.constant_score?.filter.term.names === "002",
    ).constant_score.boost;
    expect(partialName).toBeGreaterThan(fragments);
    expect(score("id", "002")).toBeGreaterThan(
      exactName + prefix + partialName + fragments,
    );
  });

  test("late responses never replace current suggestions or refill a cleared search", async () => {
    jest.useFakeTimers();
    try {
      const requests = [];
      axios.post.mockImplementation(
        () => new Promise((resolve) => requests.push(resolve)),
      );
      const { result, rerender } = renderHook(
        (term) => usePostHeaderQuickSearch(term),
        { initialProps: "000000" },
      );
      const tick = () => act(() => jest.advanceTimersByTime(300));
      const answer = (n, id) =>
        act(async () => requests[n]({ data: { hits: [{ id }] } }));
      tick();
      rerender("00000002");
      tick();
      await answer(1, "target");
      await answer(0, "other");
      expect(result.current.searchResults).toEqual([{ id: "target" }]);
      rerender("new");
      expect(result.current.loading).toBe(true);
      expect(result.current.searchResults).toEqual([]);
      tick();
      rerender("");
      await answer(2, "late");
      expect(result.current.searchResults).toEqual([]);
      expect(result.current.loading).toBe(false);
    } finally {
      jest.useRealTimers();
    }
  });
});
