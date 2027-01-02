# React sighting page

## 2026-12-25 · Review updates

- With collaboration security enabled, removing the last encounter leaves the sighting accessible only to its named owner, authorized collaborators and administrators. A sighting with neither encounters nor a named owner requires an administrator even if collaboration security is off. The owner or an edit collaborator can update an empty sighting if catalog editing is enabled.
- Researchers with access through only some linked encounters see the permitted encounter rows and their associated evidence. Sighting coordinates, notes, properties, group details and survey links require full encounter access, an independent grant from the named sighting owner or administrator access. The table retains the classic encounter authorization rule. A view-only grant can open an overview without granting access to the detailed rows or photos. Date and survey edits still require the entire encounter list.
- A failed refresh preserves an open draft and offers a retry. An access denial removes the record. After an edit conflict, researchers can compare the draft with the saved values. For older rows with missing or day-only modification times, the API also checks the PostgreSQL row revision and reads current values from the database. For observation changes, a second revision covers the actual linked rows, including edits through classic pages. New observation labels must be unique. Existing duplicates can be corrected by ID.
- An image number field supports direct navigation in large galleries. Smaller annotation boxes stay selectable inside larger ones. Rotated boxes are clipped to the displayed image. When original dimensions cannot be verified, the page warns the researcher and omits the overlays. Detection updates preserve the selected photo and table search.

## 2026-12-25 · Sighting details prototype

This revision implements the [Wildbook sighting details design](https://www.figma.com/proto/e7nVtaBNnm3OZSL1PGaKdm/WB---Sighting-Details-Page?node-id=1-11). The bookmark and API URLs are unchanged. Both /react/sighting and /react/sighting/sighting accept the same number parameter. Deploy the Java and React builds together. The existing database schema and OpenSearch mapping are sufficient.

### Reviewing a sighting

- A signed-in researcher who submits an encounter can open the encounter or the linked sighting from the confirmation dialog. Both paths retain rejected-file warnings. Anonymous submissions keep the existing encounter confirmation.
- Selecting a photo or an annotation reveals the corresponding encounter, including on another table page. The solid box belongs to the selected annotation. Dashed boxes belong to the other visible annotations. Select the image symbol in a row to find its photo. The annotation editors include a return link that selects the saved annotation if it is still visible. If drawing another animal creates a new encounter, its confirmation links to that encounter when authorized. Eight thumbnails load at a time. The gallery has no total image limit.
- The table shows individual, encounter ID, sex, haplotype and behavior. Open **More columns and filters** for the other columns, text search and identification chart. The haplotype column uses genetic data. Species are listed in Details.
- Detection and recent uploads awaiting a display image trigger bounded refreshes. The page pauses during edits and in background tabs. Use **Try again** if a detection takes longer.
- Location shows the sighting coordinates when available. Otherwise it plots visible encounter positions and labels approximate Location ID centers. The regional preview works without a Google Maps key. It uses [Natural Earth 1:110m land](https://www.naturalearthdata.com/downloads/110m-physical-vectors/110m-land/) in the [public domain](https://www.naturalearthdata.com/about/terms-of-use/), simplified and rounded to 0.1°. The coastline is for orientation. The displayed coordinates retain their recorded precision.

### Editing and privacy

- The date editor appears for a single authorized encounter with a matching reverse link. It checks both revisions and the encounter ID under database locks. A date change updates the encounter and the sighting timestamp together. A verbatim-only edit preserves the existing timestamp. With multiple encounters, change each date on its encounter page. The summary uses the visible dates and lists any year-only or month-only values separately.
- The location editor changes the sighting coordinates, bearing and distance. Encounter locations stay on their respective records. The counts for adults and estimated group size are editable. The distinct identified count is calculated from visible encounter links.
- Save observation labels and values together. Renaming retains the ID and creation time. Use the minus button to mark an entry for removal and the undo button to restore it before saving. New notes append to the sighting history. A new duplicate label or stale revision blocks the entire batch.
- PostgreSQL supplies photo membership, detection status, annotation geometry and keyword labels in batches. A current encounter search document can supply image URLs and dimensions if the asset UUID and revision agree. The query omits the annotation array from the index because it can contain private animals on the same asset.
- A shared photo shows only the annotations attached to visible encounters. For a non-admin, a linked animal outside those rows suppresses the filename, keywords and links to the whole-image editors. The underlying shared photograph itself is unchanged.

## 2026-12-24 · Original migration

The `feat/react-occurrence` branch replaces the detail page at `/occurrence.jsp?number=<sighting-id>` with `/react/occurrence?number=<sighting-id>`. The JSP redirects existing bookmarks. Deploy the React build and the Java application together. No database or index migration is needed.

### What changed

- The gallery, encounter table, species, contributors, survey links, observations, behavior history and comments remain available. The overview distinguishes the recorded group estimates from the distinct individuals identified in the visible encounters.
- Use the buttons under the identification chart to filter the table. Two encounters assigned to one animal count as two linked encounters and one identified individual. A restricted table with no visible encounters shows a dash for quantities that cannot be determined.
- The page requests current encounter fields and eligible gallery URLs from OpenSearch in batches of up to 250 authorized IDs. It verifies each returned ID, revision, owner, location and parent link. Missing or outdated documents fall back to the database. Dates retain their recorded precision.
- Researchers can edit the group, position and observations when authorized. A survey change affects encounter media and requires authorization for **every** encounter. A conflict refreshes the record while keeping the original draft open for comparison.

### Survey data

Some imports write only `SURVEYTRACK_OCCURRENCES`. The page resolves a unique track and survey from the inverse links without changing the stored record. If links disagree, the editor lists the tracks and warns that saving will retain only the selected track.

The move locks the affected tracks in a stable order. DataNucleus can miss `removeIf` on its managed list, so the handler uses tracked removals. The PostgreSQL test reopens the records after commit and checks both sides of the move, including a sighting that should stay on the original track.

### Access checks

Before every read or edit, the server checks current sighting membership, ownership, encounter locations and revisions in PostgreSQL. It refreshes changed records and returns a conflict if they still disagree with the database. This prevents another server's cached ownership from exposing a transferred encounter or its photos.

Collaboration states and shared organization memberships are queried once per request as needed. The checks use scalar values because JDO can retain a previous edit grant after another server revokes it. The database tests revoke a grant, change membership and transfer both an encounter and a sighting from an independent connection. They also check that a survey edit is blocked as soon as one encounter becomes inaccessible. The notification badge and invitation list use the same live query, so a request remains visible after following a link to a classic page.

### Testing this branch

Use a test catalog with editable records. The branch can be tested independently. Its individual links continue to use the classic URL until the individual branch is merged.

1. Open a bookmarked sighting and confirm the redirect, photos, encounter links and group counts. Filter identified and unidentified encounters.
2. Use a researcher with access to some of the encounters. Check that hidden encounters, media and names are absent and that survey editing is unavailable. Guests must sign in.
3. With full permissions, move a sighting between two tracks. Reload the sighting and both tracks. Edit the same sighting in two windows to check conflict handling.
4. Reassign an encounter on a second server. Reload on the first server before reindexing and check that the previous owner can no longer see the row or its photos without another grant.
5. With OpenSearch unavailable in the test environment, reload the record and compare the encounter table and gallery.

Run the focused Java tests with Docker available for Testcontainers.

```sh
mvn -Dtest=OccurrenceDetailTest,OccurrenceSurveyDbTest,OccurrenceMediaTest,OccurrenceFieldsTest,DetailEncountersTest,RecordGrantsDbTest,KeywordEditReindexesEncounterDbTest test
cd frontend
npx jest --ci --runInBand --coverage=false --roots src/__tests__/pages --testPathPattern 'pages/(AnnotationSuccessful|ManualAnnotationPage|RecordDetail|Occurrence|ReportAnEncounterPage/(ReportConfirm|ReportAnEncounter|ReportEncounterStore|reportDateTime)|Encounter/IdentifySectionReview)'
```
