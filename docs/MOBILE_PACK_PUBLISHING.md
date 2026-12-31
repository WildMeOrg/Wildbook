# Mobile embedding pack publishing

The Encounter Search export dialog offers mobile publication only to administrators when all publisher settings and a mobile IA profile are configured. Publication is public and requires explicit acknowledgement in the form. It is separate from ordinary downloadable exports.

## When a species or detector is unavailable

Admins can check setup in **Encounter Search → Export → Mobile Packs**. The dialog opens on **Encounter Records**. Select **Mobile Packs** below **Mark Recapture Data** to jump to the publishing form or setup instructions at the bottom. Other users see only the ordinary export sections.

- If publication is unavailable, expand the notice for the site settings to correct. Wildbook shows setting names without their values. Once the site settings are in place, it checks `IA.json`.
- If a species or body region is missing, use **Missing a species or body region?** to see site species with no profile. On first setup this list appears directly. For a subspecies, include the full scientific name in the site's indexed `genusSpecies` settings in `commonConfiguration.properties`. For example, `Giraffa giraffa giraffa` resolves to `Giraffa.giraffa.giraffa._mobile_packs` in `IA.json`. Each profile key must match the saved annotation class. A web detector or a default identification pipeline does not supply a mobile profile.
- **Unavailable profiles** lists incomplete profiles and the missing or invalid fields, such as `mobileDetector.configUrl`. Only profiles that pass the configuration checks can be selected. After correcting the settings, reload the site configuration as needed and reopen Export.

Opening Export checks settings locally. It does not download models, check the publisher token against the registry, or test inference. Wildbook rechecks the selection before queueing. If the selection is no longer available, the dialog refreshes the choices and requires a new public-release acknowledgement. During export, Wildbook checks the embedding model URL and size and verifies the detector files before decoding reference photos or uploading the pack. A failure at this stage identifies the affected file or local cache and produces no new QR code. The server log records the job ID and a reason such as an HTTP status or checksum mismatch.

## Configure Wildbook

In the instance's commonConfiguration.properties override:

```properties
mobilePackServiceUrl=https://packs.example.org
mobilePackInstanceUrl=https://wildbook.example.org
mobilePackWorkDir=/data/private/mobile-pack-jobs
```

The work directory MUST be outside all served web roots and restricted to the Tomcat account. It contains owner-scoped job state, temporary photos and ZIPs, and the verified artifact cache. Provide adequate disk capacity. Normal builds remove temporary assets; inspect/remove abandoned `build-*` directories after process crashes, while no export is running. Job JSON records remain for audit/status; apply an operational retention policy.

Run the publisher on exactly one Wildbook node per database. Job records and the `mobile-packs-<context>` file queue are both node-local, so a second node cannot read jobs accepted by the first; multi-node deployments must keep `mobilePackWorkDir` and the queue directory on the node that serves the export dialog.

In the private data-directory `apiAccessKeys.properties` override:

```properties
mobilePackPublisherToken=<instance-specific-secret>
```

The Azure registry must register the corresponding token hash and exactly matching `mobilePackInstanceUrl`. No Azure SDK or storage account keys are required in Wildbook.

## Check the deployed endpoint

Check the deployed `WEB-INF/web.xml` for both the `MobilePackExport` servlet mapping and the Shiro rule `/api/v3/mobile-packs = authc, roles[admin]`. The WAR can contain the descriptor even though `pom.xml` lists it under `packagingExcludes`. A site's installation process can also replace it. Preserve site overrides and merge both entries where needed.

If the mobile section is entirely absent, verify that the current frontend is installed and that an admin session receives JSON from `GET /api/v3/mobile-packs`. The dialog cannot show setup guidance if the endpoint is unavailable or access is denied. Check that a non-admin session cannot retrieve diagnostics or submit an export before enabling public release.

## Configure IA.json

Merge `_mobile_packs` into the existing species object; do not replace its detection/identification configuration. Each key is the exact saved Annotation IA class, including body region. The examples below use placeholder hashes and byte sizes and MUST be replaced with actual release metadata.

```json
{
  "Equus": {
    "caballus": {
      "_mobile_packs": {
        "horse+face": {
          "species": "horse",
          "featureClass": "horse+face",
          "mobileDetector": {
            "id": "horse-face-yolo11n",
            "version": "1.0.0",
            "downloadUrl": "https://assets.example.org/models/horse-face/1.0.0/detector.onnx",
            "sha256": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
            "sizeBytes": 100,
            "configUrl": "https://assets.example.org/models/horse-face/1.0.0/detector.json",
            "configSha256": "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
          },
          "embeddingModel": {
            "name": "miewid",
            "version": "4.1.0",
            "method": "REPLACE_WITH_STORED_METHOD",
            "methodVersion": "REPLACE_WITH_STORED_METHOD_VERSION",
            "downloadUrl": "https://assets.example.org/models/miewid/4.1.0/model.onnx",
            "sha256": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            "sizeBytes": 100,
            "format": "onnx",
            "embeddingDim": 2152,
            "inputSize": [
              440,
              440
            ],
            "normalize": {
              "mean": [
                0.485,
                0.456,
                0.406
              ],
              "std": [
                0.229,
                0.224,
                0.225
              ]
            }
          }
        }
      }
    }
  }
}
```

`method` and `methodVersion` select existing stored Embedding records. They are not inferred from the mobile semantic version. Set them to the actual stored values for the scientifically validated model/preprocessing used to produce the gallery embeddings.

The detector configuration URL must contain the mobile detector JSON contract with `modelFile: "detector.onnx"`, supported YOLO layout, preprocessing, class labels, and postprocessing. Files are retrieved over permanent HTTPS URLs without redirects or query tokens, verified by SHA-256, cached by content, and bundled as `models/detector.onnx` and `config/detector.json`. This first implementation uses URLs; a server-local detector-file source is not implemented. Host the separately downloaded embedding model at the pack service's immutable `models/` asset origin.

For Lightnet YOLOv2, first export an ONNX graph that decodes the anchors and
multiplies each class probability by objectness. Set `architecture` to
`lightnet-yolov2-decoded`, `outputFormat` to `yolo`, `outputSpec.layout` to
`batch_attributes_detections`, `boxFormat` to `cxcywh` and `coordinateType`
to `normalized`. The output shape must be `[1, 4 + number of labels, number of boxes]`.
Provide exactly one entry in `classLabels` per score row in output order.
When several source classes share one label, reduce their scores in the
graph to a single row (objectness times the largest class probability).

For example, a site can use `_save_as` to store both `giraffe_masai` and
`giraffe_reticulated` as `giraffe_whole`. Use the saved class as the pack's
`featureClass`. A detector with one score row may use `classLabels: ["giraffe"]`.
The phone searches that pack's gallery for every retained detection. It
does not read `_save_as` or require the box label to equal `featureClass`.
Keep unrelated species and incompatible body regions out of the detector
output. Check the local annotation classes even if another site uses the
same model.

The exporter checks the JSON declaration and file hashes. Verify the actual
graph output and compare phone crops against the server on non-square photos.
The phone stretches the input, applies suppression across classes and does
not run a separate server labeler. Use a gallery with a verified saved
feature class. Raw Lightnet weights and raw YOLOv2 grids are unsupported.

The model release owner must validate ONNX runtime compatibility, stretch-resize preprocessing, crop conventions, detector class mapping and real identification quality. Packs do not add support for arbitrary detector architectures or embedding dimensions. The first supported embedding contract is ONNX, 2152 dimensions, 440×440 input; GPU/TFLite registry variants are not yet included.

## Workflow

1. Search for one species and open **Export → Mobile Packs**.
2. Under **Create a new pack**, choose a configured species/body region and a display name. The dialog sends the profile's taxonomy with the feature class, and the worker refuses a search whose species differs from that selection.
3. Confirm public release and publish. The API queues a supervised background export and the dialog polls owner-only status. Each publication requires a new confirmation. The result shows the mobile code, link and QR. Expand **Pack ID** for the internal identifier.
4. The worker reloads the user and sanitized saved search, scans an isolated OpenSearch snapshot, reuses existing join-table-aware individual mapping, and selects cached embeddings by explicit method/version.
5. Unidentified records, annotations without compatible embeddings, and index hits whose encounter no longer exists are skipped and counted. Other feature classes are intentionally excluded. No ML inference is triggered. Maximum scope: 1,000 encounters and 5,000 embedding vectors; narrow larger searches.
6. The ZIP contains raw float32 little-endian embeddings, a contiguous individual index, one to six reference JPEGs per individual, the detector and its configuration. Public individual IDs are stable SHA-256-derived source-scoped identifiers. The exporter omits the search query and photo EXIF metadata.
7. The exporter checks that the released embedding model is reachable at its download URL with the configured size, rechecks publication privileges, uploads directly with a scoped SAS, and finalizes the release. A registry conflict (a newer release became current), a rejected token/instance URL, rejected metadata, or a missing uploaded archive/released model (registry 422) is reported verbatim in the job status. The dialog shows the code, URL and QR.

Search membership is captured during the background run, not when the button was clicked. Mixed species fail. Existing missing-embedding workflows can be used before exporting again. The skipped count combines missing known identities, missing compatible annotation embeddings, and index hits whose encounter has since been removed; it is not a count of all excluded search hits.

Each entry in the `individuals` array of `embeddings/index.json` includes the animal’s recorded `sex`. Wildbook uses the individual record without inferring sex from encounters. It ignores case and surrounding whitespace in `male` and `female` and writes `unknown` for missing or unrecognized values. To add this field to an existing pack, publish an update and download it on the phone.

### Reference photos

Wildbook keeps every eligible embedding in its original order, including embeddings from photos it does not show. It selects references only from those same annotations.

1. Keep a view when at least 10% of the pack’s animals have a usable photo of it. Count each animal once per view. The views are left, right, up, down, front and back. For example, a pack of 21 animals needs at least three with usable left views.
2. Use a compound label only when the animal has no usable exact view. Left and right take precedence in compounds, followed by up and down. For example, `frontleft` substitutes for left and `downfront` for down. Unrecognized and missing labels are grouped together.
3. Exclude assets with the `NoProfilePhoto` keyword, even if starred. Within a view, prefer `ProfilePhoto` among exact views first, then among compounds if no exact photo works. A star does not reinstate a rare view.
4. For each group of competing photos, rank typicality by the mean cosine similarity of each MiewID embedding to the others. Compare sharpness within the most typical half, rounding up and including ties. With two photos, compare both. Break focus ties by typicality and then by annotation ID.
5. If the animal has no retained view, choose one usable photo from its rare or unlabelled views. Prefer a starred winner, then the view with the most candidates for that animal. Otherwise, put starred winners first, then views shared by the most animals. Use the view order above to break ties, with unlabelled last.

Sharpness is the variance of the four-neighbour Laplacian of the grayscale annotation crop, scaled up or down to a 256-pixel longest edge. The score excludes the outer border and rotation padding. There is no minimum score or comparison across animals or views. Noise and background detail can also produce high scores. Bursts of similar photos can dominate the typicality ranking.

Ranking uses the existing embeddings before decoding images. An unreadable file may still influence typicality, but it cannot win or make a view count toward the threshold. Wildbook tries another candidate if a shortlisted crop fails. Exports with many competing photos can take longer and use more storage.

In the version 1.0 index, `referencePhotos` lists `ref_0.jpg` through at most `ref_5.jpg`. The first is the default match photo. Older versions of the mobile individual browser show at most three. All references in a downloaded ZIP are public even when a phone displays fewer.

Wildbook checks the crop against the upright image, accounts for the annotation’s rotation and limits the longest edge of the JPEG to 640 pixels. The source photo must be readable. Both the source and the crop are limited to 40 megapixels. Wildbook skips missing, malformed or completely out-of-frame crops and oversized boxes that would include the whole image. It fetches uncached photos only as needed and closes the database transaction before decoding them. Skipped photo candidates do not increase the skipped-record count.

One usable reference is enough. If any animal has none, Wildbook stops before upload and links the publishing administrator to each affected individual. Check the source photos and annotations or adjust the search to include another compatible annotation for each animal. Then retry. A failed update at this step leaves the previous release in place.

Wildbook rechecks the selected assets in the database immediately before starting publication. If a photo has been deleted or now has `NoProfilePhoto`, the job stops. Review the search and retry. A change after that check cannot recall a public copy.

An explicit whole-image (unity) annotation or a box matching the upright frame can publish the entire photo. Check the background as well as the animal before confirming publication. Existing downloads retain their original photos.

### Public attribution

Each new ZIP records the account email of the administrator who exported that version. The administrator consents to disclosure. Wildbook does not verify ownership of the mailbox during export.

| Field in `manifest.json` | Meaning |
| --- | --- |
| `exportedBy` | The account email the administrator agreed to publish. The exporter never substitutes the login name. |
| `exportDate` | The UTC time Wildbook began writing the ZIP. |
| `publishedAt` | The UTC time Wildbook sealed this version for publication. Upload and registry confirmation follow. |

Both timestamps use ISO 8601. The registry needs the SHA-256 of the complete ZIP before accepting an upload. Wildbook saves the archive hash in the private job record and adds `publicationConfirmedAt` when it receives a successful registry response. A missing confirmation can also mean the response was lost.

Anyone who downloads the pack can read the address. Use a public contact address that does not reveal your login. Wildbook blocks publication if the account email is invalid, missing or equal to the username. It checks the confirmed address and account again before upload. Older queued jobs without consent to the current photo limit and address must be resubmitted. Each update identifies the administrator publishing the new version. Previously downloaded copies retain their original contents.

### Update a pack

Include all encounters you want to keep in the search. Choose **Update a published pack**. Open the picker to see up to ten current packs from this site, or narrow the list by typing the beginning of the mobile code or the permanent `pk-` ID. Phone codes are case-insensitive and accept a hyphen after the fourth character. Choose a result and verify the name, species and body region. If more than one profile is compatible, choose the taxonomy of your search. Confirm public release and select **Publish Update**. This replaces the gallery and keeps the same code, link and QR.

Deploy the pack service with authenticated `POST /api/v1/publications/lookup` and `POST /api/v1/publications/update` before deploying this Wildbook UI and servlet together. Both calls use the existing publisher token on the server. An absent endpoint, expired login or unmatched code never turns an update into a new pack. The registry checks the selected release again before upload. If another administrator has changed it, find it again and review the current version before retrying.

A new export gets a new immutable version. To make a job recoverable on restart, Wildbook writes a private temporary record, sends the job ID to the file queue, then atomically renames the record. The worker waits for that handoff. Startup resumes committed, queued jobs and marks interrupted builds and uploads as failed. Competing exports can return a conflict instead of overwriting a newer release.

### Before upgrading a publisher

Earlier versions wrote the `queued` record before handing it to the file queue. A failed submission could therefore leave a job that publishes on restart. Before restarting Tomcat, review pending jobs in `mobilePackWorkDir` with the publishing administrator. A queued record alone cannot distinguish a failed handoff from an intended export. With Tomcat stopped, move any unconfirmed records out of that directory to private storage for review. Keep confirmed jobs in place. Leftover `job-*.tmp` files are private and cannot be replayed. Apply the job retention policy to them while the publisher is stopped.

### Recover an export after an error

Older dialogs show “Publication or status lookup failed” for several different problems. Check the original request in the browser’s Network tab or the Wildbook access log. Don’t resubmit just to capture a request. Keep request bodies, account addresses, job files and tokens private.

| Result | Next step |
| --- | --- |
| Publish POST returns 400 or 413 | Check the saved search and pack details. Run Encounter Search again if the search ID is missing. |
| POST returns 409 with `confirmExporterEmail` or `confirmReferenceLimit` | The submission was rejected before queueing. Reload the page and verify the checkbox shows the account email and current photo limit. |
| POST returns 503 with `queueUnavailable` | Ask an operator to check disk space, Tomcat’s access to `mobilePackWorkDir` and the file queue, and the queue startup log. |
| POST returns 202 but a status GET fails | Keep the dialog open. It retries only the status read and links to the original job. Sign in as the same administrator. A persistent 404 can mean the job directory was lost or the request reached a different node. |
| No reliable POST response, or an upload lost its acknowledgement | Check the current packs in the update picker and have an operator check job records in `mobilePackWorkDir` by time and state before resubmitting or restarting Tomcat. A queued job may still run. An existing code may already point to the new release. |

The dialog disables publication if the outcome of a submission is unknown. Closing the dialog clears this safeguard. Reopen it to inspect existing packs, without publishing. A new submission always creates a new job.

## API

- `GET /api/v3/mobile-packs` returns `enabled` and, for admins, either `setupIssues` or selectable `profiles` (`taxonomy`, `species`, `featureClass`, `label`), `unavailableProfiles` (`label`, `fields`) and `missingTaxonomies`. An enabled publisher may have no selectable profiles. When enabled, the response includes `maxReferencePhotos` and the signed-in administrator’s own `exporterEmail` if it can be published.
- `POST /api/v3/mobile-packs` requires a signed-in administrator and `X-Requested-With: XMLHttpRequest`. With `{action:"lookup", prefix}` it returns `{packs}` containing up to ten matching published pack summaries from the configured publisher and instance. This read-only request never queues an export or returns private job details.
- To publish, POST `{searchQueryId, taxonomy, featureClass, displayName, confirmPublic:true, confirmedExporterEmail, confirmedReferenceLimit}` to the same endpoint. Obtain consent to publish the account email and up to `maxReferencePhotos` photos per animal. Submit that exact address and limit. A missing or stale limit returns 409 with `error: "confirmReferenceLimit"`. An absent, changed or invalid email returns 409 with `error: "confirmExporterEmail"`. Reload settings and ask for fresh consent. Updates also require `packId`, `expectedCode` and `expectedRevision` from the same match. A bare ID is refused. A successful submission returns 202 with job and pack IDs. If the profile is unavailable (422) or site setup is incomplete (503), the response contains the current site configuration and no job is queued.
- `GET /api/v3/mobile-packs?jobId=...` returns status only to the job owner while they are still an administrator. Model and detector failures include a `failedArtifact` identifier for translation. When animals lack usable reference photos, `missingReferences` lists their Wildbook `individualId` and `displayName`. This diagnostic list is private. If a selected photo has been removed or excluded at the final check, `referencesChanged` is true. No ZIP or filesystem paths are returned.

Reuses `QueueUtil`, `OpenSearch.DocValuesSnapshot`, `EncounterExport.buildEncounterIndividualMap`, and `Annotation.getEmbeddingByMethod`. ml-service is unchanged.

## Validation

Run targeted Maven tests for MobilePackExportTest, MobilePackJobsTest, MobilePackPhotoTest, MobilePackReferencesTest, MobilePackArchiveTest, MobilePackConfigurationTest, MobilePackPublisherTest, ReferenceCropTest, EncounterImageExportFileTest, IAJsonPropertiesTest, OpenSearchDocValuesSnapshotTest and OpenSearchPaginationTest, plus the frontend MobilePackExport tests. Database, live storage, deployed permissions, and physical-device inference need integration acceptance before enabling publication in production.

The administrator’s confirmation authorizes public release of the selected data, including records that were private or unapproved in Wildbook. Review the search and the reference photos before publishing.
