# React individual profile

## 2026-12-24

The `feat/react-individual` branch redirects `/individuals.jsp?id=<individual-id>` to `/react/individual?id=<individual-id>`. The plural React path and bookmarked `?number=` links also work. Legacy numbers resolve to a unique canonical ID. An ambiguous alternate ID does not select an arbitrary animal. Deploy the React build and Java application together. No database or index migration is needed.

### What changed

- The profile includes names and name history, taxonomy, photos, observations, encounter history, map, lab results, relationships, social units and the comment board. A chart filters encounters by recorded year, including a separate category for undated encounters.
- **Seen together** counts distinct shared sightings. Repeated encounters in a sighting contribute once per pair. Select a node to inspect the evidence. The social diagram distinguishes explicit relationships from shared membership, allows exploration of another animal, and supports filtering and keyboard navigation. Shared membership alone does not imply kinship or overlapping membership dates.
- The map distinguishes recorded coordinates from location centers. Arrows connect fully dated, unambiguous observations. They do not establish a travel route. Marker and cluster labels count encounters. If Google Maps cannot load, a coordinate plot and table remain available.
- After checking live access, the API requests encounter fields from OpenSearch in batches of 250. Missing, stale or incompletely dated index versions fall back to the database. Social relationships, sighting joins, per-image privacy settings and detailed lab records use live data. DataNucleus imports sometimes store the sighting link on only one side. A valid encounter reference or unique inverse link supplies the evidence.

### Precision and access

Birth and death accept a year, month or full date. The profile preserves partial values in `verbatimBirthDate` and `verbatimDeathDate` observations. The existing search timestamps use the first day of the period. An old timestamp alone cannot establish that a date was approximate. A date edit will not overwrite an unrelated observation under either name.

Guests see publicly readable encounters without locations or laboratory results. A profile without encounters is readable. An administrator can edit it. Other researchers need edit access to at least one linked encounter. Taxonomy edits require access to edit every encounter. Relationship edits require edit rights on both individuals.

Anyone who can view at least one linked encounter can read the entire individual comment board, including guests if an encounter is public. Older comments may mention private merges or encounters. The comment editor explains the audience before posting. Only an administrator can read the history of an encounterless profile. Partial editors can post a comment. Relationship notes still require a researcher who can view every encounter on both profiles. File access requires a researcher who can view every encounter on the profile and edit at least one, or an administrator. Removing a file unlinks it. Uploading a replacement under the same name retains the previous copy. New files are stored under the data directory’s `WEB-INF/individuals` and served through an access-checked download. Existing files remain in their historical locations.

Collaboration states and shared organization memberships are queried once per request as needed. The checks use scalar values because JDO can retain a previous edit grant after another server revokes it. The database tests change the grant and remove each side of an organization membership from an independent connection. The notification badge and invitation list use the same live query, so a request remains visible after following a link to a classic page.

### Testing this branch

Use an editable test catalog. Sighting links use the classic URL until the sighting migration is also merged.

1. Check a legacy bookmark and a canonical ID. Verify names, birth and death precision, featured photos and history. In Biological Samples, the sample ID opens the lab record, and the encounter ID opens the React encounter.
2. Filter the history by year. Select a map point and compare its encounters with the table. Compare direct relationships, shared units and shared sightings for an animal recorded twice at the same sighting.
3. Check a public profile, a private profile and one with mixed permissions. Compare the available fields as a guest, a view-only collaborator and an editor.
4. In two windows, try saving a stale draft. With full permissions, upload, download, unlink and replace a data file. Verify the content of the replacement.
5. In the test environment, reload with the map service or OpenSearch unavailable. The record, table and coordinate plot should remain usable.

Run the focused Java tests with Docker available for Testcontainers.

```sh
mvn -Dtest=IndividualDetailTest,MarkedIndividualInfoTest,IndividualSetTaxonomyTest,DetailEncountersTest,RecordGrantsDbTest,KeywordEditReindexesEncounterDbTest test
cd frontend
npx jest --ci --runInBand --coverage=false --roots src/__tests__/pages --testPathPattern 'pages/(RecordDetail|Individual|Encounter/IdentifySectionReview)'
```
