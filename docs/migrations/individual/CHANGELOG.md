# React individual profile

## Relationship permissions

Creating, editing or deleting a relationship requires edit rights on at least
one encounter for each individual. The React API and the older relationship
handlers now use the same database grants. View-only collaborations, public
visibility and location roles alone do not qualify. Both editors lock the
relationship and reload the partners and notes before writing. This avoids
using an old copy after another server changes the record. Replacing a
partner in the classic handler requires permissions on the old and new pair.
Restricted notes stay intact. The React editor keeps the original partner fixed.

The React table explains read-only rows. When you select a partner, paste an
exact ID or open an existing relationship for editing or removal, the form checks
both profiles. If it cannot confirm access, it disables Save or Remove and
explains how to proceed. Use **Check access again** after a grant or network
failure. Selecting a different partner keeps your draft. To protect private
records, an inaccessible partner and an unknown ID get the same warning.
If a profile recheck confirms that you lost edit access to the current
individual or can no longer see its full history when you previously could,
the editor closes. The page warns that unsaved changes were discarded.

The check reads current database grants for the selected pair. It sends no
encounter or owner details to the browser. The server still checks both
individuals when you save. A refusal identifies which side needs access.
Restrictions on relationship notes or a social unit have separate messages.
If you lose permission to see some of the partner’s encounters while keeping
edit rights on both profiles, a refused notes edit removes just the notes
field. Save again to update the other fields and leave stored notes intact.
Deploy the API and React build together. No reindex or schema change is needed.

## 2026-12-26 · Adaptive profile photo

The header frames the animal using its visible annotation, including the angle of the box. Tall subjects appear above Details on the left. Use **Move right** or **Move left** to switch sides. Very wide subjects appear in a banner above the name. Other photos sit beside the name. On a phone the landscape photo sits below the name and the tall photo stays beside it.

Click the photo or **Full photo** to see the original composition and its source encounter, even when the photo is on another gallery page. Closing the viewer returns to the same tab, table filters and gallery page. **Outline** shows the available annotation boxes. These controls affect only the current view. The pencil still selects a saved profile photo for users with full edit access, and the clock opens history and comments.

On larger screens, **Latest visible encounter** links to the most recent dated encounter the viewer can access. It can be different from the encounter that supplied the photo. The link preserves partial dates and omits restricted locations.

With no usable annotation, several annotations or a preview whose proportions disagree with the source, the header shows the whole image. Guests see the whole photo without outlines. A failed preview leaves **Full photo** and **Retry preview** available. The header uses the existing gallery preview and live photo permissions. It requests no new index fields and needs no database migration.

## 2026-12-26 · Choosing the other individual in a relationship

In **Social → Social relationships → Table → Add**, search by catalog name, nickname or ID. One character searches for an exact match. Two or more also find partial matches. Select a result by clicking it or using the arrow keys and Enter. The list shows the name, matching alias and species above the stored ID. After selecting, check the names in **Direction** before saving.

The header and the relationship search put an exact stored ID first, followed by matching names. Name fragments rank ahead of incidental matches in stored IDs. Both searches return up to ten results and indicate when search is unavailable. Refine the name if the animal is missing from the list.

Typing a name and leaving the field no longer submits that text as an ID. To link an individual missing from search, choose **Enter exact ID** and paste the `id` value from the other profile’s URL. You still need edit access to both individuals.

## 2026-12-25 · Review updates

- A temporary refresh failure preserves the profile and open draft with a retry notice. Permission loss and removal hide the record. When photos move between pages, the gallery warns of the change and looks up the open asset in the current authorized list. A tag draft stays attached to that asset.
- Rotated annotation boxes are drawn when they intersect the image and clipped at its edge. Companion previews consider all visible encounters for each of the first eight companions in the sighting. These changes impose no gallery or evidence limit.
- Diagram labels retain the end of a long identifier. A mother and father linked to each other are shown as a direct relationship unless an explicit maternal or paternal type is recorded. Table search and sorting stay consistent across column layouts.
- Legacy bookmarks match complete IDs, including comma, semicolon and pipe-delimited aliases in the historic alternate ID column. Modern name lists use whole values. File uploads check the revision first, release the connection during transfer and recheck access and duplicate filenames before appending. A concurrent comment or different attachment does not interrupt the upload. An editor cannot delete a relationship with notes they cannot read. New automatic entries omit filenames, restricted names, unit names and observation values. Existing comments are unchanged. Individual comment history remains available to anyone who can view at least one associated encounter.

## 2026-12-24

The `feat/react-individual` branch redirects `/individuals.jsp?id=<individual-id>` to `/react/individual?id=<individual-id>`. The plural React path and bookmarked `?number=` links also work. Legacy numbers resolve to a unique canonical ID. An ambiguous alternate ID does not select an arbitrary animal. Deploy the React build and Java application together. No database or index migration is needed.

### Individual page and [Figma prototype](https://www.figma.com/proto/JGtPrpc2AAdElo1GqXnaPH/WB---Individuals-Details-Page?node-id=1-11)

The **Encounters** tab opens the table by default, including for individuals with photos. Select the image icon (**Gallery View**) to browse photos. Saved Map and Social links open those views directly. The gallery, table and map share a profile photo and details sidebar. The clock button opens history and comments. The sidebar also links to names, samples, observations and collaborating researchers. On phones, the sidebar collapses above the content.

**Social** has three sections. Social relationships and co-occurrences each have a diagram and a sortable, searchable table. Group memberships have their own editable table. The prototype does not specify this layout. The sections follow the records and controls on the classic Flukebook page. Select any animal in the relationship diagram to inspect its recorded roles and follow its connections one individual at a time. A breadcrumb returns to any previous individual. Both diagrams support paging, zoom and a legend. On a large network, search across all matching individuals.

#### Images

- Every distinct eligible image is reachable. Pages contain up to 24 thumbnails. Enter a page number to skip ahead in a long gallery. Arrow keys in the viewer cross page boundaries. The annotation and details controls work independently.
- Photos are ordered by encounter date. For duplicate assets, the latest visible encounter supplies the metadata and the selected individual's annotations. Signed-in viewers can see the bounding boxes. The full photo details are fetched only when opened.
- Multiple photos can carry the existing `ProfilePhoto` star. Anyone with full edit access to an individual can also pin one portrait or restore automatic selection. The automatic choice favors a visible star and then a recent photo. A `NoProfilePhoto` tag always takes precedence. Selecting a portrait never changes another individual's choice. The portrait uses an integer asset ID in the existing `SystemValue` store.
- Stars and plain tags affect the entire asset. Editing requires access to edit and view every linked encounter. Restricted siblings suppress the tags and editing controls. Viewpoint and labeled keywords stay in the encounter workflow. A conflict refreshes the photo and profile so the editor can review and retry a draft.
- The image panel lists visible companions from the same sighting. Up to eight previews are loaded for this panel. That limit does not affect the companion list, the gallery or the evidence tables.

#### Evidence and performance

- The profile includes names and name history, taxonomy, photos, observations, encounter history, map, lab results, relationships, social units and the comment board. The table starts with the six prototype columns. **Show all columns** reveals the additional legacy fields. A chart filters by recorded year, including a separate category for undated encounters. Status uses reported living status or a recorded death date. With neither, it is unknown.
- **Co-occurrences** counts distinct shared sightings. Repeated encounters in a sighting contribute once per pair. Select a node to inspect the evidence. The social diagram distinguishes explicit relationships from shared membership, allows exploration of another animal, and supports filtering and keyboard navigation. Shared membership alone does not imply kinship or overlapping membership dates.
- The map distinguishes recorded coordinates from location centers. Arrows connect fully dated, unambiguous observations. They do not establish a travel route. Marker and cluster labels count encounters. If Google Maps cannot load, a coordinate plot and table remain available.
- After checking live access, the API searches OpenSearch in batches of up to 250 authorized encounter IDs. Each hit must match a requested ID, the live owner and location, parent links and revision. Missing, stale or incompletely dated index versions fall back to the database. Social relationships, sighting joins, per-image privacy settings and detailed lab records use live data. DataNucleus imports sometimes store the sighting link on only one side. A valid encounter reference or unique inverse link supplies the evidence. The gallery uses indexed media types and batch queries for live photo links and exclusions. Each request compares live membership, owner, location and revisions with cached objects. Social diagrams check peer visibility by owner and location in batches. The group list and diagrams skip the detailed relationship table's haplotype lookup.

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
5. For a profile with more than 24 photos, cross a page boundary from the viewer. Compare the profile portrait with the stars. Check that a hidden image stays hidden even if it was previously pinned. Check a photo shared with a private encounter as a partial editor.
6. Open the classic bookmarks `#relationshipTable`, `#cooccurrenceTable`, `#socialGroups` and `#commentBoard`. Check both social views on a phone and in a desktop browser.
7. In the test environment, reload with the map service or OpenSearch unavailable. The record, table and coordinate plot should remain usable.

Run the focused Java tests with Docker available for Testcontainers.

```sh
mvn -Dtest=IndividualDetailTest,IndividualDetailDbTest,MarkedIndividualInfoTest,IndividualSetTaxonomyTest,DetailEncountersTest,RecordGrantsDbTest,KeywordEditReindexesEncounterDbTest test
cd frontend
npx jest --ci --runInBand --coverage=false --roots src/__tests__/pages --testPathPattern 'pages/(RecordDetail|Individual|Encounter/IdentifySectionReview)'
```
