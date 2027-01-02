# Receiving observations from Wildbook Mobile

This opt-in pilot uses the [v3 submission worker](pilot-runbook.md) and the existing
`api-submission` role. Each included animal becomes an `unapproved` Encounter.
The submitter is the authenticated human's canonical Wildbook username.
From import onward the ordinary site rules apply to state changes, matching,
access, individual profiles and pack exports. There is no additional approval
step or mobile-specific database migration.

| The phone decision | What Wildbook saves |
|---|---|
| Verified pack ID with a current, editable profile | A link to the individual |
| Verified pack ID without a current, editable profile | An unassigned Encounter with the proposed pack ID in researcher comments |
| Explicitly unidentified | An unassigned Encounter with no proposed ID |

The worker checks edit access **before adding any Encounters**, using the
existing permissions on that individual's profile. Site admins qualify.
For other users, at least one existing Encounter must belong to them or
have an edit collaboration with them. This includes an organization
administrator's edit access to members of the same organization. View,
public or location access alone does not suffice. The decision is made at
import. If the profile was deleted or merged away, Wildbook saves the
same proposal as it would for a profile the submitter cannot edit. It
never redirects the link to the surviving individual.

A proposal includes the name from the published pack when available, the
public `wb-…` ID, and the release UUID. If the name is missing or ambiguous,
an authorized site operator can look up the key in `mobileMembers` in
`<mobilePackWorkDir>/<release UUID>.json`. Keep that file private.
Wildbook appends the proposal even when optional notes are off. A proposal
makes no change to the individual's profile. Invalid release or member
references still fail. A species mismatch on an editable profile also
fails the import.

**Unapproved does not mean private.** Check ordinary record and media access
before authorizing submissions. A linked Encounter can affect matching,
profile traits and future permissions immediately. Ownership of the linked
Encounter can confer edit rights even if the original collaboration later
ends. A future pack can include eligible unapproved evidence. Pack export
still requires its usual authorization. All animals share the full image,
even those the user skips.

## Prepare one staging installation

1. Use a single Tomcat JVM, PostgreSQL and the root web context (`context0`).
   The app build must explicitly trust this Wildbook origin. Route the browser
   login, callback and API to the same JVM. One-time grants live in memory.
2. Back up the database, private publishing jobs, staging files and asset
   store. Test restore and bring the ordinary v3 submission schema up to
   date per the [pilot runbook](pilot-runbook.md). Deploy the server and
   rebuilt React UI with mobile writes disabled.
3. Keep the existing pack publishing configuration in `commonConfiguration.properties`.
   `mobilePackInstanceUrl` must be the lowercase HTTPS origin, with no port, path or
   trailing slash. `mobilePackWorkDir` must be private and persistent. Use a
   separate private `submissions.stagingDirectory` outside all web and asset roots.
4. In private `apiAccessKeys.properties` keep the existing v3 RSA JWT signing
   and verification keys. Add the mobile settings below. Generate a lowercase
   UUID once with `uuidgen | tr '[:upper:]' '[:lower:]'`. Pin it to this
   installation and database. Never reuse that ID or those signing keys on a clone.
   ```properties
   mobileSubmissions.installationId=<permanent-installation-uuid>
   mobileSubmissions.enabled=false
   mobileSubmissions.releases=
   ```
   Installation IDs are public. Changing the ID or origin breaks ownership
   checks for outstanding uploads. Plan how to drain and reconcile work before
   changing either. Isolate a restored snapshot from traffic until its
   reservations have been reconciled with later uploads.
5. Tomcat must see a secure request, the canonical server name and port 443.
   If TLS terminates at a proxy, trust only that proxy and discard client
   overrides of forwarded headers. Keep request bodies, tokens, query strings
   and redirect headers out of logs. Confirm that `GET /api/v3/mobile-auth` returns JSON
   with `mobileProtocol=1`, the expected `instanceUrl` and `installationId`
   and `stateAtImport=unapproved`. This check works with mobile writes disabled.
6. Serve both app association files as public HTTPS JSON on **this Wildbook**
   with no redirects, login page or wildcard IDs. Preserve any unrelated
   associations. The pack registry has its own QR link configuration.
   - `/.well-known/apple-app-site-association` must list the signed
     `<app-ID-prefix>.<bundle-ID>` in `webcredentials.apps`. The app needs a
     `webcredentials:<wildbook-host>` entitlement.
   - `/.well-known/assetlinks.json` must grant
     `delegate_permission/common.handle_all_urls` to the installed Android
     package and its release signing certificate SHA-256 fingerprint.
   - Test [Apple's HTTPS authentication callback](https://developer.apple.com/documentation/authenticationservices/aswebauthenticationsession/callback/https%28host%3Apath%3A%29)
     and [Chrome Auth Tab](https://developer.chrome.com/docs/android/custom-tabs/guide-auth-tab)
     on signed builds. The fixed path is `/wildbook-mobile/return`. Do not enable
     a custom scheme or insecure browser fallback.
7. In Encounter Search, publish or update a pack on this build. On the ready
   screen open **Server setup details** and copy **Release ID for mobile uploads**.
   Enter this UUID in `mobileSubmissions.releases`. Separate multiple releases
   with commas. Never put a short code or `pk-` pack ID in this setting.
   Authorize each update separately. Keep the private `<release UUID>.json`
   job while it may be used. The file contains sensitive individual IDs. Only
   ready releases with matching origin, pack ID, version and ZIP digest qualify.
   Wildbook keeps `mobileMembers` and a snapshot of the public names
   (`mobileNames`) in the private job, outside the archive and receipts.
   Older authorized releases without that lookup only allow explicitly
   unidentified animals. Updating a pack leaves earlier captures on their
   original version.
8. In the context0 user editor grant **api-submission** to an individual
   human account. This is the same grant used by integrations. It confers no
   additional profile permissions. Even an admin needs the grant. No
   separate researcher role is required to submit.
9. Check `submissions.enabled`, `submissions.commitEnabled` and
   `submissions.workerEnabled`. All must be true for import. They affect
   other clients too. Restart after first enabling the worker. Set
   `mobileSubmissions.enabled=true` for the pilot only when the other checks
   pass. If settings are cached by the deployment, restart and verify access
   again on the phone.

## What crosses the network

- `/wildbook-mobile/authorize` uses the existing Shiro browser session and
  explicit consent. Wildbook login must preserve the original request URL.
  The S256 PKCE code is single use, expires after 90 seconds and returns
  in the URL fragment. `POST /api/v3/mobile-auth` exchanges it for a
  mobile-only bearer token valid for up to 30 minutes. Passwords and
  integration credentials never go into the app or the pack service.
- All paths below are relative to `/api/v3/mobile-submissions`.
  The mobile token is bound to the installation and origin. A signed-in human
  without the role can check their own status but cannot write. A newly
  granted writer may have to sign in again. Mobile routes have no admin
  override. Ordinary v3 credentials cannot read or edit mobile drafts.
- `GET /capabilities` reports the account, grant, admission state and limits.
  The phone separately reads public site locations from `/api/v3/site-settings`
  without a token. `GET /release` resolves the exact pack reference and indicates
  whether links are possible. `POST` to the collection reserves immutable
  JSON with an `Idempotency-Key`. It carries the reviewed site, account and
  pack, observation UUID, date, optional time and offset, location ID,
  optional coordinates and plain-text notes, JPEG digest and the selected
  boxes, sex and identity decisions. `clientRowId` identifies each animal.
  The worker uses local date and time fields. The offset and decision evidence
  remain in the submission.
- `POST /{id}/files` uploads the single, re-encoded full-frame `photo.jpg`
  as multipart `file`. `POST /{id}/validate` and `POST /{id}/commit` use
  the current revision in `If-Match`. Commit also requires the validation ID
  and its own `Idempotency-Key`. The phone checks normalized rows before
  accepting them. `requestSha256` binds the exact UTF-8 body to retries.
  `mobileDigest` binds the server's canonical envelope to validation.
- Acceptance means queued. Mobile `operationId` is an opaque UUID that
  stays the same across retries and status reads. For jobs accepted on
  earlier builds, the submission UUID serves as the operation UUID.
  `GET /{id}` and `GET /{id}/results` confirm
  import and return only currently visible receipts. The import transaction
  verifies the role, account, release and profile permissions again. Each
  visible receipt includes `linked` and `proposed`. Only a link sets `linked`.
  Only a comment-only suggestion sets `proposed`. Both are false for an
  explicitly unidentified animal. Earlier receipts can omit `proposed`.
  These decisions describe the import and will not reflect later edits.
  The worker
  groups Encounters in `wbm-<observationId>` and associates the image with
  each annotation. There is no automatic AI rerun. A name, a candidate
  score or a provisional FIELD ID cannot create a Wildbook identity.
- `GET /lookup` resolves an uncertain create. `POST /withdraw` can reserve
  a cancellation without the photo or animal data. `DELETE /{id}` cancels
  an editable draft. Keep the reservation, including cancelled markers, for
  duplicate prevention. A single successor can follow a cancelled, expired
  or conclusively failed draft, even if the empty failed import task was
  deleted. A missing task alone never authorizes a new attempt. Queued,
  importing and uncertain work cannot be reset from the phone.

## Verify on the site

1. Sign in as a user without the grant. Check that the role warning appears
   and a submission is blocked. Confirm the grant, recheck access and renew
   the session if prompted. Decline consent, switch accounts and lock the app.
   A different person must not resume the original account's submission.
2. Install the authorized pack, photograph or import an approved test image,
   and review one confirmed ID and one unidentified animal. Select a site
   location and explicitly choose whether to share GPS and notes. Check all
   values and the destination before submitting. Interrupt the connection,
   resume and confirm exactly one Encounter per included animal.
3. Check each Encounter's submitter, initial state, date, sex, comments,
   coordinates, photo, box, occurrence and ID. Verify the ordinary site
   permissions and state controls, including what anonymous users can see.
4. Test with an account that has the role but cannot edit a selected
   individual's profile. Leave notes off. Check for an unassigned,
   `unapproved` Encounter, the proposed ID in its comments and the
   comment-only receipt on the phone. Check the profile stayed unchanged.
   Repeat with a pack member merged away after queueing. Expect the same
   kind of proposal. A reviewer can resolve it in the usual Wildbook editor.
5. Check the Encounter itself if a linked individual's cached encounter list
   lags. Import evicts the local inverse list after commit, including a lost
   acknowledgement. Concurrent readers can still hold stale copies. Inspect
   the committed foreign key and submission result before considering a retry.

## Stop admissions and reconcile

Disable `mobileSubmissions.enabled` to stop mobile writes. Removing a release
blocks further import of that version. Both admission and execution recheck
eligibility. Neither switch reverses an in-flight commit. Preserve the signing
configuration for owner status lookups. Drain and reconcile pending jobs
before rolling back. Earlier server builds cannot resume mobile uploads.

The shared limits are 20 active drafts and 20 new reservations per account in
a rolling 24 hours. Cancelling does not restore the daily allowance. Pending
jobs, including `needs_reconciliation`, can block another job for that owner.
Staging retention and the stale-claim timeout follow the [pilot runbook](pilot-runbook.md).
Staging cleanup is separate from reservation, evidence and asset retention.

When a mobile check temporarily fails before any files or records are written,
the worker rolls back, waits and repeats the checks in a fresh transaction.
It retries at most twice, after 250 ms and 1 s. The status stays `importing`
throughout. Disabling mobile writes stops the import. If the checks keep
timing out, the worker records a definite failure. Review and resubmit
the same observation from Uploads once the problem is resolved. The worker
never automatically retries a write or a commit with an uncertain outcome.

For `needs_reconciliation` or a missing receipt, start with the original
reference shown in Uploads. Do not delete the observation, start it under
another account or requeue it.

1. A missing receipt can mean lost view access. Recheck the same account and
   site first. If unresolved, record the installation, submission and
   operation IDs in a restricted operator ticket. Pause commit admission
   and stop workers before repair. Back up the database and files.
2. In a fresh database session use the submission ID to find the reserved
   ImportTask through `Submission.getJobId()`. Check the context,
   owner, batch, task, result rows and corresponding Encounters,
   occurrence, annotations and assets. Inspect private staging and files
   copied under the reserved task too. Do not paste payloads in a ticket.
3. A committed `imported` result wins. Repair visibility or secondary work
   separately. An empty task, empty result or absent occurrence alone does
   **not** prove rollback. Keep partial or ambiguous outcomes quarantined.
4. Only after independent proof of rollback and accounting for file effects
   should a site operator prepare a reviewed one-off repair. In a fresh
   transaction acquire the same advisory lock as the worker via
   `SubmissionStore.lock(sh, "submission:" + id)`. Refresh both entities and verify the
   identifiers, both uncertain states, absent result, empty task and absence
   of imported records again. Mark the submission certainly failed through
   `Submission.fail(code, false)` and set the same ImportTask to `failed`
   atomically. Preserve all IDs, completion time and operator evidence.
   Verify the durable state before permitting one successor on the phone.

5. Restore the prior worker and admission settings for all affected clients.
   Check worker startup, outstanding references and the queue. Re-enable
   mobile writes only when the site's recovery checks pass.

There is no public operator retry API. `MobileDraftDbTest` covers lock
timeouts, competing successors after task deletion, a proven rollback,
a failure after copying that stays quarantined and a lost acknowledgement
after commit.
