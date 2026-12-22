---
name: year-in-review
description: Make a year-end report about the animals you recorded, or, for an organization admin, the animals your whole organization recorded.
---

# Year in review

## When to use this
Use this when the person asks things like "what did my year look like?", "how many animals did I
record in 2026?", or "make a year-end summary for our organization."

## What it does, in plain terms
It looks up the year's sightings and turns them into a short report: how many animals were recorded,
which were new, which came back after years away, and which were recorded most often. A **personal
report** covers one account. An **organization report** covers the accounts of an organization's
members, and is for that organization's admins (orgAdmins).

It is read-only: it changes nothing in Wildbook. The report is private to the person. A second
version for sharing is made only if they ask for one.

## What you'll need
Read **api-reference** first (`/api/v3/agent-skill/api-reference`) for how to send the token and read
replies. Then gather:

- The Wildbook's web address, and the year. Use the current calendar year unless told otherwise, and
  mark it "so far" if it has not ended. In January, ask whether they mean the year that just ended.
  Other dates, such as a field season, are fine.
- A **Read data** token, or an organization service key already set up for you. Never ask for a
  password.
- For a personal report: the person's exact username.
- For an organization report: the organization's name and its members' exact usernames, copied from
  Wildbook's user list. Include the organization's service account if it submits sightings.

## How to do it

### 1. Choose the report
With a pasted token, make a personal report. With a service key, make an organization report. The
person can ask for the other kind. Use a service key for a personal report only if it was made with
**Read data with my access** by that person, an orgAdmin of their organization or a site
administrator. Otherwise ask for that person's own Read data token.

Before an organization report, ask whether the person is an orgAdmin of that organization or a site
administrator, or is running the report for one. Wildbook does not tell you. Anyone else would get
partial numbers that look complete, so offer a personal report instead.

With a service key, also ask whether an orgAdmin of that organization, or a site administrator,
created it with **Read data with my access**. If not, or if nobody knows, do not make an
organization report: the key may see only public data and its own submissions. Suggest a new key
made with that option, or the orgAdmin's own token. For a once-a-year report, suggest the token,
because anyone holding such a key can see everything its creator can. Follow *Using an organization
service key* in **api-reference**. The key stays in your secret store; never ask the person to paste
a service key into the chat.

### 2. Find the year's sightings
For each account, send this to `POST /api/v3/search/encounter?from=0&size=200&sort=id`:

```json
{ "query": { "bool": { "filter": [
    { "term": { "assignedUsername": "<username>" } },
    { "range": { "dateMillis": { "gte": 1767225600000, "lt": 1798761600000 } } } ] } },
  "_source": { "excludes": [ "locationGeoPoint", "occurrenceLocationGeoPoint", "verbatimLocality",
    "submitters", "photographers", "informOthers", "individual*Encounter*", "individualTimeOf*",
    "importTaskCreatorId", "importTaskSourceName", "occurrenceRemarks", "occurrenceComments",
    "dynamicProperties", "mediaAssets.annotations", "mediaAssets.userFilename" ] } }
```

The two numbers are the start of 2026 and the start of 2027 in UTC; calculate them for the chosen
year. Send the same `_source` with every search. Do not replace it with a list of wanted fields: that
drops fields the server needs for its access check, and results come back trimmed.

The search ignores case and accents, so "Jose" also finds "José". Keep only sightings whose
`assignedUsername` is an exact match. If others appeared, ask whether one of those is the right account,
and if so use that exact spelling.

### 3. Check the accounts with the person
Show the number of sightings for each account and ask whether it looks right before going on. For an
organization, list the accounts alphabetically, including those with zero sightings. Zero often means
a display name or email address was given instead of a username, so ask. Also ask who joined or left
recently.

If there are no sightings in that year, say so and offer another year. Do not make an empty report.

### 4. Find the rest
- **Last year.** The same search for the year before, for comparison.
- **Accessible history.** Every sighting this token can see of the year's animals, whoever it is
  assigned to: a `terms` filter on `individualId`, up to 100 animals at a time, with no account or
  date filter.
- **Undated sightings.** The same accounts, with `must_not` `exists` on `dateMillis`. Report these as
  an all-time count, outside the year's totals.
- **Older sightings added this year,** only if asked: the same accounts, `dateSubmitted` in the year
  and `dateMillis` before it.

### 5. Collect every page
Page with `from` and `size`, and remove duplicates by `id`. If `X-Wildbook-Total-Hits` is larger than
`X-Wildbook-Max-Result-Window`, split the search by date, plus one search for undated sightings, or
use fewer animals at a time. Never cut a search short without saying so.

For every search, compare the number of different `id`s with the total, before keeping only exact
usernames. If they differ, retry once. If they still differ, or a search cannot be split small
enough, leave out the statistics that depend on it and say why.

If the token expires partway, get a new one and carry on from the same page. With a service key,
trade it again; otherwise ask the person for a fresh token.

### 6. Handle dates with care
- **Partial dates.** A year-only or month-only sighting normally has `dateMillis` but no `date`.
  Trust only its year. It counts in the year's totals and in new vs. seen before, but not in distinct
  sighting days, busiest month or part-year comparisons. If one falls in any year touched by a gap,
  do not report that gap.
- **Field seasons.** For dates other than a calendar year, leave out partial dates from any year the
  period touches, and say how many. If one of those is an animal's only earlier evidence, it is "can't
  tell" for new vs. seen before.
- **Conflicting dates.** If `date` and `dateMillis` give different days, list the sighting for the
  person to check. It still counts in the year's totals, by `dateMillis`, but not in distinct sighting
  days or busiest month. Until it is resolved, its animal is "can't
  tell" for new vs. seen before, cannot win longest gap or known the longest, and is left out of the
  running total.
- **Placeholder dates.** Before naming a longest gap or longest-known animal, look for many sightings
  sharing one old date, such as 2000-01-01. Show the winning dates and ask the person to confirm.
- Work out history only from the sightings you collected, never from ready-made lifetime counts or
  dates.

## How to report results
Speak plainly, and show when the data was collected. Make one self-contained web page (HTML) on the
person's computer, with the highlights, a chart by month and photos of the highlighted animals. Use photos only from the year's sightings
assigned to the report's accounts. Treat all text from Wildbook as plain text, never as code. Send the token only to Wildbook's API, never to a
photo address on another site. Do not publish or send the report yourself.

**Highlights.** Leave out any the data cannot support. Show ties.

| Highlight | What to count |
|---|---|
| Sightings and photos | The year's sightings, and different images in them (non-blank `uuid`, `mimeTypeMajor` of `image`). Say how many files had no recorded type and were not counted. Compare with last year only if it has data. If this year is unfinished, compare the same dates and leave out partial dates. |
| Individual animals | Different `individualId`s in the year's sightings. Sightings with no named animal never count as animals. |
| New vs. seen before | Seen before: at least one accessible sighting dated before the year. New: none, and no undated ones. Otherwise "can't tell", with its own count. |
| Longest gap | Longest time between one of the year's sightings and the same animal's previous accessible sighting. Both need a full `date`. Only a year or more, and only if the animal has no undated sightings. |
| Known the longest | The year's animal with the earliest dated accessible sighting. Compare and give years only; every animal from the earliest year ties. |
| Most often recorded | Most distinct sighting days in the year, so one busy day does not win |
| Species labels and sites | Different `taxonomy` and `locationId` values, ignoring blanks. Say "species labels recorded", because a label can be a genus alone. |
| Busiest month | Month with the most sightings, from full dates only |

**Extras to offer researchers**
- Share of the year's sightings with a named animal, and how many have none.
- Running total of the year's animals by the year each was first recorded. Say that it depends on
  effort, covers only animals seen this year, and how many were left out for conflicting dates.
- Sex and life stage, counted per sighting, with "unknown" shown.
- How many of the year's animals also have sightings assigned to accounts outside the report, as a
  count only. Ignore sightings with no account, a blank one, `public` or `N/A`.
- How many animals were recorded at more than one site, using only the year's sightings.
- Older sightings added this year, separate from the year's activity. They still count in history.

**For an organization,** add a private table of sightings, photos and animals per account, in
alphabetical order. Do not rank people. One animal or photo can count for several accounts, so those
columns can add up to more than the organization's total.

**A version to share.** Make this only when asked, from values and photos the person approves one by
one. Copy nothing else into it from Wildbook. Keep the notes that explain the numbers: the date the data
was collected, "so far", "new to the records you can access" and "based on the records this token can
see".
- For an organization, first ask the orgAdmin to confirm they may share figures drawn from members'
  records, some of which may be private. Without that, do not make it.
- Start with sightings, photos, individual animals and most often recorded.
- New vs. seen before, longest gap, known the longest, the running total and the count shared with
  other accounts can reveal other people's private sightings. For each, say how many of the sightings
  behind it are assigned to accounts outside the report. Include it only if the person can confirm
  they may share it.
- Site names are fine if approved. Give a reminder if a species is threatened. Ask before including
  animal names.
- Never include coordinates, locality descriptions, record IDs, filenames, photo web addresses,
  account names, other people's names or the token.
- Ask the person to check each photo for faces, signs, watermarks and recognizable places, and to
  confirm they have permission to share it. For an organization, first tell the orgAdmin which account
  each photo came from. Embed a copy with hidden details such as GPS removed. If
  you cannot remove them, or the photo has no address, leave it out.

## Cautions
- More sightings does not mean more animals. Never describe a change in sightings as a change in the
  population.
- Say "new to the records you can access". Earlier sightings may exist that this account cannot see.
- The year's totals leave out sightings assigned to accounts outside the report, even if someone in it
  took the photos. Those sightings still count in accessible history.
- An organization report is "based on the records this token can see". Never call it complete.
  Recent membership changes can take time to appear in these counts.
- An organization report covers direct members only, not people who belong only to a sub-organization.
  Someone in two organizations has all their sightings counted in both. Say so in the report.
