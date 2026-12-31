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

  test("matches encounter alternate IDs below names", async () => {
    axios.post.mockResolvedValue({ data: { hits: [] } });

    renderHook(() => usePostHeaderQuickSearch(" PHS-12 "));

    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 300));
    });

    const should = axios.post.mock.calls[0][1].query.bool.should;
    const boostOf = (type, field) =>
      should.find((clause) => clause[type]?.[field])?.[type][field].boost;

    // the field is normalized like names, so exact and prefix use the lowercased value
    expect(should).toContainEqual({
      term: { encounterAlternateIds: { value: "phs-12", boost: 60 } },
    });
    expect(should).toContainEqual({
      prefix: { encounterAlternateIds: { value: "phs-12", boost: 30 } },
    });
    expect(should).toContainEqual({
      wildcard: {
        encounterAlternateIds: {
          value: "*PHS-12*",
          case_insensitive: true,
          boost: 3,
        },
      },
    });
    expect(boostOf("term", "encounterAlternateIds")).toBeLessThan(
      boostOf("term", "names"),
    );
    expect(boostOf("wildcard", "encounterAlternateIds")).toBeGreaterThan(
      boostOf("wildcard", "encounterIds"),
    );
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
  });
});
