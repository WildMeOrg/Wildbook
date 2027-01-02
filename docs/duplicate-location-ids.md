# Finding duplicate location IDs

Each location ID in `locationID.json` should be used only once. When two
locations share an ID, Wildbook cannot reliably tell them apart. The Duplicate
Location IDs page shows administrators which IDs are repeated.

Open **Administer > Data Integrity** and choose **Duplicate Location IDs**, or go
to `/react/admin/LocationIDCheck`. The page is for users with the `admin` role
and only reads data; it does not change the location list or any encounter.

## Reading the page

| What you see | Meaning |
| --- | --- |
| A table | One row per repeated ID, followed by the name of each location that uses it, in the order they appear in the list. The number of name columns matches the most repeated ID. |
| "No duplicates to resolve" | The whole list was checked and no ID is repeated. An empty list also gives this result. |
| A warning that part of the list is malformed | An entry, an ID or a list of child locations has the wrong type, so it was not checked. Any duplicates found in the rest of the list are still shown. |
| An error that the list could not be loaded | Nothing was checked. If reloading does not help, check that `locationID.json` is valid JSON. |

IDs are compared as exact text at every level of the list. Upper and lower case,
spaces and leading zeros all count, so `1a` and `1A` are different, and so are
`0` and `00`. A numeric ID is compared by its text, so `0` and `"0"` are the same.

An entry may have no ID, for example when it only groups other locations. That
is not a problem and is not reported. The locations inside it are still checked.

## Limits

- The page checks the default list, `locationID.json`, as returned by
  `/api/v3/site-settings`. It does not check organization-specific
  `locationID_*.json` files.
- Wildbook keeps the list in memory. After you edit the file, open
  `/appadmin/locationIDTester.jsp?refresh=1` under your Wildbook installation
  as an administrator. Then reload the report to see the updated list.
- Before you change a repeated ID, consider the encounters that already use it.
  The page does not update them.

## Checking the layout by hand

After changing the page, use a test site whose list has one ID used about 12
times and some long IDs and names. At a desktop width and at a phone width of
about 375 pixels, check that:

- every column number can be read
- long IDs and names wrap and are not cut off
- the table scrolls sideways inside the page, as far as the last column
