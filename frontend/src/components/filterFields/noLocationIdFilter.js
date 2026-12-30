import { comparer } from "mobx";

// A blank location ID can be stored as an empty string, which "exists" matches.
export const NO_LOCATION_ID_QUERY = {
  bool: {
    should: [
      { bool: { must_not: { exists: { field: "locationId" } } } },
      { term: { locationId: "" } },
    ],
    minimum_should_match: 1,
  },
};

export const isNoLocationIdFilter = (filter) =>
  filter?.filterId === "locationId" &&
  filter.clause === "filter" &&
  comparer.structural(filter.query, NO_LOCATION_ID_QUERY);
