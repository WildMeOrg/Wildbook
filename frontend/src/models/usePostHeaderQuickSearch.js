import axios from "axios";
import { useState, useEffect } from "react";

function rankedMatches(text, exactOnly) {
  const name = text.toLowerCase();
  const literal = text.replace(/[\\*?]/g, "\\$&");
  // "id" is a keyword without a normalizer. Use a literal wildcard query
  // for case-insensitive matching. "names" uses a lowercase normalizer.
  const wildcard = (field, value, boost) => ({
    wildcard: { [field]: { value, case_insensitive: true, boost } },
  });
  // Many animals can share a name that happens to be another animal's ID.
  // Score exact names independently of their frequency in the index. Keep
  // the exact ID ahead of even the sum of all other boosts (176).
  const exact = [
    wildcard("id", literal, 200),
    { constant_score: { filter: { term: { names: name } }, boost: 80 } },
  ];
  if (exactOnly) return exact;

  // A short catalog number also occurs in many UUIDs. A name fragment
  // should beat both ID fragment boosts combined (15 + 10), even with
  // an incidental encounter match. Exact IDs still rank above fragments.
  const anywhere = "*" + literal + "*";
  return [
    ...exact,
    { prefix: { names: { value: name, boost: 40 } } },
    wildcard("names", anywhere, 30),
    wildcard("id", literal + "*", 15),
    wildcard("id", anywhere, 10),
    wildcard("encounterIds", anywhere, 1),
  ];
}

export default function usePostHeaderQuickSearch(value, excludeId) {
  const searchValue = value.trim();
  const [result, setResult] = useState(null);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    setResult(null);
    if (!searchValue) return;

    let current = true;
    const delayDebounce = setTimeout(() => {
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
              // A partner can have a one-letter name. Keep that lookup
              // exact to avoid an expensive, overly broad fragment search.
              should: rankedMatches(
                searchValue,
                !!excludeId && searchValue.length === 1,
              ),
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
