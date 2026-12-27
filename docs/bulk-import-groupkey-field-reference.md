# Bulk import: giving one encounter several photos (Group key)

Field name: `Encounter.groupKey`. Name the column `Encounter.groupKey` in your spreadsheet; the bulk import review table labels it "Group key".

The bulk import spreadsheet normally has one row per encounter. When one
encounter has several photos, you can instead put one photo on each row and give
those rows the same Group key. Wildbook then imports all of those rows as one
encounter holding all of their photos. The column is optional; a row with an empty
Group key is an ordinary one-row encounter.

## The rules

| Topic | Rule |
| --- | --- |
| Which rows are one encounter | Rows with the same Group key. Spaces at the start and end of a key are ignored. A row whose key is empty is not grouped. A group may hold a single row. |
| Upper and lower case | Only the letters A to Z ignore case, so `A1` and `a1` are the same group. Everything else must match exactly: `001` and `1` are different groups, and so are `É1` and `é1`. Type keys as text so a spreadsheet program does not turn `001` into `1`. |
| Key length | At most 256 characters. |
| Photos | Every row of a group needs at least one photo (an ungrouped row may have none), and the same photo may not appear twice in one group. A group can hold at most 200 photos (the usual limit of 200 photo columns per encounter). |
| Encounter details | Date, time, location, coordinates, species, sex, remarks and the other details of the encounter apply to the whole encounter. Fill each one in on a single row of the group, or repeat exactly the same value on several rows. Different values are an error. Single-value details can be spread over different rows (for example, the genus on one row and the species name on another). |
| Column sets that go together | Projects, submitters, informants, photographers, individual names, measurements and sampling protocols, and samples and genetics columns are different: each row that gives any of them must give the complete set, identical on every such row. Do not put some of them on one row and the rest on another; give the whole set on one row and leave it blank on the others, or repeat the whole set exactly. |
| Strict by design | Nothing is guessed or averaged. If rows of a group disagree, or a group has a problem, the whole import is rejected and nothing is imported; fix the rows named in the error messages and submit again. |
| Encounter ID | Leave it blank and one is generated. If you fill it in, it must be a UUID that is not already used by any encounter, otherwise the import is rejected. |
| Per-photo details | Photo-specific columns (for example keywords, or a bounding box and its class) go on the row of that photo. There is no per-photo note column; use per-photo keywords. |

## Example

Two encounters: group `A1` has two photos and group `B2` has two photos. In
group `A1` the genus is on the first row and the species name on the second;
the date and location are given once per group. Replace `L1` with a location ID that exists in your Wildbook.

```csv
Encounter.groupKey,Encounter.mediaAsset0,Encounter.genus,Encounter.specificEpithet,Encounter.year,Encounter.month,Encounter.day,Encounter.decimalLatitude,Encounter.decimalLongitude,Encounter.locationID
A1,photo-a1-1.jpg,Megaptera,,2020,3,14,45.1,-122.6,L1
a1,photo-a1-2.jpg,,novaeangliae,,,,,,
B2,photo-b2-1.jpg,Megaptera,novaeangliae,2020,3,15,46.2,-123.1,L1
B2,photo-b2-2.jpg,,,2020,3,15,,,
```

Rows 1 and 2 are one encounter (`A1` and `a1` are the same key). Rows 3 and 4 are
another; row 4 repeats the same year, month and day as row 3, which is allowed.

## The submissions API

The same Group key works when a program sends sightings through the submissions
API. That API has its own rules and error format; they are described in the
submissions guide ("Grouping photo rows into one encounter"), not here.
