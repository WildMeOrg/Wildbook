import axios from "axios";
import { useState, useEffect } from "react";

export default function usePostHeaderQuickSearch(value, excludeId) {
  const searchValue = value.trim();
  const [result, setResult] = useState(null);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    setResult(null);
    if (!searchValue) return;

    let current = true;
    const delayDebounce = setTimeout(() => {
      const searchValueLower = searchValue.toLowerCase();
      axios
        .post("/api/v3/search/individual?size=10", {
          _source: ["id", "displayName", "names", "taxonomy"],
          // Rank by relevance (the boosted should-clauses below), then by name
          // for deterministic order within a tier. A `sort` URL param would
          // replace relevance ranking entirely, and `id` is a UUID for newer
          // individuals, so sorting on it returns an arbitrary subset of the
          // matches (issue #1541).
          // (multi-valued names sort by their lowest value; unmapped_type keeps
          // the query working on an index without the names mapping)
          sort: [
            { _score: { order: "desc" } },
            { names: { order: "asc", unmapped_type: "keyword" } },
          ],
          query: {
            bool: {
              ...(excludeId && { must_not: { term: { id: excludeId } } }),
              minimum_should_match: 1,
              should: [
                // Exact match on ID - highest priority (case-insensitive via wildcard)
                // Note: id field is keyword without normalizer, so we use wildcard
                // with no wildcards for case-insensitive exact match
                {
                  wildcard: {
                    id: {
                      value: searchValue,
                      case_insensitive: true,
                      boost: 100,
                    },
                  },
                },
                // Prefix match on ID - high priority
                {
                  wildcard: {
                    id: {
                      value: `${searchValue}*`,
                      case_insensitive: true,
                      boost: 50,
                    },
                  },
                },
                // Exact match on names - high priority
                // names field has normalizer, so term query with lowercase works
                {
                  term: {
                    names: {
                      value: searchValueLower,
                      boost: 80,
                    },
                  },
                },
                // Prefix match on names - medium priority
                {
                  prefix: {
                    names: {
                      value: searchValueLower,
                      boost: 40,
                    },
                  },
                },
                // Wildcard fallback for partial matches - lower priority
                {
                  wildcard: {
                    id: {
                      value: `*${searchValue}*`,
                      case_insensitive: true,
                      boost: 10,
                    },
                  },
                },
                {
                  wildcard: {
                    names: {
                      value: `*${searchValue}*`,
                      case_insensitive: true,
                      boost: 5,
                    },
                  },
                },
                {
                  wildcard: {
                    encounterIds: {
                      value: `*${searchValue}*`,
                      case_insensitive: true,
                      boost: 1,
                    },
                  },
                },
              ],
            },
          },
        })
        .then(({ data }) => {
          if (!current) return;
          if (data?.success === false || !Array.isArray(data?.hits)) {
            setResult({ searchValue, excludeId, error: true });
            return;
          }
          setResult({ searchValue, excludeId, hits: data.hits });
        })
        .catch(() => {
          if (current) setResult({ searchValue, excludeId, error: true });
        });
    }, 300);

    return () => {
      current = false;
      clearTimeout(delayDebounce);
    };
  }, [searchValue, excludeId, attempt]);

  // Never offer a previous term's results while the next request is pending.
  const response =
    result?.searchValue === searchValue && result.excludeId === excludeId
      ? result
      : null;
  return {
    searchResults: response?.hits || [],
    loading: !!searchValue && !response,
    error: !!response?.error,
    retry: () => setAttempt((n) => n + 1),
  };
}
