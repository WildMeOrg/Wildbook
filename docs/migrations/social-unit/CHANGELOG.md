# React Social Unit

Open a group from an individual's Social section. Existing links to
`/socialUnit.jsp?name=…` redirect to `/react/social-unit?name=…`.
Signed-in users can also open the group in Individual Search.

## What the roster shows

Each animal appears once, with its profile photo, display name, optional
nickname, sex, first visible encounter, encounter count, number of distinct
location IDs and sighting span. Membership rows show each recorded role and
its start and end dates. Returning to a unit adds a period without inflating
the counts. Sorting by role or date uses the period with the latest known
start. Text searches cover all periods.

The year filter finds animals observed in a particular year. The summary
above the table covers the whole visible roster. The filter leaves each
animal’s observation history and the shared calendar scale intact. Expand
a year range to see the exact years. The span is the last year minus the
first. Observations can fall outside membership dates. Undated encounters
contribute to the count and may contribute a location.

## Visibility and deployment

Members and all their statistics are based on encounters the viewer can
see. Signed-out visitors see members with publicly readable encounters.
On sites with multiple databases, the public access rules of both the
default database and the current database apply to signed-out visitors.
Site administrators can also see empty units and members with no encounters.
The photo selection honors a saved Individual profile photo or a profile
keyword when the viewer can see the source encounter.

The page reads current memberships and encounter grants in batches from
PostgreSQL. Indexed totals can include encounters hidden from the viewer.
The roster loads separately from the photos on the current page. Deploy
the React build and Java classes together. The existing servlet mapping
covers the read-only API. No database migration or OpenSearch reindex
is required.

## Checks after deployment

- Open a group with a reserved character in its name using an existing link.
- Compare the roster and photos as a site administrator, a researcher with
  partial access and a signed-out visitor.
- Verify a returning member’s periods, partial dates, year filter and
  sortable columns. Try opening the individual from their photo or name.
- Change pages on a phone and expand a year range with the keyboard.
