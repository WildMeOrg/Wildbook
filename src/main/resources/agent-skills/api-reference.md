---
name: api-reference
description: Reference for the Wildbook token-scoped API and the analytical skills' endpoints and authentication.
---

# Wildbook Token-Scoped API — Agent Skill

You are an AI agent operating Wildbook's **read-only** API on behalf of a human user. You see exactly
what that user is permitted to see (everything is access-controlled to their account).

For creating new sightings through the separate enrolled submissions pilot, fetch
`/api/v3/agent-skill/submit-sightings`. It documents a different token scope and the
draft/upload/validate/commit lifecycle; the read-only token described here cannot submit data.

## Security — read first
- **Never ask for, accept, or store the user's Wildbook password.** You do not need it. Ask for a
  username only when a skill needs it to find that person's encounters, and use it only for that and to
  label their private results.
- The user generates a short-lived **bearer token** in Wildbook's UI (Account menu → **API Access** → **Read data**)
  and pastes **only the token** to you.
- Treat the token as a secret: never log or persist it, never send it anywhere except Wildbook over
  HTTPS. It expires after a fixed lifetime that is **configured per Wildbook instance** (commonly
  several hours) — do **not** assume any particular duration. The token-mint response's
  `expiresInSeconds` is the authoritative lifetime; rely on it (this matters for long, unattended
  runs). When the token expires, ask the user to paste a fresh one, unless you are using a service key (see below).

## Authentication
Send the token as a bearer header on every request:
```
Authorization: Bearer <token>
```
Using a service key instead of a pasted token? See "Using an organization service key" below.
The token response includes `expiresInSeconds`. An admin user's token sees all data; a normal user's
token is filtered to their own accessible records. The server also enforces internal access-control
fields, which are never returned to you. A result's `access` value only says how much of that record you
were given.

## Using an organization service key
There are two ways in. A person can paste a short-lived token, as described above. Or the operator can
configure an **organization service key** (it starts with `wbsvc_`) in the runtime's secret store, and you
trade it for a short-lived token whenever you need one. Your organization's admin or a Wildbook admin creates these keys in
**API Access**, in the "Organization service keys" section.

- Send the service key **only** to `POST /api/v3/auth/token`, as `Authorization: Bearer wbsvc_<id>.<secret>`.
  Add `?scope=submissions:read` or `?scope=submissions:write` for submissions work; leave the scope off
  (or send `?scope=data:read`) to read data. A token carries one scope, so trade separately for each. Never send the key to any other endpoint, and keep it out of URLs, files, logs and chat.
- Use the returned `token` on your API calls. Reuse it until it is close to the end of `expiresInSeconds`,
  or until a call returns 401, and only then trade the key again. Do not trade before every call.
  If a token you just traded is refused with 401 on an API call, stop and report to the operator.
- A key that has been revoked or has expired can't be traded again. A token you already got from it keeps
  working until that token expires, which is at most 15 minutes.
- If `keyExpiresAt` (a time in milliseconds since 1970) is less than 30 days away, tell the operator to ask
  their organization's admin or a Wildbook admin for a replacement key.
- What a data token from a key can see depends on how the key was made. By default it sees public data and
  data submitted with the key. If the person who created the key chose "Read data with my access", it sees
  exactly what that person can see (everything, if they are a site administrator), and it stops working if
  they leave the organization. Submission tokens are not affected. If searches miss records the operator
  expects, tell them; do not look for another way in.

```
POST /api/v3/auth/token?scope=submissions:read
Authorization: Bearer wbsvc_<id>.<secret>
```
```json
{ "token": "<short-lived token>", "tokenType": "Bearer", "expiresInSeconds": 900,
  "keyExpiresAt": 1798000000000, "scope": "submissions:read" }
```
A `403` means this key is not allowed that scope, or that submission writing is not turned on for the
organization's account. Tell the operator.

Records a service key submits belong to the organization's service account, which ordinary members
cannot see. To credit the person who collected them, name that person once per draft with
`onBehalfOf` (see the submit-sightings skill): the exact username of a direct member of the key's
organization, or `public`. A named member, admins and orgAdmins included, then owns the records and
the import as if they had uploaded them, so their collaborators and their organizations' orgAdmins
keep their usual viewing and editing permissions. `public` makes the records readable by anyone and editable by any logged-in user.

If the trade fails with 401, the `error` message says why:

| Message | What it means and what to do |
|---|---|
| `"invalid service key"` | The key is wrong or mistyped. Ask the operator to check the configured key. |
| `"service key expired"` | The key has run out. Ask the operator for a new key from their organization's admin or a Wildbook admin. |
| `"service key revoked"` | The key was canceled on purpose. Stop; do not look for a way around it. |
| `"service key unavailable; contact your Wildbook administrator"` | The key's account is not usable right now, or the person whose access the key reads with has left the organization. Tell the operator to contact their Wildbook administrator. |

In all four cases, stop and report to the operator. Do not retry in a loop. Any other failure when
trading the key (400, 500, 503) is the same: stop and report, and do not retry in a loop.

## Endpoints

### Search — `POST /api/v3/search/{index}`
`{index}` is one of: `encounter`, `individual`, `annotation`. (`occurrence` and `media_asset` return
`403` for token callers.) Body is an OpenSearch query, e.g.:
```json
{ "query": { "term": { "taxonomy": "Salamandra salamandra" } } }
```
Pagination via `?from=&size=` query params; total hits in the `X-Wildbook-Total-Hits` response header.
Non-admin `individual` search may only query/sort identity fields. Scripted queries and cross-index
term lookups are rejected.

**What `annotation` search covers.** The `annotation` index holds only annotations that are ready for
photo-matching — ones that have been through animal detection or otherwise carry a matching
fingerprint. A plain whole-photo entry for a picture that has not yet been through detection is **not**
in this index, so it will not appear in `annotation` search results, counts, or aggregations. To see
every photo on an encounter — including not-yet-detected ones — search `encounter` instead: each
encounter result lists all of its photos with image URLs (`mediaAssets[].url`).

**Counting with aggregations.** A single bounded `terms` aggregation is supported — e.g. to count
records per location without paging them all:
```json
{ "query": { "term": { "taxonomy": "Equus quagga" } },
  "aggs": { "byLoc": { "terms": { "field": "encounterLocationId", "size": 1000 } } } }
```
The response includes an `aggregations` object alongside `hits`. Rules (anything else → **400**, never a
silent empty result):
- exactly one **`terms`** aggregation per name — no sub-aggregations, no other aggregation type
  (`cardinality`, `date_histogram`, scripted, pipeline, `global`/`filter`/`nested` wrappers, …);
- `terms` may set only `field` (required) and integer `size` (1–1000); no `script`/`include`/`order`/etc.;
- `field` must be one of the allow-listed keyword fields — **encounter**: `locationId`, `taxonomy`,
  `country`, `lifeStage`; **annotation**: `viewpoint`, `iaClass`, `encounterLocationId`,
  `encounterTaxonomy`; **individual** (admin): `taxonomy`, `sex`;
- the only other top-level body key allowed with an aggregation is `query`. For counts only, request
  `?size=0` (URL param) so no hits are returned. Counts are access-controlled to your account, exactly
  like `hits`.

**Response shape (important):** the body is a *flat* envelope — `{ "hits": [ {…document fields…}, … ] }`
— where each element is the document's fields directly. It is **not** the standard OpenSearch
`{"hits":{"hits":[{"_source":…}]}}` shape, and the hit total lives only in the `X-Wildbook-Total-Hits`
header, never in the body.

For a scored shortlist from one catalog photo, use [similarity by annotation ID](#similarity-by-annotation-id)
when the scope fits. The general search below can work across larger catalogs, with limits on recall.
Each token kNN page searches the current index. Changes between requests can repeat or skip hits.

**Nearest-neighbour (`knn`) search on `annotation`.** A `knn` clause against an embedding vector field is
accepted, so you can ask "which catalog photos look most like this one?" directly instead of paging
the catalog and comparing every pair yourself. `embeddings` is a **nested** field, so the `knn` must
sit inside a `nested` query:
```json
{ "query": { "bool": {
    "must": [ { "nested": { "path": "embeddings", "query": {
        "knn": { "embeddings.vector": {
            "vector": [ /* the query photo's stored vector */ ], "k": 200,
            "filter": { "term": { "embeddings.methodVersion": "<version>" } } } } } } } ],
    "filter": [ { "term": { "matchAgainst": true } } ] } },
  "_source": { "excludes": ["embeddings.vector", "embeddings.vector_1536"] } }
```
Five things to know before relying on it:

- **Query the vector field that matches the model's length.** Each embedding stores its numbers in
  exactly one field, chosen by vector length: `embeddings.vector` holds 2152-number vectors (the
  EfficientNet MiewID models, e.g. `msv4.1`, `msv5`) and `embeddings.vector_1536` holds 1536-number
  vectors (the DINOv3 model, `msv5-dinov3`). Read the query photo's vector from whichever of the two
  its embedding carries, send the `knn` against that same field, and filter on the same
  `methodVersion` inside the `knn` clause's own `filter` (see the last point below). A vector sent against the other field fails the whole request (currently a `500`
  with `"error": "query failed"`, the same response as other query failures). Before retrying a
  failed `knn`, check that the vector's length matches the field (2152 for `embeddings.vector`, 1536
  for `embeddings.vector_1536`); if it does not, fix the field instead of retrying.
  Vectors from different models are not comparable even when their lengths agree, so never mix
  `methodVersion`s in one similarity calculation.

- **The `nested` wrapper is mandatory and its absence fails silently.** A plain
  `{"term": {"embeddings.methodVersion": "…"}}` in the outer query matches **zero** documents and
  still returns `200 OK` — it reads as "no annotations use that model version" rather than as a
  mistake. Wrap every `embeddings.*` condition in `{"nested": {"path": "embeddings", …}}`. Sanity-check
  any new embeddings query by confirming that a bare `exists` on the same field returns a plausible
  count.
- **There is no `_score`.** The flat envelope carries document fields only, so ranking reaches you as
  the *order* of `hits`, never as a number. If you need an actual similarity value — to threshold on,
  to report, or to compare across queries — fetch the candidates' vectors and compute it yourself.
  MiewID vectors are L2-normalised, so cosine similarity is just the dot product.
- **Exclude `embeddings.vector` and `embeddings.vector_1536` from `_source` whenever you do not need
  the numbers.** Serialising thousands of floats per embedding dominates the response: a kNN that answers in seconds without the
  vectors can take a minute with them. When you do need vectors, fetch them in batches by id
  (`{"terms": {"id": [...]}}`, ~40 per call) rather than one at a time — per-request overhead, not
  payload size, is the cost that matters.
- **Put `methodVersion` inside the `knn` clause's `filter`, as in the example.** That filter applies
  while the `k` nearest are chosen, so another model's vectors (same length, same field) cannot take
  the slots. Anywhere else, including beside the `knn`, it only removes hits afterwards and can leave
  few or none. In this example `matchAgainst` stays in the outer `bool.filter`, and Wildbook adds its
  permission filter for a non-admin key outside the `knn` too, so both remove hits from the `k`
  already chosen. Ask for a `k` comfortably larger than the number of results you need. An empty
  result does not prove that no similar photo you can see exists.

Be considerate with volume. An instance whose vector index has no approximate-search structure
answers every kNN with an exact scan of all stored vectors — seconds of CPU per query, and
substantially slower while that instance is busy ingesting. A few hundred queries is reasonable; a
sweep of many thousands is not, and belongs in a Wildbook-side identification run instead.

### Similarity by annotation ID

Send `POST /api/v3/similarity` with a **Read data** bearer token and a JSON object.

```json
{"annotationId":"photo-id","methodVersion":"msv5-dinov3","locationId":"reef","k":10}
```

Only `annotationId` is required. The photo must be visible and have a known encounter,
taxonomy and viewpoint. Use `method` and/or `methodVersion` to select one versioned
model if the photo has more than one. Wildbook chooses the vector field. For repeated
extractions of the same model it takes the newest query embedding, breaking timestamp
ties by greatest embedding ID. A candidate's best score for that model counts once.
No vectors or search queries need to be sent or saved.

Candidates must be visible, marked `matchAgainst`, from a different encounter, and match
the photo's taxonomy, viewpoint, model, version and vector length. Optional `locationId`,
`projectId` and `candidateIds` (1–2,000 IDs) further restrict the candidates. These
options apply together and do not restrict the query photo. A location ID matches
exactly and excludes child locations. The body limit is 128 KiB.

Wildbook scores **at most 2,000 eligible annotations** exactly, before picking the first
`k` (1–100, default 20). A larger scope returns `422`. Narrow it or use a Wildbook
identification run. A successful response looks like this.

```json
{"annotationId":"photo-id","method":"miewid","methodVersion":"msv5-dinov3","candidateCount":1,"neighbors":[{"id":"other-photo","cosineSimilarity":0.82}]}
```

`candidateCount` counts eligible annotations scored, including those outside the first
`k`. Results are sorted by decreasing cosine similarity (−1 to 1), then ID. The score
measures visual similarity. It does not give the probability that two photos show the
same animal. Resolve the returned IDs with `media/resolve` to inspect the photos together.
An empty list applies only to the selected scope in the current index.

- `404` means the query photo is unavailable. Missing, inaccessible and unindexed IDs respond alike.
- `422` can also mean missing photo metadata, no usable versioned embedding, or an
  ambiguous selection. Check the error before changing the scope.
- `429` means the token search limit is busy. Honor `Retry-After`. Direct and replayed
  annotation searches with `knn`, `script_score` or `wrapper` share this limit.
- `503` means the lookup could not complete. Do not treat this as zero matches.

### Media resolve — `POST /api/v3/media/resolve`
Resolve up to 100 annotation IDs you are allowed to see into displayable image references:
```json
{ "annotationIds": ["<uuid>", "<uuid>"] }
```
Returns an array with **one entry per unique requested ID** (duplicate IDs collapse to one), each
carrying a `status`:
- `identified` — resolved; full image reference present **and** assigned to a named animal
  (`individualId` set).
- `unidentified` — resolved; full image reference present but **not yet assigned** to a named animal
  (`individualId` is `null`). This is a legitimate state, not an error.
- `no_image` — the annotation is visible to you and exists, but has no displayable image to return.
- `unavailable` — the ID is not visible to your account **or** does not exist. These two are
  deliberately reported the same way and the response never reveals which (no existence oracle).
- `error` — a transient failure while resolving this one ID; the rest of the batch is unaffected, so
  **retry just this ID** (with backoff). Distinct from `unavailable`, which you should not retry.

A resolved entry (`identified`/`unidentified`) has the shape `{ id, status, imageUrl, imageWidth,
imageHeight, bbox: [x,y,w,h], theta, viewpoint, encounterId, individualId, methodVersion }`; the others
are just `{ id, status }`. **Branch on `status`: only `identified` and `unidentified` entries carry an
`imageUrl`** — skip image handling for `no_image`/`unavailable`, and retry `error` entries. For an
entry that has an image: the `bbox` is in the `imageWidth`×`imageHeight` coordinate space; **fetch
`imageUrl`, read its real pixel dimensions, and scale `bbox` by `realW/imageWidth`, `realH/imageHeight`
before cropping** (usually a no-op).

**Which IDs resolve to an image.** `media/resolve` can only return an image for an annotation that is
in the `annotation` index — that is, a match-ready annotation (see *What `annotation` search covers*
above). If you pass the ID of a plain whole-photo entry (a picture that has not been through
detection), it comes back `unavailable` — the same status as an ID you are not allowed to see. That
does **not** mean the photo is out of reach: read the whole-photo URL directly from the encounter
result's `mediaAssets[].url`. Use `media/resolve` for detected annotation crops, and `search/encounter`
for an encounter's complete photo list.

## OpenSearch schema (token-exposed fields)
Key indices and fields:
- **encounter** — `id`, `taxonomy`, `locationId`/`locationName`, `date`/`dateMillis`, `individualId`,
  `individualDisplayName`, `sex`, `lifeStage`, `livingStatus`, `country`, `behavior`,
  `assignedUsername`, `dateSubmitted`, `mediaAssets[].uuid`, `mediaAssets[].mimeTypeMajor`
  (`image`, `video`, ...), `mediaAssets[].url`, `version` (last recorded edit stamp — see *Knowing
  when a record changed* below), ...
  - `id` identifies the encounter. Its `occurrenceId`, when present, identifies the linked sighting.
    Several encounters may share one sighting. A missing ID gives no evidence of a distinct sighting.
  - `assignedUsername` is the account the encounter is assigned to. Searches on it ignore case and
    accents, so check the returned values for an exact match.
  - `dateSubmitted` is when the encounter was added to Wildbook. Use `date` and
    `dateMillis` for the observation date.
  - A year-only or month-only encounter normally has `dateMillis` but no `date`. Only its year can be
    trusted.
- **individual** — `id`, `displayName`, `names`/`nameMap`, `sex`, `taxonomy`, `timeOfBirth`/`timeOfDeath`.
- **annotation** — `id`, `encounterId`, `viewpoint`, `iaClass`, `matchAgainst`, `mediaAssetId`, and
  `embeddings` (a **nested** field with one entry per model, each holding `method`, `methodVersion`,
  and the MiewID vector in either `vector` (2152 numbers) or `vector_1536` (1536 numbers, DINOv3);
  querying any of them requires a `nested` wrapper — see *Nearest-neighbour search* above, and note
  that forgetting it returns zero hits rather than an error). The parent sighting's date is copied
  onto the annotation as `encounterDateMillis` (epoch milliseconds; absent when the sighting has no
  date), so time-based analyses need no second lookup; for the full `date` string, look the
  `encounterId`s up in the encounter index (a `terms` query). Indexed vectors in both fields are
  **L2-normalised** (unit length), so cosine similarity between two of them is just their dot product.

Access-control fields exist server-side but are **never** returned.

### Knowing when a record changed

Every stamped `encounter` document carries `version`: the encounter's **last recorded edit stamp**
(the record's `modified` time) as milliseconds since the Unix epoch, for example `1790863407000`.
The API returns the stamp in no other form, so convert `version` yourself for display, as you would
any epoch-millis value derived from the server's clock, and compare it as a number.

`version` is a **best-effort polling aid, not a guaranteed change feed**: independent pages, tied
versions, delayed indexing and one-second stamps can all cause a missed update, so use overlap and
periodic full reconciliation. A sync built on it looks like this:

1. Take a full baseline first (see *Paging and limits* for the ceiling and how to split a large
   catalogue).
2. On each poll, sweep a `range` on `version` from `highWaterMark - overlapMillis` — choose the
   overlap to cover your install's indexing delays; no finite overlap guarantees completeness —
   oldest first with `?sort=version&sortOrder=asc`, paging with `?from=`/`?size=` until `from` is at
   or past `X-Wildbook-Total-Hits`:

   ```json
   { "query": { "range": { "version": { "gt": 1790863407000 } } } }
   ```

3. Upsert each hit by `id`, even when its `version` is unchanged. Only once the sweep is complete,
   move the mark to the larger of the old mark and the largest `version` you saw (an overlap-only
   sweep must never move it backwards).
4. Re-baseline periodically (nightly or weekly, as your use demands).

If a sweep would exceed the result-window ceiling, add an upper bound (`lte`) and advance in
slices; if a single `version` holds more records than the window (several imported records can
share one stamp), partition that slice by another field such as `locationId`.

Things to know:

- **`indexTimestamp` is not an edit time.** It records when the search index last wrote the
  document, and it moves for reasons that are not edits (a refresh of access lists, a reindex).
  Ignore it.
- The stamp is refreshed by the encounter PATCH API (which the Wildbook web UI uses), by match
  confirmation, and by creation through bulk import — but not by every path: some legacy servlets
  and internal operations (an individual merge re-pointing encounters, for one) save without
  re-stamping, and photo or annotation changes do not consistently refresh it. That is another
  reason to re-baseline.
- A record with no usable stamp has `version: 0`; treat zero as "unknown", not "old".
- `individual` and `annotation` documents carry a `version` of their own — a millisecond-based
  change marker (for annotations it is nudged forward if the clock has not moved).

## Paging and limits

Search results come back a page at a time. Pass `?from=` and `?size=` on the request and walk the
set across calls: `from=0&size=200`, then `from=200&size=200`, and so on. The total number of
matches is in the `X-Wildbook-Total-Hits` response header — read it first.

There is a hard ceiling: `from + size` must stay at or below the index's `max_result_window`,
reported in the `X-Wildbook-Max-Result-Window` response header (**10,000** by default). The API
does not offer `scroll` or `search_after`, so a result set larger than that cannot be fully walked —
narrow your search (species, site, date range) instead. Pages are fetched independently, so a
result set that changes while you page can shift slightly at page boundaries.

To turn annotation IDs into a catalog-animal label and a croppable image, call
`POST /api/v3/media/resolve` with up to **100** annotation IDs per call; it returns `individualId`,
`encounterId`, `viewpoint`, `bbox`, `imageUrl`, and `methodVersion`. The annotation search itself
does not return `individualId`.

For whole-population work that would exceed 10,000 records, split the query into sub-scopes that each
stay under the ceiling and combine the results yourself. For **encounter** searches, split by date
range (`dateMillis`) or site (`locationId`). For **annotation** searches — which carry no date — split
by `viewpoint`, or first fetch the encounter IDs for a date band and then query annotations by those
`encounterId`s. This is the reliable pattern for large catalogues today.

**Transient errors:** retrieving large pages (especially with the heavy embedding `vector`s) is slow,
and under sustained paging the API may intermittently return HTTP `500` (`"query failed"`). These are
transient — retry the same request with a short backoff (e.g. wait 1s, then 2s, then 4s, up to ~4
attempts) before giving up, and pace large sweeps rather than firing requests back-to-back.

## Worked examples

**Find an individual's salamander encounters, then view two annotations:**
1. `POST /api/v3/search/encounter` with `{"query":{"term":{"taxonomy":"Salamandra salamandra"}}}`.
2. Collect annotation IDs (search `annotation`, or via the encounters), then
   `POST /api/v3/media/resolve` with those IDs.
3. For each entry whose `status` is `identified` or `unidentified`, fetch `imageUrl`, scale `bbox`
   to the fetched pixels, crop, and present side-by-side. Skip `no_image`/`unavailable`; retry `error`.

**Comparing embeddings for missed matches:** only compare embeddings within the **same `viewpoint` and
same `methodVersion`** — different viewpoints/versions live in different latent spaces and are not
directly comparable. Calibrate similarity against known same-individual pairs before trusting a score.
Similarity baselines are **species-specific** — e.g. same-individual cosine similarity runs around
~0.50 for whale sharks but ~0.35 for grey nurse sharks — so calibrate per species and never reuse a
threshold across species. Similarity also **decays as the time between two sightings grows**; when
judging a match or measuring reliability, factor in the elapsed time between the photos being compared
(join via `encounterId` to the encounter `dateMillis`).

## References
- **Wildbook documentation** — https://wildbook.docs.wildme.org/ — background on the data model
  (encounters, individuals, annotations, occurrences), taxonomy, and platform concepts. This describes
  the broader Wildbook platform and UI; for anything specific to this read-only token API (endpoints,
  allowed indices, token handling) **this skill is authoritative** where the two differ.
