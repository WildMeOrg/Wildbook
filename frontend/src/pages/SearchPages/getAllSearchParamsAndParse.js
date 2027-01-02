const helperFunction = async (searchParams, store, setFilterPanel) => {
  const params = Object.fromEntries(searchParams.entries()) || {};
  if (Object.keys(params).length === 0) {
    return;
  }

  let didAddFilter = false;

  for (const key of Object.keys(params)) {
    if (key === "username") {
      store.addFilter(
        "assignedUsername",
        "filter",
        {
          terms: {
            assignedUsername: [params.username],
          },
        },
        "Assigned User",
      );
      didAddFilter = true;
    }
    if (key === "state") {
      store.addFilter(
        "state",
        "filter",
        {
          terms: {
            state: [params.state],
          },
        },
        "Encounter State",
      );
      didAddFilter = true;
    }
    if (key === "searchQueryId") {
      store.getFiltersFromStorage();
    }
    if (key === "locationID" && params.locationID) {
      store.addFilter(
        "locationId",
        "filter",
        { terms: { locationId: [params.locationID] } },
        "Location ID",
      );
      didAddFilter = true;
    }
    if (key === "individualIDExact") {
      store.addFilter(
        "individualId",
        "filter",
        {
          terms: {
            individualId: [params.individualIDExact],
          },
        },
        "Individual ID",
      );
      didAddFilter = true;
    }
  }
  if (didAddFilter) {
    store.applyFilters();
    setFilterPanel(false);
  }

  return;
};

export { helperFunction };
