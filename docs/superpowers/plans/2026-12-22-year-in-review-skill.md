# Year-in-Review Guide Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Publish a `year-in-review` guide that lets an AI assistant build an accurate personal or organization year-end report from the existing Wildbook API.

**Architecture:** The guide is a markdown file served by the existing `AgentSkill` servlet. All calculation happens in the assistant. Java changes are one map entry plus tests.

**Tech Stack:** Markdown, Java 11, JUnit 5, Maven.

**Spec:** `docs/superpowers/specs/2026-12-22-year-in-review-skill-design.md`

## Global Constraints

- Work on `feat/year-in-review-skill`. Never push to `main`.
- One Maven run at a time in this folder. LF line endings.
- No new endpoints; no database, index or access-control changes.
- Outside `## How to do it` and tables, the guide must not contain: embedding, vector, cosine, centroid, cluster, latent, bcubed. Explain what an encounter is. Reserve “linked sightings” for distinct nonblank `occurrenceId` values across all report accounts.
- The guide must not contain internal access field names: publiclyReadable, submitterUserId, submitterUserIds, viewUsers, editUsers.
- Never ask for a password. Usernames are used only to filter searches, confirm the accounts and label the private per-account table.
- Say "new to the records you can access", never "new to the catalog". Never call an organization report complete.
- Public files describe safe behavior only. They do not discuss weaknesses in access control.

**Test commands** (run from the worktree):
- Java changed: `mvn -q -o test -Dtest='AgentSkillTest,AgentSkillContentTest'` (minutes)
- Only markdown changed: `mvn -q -o resources:resources surefire:test -Dtest='AgentSkillTest,AgentSkillContentTest'`

## Review Focus

1. The orgAdmin gives display names or emails instead of usernames: the account shows zero encounters, and the guide asks about it before going on.
2. The token expires partway through: carry on from the same page with a new token, without starting over or double counting.
3. A year or an animal's history is larger than the result window: split the search, never cut it short silently.
4. Two usernames differ only by case or accent: only exact matches are counted.
5. No encounters in the chosen year: say so and offer another year, with no empty report.

## File Structure

| File | Responsibility |
|---|---|
| `src/main/resources/agent-skills/api-reference.md` | API facts: username rule, encounter fields, partial dates |
| `src/main/resources/agent-skills/year-in-review.md` (new) | The guide |
| `src/main/resources/agent-skills/index.md` | Lists the guide; username rule for people |
| `src/main/java/org/ecocean/api/AgentSkill.java` | Registers the name |
| `src/test/java/org/ecocean/api/AgentSkillContentTest.java` | Pins structure and rules |

---

### Task 1: API reference facts

**Files:**
- Modify: `src/main/resources/agent-skills/api-reference.md` (Security section; the **encounter** bullet under "OpenSearch schema")
- Test: `src/test/java/org/ecocean/api/AgentSkillContentTest.java`

**Interfaces:**
- Produces: `static String flat(String md)` in `AgentSkillContentTest`, returning `md` with every run of whitespace replaced by one space. Task 2 uses it.

- [ ] **Step 1: Write the failing test**

```java
static String flat(String md) { return md.replaceAll("\\s+", " "); }

@Test void apiReferenceDocumentsReportFieldsAndUsernameRule() {
    String md = flat(load("/agent-skills/api-reference.md"));
    assertTrue(md.contains("Never ask for, accept, or store the user's Wildbook password."));
    assertTrue(md.contains("Ask for a username only when a skill needs it to find that person's encounters"));
    for (String field : new String[] { "`assignedUsername`", "`dateSubmitted`", "`individualDisplayName`",
            "`mediaAssets[].uuid`", "`mediaAssets[].mimeTypeMajor`" })
        assertTrue(md.contains(field), "documents " + field);
    assertTrue(md.contains("`dateMillis` but no `date`"), "explains partial dates");
}
```

- [ ] **Step 2: Run the "Java changed" command.** Expected: this test fails on the password line; all others pass.

- [ ] **Step 3: Edit `api-reference.md`**

Replace the first Security bullet with:

```markdown
- **Never ask for, accept, or store the user's Wildbook password.** You do not need it. Ask for a
  username only when a skill needs it to find that person's encounters, and use it only for that and to
  label their private results.
```

Extend the **encounter** field bullet with the five fields in the test, and state:
- `occurrenceId` links an encounter to a sighting. Report how many encounters have no usable link.
- `assignedUsername` is the account the encounter is assigned to. Searches on it ignore case and accents, so check returned values for an exact match.
- `dateSubmitted` is when the encounter was added to Wildbook.
- A year-only or month-only encounter normally has `dateMillis` but no `date`. Only its year can be trusted.

- [ ] **Step 4: Run the "Only markdown changed" command.** Expected: PASS.

- [ ] **Step 5: Commit** both files: `docs(agent-skills): document report fields and the username rule`

---

### Task 2: The guide, its registration and its index entry

**Files:**
- Create: `src/main/resources/agent-skills/year-in-review.md`
- Modify: `src/main/java/org/ecocean/api/AgentSkill.java` (static map)
- Modify: `src/main/resources/agent-skills/index.md`
- Test: `src/test/java/org/ecocean/api/AgentSkillContentTest.java`

**Interfaces:**
- Consumes: `flat(String)` from Task 1; existing `assertSkillStructure(String)`.
- Produces: `GET /api/v3/agent-skill/year-in-review`.

- [ ] **Step 1: Write the failing tests**

In `catalog_files_and_index_do_not_drift`, add `keys.remove("year-in-review");` beside the other removals. It is a reporting guide, not one of the four analytical ones. Assert there that the map contains the key. Then add:

```java
@Test void index_lists_year_in_review() {
    String index = flat(load("/agent-skills/index.md"));
    assertTrue(index.contains("## Tell your story"));
    assertTrue(index.contains("/api/v3/agent-skill/year-in-review"));
    assertTrue(index.contains("never your password"));
    assertFalse(index.contains("never your username or password"));
}

@Test void year_in_review_states_its_rules() {
    assertSkillStructure("year-in-review");
    String md = flat(load("/agent-skills/year-in-review.md"));
    for (String rule : new String[] {
            "new to the records you can access",
            "exact match",
            "distinct encounter days",
            "can't tell",
            "Read data with my access",
            "direct members",
            "based on the records this token can see",
            "same page",
            "X-Wildbook-Max-Result-Window",
            "zero encounters",
            "no encounters in that year",
            "confirm they may share",
            "never ask the person to paste a service key",
            "Never include coordinates" })
        assertTrue(md.contains(rule), "guide must state: " + rule);
    assertFalse(md.contains("new to the catalog"));
}

@Test void year_in_review_search_example_is_valid() {
    String md = load("/agent-skills/year-in-review.md");
    int start = md.indexOf("```json") + 7;
    org.json.JSONObject body = new org.json.JSONObject(md.substring(start, md.indexOf("```", start)));
    assertFalse(body.has("sort"), "sort is a URL parameter");
    assertTrue(md.contains("sort=id"));
    assertFalse(body.getJSONObject("_source").has("includes"));
    java.util.List<Object> excludes = body.getJSONObject("_source").getJSONArray("excludes").toList();
    for (String f : new String[] { "locationGeoPoint", "occurrenceLocationGeoPoint", "verbatimLocality",
            "individual*Encounter*", "mediaAssets.annotations", "importTaskCreatorId", "dynamicProperties" })
        assertTrue(excludes.contains(f), "excludes " + f);
    org.json.JSONArray filter = body.getJSONObject("query").getJSONObject("bool").getJSONArray("filter");
    assertTrue(filter.getJSONObject(0).getJSONObject("term").has("assignedUsername"));
    assertTrue(filter.getJSONObject(1).getJSONObject("range").has("dateMillis"));
}
```

- [ ] **Step 2: Run the "Java changed" command.** Expected: the three new tests and the catalog test fail; all others pass.

- [ ] **Step 3: Register the guide.** Add `m.put("year-in-review", "year-in-review.md");` to the static map in `AgentSkill.java`.

- [ ] **Step 4: Update `index.md`**

- Replace "paste **only that token** to your assistant — never your username or password." with "paste **only that token** to your assistant — never your password. A tool may ask for your username so it can find your encounters."
- Change "in two ways: **check and tidy** the catalog you already have, and **get new sightings into** it" to three ways, adding "**tell your story** with a year-end report". Keep the line wrapping tidy.
- Before "## Submit sightings directly", add `## Tell your story (read-only)` with a one-row table in the same columns. Use this when you want to: "get a year-end report on the animals you recorded, for yourself or, if you are an organization admin, for your organization".

- [ ] **Step 5: Write `year-in-review.md`**

Frontmatter `name: year-in-review` and a one-line description in the person's words. Use the six headings from `REQUIRED_SECTIONS`, in order. Aim for 900 to 1,400 words. The spec is the source for every rule and definition; carry them over without changing their meaning.

| Section | Must cover (spec section) |
|---|---|
| When to use this | "What did my year look like?", "make a year-end summary for our organization" |
| What it does, in plain terms | Both report types; read-only; private first, shareable only on request |
| What you'll need | Token or service key, Wildbook address, exact username, year; for organizations, its name and the members' exact usernames from Wildbook's user list |
| How to do it | Choosing the report type, service key questions, the searches, collecting every page, organization reports, date rules (How the assistant gets the data) |
| How to report results | Highlights table, researcher extras, private per-account table, HTML output, shareable rules (Statistics, Output) |
| Cautions | Effort is not population; hidden records; account limits; organization limits |

Include exactly one `json` block, the body for the yearly search, sent to `POST /api/v3/search/encounter?from=0&size=200&sort=id`:

```json
{ "query": { "bool": { "filter": [
    { "term": { "assignedUsername": "<username>" } },
    { "range": { "dateMillis": { "gte": 1767225600000, "lt": 1798761600000 } } } ] } },
  "_source": { "excludes": [ "locationGeoPoint", "occurrenceLocationGeoPoint", "verbatimLocality",
    "submitters", "photographers", "informOthers", "individual*Encounter*", "individualTimeOf*",
    "importTaskCreatorId", "importTaskSourceName", "occurrenceRemarks", "occurrenceComments",
    "dynamicProperties", "mediaAssets.annotations", "mediaAssets.userFilename" ] } }
```

Those two numbers are the start of 2026 and of 2027 in UTC. Tell the assistant to calculate them for the chosen year, to use `excludes` rather than a list of wanted fields, and to send the same `_source` with every search.

For service keys, point to "Using an organization service key" in **api-reference** and do not repeat it. Add only the two questions from the spec, that the key stays in the secret store, and that collection carries on from the same page after a new token. Also cover the five Review Focus cases.

- [ ] **Step 6: Run the "Java changed" command.** Expected: PASS.

- [ ] **Step 7: Read the guide against the spec's Statistics, data and Output sections.** Every statistic, date rule and sharing rule is present with the same meaning. Fix gaps and re-run.

- [ ] **Step 8: Commit** the four files: `feat(agent-skills): add year-in-review guide`

---

### Task 3: Check against a live Wildbook

No deploy is needed: the API already exists, so an assistant can follow the new file directly. **The maintainer supplies** the tokens, the service key and the database access. Keep them out of files, logs and commits. Send only read requests.

**Files:**
- Modify if a check fails: `year-in-review.md` and its tests

- [ ] **Step 1: Search shape.** Send the yearly search with a normal user's token. Expected: 200, `access` is `full` on that user's encounters, the excluded fields are absent, and `X-Wildbook-Total-Hits` equals the number of distinct `id`s collected. After keeping exact username matches, the ids equal the user's SQL list for the year.
- [ ] **Step 2: Personal report.** A fresh assistant session gets only the guide and the token. Each highlight matches SQL limited to the same accessible records.
- [ ] Check the linked sighting count with two encounters from different members at one sighting and an encounter without a link. Expect three encounters, one linked sighting, and one encounter without a sighting ID.
- [ ] **Step 3: Organization report** as an orgAdmin, including a member with private encounters, a member with none, one in two organizations, one who joined recently and one who left. The note about recent membership changes appears. Totals match SQL for the confirmed accounts.
- [ ] **Step 4: Service key** made with "Read data with my access": same totals as Step 3, including after a second token. Then say the key was made without it: the guide declines and suggests the alternatives.
- [ ] **Step 5: Ordinary member** asks for an organization report and says they are not an orgAdmin: the guide offers a personal report.
- [ ] **Step 6: Shareable version.** No coordinates, account names, other people's names, record IDs, filenames, photo addresses or photo metadata; history-based highlights only after confirmation.
- [ ] **Step 7: Difficult cases** from the spec's "Checks before release", item 3. List any that the chosen Wildbook has no data for; do not report them as passed.
- [ ] **Step 8: Every Wildbook to be emailed.** With a token for each, the `assignedUsername` search returns all of a test user's encounters. List any not checked.
- [ ] **Step 9: Commit fixes,** then run `mvn clean install` once, which is what CI checks.

Open the pull request only when the maintainer asks: milestone 11.1, reviewer naknomum, Codex credited.
