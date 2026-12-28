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

Sign-in is required for the page and its data, even when a unit includes
public encounters. Each member appears when the viewer can see at least
one linked encounter. Only visible encounters contribute to its statistics.
Site administrators can also see empty units and members with no encounters.
The photo selection honors a saved Individual profile photo or a profile
keyword when the viewer can see the source encounter.

The page reads current memberships and encounter grants in batches from
PostgreSQL. Indexed totals can include encounters hidden from the viewer.
The roster loads separately from the photos on the current page. The
read-only API verifies the signed-in account on every request.

Deploy the Java classes, JSPs, language bundles, React build and updated
`WEB-INF/web.xml` together. Reload the application so Shiro reads the
new rules.

For a customized descriptor, merge these entries into the existing
Shiro sections. Place the URL rules before broader matches, especially
`/api/v3/**`.
Set the login URL to the site's usual sign-in page.

```ini
[main]
authcPage = org.ecocean.security.PageAuthenticationFilter
authcPage.loginUrl = /react/login

[urls]
/api/v3/individuals/info/social-unit/** = authcPage
/react/social-unit/** = authcPage
/socialUnit.jsp = authcPage
```

`authcPage` requires the same authenticated session as Shiro's
`authc`. For these routes it keeps the session ID out of login
redirects and uses the session cookie to restore the bookmark. When a
session expires, background API requests return HTTP 401 and leave
the saved page URL intact.

No new servlet mapping, database migration or OpenSearch reindex is required.

## Checks after deployment

- While signed out, open a saved group link with a reserved character in
  the name. Check that sign-in returns you to the correct group.
- Compare the roster and photos as a site administrator and a researcher
  with partial access. Check that a signed-in user with no visible members
  cannot view the unit.
- Verify a returning member’s periods, partial dates, year filter and
  sortable columns. Try opening the individual from their photo or name.
- Change pages on a phone and expand a year range with the keyboard.
