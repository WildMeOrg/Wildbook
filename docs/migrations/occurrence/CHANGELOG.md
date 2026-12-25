# React sighting page

## 2026-12-24

The `feat/react-occurrence` branch replaces the detail page at `/occurrence.jsp?number=<sighting-id>` with `/react/occurrence?number=<sighting-id>`. The JSP redirects existing bookmarks. Deploy the React build and the Java application together. No database or index migration is needed.

### What changed

- The gallery, encounter table, species, contributors, survey links, observations, behavior history and comments remain available. The overview distinguishes the recorded group estimates from the distinct individuals identified in the visible encounters.
- Select either segment of the identification chart to filter the table. Two encounters assigned to one animal count as two linked encounters and one identified individual. A restricted table with no visible encounters shows a dash for quantities that cannot be determined.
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
mvn -Dtest=OccurrenceDetailTest,OccurrenceSurveyDbTest,DetailEncountersTest,RecordGrantsDbTest,KeywordEditReindexesEncounterDbTest test
cd frontend
npx jest --ci --runInBand --coverage=false --roots src/__tests__/pages --testPathPattern 'pages/(RecordDetail|Occurrence|Encounter/IdentifySectionReview)'
```
