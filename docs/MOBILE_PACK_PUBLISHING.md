# Mobile embedding pack publishing

The Encounter Search export dialog offers mobile publication only to administrators when all publisher settings and a mobile IA profile are configured. Publication is public and requires explicit acknowledgement in the form. It is separate from ordinary downloadable exports.

## When a species or detector is unavailable

Admins can check setup in **Encounter Search → Export**. Other users see no mobile publishing controls or diagnostics. Ordinary exports remain available.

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

1. Search for one species and open Export.
2. Choose a configured species/body region and a display name. The dialog sends the profile's taxonomy with the feature class, and the worker refuses a search whose species differs from that selection. Leave pack ID blank for a new code; retain the returned ID when publishing updates to the same site.
3. Confirm public release and publish. The API queues a supervised background export and the dialog polls owner-only status. Each request requires a new confirmation. Switching profiles clears the previous pack ID and QR code. Re-enter the ID only if you intend to update that pack.
4. The worker reloads the user and sanitized saved search, scans an isolated OpenSearch snapshot, reuses existing join-table-aware individual mapping, and selects cached embeddings by explicit method/version.
5. Unidentified records, annotations without compatible embeddings, and index hits whose encounter no longer exists are skipped and counted. Other feature classes are intentionally excluded. No ML inference is triggered. Maximum scope: 1,000 encounters and 5,000 embedding vectors; narrow larger searches.
6. The ZIP contains raw float32 little-endian embeddings, a contiguous individual index, up to two resized reference JPEGs per individual, the detector, and configuration. Reference assets are read through the asset store (remote stores are cached locally first) and must decode to no more than 40 megapixels; crops are taken in the EXIF-upright frame and honour rotated boxes (theta). Public individual IDs are stable SHA-256-derived source-scoped identifiers. Private query/user details and EXIF are not included.
7. The exporter checks that the released embedding model is reachable at its download URL with the configured size, rechecks publication privileges, uploads directly with a scoped SAS, and finalizes the release. A registry conflict (a newer release became current), a rejected token/instance URL, rejected metadata, or a missing uploaded archive/released model (registry 422) is reported verbatim in the job status. The dialog shows the code, URL and QR.

Search membership is captured during the background run, not when the button was clicked. Mixed species fail. Existing missing-embedding workflows can be used before exporting again. The skipped count combines missing known identities, missing compatible annotation embeddings, and index hits whose encounter has since been removed; it is not a count of all excluded search hits.

The file queue is at-most-once. Startup republishes queued jobs and marks previously building/publishing jobs failed with a retry instruction. A new export gets a new immutable version; a lost completion acknowledgement may already have published the previous release, so inspect the code before retrying. Competing exports can return a conflict instead of overwriting a newer release.

## API

- `GET /api/v3/mobile-packs` returns `enabled` and, for admins, either `setupIssues` or selectable `profiles` (`taxonomy`, `featureClass`, `label`), `unavailableProfiles` (`label`, `fields`) and `missingTaxonomies`. An enabled publisher may have no selectable profiles.
- `POST /api/v3/mobile-packs` accepts `{searchQueryId, taxonomy, featureClass, displayName, confirmPublic:true, packId?}` and requires session auth, administrator role, and `X-Requested-With: XMLHttpRequest`. It returns 202 with job and pack IDs. If the selection is unavailable (422) or site setup is incomplete (503), it returns the current configuration without queuing a job.
- `GET /api/v3/mobile-packs?jobId=...` returns status only to the job owner while they are still an administrator. Model and detector failures include a `failedArtifact` identifier for translation. No ZIP or filesystem paths are returned.

Reuses `QueueUtil`, `OpenSearch.DocValuesSnapshot`, `EncounterExport.buildEncounterIndividualMap`, and `Annotation.getEmbeddingByMethod`. ml-service is unchanged.

## Validation

Run targeted Maven tests for MobilePackExportTest, MobilePackJobsTest, MobilePackArchiveTest, MobilePackConfigurationTest, MobilePackPublisherTest, ReferenceCropTest, IAJsonPropertiesTest, OpenSearchDocValuesSnapshotTest and OpenSearchPaginationTest, plus the frontend MobilePackExport tests. Database, live storage, deployed permissions, and physical-device inference need integration acceptance before enabling publication in production.

The administrator’s confirmation authorizes public publication of the selected data, including records that were private or unapproved in Wildbook. Review the search before publishing. V1 caps each export at 1,000 encounters and 5,000 embeddings, and decodes reference images after closing the database transaction. Missing reference media fails the export rather than silently changing the selected gallery.
