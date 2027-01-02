package org.ecocean.api;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.ServletException;

import org.ecocean.api.bulk.*;

import org.ecocean.Encounter;
import org.ecocean.ia.IA;
import org.ecocean.LocationID;
import org.ecocean.media.AssetStore;
import org.ecocean.media.MediaAsset;
import org.ecocean.servlet.importer.ImportTask;
import org.ecocean.servlet.importer.RunningImports;
import org.ecocean.servlet.IAGateway;
import org.ecocean.servlet.ServletUtilities;
import org.ecocean.shepherd.core.AdvisoryLock;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.User;
import org.ecocean.Util;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class BulkImport extends ApiBase {
    // starts the background import; tests replace it to capture or run the worker
    Consumer<Runnable> launcher = r -> new Thread(r).start();

    /** A bulkImportId that has already been submitted (or is being submitted right now). */
    private static class DuplicateImport extends Exception {
        DuplicateImport(String id) {
            super("bulkImportId " + id + " has already been submitted. Each bulkImportId is imported" +
                " once; to try again, use a new bulkImportId and upload the images again.");
        }
    }

    /**
     * Starting a bulk import takes the researcher or admin role. Deleting one also allows an
     * orgAdmin, who manages the imports of their organization's members; the per-task check still
     * applies on top. Reading (GET) takes no role: the per-task checks decide, and pages open to
     * every logged-in user, such as the encounter search filters, load the caller's own list.
     */
    static boolean canCreateImports(User user, Shepherd myShepherd) {
        return (user != null) && (user.isAdmin(myShepherd) ||
            user.hasRoleByName("researcher", myShepherd));
    }

    static boolean canManageImports(User user, Shepherd myShepherd) {
        return canCreateImports(user, myShepherd) ||
            ((user != null) && user.hasRoleByName("orgAdmin", myShepherd));
    }

    private static void writeForbidden(HttpServletResponse response, JSONObject rtn)
    throws IOException {
        rtn.put("error", "bulk import requires the researcher or admin role");
        response.setStatus(403);
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Content-Type", "application/json");
        response.getWriter().write(rtn.toString());
    }

    protected void doGet(HttpServletRequest request, HttpServletResponse response)
    throws ServletException, IOException {
        String context = ServletUtilities.getContext(request);
        int statusCode = 500;
        JSONObject rtn = new JSONObject("{\"success\": false}");
        Shepherd myShepherd = null;

        try {
            myShepherd = new Shepherd(context);
            myShepherd.setAction("api.Bulk.doGet");
            myShepherd.beginDBTransaction();
            User currentUser = myShepherd.getUser(request);
            if (currentUser == null) {
                response.setStatus(401);
                response.setHeader("Content-Type", "application/json");
                response.getWriter().write("{\"success\": false}");
                return;
            }
            boolean isAdmin = currentUser.isAdmin(myShepherd); // only compute once
            String uri = request.getRequestURI();
            String[] args = uri.substring(8).split("/"); // args[0] == 'bulk-import'
            String bulkImportId = null;
            if ((args.length == 1) || ((args.length > 1) && "sourceNames".equals(args[1]))) {
                List<ImportTask> tasks = null;
                if (isAdmin) {
                    tasks = myShepherd.getImportTasks();
                } else {
                    tasks = myShepherd.getImportTasksForUser(currentUser);
                }
                if (args.length == 1) { // listing case
                    JSONArray tasksArr = new JSONArray();
                    for (ImportTask task : tasks) {
                        if (isAdmin || ServletUtilities.isUserAuthorizedForImportTask(task, request, myShepherd))
                            tasksArr.put(taskJson(task, false, myShepherd));
                    }
                    rtn.put("tasks", tasksArr);
                } else { // sourceNames case
                    Set<String> sourceNames = new HashSet<String>();
                    for (ImportTask task : tasks) {
                        String sn = task.getSourceName();
                        if (!Util.stringIsEmptyOrNull(sn)) sourceNames.add(sn);
                    }
                    // we want it sorted, so...
                    List<String> ordered = new ArrayList<String>(sourceNames);
                    java.util.Collections.sort(ordered);
                    rtn.put("sourceNames", new JSONArray(ordered));
                }
                rtn.put("success", true);
                statusCode = 200;
            } else if (args.length < 2) { // i guess this means 0?
                throw new IOException("invalid api endpoint");
            } else {
                bulkImportId = args[1];
                if (!Util.isUUID(bulkImportId))
                    throw new IOException("invalid bulk import id passed");
                if (args.length == 2) { // dump info on single task
                    ImportTask task = myShepherd.getImportTask(bulkImportId);
                    if (task == null) {
                        statusCode = 404;
                    } else if (!isAdmin && !ServletUtilities.isUserAuthorizedForImportTask(task, request, myShepherd)) {
                        statusCode = 403;
                        rtn.put("message", "no access to task");
                    } else {
                        rtn.put("task", taskJson(task, true, myShepherd));
                        statusCode = 200;
                        rtn.put("success", true);
                    }
                } else if (args[2].equals("files")) { // list files uploaded for this id
                    File uploadDir = UploadedFiles.getUploadDir(request, bulkImportId, true);
                    if (!uploadDir.exists()) {
                        statusCode = 404;
                        throw new IOException("uploadDir " + uploadDir + " not found");
                    }
                    JSONArray farr = new JSONArray();
                    for (final File f : uploadDir.listFiles()) {
                        if (f.isDirectory()) continue;
                        JSONArray fa = new JSONArray();
                        fa.put(f.getName());
                        fa.put(f.length());
                        farr.put(fa);
                    }
                    statusCode = 200;
                    rtn.put("success", true);
                    rtn.put("files", farr);
                }
            }
        } catch (Exception ex) {
            ex.printStackTrace();
        } finally {
            if (myShepherd != null) myShepherd.rollbackAndClose();
        }
        rtn.put("statusCode", statusCode);
        response.setStatus(statusCode);
        response.setHeader("Content-Type", "application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(rtn.toString());
    }

    protected void doPost(HttpServletRequest request, HttpServletResponse response)
    throws ServletException, IOException {
        // the import's mark (it blocks deletes) while this request owns it; a background worker
        // takes it over when it starts
        AtomicReference<RunningImports.Mark> running = new AtomicReference<RunningImports.Mark>();
        try {
            importRequest(request, response, running);
        } finally {
            RunningImports.Mark mark = running.get();
            if (mark != null) mark.finish();
        }
    }

    private void importRequest(HttpServletRequest request, HttpServletResponse response,
        AtomicReference<RunningImports.Mark> running)
    throws ServletException, IOException {
        String context = ServletUtilities.getContext(request);
        int statusCode = 500;
        JSONObject rtn = new JSONObject();

        rtn.put("success", false);
        rtn.put("annotationsImported", false); // bulk-import boxes: on every response, even early 400s
        boolean validateOnly = false;
        boolean skipDetection = false;
        boolean skipIdentification = false;
        boolean boxedImport = false; // bulk-import boxes: any validated .bbox value (spec 4.5)
        JSONObject matchingSetFilter = new JSONObject();
        JSONObject encAssets = null;
        String dupId = null; // gets set as bulkImporId to be used in finally block
        JSONObject payload = null; // archived at the response tail, unless refused
        boolean refused = false; // a duplicate bulkImportId: nothing archived
        // GH-1514: hoisted so the finally block can queue a post-commit deep
        // reindex of individuals the foreground importer touched.
        BulkImporter fgImporter = null;
        // set once this request has reserved a foreground task: the finally marks it failed
        // unless the import commits (a background task is the worker's, or the launch undo's)
        boolean fgReserved = false;
        JSONArray fgErrors = null; // set on that task with "failed"
        long startProcess = System.currentTimeMillis();
        Shepherd myShepherd = null;

        long startTime = System.currentTimeMillis();
        try {
            myShepherd = new Shepherd(context);
            myShepherd.setAction("api.Bulk.doPost");
            myShepherd.beginDBTransaction();
            User currentUser = myShepherd.getUser(request);
            if (currentUser == null) {
                response.setStatus(401);
                response.setHeader("Content-Type", "application/json");
                response.getWriter().write(rtn.toString()); // success:false, annotationsImported:false
                return;
            }
            if (!canCreateImports(currentUser, myShepherd)) {
                writeForbidden(response, rtn);
                return;
            }
            try {
                payload = ServletUtilities.jsonFromHttpServletRequest(request);
            } catch (JSONException ex) { // not JSON, or a key given twice in one object
                throw new ApiException("malformed request", malformedRow(null, ex.getMessage()));
            }
            if (payload == null) throw new ServletException("empty payload");
            JSONArray rows = payload.optJSONArray("rows");
            if (rows == null) throw new ServletException("no rows in payload");
            String bulkImportId = payload.optString("bulkImportId", null);
            if (bulkImportId == null) throw new ServletException("bulkImportId is required");
            rtn.put("bulkImportId", bulkImportId);
            // one identical string for the lock key, task lookup, new ImportTask and upload dir
            if (bulkImportId.isEmpty() || !bulkImportId.equals(bulkImportId.trim())) {
                JSONObject idErr = new JSONObject();
                idErr.put("code", ApiException.ERROR_RETURN_CODE_INVALID);
                idErr.put("fieldName", "bulkImportId");
                idErr.put("details", "bulkImportId must be non-empty, without surrounding spaces");
                throw new ApiException("invalid bulkImportId", idErr);
            }
            // an upload is imported once: refuse an ID another request holds or that has a task
            if (!payload.optBoolean("validateOnly", false)) {
                // the lock lasts as long as the request transaction, so it needs one
                if (!myShepherd.isDBTransactionActive())
                    throw new IllegalStateException("database transaction unavailable");
                if (!AdvisoryLock.tryXact(myShepherd, AdvisoryLock.key("bulk-import:" + bulkImportId)))
                    throw new DuplicateImport(bulkImportId);
                if (myShepherd.findImportTask(bulkImportId) != null)
                    throw new DuplicateImport(bulkImportId);
            }
            dupId = bulkImportId;

            JSONObject tolerance = payload.optJSONObject("tolerance");
            if (tolerance == null) tolerance = new JSONObject();
            // default failImportOnError behavior is true, means any single error bails on whole import
            boolean toleranceFailImportOnError = tolerance.optBoolean("failImportOnError", true);
            // skipRowOnError is accepted but NOT applied: it has never been wired in. What a
            // tolerant import (failImportOnError false) actually does is leave out each field
            // that failed validation and import the rest of the row. Making this setting skip
            // whole rows would change results for existing API clients, so it is left as is.
            boolean toleranceSkipRowOnError = tolerance.optBoolean("skipRowOnError", true);
            // defaulting to true for this, so basically bad fieldnames (and their values) are skipped
            boolean toleranceBadFieldnamesAreWarnings = tolerance.optBoolean(
                "badFieldnamesAreWarnings", true);

            // dont create anything, just check data (always returns a 200,
            // but returned "success" (boolean) indicates total validity
            validateOnly = payload.optBoolean("validateOnly", false);
            if (validateOnly) {
                toleranceFailImportOnError = false;
                toleranceSkipRowOnError = false;
            }
            boolean verboseReturn = payload.optBoolean("verbose", false);
            // should this be on by default?
            boolean processInBackground = payload.optBoolean("processInBackground",
                false) && !validateOnly;
            List<File> files = UploadedFiles.findFiles(request, bulkImportId);
            JSONArray fieldNamesArr = payload.optJSONArray("fieldNames");
            Set<String> fieldNames = null;
            if (fieldNamesArr != null) {
                fieldNames = new LinkedHashSet<String>();
                for (int i = 0; i < fieldNamesArr.length(); i++) {
                    String fn = fieldNamesArr.optString(i, null);
                    if (fn == null)
                        throw new ServletException("could not find field name at i=" + i);
                    if (fieldNames.contains(fn)) { // yes this happens :(
                        JSONObject dupErr = new JSONObject();
                        dupErr.put("code", ApiException.ERROR_RETURN_CODE_INVALID);
                        dupErr.put("type", BulkValidatorException.TYPE_INVALID_DUPLICATE);
                        dupErr.put("details", "> 1 column named " + fn);
                        dupErr.put("fieldName", fn);
                        throw new ApiException("duplicate columns: " + fn, dupErr);
                    }
                    fieldNames.add(fn);
                }
                String[] aliases = BulkImportUtil.findIndexAliases(fieldNames);
                if (aliases != null) {
                    JSONObject dupErr = new JSONObject();
                    dupErr.put("code", ApiException.ERROR_RETURN_CODE_INVALID);
                    dupErr.put("type", BulkValidatorException.TYPE_INVALID_DUPLICATE);
                    dupErr.put("details", aliases[0] + " and " + aliases[1] +
                        " are the same numbered column");
                    dupErr.put("fieldName", aliases[1]);
                    throw new ApiException("duplicate columns: " + aliases[0] + ", " + aliases[1],
                            dupErr);
                }
                List<List<String> > syn = BulkValidator.findSynonyms(fieldNames);
                if (syn != null) throw synonymColumns(syn);
            }
            // we might grow matchingSetFilter stuff later, but for now we only have locationIds from ui
            JSONArray mloc = payload.optJSONArray("matchingLocations");
            if (mloc != null) {
                JSONArray locArr = new JSONArray();
                for (int i = 0; i < mloc.length(); i++) {
                    String locId = mloc.optString(i, null);
                    if (locId == null) continue;
                    if (!LocationID.isValidLocationID(locId))
                        throw new ApiException("matchingLocations contains invalid id=" + locId,
                                ApiException.ERROR_RETURN_CODE_INVALID);
                    locArr.put(locId);
                }
                matchingSetFilter.put("locationIds", locArr);
            }
            skipDetection = payload.optBoolean("skipDetection", false);
            // if you skipDetection, you cant do identification, so:
            skipIdentification = skipDetection || payload.optBoolean("skipIdentification", false);
            // every row as an object row, in sheet order; a row of the wrong shape is refused
            List<JSONObject> sourceRows = sourceRows(rows, fieldNames);
            if (fieldNames == null) checkGroupedDateColumns(sourceRows);
            BulkImporter.logProgress(bulkImportId,
                "doPost: pre-validated [" + rows.length() + " rows]", startTime);
            // rows sharing an Encounter.groupKey become one row; every other row is validated as is
            final GroupedRows grouped = GroupCollapse.collapse(sourceRows, myShepherd,
                skipIdentification, BulkValidator.MAX_INDEX + 1);
            final List<Map<String, Object> > validatedRows = grouped.mergedRows();
            Map<String, File> fileByName = new HashMap<String, File>();
            for (File f : files) fileByName.put(f.getName(), f);
            Set<String> filenamesNeeded = new HashSet<String>();
            // now we check if we actually have all the mediaAssets we need
            for (Map<String, Object> vrow : validatedRows) {
                for (String fieldName : new ArrayList<String>(vrow.keySet())) {
                    if (!BulkValidator.isValidFieldName(fieldName)) continue;
                    String prefix = BulkValidator.indexPrefixValue(fieldName);
                    if (!"Encounter.mediaAsset".equals(prefix)) continue;
                    if (vrow.get(fieldName) instanceof Exception) continue;
                    BulkValidator bv = (BulkValidator)vrow.get(fieldName);
                    if (bv.getValue() == null) continue;
                    String filename = bv.getValue().toString();
                    if (fileByName.containsKey(filename)) {
                        filenamesNeeded.add(filename);
                    } else {
                        System.out.println(bv.getValue() + " not found in uploaded files");
                        vrow.put(fieldName,
                            new BulkValidatorException("file '" + bv.getValue().toString() +
                            "' not found in uploaded files",
                            ApiException.ERROR_RETURN_CODE_REQUIRED,
                            BulkValidatorException.TYPE_REQUIRED_VALUE));
                    }
                }
            }
            BulkImporter.logProgress(bulkImportId, "doPost: post-validated", startTime);
            // related to how to set owner when none given in row
            boolean nullSubmitterIsPublic = payload.optBoolean("nullSubmitterIsPublic", false);
            String submitterIDFieldName = "Encounter.submitterID";
            BulkValidator defaultSubmitterIDBV = null;
            if (nullSubmitterIsPublic) {
                defaultSubmitterIDBV = new BulkValidator(submitterIDFieldName, "public",
                    myShepherd);
            } else {
                defaultSubmitterIDBV = new BulkValidator(submitterIDFieldName,
                    currentUser.getUsername(), myShepherd);
            }
            int numberFieldsValid = 0; // merged fields of ungrouped rows
            JSONArray dataErrors = new JSONArray();
            JSONArray dataWarnings = new JSONArray();
            // bulk-import boxes (spec 4.2 import layer): the checks that need the uploaded files or
            // other rows, in both modes, written into the row maps so the aggregation below reports
            // them like any other field error; validity and dimensions are read once per file
            Map<String, Boolean> fileValid = new HashMap<String, Boolean>();
            Map<String, int[]> fileDims = new HashMap<String, int[]>();
            boxedImport = checkBoxedFiles(grouped, fileByName, dataWarnings, fileValid, fileDims);
            // every field error on its source cell, in source-row order. Collected before the
            // default submitter is put into the rows: that put can resize a row's map and change
            // the order its errors are reported in
            GroupedErrors fieldErrors = GroupedErrors.collect(grouped,
                toleranceBadFieldnamesAreWarnings);
            for (JSONObject warn : fieldErrors.warnings()) dataWarnings.put(warn);
            for (JSONObject err : fieldErrors.errors()) dataErrors.put(err);
            for (int rowNum = 0; rowNum < validatedRows.size(); rowNum++) {
                Map<String, Object> rowResult = validatedRows.get(rowNum);
                // a rejected submitter keeps its error; only a missing column gets the default
                boolean hasSubmitterColumn = rowResult.containsKey(submitterIDFieldName);
                for (String rowFieldName : rowResult.keySet()) {
                    Object fieldObj = rowResult.get(rowFieldName);
                    if (fieldObj instanceof BulkValidator) {
                        BulkValidator bv = (BulkValidator)fieldObj;
                        // either we have passed a (valid) owner, or we have the field, but no value
                        // in latter case we set to the default
                        if (rowFieldName.equals(submitterIDFieldName)) {
                            if (bv.getValue() == null)
                                rowResult.put(submitterIDFieldName, defaultSubmitterIDBV);
                        }
                        // a grouped row's valid cells are counted on its source rows below
                        if (!grouped.isGrouped(rowNum)) numberFieldsValid++;
                    } else if (fieldObj instanceof BulkValidatorException) {
                        System.out.println("[INFO] rowResult[" + rowNum + ", " + rowFieldName +
                            "]: " + fieldObj);
                    } else {
                        System.out.println(
                            "[ERROR] Non-bulk exception (or something weird) for rowNum=" + rowNum +
                            ", rowFieldName=" + rowFieldName + ": " + fieldObj);
                        Exception ex = (Exception)fieldObj;
                        ex.printStackTrace();
                        throw new ServletException("cannot process rowResult[" + rowNum + ", " +
                                rowFieldName + "]: " + fieldObj);
                    }
                }
                // case where we simply didnt have the column for submitter, we add it now; for an
                // invalid row too (bulk-import boxes): such rows reach the importer only under
                // tolerance, where processRow threw "no value for Encounter.submitterID" without it
                if (!hasSubmitterColumn) rowResult.put(submitterIDFieldName, defaultSubmitterIDBV);
            }
            int numFieldErrors = dataErrors.length();
            List<File> validFiles = new ArrayList<File>();
            // now we only do "lightweight" (fast) file validation, as the MediaAsset creation
            // takes too long, and therefore we do that later in the background (if applicable)
            // bulk-import boxes: a tolerant import (failImportOnError false) now validates and creates
            // its files despite row errors (the boxed-file pass above adds row errors before this
            // loop; previously a tolerant import with any row error created no media at all); a file
            // that pass already rejected is skipped here without a second error. A group's photo is
            // checked in every mode, validate-only included: a bad one fails the whole request.
            boolean checkUngroupedFiles = !validateOnly &&
                ((numFieldErrors == 0) || !toleranceFailImportOnError);
            for (File file : files) {
                String filename = file.getName();
                if (!filenamesNeeded.contains(filename)) continue; // uploaded, but not referenced :(
                if (!checkUngroupedFiles && !fieldErrors.isGroupedFile(filename)) continue;
                Boolean cachedValid = fileValid.get(filename);
                if (Boolean.FALSE.equals(cachedValid)) continue;
                // this takes about 30 sec for 1000 images :(
                // if (!AssetStore.isValidImage(file))
                // ... but this new method is less than 1 sec :)
                if ((cachedValid == null) && !Util.fastFileValidation(file)) {
                    // we mimic the ApiException type errors here, but special type for frontend
                    JSONObject err = new JSONObject();
                    err.put("type", "INVALID_IMAGE");
                    err.put("details", filename + " is not a valid file");
                    JSONArray errArr = new JSONArray();
                    // this internal one is nearly a duplicate of the outside json
                    JSONObject singleErr = new JSONObject(err.toString());
                    singleErr.put("code", "INVALID");
                    errArr.put(singleErr);
                    err.put("errors", errArr);
                    err.put("filename", filename);
                    dataErrors.put(err);
                    fieldErrors.fileFailed(filename);
                    System.out.println("[ERROR] image validation failed on " + filename);
                    continue;
                }
                validFiles.add(file);
            }
            // counted after the file pass: a group's bad photo invalidates the rows naming it
            final boolean fatal = fieldErrors.fatal();
            rtn.put("numberRows", grouped.sourceRowCount());
            rtn.put("annotationsImported", boxedImport);
            rtn.put("numberRowsValid", fieldErrors.numberRowsValid());
            rtn.put("numberFieldsWarning", dataWarnings.length());
            rtn.put("numberFieldsError", numFieldErrors);
            // in the unit of numberFieldsError: merged fields of ungrouped rows (one per source
            // cell, as before grouping existed) plus the valid source cells of grouped rows
            rtn.put("numberFieldsValid", numberFieldsValid + fieldErrors.numberGroupedCellsValid());
            if ((numFieldErrors > 0) || (fatal && (dataErrors.length() > 0)))
                rtn.put("errors", dataErrors);
            rtn.put("numberFilenamesReferenced", filenamesNeeded.size());
            rtn.put("numberFilesUploaded", files.size());
            rtn.put("numberFilesValid", validFiles.size());
            if (dataWarnings.length() > 0) rtn.put("warnings", dataWarnings);
            if (validateOnly) {
                rtn.put("validateOnly", true);
                rtn.put("success", (dataErrors.length() == 0) && !fatal);
                statusCode = 200;
            } else if (fatal || ((dataErrors.length() > 0) && toleranceFailImportOnError)) {
                // an error on a grouped row is never tolerated: the group would lose data
                statusCode = 400;
                rtn.put("errors", dataErrors);
            } else {
                // if we get here, it means we should attempt to create and persist objects for real
                // (we may have some errors in rows depending on tolerance)
                Util.mark("BEGIN createImport() for " + bulkImportId, startProcess);

                BulkImporter.logProgress(bulkImportId, "doPost: fg/bg split", startTime);
                rtn.put("processInBackground", processInBackground);
                if (processInBackground) {
                    // the worker is built before the reservation, so nothing between the reservation
                    // and the guarded launch can fail; these need to be final
                    final boolean bgToleranceFailImportOnError = toleranceFailImportOnError;
                    final boolean bgSkipDetection = skipDetection;
                    final boolean bgSkipIdentification = skipIdentification;
                    final boolean bgBoxedImport = boxedImport;
                    final String currentUsername = currentUser.getUsername();
                    final String bgContext = myShepherd.getContext();
                    // the worker and a launch-failure undo each claim the reservation; only one wins
                    final AtomicBoolean claimed = new AtomicBoolean(false);
                    // the worker's own copies: the request is still writing its response
                    final JSONObject bgRtn = new JSONObject(rtn.toString());
                    final JSONArray bgDataErrors = new JSONArray(dataErrors.toString());
                    Runnable r = new Runnable() {
                        public void run() {
                            if (!claimed.compareAndSet(false, true)) return; // the reservation was undone
                            // make our background thread safely use our own Shepherd
                            Shepherd bgShepherd = null;
                            JSONObject bgEncAssets = null;
                            JSONArray bgFailErrors = null; // set with "failed" when media errors block
                            String bgFailure = null; // why the import itself failed
                            // true only once the import and the task's final update are committed
                            boolean success = false;
                            // GH-1514: hoisted so the finally block can queue
                            // post-commit deep reindex of touched individuals.
                            BulkImporter bgImporter = null;
                            try {
                                // inside the try: a failure here still marks the task failed
                                bgShepherd = new Shepherd(bgContext);
                                bgShepherd.setAction("api.Bulk.processBackground");
                                bgShepherd.beginDBTransaction();
                                User bgUser = bgShepherd.getUser(currentUsername);
                                int numNewErrors = bgDataErrors.length();
                                BulkImporter.logProgress(bulkImportId,
                                    "doPost: bg pre-createMediaAssets()", startTime);
                                Map<String, MediaAsset> maMap = createMediaAssets(bulkImportId,
                                    validFiles, bgDataErrors, bgShepherd, startTime);
                                BulkImporter.logProgress(bulkImportId,
                                    "doPost: bg post-createMediaAssets()", startTime);
                                // a group never loses a photo, whatever the tolerance
                                boolean blockedByMAErrors = missingGroupedAssets(grouped, maMap,
                                    bgDataErrors, numNewErrors);
                                numNewErrors = bgDataErrors.length() - numNewErrors;
                                if (numNewErrors > 0) {
                                    System.out.println(bulkImportId +
                                        " background createMediaAssets() failed: " + bgDataErrors);
                                    bgRtn.put("errors", bgDataErrors);
                                    // a missing group photo blocks the import in every mode
                                    if (bgToleranceFailImportOnError || blockedByMAErrors) {
                                        bgFailErrors = bgDataErrors; // blocks the import
                                    } else {
                                        importTaskSet(context, bulkImportId, null, bgDataErrors);
                                    }
                                }
                                bgRtn.put("numberMediaAssetsCreated", maMap.size());
                                BulkImporter importer = null;
                                JSONObject results = null;
                                if (bgFailErrors == null) {
                                    importer = new BulkImporter(bulkImportId, validatedRows, maMap,
                                        bgUser, bgShepherd, grouped.exactSlotMode(),
                                        grouped.groupedMergedIndexes());
                                    bgImporter = importer;
                                    try {
                                        BulkImporter.logProgress(bulkImportId,
                                            "doPost: bg pre-createImport()", startTime);
                                        results = importer.createImport();
                                        BulkImporter.logProgress(bulkImportId,
                                            "doPost: bg post-createImport()", startTime);
                                    } catch (ServletException ex) {
                                        // this will overwrite existing errors, but likely we dont have any here?
                                        bgRtn.put("errors", ex.toString());
                                        bgFailure = ex.toString();
                                        System.out.println(
                                            "ERROR: background importer on ImportTask " +
                                            bulkImportId + "failed with: " + ex);
                                        ex.printStackTrace();
                                    }
                                    System.out.println(bulkImportId + " IMPORTER RESULTS => " +
                                        results);
                                }
                                if (results != null)
                                    for (String rkey : results.keySet()) {
                                        bgRtn.put(rkey, results.get(rkey));
                                    }
                                if (!verboseReturn) {
                                    bgRtn.remove("mediaAssets");
                                    bgRtn.remove("encounters");
                                    bgRtn.remove("sightings");
                                    bgRtn.remove("individuals");
                                }
                                if (results != null) {
                                    // we must use our shepherd, as encounters are associated with it
                                    ImportTask itask = bgShepherd.getImportTask(bulkImportId);
                                    if (itask == null) {
                                        bgFailure = "import could not be saved";
                                        System.out.println(
                                            "[ERROR] bg import could not load ImportTask for " +
                                            bulkImportId + "; the import is not saved");
                                    } else {
                                        Util.mark("success; writing final ImportTask update");
                                        itask.setProcessingProgress(1.0D);
                                        itask.setEncounters(importer.getEncounters());
                                        itask.addLog("import complete");
                                        if (bgSkipDetection && !bgBoxedImport) {
                                            itask.addLog("detection skipped; task complete");
                                            itask.setStatus("complete");
                                        } else {
                                            itask.setStatus("imported");
                                            bgEncAssets = generateEncAssets(
                                                importer.getEncounters());
                                        }
                                        bgShepherd.storeNewImportTask(itask);
                                        success = bgShepherd.commitDBTransactionWithStatus();
                                        if (!success) {
                                            bgFailure = "import could not be saved";
                                            System.out.println("[ERROR] bg import " + bulkImportId +
                                                " could not be saved");
                                        }
                                    }
                                }
                                bgRtn.put("success", success);
                            } catch (Exception ex) {
                                bgFailure = ex.toString();
                                System.out.println(
                                    "ERROR: background importing process on ImportTask " +
                                    bulkImportId + "failed with: " + ex);
                                ex.printStackTrace();
                            } finally {
                                try {
                                    if (bgShepherd != null) {
                                        if (success) bgShepherd.closeDBTransaction();
                                        else bgShepherd.rollbackAndClose();
                                    }
                                } finally {
                                    // any ending without a saved import (an exception, an Error,
                                    // blocked by media errors, a failed commit) leaves the reserved
                                    // task failed, not processing
                                    if (!success)
                                        markReservedFailed(context, bulkImportId,
                                            "processing-background", bgFailErrors, bgFailure);
                                }
                                // GH-1514: post-commit, queue deep reindex of touched
                                // individuals so sibling encounters pick up refreshed
                                // individualNumberEncounters. The bulkOpensearchIndex
                                // pass only does shallow individual doc indexing.
                                if (success && bgImporter != null) {
                                    org.ecocean.IndexingManager
                                        .queueIndividualsByIdForDeepReindex(bgShepherd,
                                            bgImporter.getTouchedIndividualIds());
                                }
                                if (success && (!bgSkipDetection || bgBoxedImport))
                                    initiateIA(context, bulkImportId, bgSkipIdentification,
                                        bgEncAssets, matchingSetFilter);
                            }
                            bgRtn.put("processingTime", System.currentTimeMillis() - startProcess);
                            archiveBulkJson(bgRtn,
                                "backgroundComplete_" + (success ? "success" : "failed"));
                            Util.mark("END [background] createImport() for " + bulkImportId,
                                startProcess);
                            BulkImporter.logProgress(bulkImportId, "doPost: bg DONE", startTime);
                        }
                    };
                    final RunningImports.Mark bgRunning = RunningImports.start(context,
                        bulkImportId);
                    running.set(bgRunning);
                    // a failed reservation (a duplicate included) throws here, before the launch
                    // guard: there is nothing to undo
                    reserveImportTask(context, bulkImportId, currentUser, payload,
                        "processing-background", boxedImport);
                    try {
                        launcher.accept(() -> {
                            try {
                                r.run();
                            } finally {
                                bgRunning.finish();
                            }
                        });
                        running.set(null); // the worker ends it
                    } catch (RuntimeException | Error launchFailure) {
                        // the worker has not claimed the task, and this request still holds the
                        // lock: free the ID so the same upload can be submitted again. The launch
                        // failure is what the request reports, whatever the cleanup does.
                        if (claimed.compareAndSet(false, true)) {
                            try {
                                undoReservation(context, bulkImportId);
                            } catch (Throwable cleanupFailure) {
                                launchFailure.addSuppressed(cleanupFailure);
                                // the task stays; it must not stay processing
                                markReservedFailed(context, bulkImportId, "processing-background",
                                    null, launchFailure.toString());
                            }
                        } else {
                            running.set(null); // the worker has started, and ends it
                        }
                        throw launchFailure;
                    }
                    rtn.put("processingTime", System.currentTimeMillis() - startProcess);
                    rtn.put("backgrounded", true);
                    rtn.put("success", true);
                    statusCode = 200;
                } else {
                    // foreground processing
                    running.set(RunningImports.start(context, bulkImportId));
                    reserveImportTask(context, bulkImportId, currentUser, payload,
                        "processing-foreground", boxedImport);
                    fgReserved = true;
                    int numNewErrors = dataErrors.length();
                    BulkImporter.logProgress(bulkImportId, "doPost: fg pre-createMediaAssets()",
                        startTime);
                    Map<String, MediaAsset> maMap = createMediaAssets(bulkImportId, validFiles,
                        dataErrors, myShepherd, startTime);
                    BulkImporter.logProgress(bulkImportId, "doPost: fg post-createMediaAssets()",
                        startTime);
                    // a group never loses a photo, whatever the tolerance
                    boolean blockedByMAErrors = missingGroupedAssets(grouped, maMap, dataErrors,
                        numNewErrors);
                    numNewErrors = dataErrors.length() - numNewErrors;
                    if (numNewErrors > 0) {
                        System.out.println(bulkImportId +
                            " foreground createMediaAssets() failed: " + dataErrors);
                        rtn.put("errors", dataErrors);
                        if (toleranceFailImportOnError) blockedByMAErrors = true;
                    }
                    rtn.put("numberMediaAssetsCreated", maMap.size());
                    if (blockedByMAErrors) {
                        fgErrors = dataErrors; // the finally marks the task failed with these
                        rtn.put("success", false);
                        statusCode = 400;
                    } else {
                        BulkImporter importer = new BulkImporter(bulkImportId, validatedRows, maMap,
                            currentUser, myShepherd, grouped.exactSlotMode(),
                            grouped.groupedMergedIndexes());
                        fgImporter = importer;
                        BulkImporter.logProgress(bulkImportId, "doPost: fg pre-createImport()",
                            startTime);
                        JSONObject results = importer.createImport();
                        BulkImporter.logProgress(bulkImportId, "doPost: fg post-createImport()",
                            startTime);
                        for (String rkey : results.keySet()) {
                            rtn.put(rkey, results.get(rkey));
                        }
                        if (!verboseReturn) {
                            rtn.remove("mediaAssets");
                            rtn.remove("encounters");
                            rtn.remove("sightings");
                            rtn.remove("individuals");
                        }
                        // we must use our shepherd, as encounters are associated with it
                        ImportTask itask = myShepherd.getImportTask(bulkImportId);
                        if (itask == null) {
                            System.out.println("[ERROR] fg import could not load ImportTask for " +
                                bulkImportId + "; the import is not saved");
                            rtn.put("success", false);
                            rtn.put("error", "import could not be saved");
                            statusCode = 500;
                        } else {
                            Util.mark("success; writing final ImportTask update");
                            itask.setProcessingProgress(1.0D);
                            itask.setEncounters(importer.getEncounters());
                            itask.addLog("import complete");
                            if (skipDetection && !boxedImport) {
                                itask.addLog("detection skipped; task complete");
                                itask.setStatus("complete");
                            } else {
                                itask.setStatus("imported");
                                encAssets = generateEncAssets(importer.getEncounters());
                            }
                            myShepherd.storeNewImportTask(itask);
                            rtn.put("success", true);
                            statusCode = 200;
                        }
                    }
                    rtn.put("processingTime", System.currentTimeMillis() - startProcess);
                    Util.mark("END [foreground] createImport() for " + bulkImportId, startProcess);
                    BulkImporter.logProgress(bulkImportId, "doPost: fg DONE", startTime);
                }
            }
        } catch (ServletException ex) { // should just be thrown, not caught (below)
            System.out.println("BulkImport.doPost() threw " + ex);
            ex.printStackTrace();
            rtn.put("error", ex.toString()); // for the task, see finally
            if (payload != null) archiveBulkJson(payload, "payload");
            throw ex;
        } catch (DuplicateImport dup) {
            statusCode = 409;
            refused = true;
            rtn.put("annotationsImported", false); // validation may have set it; nothing was imported
            System.out.println("BulkImport.doPost() returning 409: " + dup.getMessage());
            JSONObject err = new JSONObject();
            err.put("type", "DUPLICATE_IMPORT");
            err.put("code", ApiException.ERROR_RETURN_CODE_INVALID);
            err.put("details", dup.getMessage());
            rtn.put("errors", new JSONArray().put(err));
        } catch (ApiException apiEx) {
            statusCode = 400;
            System.out.println("BulkImport.doPost() returning 400 due to " + apiEx + " errors=" +
                apiEx.getErrors());
            rtn.put("errors", apiEx.getErrors());
        } catch (Exception ex) {
            rtn.put("error", ex.toString());
            statusCode = 500;
            ex.printStackTrace();
        } finally {
            boolean committed = false;
            if (myShepherd != null) {
                boolean commitWanted = (statusCode == 200) && !validateOnly;
                if (commitWanted) committed = myShepherd.commitDBTransactionWithStatus();
                if (committed) {
                    myShepherd.closeDBTransaction();
                } else {
                    myShepherd.rollbackAndClose();
                    // a foreground import (and its task's final status) was not saved; a
                    // background request's transaction holds only the lock, and the worker
                    // owns the task, so that request keeps its 200
                    if (commitWanted && fgReserved) {
                        statusCode = 500;
                        rtn.put("success", false);
                        rtn.put("error", "import could not be saved");
                    }
                }
            }
            // a foreground task this request reserved: anything but a saved import is a failure
            if (fgReserved && !committed)
                markReservedFailed(context, dupId, "processing-foreground", fgErrors,
                    rtn.optString("error", null));
            // GH-1514: post-commit, queue deep reindex of individuals touched by
            // the foreground import so sibling encounters refresh individualNumberEncounters.
            if ((statusCode == 200) && !validateOnly && (fgImporter != null)) {
                org.ecocean.IndexingManager.queueIndividualsByIdForDeepReindex(myShepherd,
                    fgImporter.getTouchedIndividualIds());
            }
            if ((statusCode == 200) && (!skipDetection || boxedImport))
                initiateIA(context, dupId, skipIdentification, encAssets, matchingSetFilter);
        }
        rtn.put("statusCode", statusCode);
        response.setStatus(statusCode);
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Content-Type", "application/json");
        response.getWriter().write(rtn.toString());
        if (!refused) {
            if (payload != null) archiveBulkJson(payload, "payload");
            archiveBulkJson(rtn, "return" + statusCode);
        }
        BulkImporter.logProgress(rtn.optString("bulkImportId", "(unknown)"), "doPost: fg EXIT",
            startTime);
    }

    protected void doDelete(HttpServletRequest request, HttpServletResponse response)
    throws ServletException, IOException {
        int statusCode = 500;
        JSONObject rtn = new JSONObject();

        rtn.put("success", false);
        String context = ServletUtilities.getContext(request);
        Shepherd myShepherd = new Shepherd(context);

        myShepherd.setAction("api.Bulk.doDelete");
        java.util.Set<String> touchedSurvivingIndividualIds =
            new java.util.LinkedHashSet<String>();
        myShepherd.beginDBTransaction();
        try {
            User currentUser = myShepherd.getUser(request);
            // refused here, before any task is looked up (a missing user keeps its 400)
            if (currentUser == null) throw new IOException("must provide id and user");
            if (!canManageImports(currentUser, myShepherd))
                throw new IOException("user does not have privileges to delete task");
            String uri = request.getRequestURI();
            String[] args = uri.substring(8).split("/");
            if (args.length < 2) throw new ServletException("bad api path");
            String bulkImportId = args[1];
            // this may throw IOException (and will if currentUser is null or cannot delete)
            touchedSurvivingIndividualIds = ImportTask.deleteWithRelated(bulkImportId,
                currentUser, myShepherd);
            statusCode = 204;
            rtn.put("success", true);
        } catch (RunningImports.StillRunningException ex) {
            System.out.println("BulkImport.doDelete() returning 409: " + ex.getMessage());
            statusCode = 409;
            rtn.put("error", ex.getMessage());
        } catch (IOException ex) {
            ex.printStackTrace();
            statusCode = 400;
            // mildly hacky:
            if (ex.getMessage().contains("does not have privileges")) statusCode = 403;
            rtn.put("error", ex.toString());
        } catch (ServletException ex) { // should just be thrown, not caught (below)
            throw ex;
        } catch (Exception ex) {
            ex.printStackTrace();
        } finally {
            if (statusCode == 204) {
                myShepherd.commitDBTransaction();
            } else {
                myShepherd.rollbackDBTransaction();
            }
            myShepherd.closeDBTransaction();
        }
        // GH-1514: post-commit, queue deep reindex of individuals that survived
        // the bulk-import delete so their remaining encounters refresh in OpenSearch.
        if (statusCode == 204) {
            org.ecocean.IndexingManager.queueIndividualsByIdForDeepReindex(myShepherd,
                touchedSurvivingIndividualIds);
        }
        response.setStatus(statusCode);
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Content-Type", "application/json");
        response.getWriter().write(rtn.toString());
    }

    // a MALFORMED_ROW error; rowNumber may be null (the request itself could not be read)
    static JSONObject malformedRow(Integer rowNumber, String details) {
        JSONObject err = new JSONObject();
        err.put("code", ApiException.ERROR_RETURN_CODE_INVALID);
        err.put("type", BulkValidatorException.TYPE_MALFORMED_ROW);
        if (rowNumber != null) err.put("rowNumber", rowNumber);
        err.put("details", details);
        return err;
    }

    // the request-level error for synonym columns (one entry per synonym set)
    static ApiException synonymColumns(List<List<String> > syn) {
        JSONArray synErrs = new JSONArray();
        for (List<String> syns : syn) {
            JSONObject err = new JSONObject();
            err.put("code", ApiException.ERROR_RETURN_CODE_INVALID);
            err.put("type", BulkValidatorException.TYPE_INVALID_SYNONYM);
            err.put("details", "synonym columns: " + String.join(", ", syns));
            err.put("fieldNames", syns);
            synErrs.put(err);
        }
        return new ApiException("duplicate columns due to synonyms in field names", synErrs);
    }

    /**
     * The request's rows as object rows, in sheet order: a positional request's rows must be
     * arrays, an object request's rows objects; anything else (null included) is a MALFORMED_ROW.
     * An object row holding one numbered column under two spellings ("Encounter.mediaAsset01" and
     * "Encounter.mediaAsset1") is refused whatever the tolerance, as the positional header check
     * refuses it.
     */
    static List<JSONObject> sourceRows(JSONArray rows, Set<String> fieldNames)
    throws ApiException {
        List<JSONObject> rtn = new ArrayList<JSONObject>(rows.length());
        for (int i = 0; i < rows.length(); i++) {
            Object raw = rows.opt(i);
            if (fieldNames != null) {
                if (!(raw instanceof JSONArray))
                    throw new ApiException("malformed row " + i, malformedRow(i,
                            "row " + i + " is not a list of values"));
                rtn.add(BulkImportUtil.rowFromPositional(fieldNames, (JSONArray)raw));
                continue;
            }
            if (!(raw instanceof JSONObject))
                throw new ApiException("malformed row " + i, malformedRow(i,
                        "row " + i + " is not an object"));
            JSONObject row = (JSONObject)raw;
            String[] aliases = BulkImportUtil.findIndexAliases(new HashSet<String>(row.keySet()));
            if (aliases != null) {
                JSONObject dupErr = new JSONObject();
                dupErr.put("code", ApiException.ERROR_RETURN_CODE_INVALID);
                dupErr.put("type", BulkValidatorException.TYPE_INVALID_DUPLICATE);
                dupErr.put("rowNumber", i);
                dupErr.put("details", aliases[0] + " and " + aliases[1] +
                    " are the same numbered column");
                dupErr.put("fieldName", aliases[1]);
                String key = GroupCollapse.echoKey(row.opt(GroupCollapse.GROUP_KEY));
                if (key != null) dupErr.put("groupKey", key);
                throw new ApiException("duplicate columns: " + aliases[0] + ", " + aliases[1],
                        dupErr);
            }
            rtn.add(row);
        }
        return rtn;
    }

    /**
     * An object request with any grouped row: a year column and a millis column anywhere on the
     * sheet (blank cells and ungrouped rows included) are refused once, as the positional header
     * check refuses them. Object requests without a grouped row keep their per-row check.
     */
    static void checkGroupedDateColumns(List<JSONObject> rows)
    throws ApiException {
        boolean anyGrouped = false;
        Set<String> names = new HashSet<String>();
        for (JSONObject row : rows) {
            names.addAll(row.keySet());
            Object key = row.opt(GroupCollapse.GROUP_KEY);
            if ((key != null) && (key != JSONObject.NULL) &&
                (!(key instanceof String) || !((String)key).trim().isEmpty()))
                anyGrouped = true;
        }
        if (!anyGrouped) return;
        boolean year = names.contains("Encounter.year") || names.contains("Sighting.year");
        if (!year || Collections.disjoint(names, BulkValidator.DATE_MILLIS_FIELDS)) return;
        List<String> syns = new ArrayList<String>();
        for (String f : BulkValidator.DATE_EXCLUSIVE) {
            if (names.contains(f)) syns.add(f);
        }
        throw synonymColumns(List.of(syns));
    }

    /**
     * After createMediaAssets: every photo of a group must have its MediaAsset. A grouped photo
     * without one (and without the creation error createMediaAssets already reported since
     * errorsBefore) gets an INVALID_IMAGE error. True when any is missing: the import is blocked
     * whatever the tolerance.
     */
    static boolean missingGroupedAssets(GroupedRows g, Map<String, MediaAsset> maMap,
        JSONArray dataErrors, int errorsBefore) {
        boolean missing = false;
        Set<String> reported = new HashSet<String>();
        for (int i = errorsBefore; i < dataErrors.length(); i++) {
            JSONObject err = dataErrors.optJSONObject(i);
            if ((err != null) && err.has("filename")) reported.add(err.optString("filename"));
        }
        for (String filename : g.groupedFilenames()) {
            if (maMap.get(filename) != null) continue;
            missing = true;
            if (reported.contains(filename)) continue;
            JSONObject err = new JSONObject();
            err.put("type", "INVALID_IMAGE");
            err.put("details", filename + " could not be imported");
            JSONObject singleErr = new JSONObject(err.toString());
            singleErr.put("code", "INVALID");
            err.put("errors", new JSONArray().put(singleErr));
            err.put("filename", filename);
            dataErrors.put(err);
            System.out.println("[ERROR] grouped photo " + filename + " has no MediaAsset");
        }
        return missing;
    }

    // one reference to an uploaded file from a photo slot of a validated (merged) row
    private static class SlotRef {
        int row;          // merged row
        int sourceRow;    // the source row and slot the photo came from, for ordering and messages
        int sourceSlot;
        String bareField;
        String bboxField;
        int[] box;     // null when the slot is not boxed
        double theta;
        boolean thetaRejected;   // its angle failed validation: the box will not be imported
    }

    private static final Comparator<SlotRef> SOURCE_ORDER = Comparator.comparingInt(
        (SlotRef r) -> r.sourceRow).thenComparingInt(r -> r.sourceSlot);

    /**
     * Bulk-import boxes (spec 4.2 import layer), both modes. The boxed-import predicate is read
     * first, over every validated .bbox value, independent of whether the photo was uploaded.
     * Then, for every file referenced by a boxed slot: rows naming that file without a box get
     * their error (independent of the file's readability); fastFileValidation and a header-only
     * dimension read run once per file (cached in the two maps; a file failing either is marked
     * invalid for the later file loop so it is never created); every box must lie within the
     * image (long arithmetic, the edge equal to the image size allowed) and no identical box
     * (x,y,width,height,theta; -0.0 counts as 0.0) may appear twice on one file. Filenames are
     * matched exactly as uploaded (only a blank cell counts as empty). References are taken in
     * source order (source row, then source slot), so the later one in the sheet is the one
     * blamed, and messages name source rows. Findings are written into the merged row maps under
     * the slot's field; the aggregation maps them back to source cells. Un-boxed photos of a
     * boxed import get one UNBOXED_PHOTOS warning. Returns the predicate.
     */
    private boolean checkBoxedFiles(GroupedRows g, Map<String, File> fileByName,
        JSONArray dataWarnings, Map<String, Boolean> fileValid, Map<String, int[]> fileDims) {
        List<Map<String, Object> > validatedRows = g.mergedRows();
        boolean anyBox = false;
        for (Map<String, Object> row : validatedRows) {
            for (String name : BulkImportUtil.findIndexedFieldNames(row.keySet(),
                "Encounter.mediaAsset.bbox")) {
                if (name == null) continue;
                Object bv = row.get(name);
                if ((bv instanceof BulkValidator) && !((BulkValidator)bv).valueIsNull()) anyBox = true;
            }
        }
        if (!anyBox) return false;
        Map<String, List<SlotRef> > boxedRefs = new LinkedHashMap<String, List<SlotRef> >();
        Map<String, List<SlotRef> > plainRefs = new LinkedHashMap<String, List<SlotRef> >();
        for (int r = 0; r < validatedRows.size(); r++) {
            Map<String, Object> row = validatedRows.get(r);
            List<String> bare = BulkImportUtil.findIndexedFieldNames(row.keySet(),
                "Encounter.mediaAsset");
            Map<String, List<String> > boxFields = BulkImportUtil.boxFieldNames(row.keySet());
            for (int n = 0; n < bare.size(); n++) {
                String bareName = bare.get(n);
                if (bareName == null) continue;
                Object bareObj = row.get(bareName);
                if (!(bareObj instanceof BulkValidator)) continue; // already an error (e.g. no such file)
                String filename = ((BulkValidator)bareObj).getValueString();
                if ((filename == null) || filename.trim().isEmpty()) continue;
                SlotRef ref = new SlotRef();
                ref.row = r;
                ref.sourceRow = g.membersOf(r).get(0);
                ref.sourceSlot = n;
                if (g.isGrouped(r)) {
                    List<GroupedRows.Cell> cells = g.contributorsOf(r, bareName);
                    BulkImportUtil.Slot slot = cells.isEmpty() ? null :
                        BulkImportUtil.slotOf(cells.get(0).field);
                    if (slot != null) {
                        ref.sourceRow = cells.get(0).row;
                        ref.sourceSlot = slot.index;
                    }
                }
                ref.bareField = bareName;
                ref.bboxField = BulkImportUtil.boxFieldName(boxFields, "bbox", n);
                Object bboxObj = row.get(ref.bboxField);
                if ((bboxObj instanceof BulkValidator) && !((BulkValidator)bboxObj).valueIsNull()) {
                    try {
                        ref.box = BulkValidator.parseBbox(((BulkValidator)bboxObj).getValueString(),
                            ref.bboxField);   // canonical already, cannot fail
                    } catch (BulkValidatorException ex) {
                        row.put(ref.bboxField, ex);
                        continue;
                    }
                    Object thetaObj = row.get(BulkImportUtil.boxFieldName(boxFields, "theta", n));
                    ref.thetaRejected = (thetaObj instanceof Exception);
                    ref.theta = ((thetaObj instanceof BulkValidator) &&
                        !((BulkValidator)thetaObj).valueIsNull()) ?
                        ((BulkValidator)thetaObj).getValueDouble() : 0.0;
                    if (ref.theta == 0.0) ref.theta = 0.0; // -0.0 and 0.0 are the same box
                    if (!boxedRefs.containsKey(filename))
                        boxedRefs.put(filename, new ArrayList<SlotRef>());
                    boxedRefs.get(filename).add(ref);
                } else {
                    if (!plainRefs.containsKey(filename))
                        plainRefs.put(filename, new ArrayList<SlotRef>());
                    plainRefs.get(filename).add(ref);
                }
            }
        }
        // before any decision: which reference is first decides which later one is blamed
        for (List<SlotRef> refs : boxedRefs.values()) refs.sort(SOURCE_ORDER);
        for (List<SlotRef> refs : plainRefs.values()) refs.sort(SOURCE_ORDER);
        for (Map.Entry<String, List<SlotRef> > e : boxedRefs.entrySet()) {
            String filename = e.getKey();
            List<SlotRef> refs = e.getValue();
            List<SlotRef> plain = plainRefs.get(filename);
            if (plain != null) {
                for (SlotRef ref : plain) {
                    BulkImportUtil.putIfClean(validatedRows.get(ref.row), ref.bareField,
                        new BulkValidatorException("photo " + filename + " has a box on row " +
                        refs.get(0).sourceRow + " but none here",
                        ApiException.ERROR_RETURN_CODE_INVALID,
                        BulkValidatorException.TYPE_INVALID_VALUE, ref.bareField));
                }
            }
            File file = fileByName.get(filename);
            if (file == null) continue; // reported by the rows loop already
            if (!fileValid.containsKey(filename))
                fileValid.put(filename, Util.fastFileValidation(file));
            String problem = null;
            int[] dims = null;
            if (!fileValid.get(filename)) {
                problem = filename + " is not a valid file";
            } else {
                if (!fileDims.containsKey(filename))
                    fileDims.put(filename, Util.fastImageDimensions(file));
                dims = fileDims.get(filename);
                if (dims == null) {
                    problem = filename + ": image size could not be read";
                    fileValid.put(filename, Boolean.FALSE); // never created by the later file loop
                }
            }
            if (problem != null) {
                for (SlotRef ref : refs) {
                    BulkImportUtil.putIfClean(validatedRows.get(ref.row), ref.bareField,
                        new BulkValidatorException(problem, ApiException.ERROR_RETURN_CODE_INVALID,
                        BulkValidatorException.TYPE_INVALID_VALUE, ref.bareField));
                }
                continue;
            }
            Set<String> seenBoxes = new HashSet<String>();
            for (SlotRef ref : refs) {
                String canonical = BulkValidator.canonicalBbox(ref.box);
                long x = ref.box[0], y = ref.box[1], w = ref.box[2], h = ref.box[3];
                if ((x + w > dims[0]) || (y + h > dims[1])) {
                    BulkImportUtil.putIfClean(validatedRows.get(ref.row), ref.bboxField,
                        new BulkValidatorException("box " + canonical + " exceeds image " + dims[0] +
                        "x" + dims[1], ApiException.ERROR_RETURN_CODE_INVALID,
                        BulkValidatorException.TYPE_INVALID_VALUE, ref.bboxField));
                    continue;
                }
                // its real angle is unknown and it will not be imported: it neither is nor
                // makes a duplicate
                if (ref.thetaRejected) continue;
                if (!seenBoxes.add(canonical + "@" + ref.theta)) {
                    BulkImportUtil.putIfClean(validatedRows.get(ref.row), ref.bboxField,
                        new BulkValidatorException("box " + canonical + " on " + filename +
                        " duplicates an earlier row", ApiException.ERROR_RETURN_CODE_INVALID,
                        BulkValidatorException.TYPE_INVALID_DUPLICATE, ref.bboxField));
                }
            }
        }
        List<String> unboxed = new ArrayList<String>();
        for (String fn : plainRefs.keySet()) {
            if (!boxedRefs.containsKey(fn)) unboxed.add(fn);
        }
        if (!unboxed.isEmpty()) {
            JSONObject warn = new JSONObject();
            warn.put("type", "UNBOXED_PHOTOS");
            warn.put("details", unboxed.size() +
                " photos have no box and will be imported without detection");
            warn.put("filenames", new JSONArray(unboxed));
            dataWarnings.put(warn);
        }
        return true;
    }

    private Map<String, MediaAsset> createMediaAssets(String bulkImportId, List<File> files,
        JSONArray dataErrors, Shepherd myShepherd, long startTime) {
        Map<String, MediaAsset> maMap = new HashMap<String, MediaAsset>();
        int ct = 0;

        for (File file : files) {
            ct++;
            String filename = file.getName();
            try {
                MediaAsset ma = UploadedFiles.makeMediaAsset(bulkImportId, file, myShepherd);
                maMap.put(filename, ma);
            } catch (ApiException apiEx) {
                JSONObject err = new JSONObject();
                err.put("filename", filename);
                err.put("mediaAssetError", true);
                err.put("errors", apiEx.getErrors());
                err.put("details", apiEx.toString());
                dataErrors.put(err);
                System.out.println("[ERROR] " + filename + " MediaAsset creation: " + apiEx);
            }
            if (ct % 100 == 1)
                BulkImporter.logProgress(bulkImportId, "doPost: createMediaAssets() ct=" + ct,
                    startTime);
            // just to save a little db overhead, we only do this every 10 files
            if (ct % 10 == 0) {
                // this 20% has to be coordinated with BulkImporter values
                Double progress = 0.2D * new Double(ct) / new Double(files.size());
                importTaskSet(myShepherd.getContext(), bulkImportId, progress, null);
            }
        }
        System.out.println("[INFO] created " + maMap.size() + " MediaAssets from " + files.size() +
            " files");
        return maMap;
    }

    // Reserves the ImportTask for this upload, committed before it returns (so the row guards the
    // ID while the request still holds its advisory lock). An existing task is a duplicate; any
    // other failure propagates and nothing is imported. annotationsImported is the server's own
    // predicate (bulk-import boxes, spec 4.5), so a client cannot supply it in the payload.
    void reserveImportTask(String context, String id, User user, JSONObject payload,
        String status, boolean annotationsImported)
    throws Exception {
        if ((user == null) || (user.getId() == null))
            throw new IllegalStateException("reservation needs a user with an id");
        Shepherd sh = new Shepherd(context);
        try {
            sh.setAction("BulkImport.reserveImportTask");
            sh.beginDBTransaction();
            if (!sh.isDBTransactionActive())
                throw new IllegalStateException("database transaction unavailable");
            if (sh.findImportTask(id) != null) throw new DuplicateImport(id);
            // loaded on our shepherd; a user that cannot be loaded throws instead of reading as null
            User creator = sh.getPM().getObjectById(User.class, user.getId());
            if (creator == null)
                throw new IllegalStateException("reservation could not load user " + user.getId());
            ImportTask task = new ImportTask(creator, id);
            task.setProcessingProgress(0.0D);
            task.setStatus(status);
            task.setEncounters(new ArrayList<Encounter>()); // readable and deletable before the import
            JSONObject passedParams = new JSONObject();
            for (String k : payload.keySet()) {
                if (k.equals("rows") || k.equals("fieldNames")) continue; // skip the data, basically
                passedParams.put(k, payload.get(k));
            }
            passedParams.put(ImportTask.PARAM_ANNOTATIONS_IMPORTED, annotationsImported);
            task.setPassedParameters(passedParams);
            sh.getPM().makePersistent(task);
            if (!sh.commitDBTransactionWithStatus())
                throw new IOException("could not reserve ImportTask " + id);
        } catch (Exception ex) {
            try {
                sh.rollbackAndClose();
            } catch (Exception rollbackEx) { // the original failure is the one to report
                System.out.println("reserveImportTask(" + id + ") rollback failed: " + rollbackEx);
                rollbackEx.printStackTrace();
            }
            throw ex;
        }
        sh.closeDBTransaction();
        Util.mark("reserveImportTask(" + id + ", " + status + ")");
    }

    // Removes the task reserveImportTask committed, when the worker could not be started. Called
    // while the request still holds the lock, so the task is still this request's own. A failure
    // propagates (after the Shepherd is closed); the caller attaches it to the launch failure.
    void undoReservation(String context, String id)
    throws Exception {
        Shepherd sh = new Shepherd(context);
        try {
            sh.setAction("BulkImport.undoReservation");
            sh.beginDBTransaction();
            if (!sh.isDBTransactionActive())
                throw new IllegalStateException("database transaction unavailable");
            ImportTask task = sh.findImportTask(id);
            if (task != null) sh.getPM().deletePersistent(task);
            if (!sh.commitDBTransactionWithStatus())
                throw new IOException("could not remove reserved ImportTask " + id);
        } catch (Exception ex) {
            try {
                sh.rollbackAndClose();
            } catch (Exception rollbackEx) {
                ex.addSuppressed(rollbackEx);
            }
            throw ex;
        }
        sh.closeDBTransaction();
        Util.mark("undoReservation(" + id + ")");
    }

    // Marks the task this request reserved "failed", on the request's context. The errors that
    // blocked the import, when given, replace the task's; a failure is added to them, so the task
    // always says why it failed. Only a task still in the status it was reserved with changes: a
    // finished task, one handed on (e.g. "processing-detection"), or one replaced under the same ID
    // in another state is left alone. Best effort: a failure is logged, never thrown.
    private void markReservedFailed(String context, String id, String reservedStatus,
        JSONArray errors, String failure) {
        if (id == null) return;
        Shepherd sh = null;
        try {
            sh = new Shepherd(context);
            sh.setAction("BulkImport.markReservedFailed");
            sh.beginDBTransaction();
            ImportTask task = sh.findImportTask(id);
            String status = (task == null) ? null : task.getStatus();
            if (!reservedStatus.equals(status)) {
                System.out.println("markReservedFailed(" + id + "): status " + status +
                    ", left as is");
                sh.rollbackAndClose();
                return;
            }
            task.setStatus("failed");
            task.addLog("status: failed");
            if ((errors == null) || (failure != null)) {
                JSONArray all = (errors == null) ? task.getErrors() : errors;
                if (all == null) all = new JSONArray();
                JSONObject err = new JSONObject();
                err.put("type", "IMPORT_FAILED");
                err.put("details", (failure == null) ? "import failed unexpectedly" : failure);
                errors = all.put(err);
            }
            task.setErrors(errors);
            task.addLog("errors: " + errors);
            if (!sh.commitDBTransactionWithStatus()) {
                System.out.println("[ERROR] markReservedFailed(" + id +
                    "): commit failed; the task stays " + status);
                sh.rollbackAndClose();
                return;
            }
            sh.closeDBTransaction();
            Util.mark("markReservedFailed(" + id + ")");
        } catch (Exception ex) {
            System.out.println("[ERROR] markReservedFailed(" + id + ") failed: " + ex);
            ex.printStackTrace();
            if (sh != null) sh.rollbackAndClose();
        }
    }

    // this assumes task was created! and: we always ignore nulls
    private void importTaskSet(String context, String id, Double progress, JSONArray errors) {
        if (id == null) return;
        Shepherd taskShepherd = new Shepherd(context);
        taskShepherd.setAction("BulkImport.importTaskSet");
        taskShepherd.beginDBTransaction();
        try {
            ImportTask itask = taskShepherd.getImportTask(id);
            if (itask == null) return;
            if (progress != null) itask.setProcessingProgress(progress);
            if (errors != null) {
                itask.setErrors(errors);
                itask.addLog("errors: " + errors);
            }
            taskShepherd.storeNewImportTask(itask);
            taskShepherd.commitDBTransaction();
        } catch (Exception ex) {
            ex.printStackTrace();
            taskShepherd.rollbackDBTransaction();
        } finally {
            taskShepherd.closeDBTransaction();
        }
        Util.mark("importTaskSet(" + id + ": " + progress + "% [etc] )");
    }

    // based on behavior in sendToIA() from import.jsp
    private void initiateIA(String context, String importId, boolean skipIdent,
        JSONObject encAssets, JSONObject matchingSetFilter) {
        Util.mark("[INFO] > > > > > > BulkImport.initiateIA(" + importId + ") with encAssets=" +
            encAssets);
        if ((importId == null) || (encAssets == null) || (encAssets.length() < 1)) return;
        Shepherd myShepherd = new Shepherd(context);
        myShepherd.setAction("BulkImport.initiateIA()");
        myShepherd.beginDBTransaction();
        try {
            ImportTask itask = myShepherd.getImportTask(importId);
            if (itask == null) throw new IOException("could not load ImportTask " + importId);
            itask.setStatus("processing-detection");
            myShepherd.getPM().makePersistent(itask);
            // build data to send to handleBulkImport()
            JSONObject taskParams = new JSONObject();
            taskParams.put("importTaskId", importId);
            taskParams.put("skipIdent", skipIdent);
            if (!skipIdent) taskParams.put("matchingSetFilter", matchingSetFilter);
            JSONObject data = new JSONObject();
            data.put("taskParameters", taskParams);
            data.put("bulkImport", encAssets);
            Util.mark("[INFO] > > > > > > data => " + data);
            JSONObject res = new JSONObject();
            res.put("success", false);
            JSONObject rtn = IAGateway.handleBulkImport(data, res, myShepherd, context,
                IA.getBaseURL(context));
            Util.mark("[INFO] > > > > > > rtn => " + rtn);
            if (!rtn.optBoolean("success", false))
                itask.addLog("IA hand-off failed: " + rtn.optString("error", "unknown"));
            myShepherd.commitDBTransaction();
        } catch (Exception ex) {
            System.out.println("[ERROR] BulkImport.initiateIA(" + importId + ") failed with " + ex);
            ex.printStackTrace();
            myShepherd.rollbackDBTransaction();
        } finally {
            myShepherd.closeDBTransaction();
        }
    }

    private JSONObject generateEncAssets(List<Encounter> encs) {
        if (Util.collectionIsEmptyOrNull(encs)) return null;
        int numAssets = 0;
        JSONObject ea = new JSONObject();
        for (Encounter enc : encs) {
            JSONArray maIds = new JSONArray();
            for (MediaAsset ma : enc.getMedia()) {
                if ((ma != null) && (ma.getIdInt() > 0)) {
                    maIds.put(ma.getIdInt());
                    numAssets++;
                }
            }
            ea.put(enc.getId(), maIds);
        }
        if (numAssets < 1) return null;
        return ea;
    }

    private void archiveBulkJson(JSONObject payload, String suffix) {
        String path = BulkImportUtil.bulkImportArchiveFilepath(payload.optString("bulkImportId",
            "__FAIL__"), suffix);

        try {
            Util.writeToFile(payload.toString(4), path);
        } catch (java.io.FileNotFoundException ex) {}
    }

    /**
     * Original (user-supplied) file names of the given assets, in order, for display
     * on the bulk import task pages (issue #1795). An asset whose name cannot be
     * resolved (e.g. a legacy asset with a missing or invalid path) is skipped, so one
     * bad asset never breaks the whole task view.
     */
    public static List<String> imageFilenames(List<MediaAsset> assets) {
        List<String> names = new ArrayList<String>();

        if (assets == null) return names;
        for (MediaAsset ma : assets) {
            if (ma == null) continue;
            try {
                String fn = ma.getUserFilename();
                if (Util.stringExists(fn)) names.add(fn);
            } catch (RuntimeException ex) {
                // log the id only: MediaAsset.toString() can throw on the same bad data
                System.out.println("[WARNING] BulkImport.imageFilenames() skipping MediaAsset " +
                    ma.getIdInt() + ": " + ex);
            }
        }
        return names;
    }

    private static JSONObject taskJson(ImportTask task, boolean detailed, Shepherd myShepherd) {
        JSONObject jt = new JSONObject();

        jt.put("id", task.getId());
        jt.put("creator",
            task.getCreator() ==
            null ? JSONObject.NULL : task.getCreator().infoJSONObject(myShepherd));
        jt.put("dateCreated", task.getCreated());
        jt.put("sourceName", task.getSourceName());
        jt.put("matchingLocations", task.getMatchingLocations());
        jt.put("legacy", task.isLegacy());
        jt.put("errors", task.getErrors());
        // "importPercent" was deemed more consistent and useful
        jt.put("importPercent", task.getProcessingProgress());
        jt.put("numberEncounters", task.numberEncounters());

        // FIXME - this status may get tweaked below. hacky. we should figure out a way to
        // set it properly when IA pipeline is finished
        String persistedStatus = task.getStatus();
        jt.put("status", persistedStatus);
        jt.put("_statusPersisted", persistedStatus);
        // FIXME see note on iaSummaryJson() about how this is slow, therefore
        // we move it inside detailed==true, but this makes status fubar! :(
        if (detailed) {
            JSONObject iaSummary = task.iaSummaryJson(myShepherd);
            jt.put("iaSummary", iaSummary);
            if (iaSummary.optBoolean("pipelineStarted", false)) {
                if (iaSummary.optBoolean("pipelineComplete", false)) {
                    jt.put("status", "complete");
                } else if ("complete".equals(persistedStatus)) {
                    // i guess this means we dont trust this complete, so...
                    jt.put("status", "processing-pipeline");
                }
            }
        }
        Set<String> indivIds = new HashSet<String>();
        if (task.numberEncounters() > 0) {
            JSONArray encArr = new JSONArray();
            for (Encounter enc : task.getEncountersOrderByCreated()) {
                JSONObject encj = new JSONObject();
                encj.put("id", enc.getId());
                if (detailed) {
                    encj.put("id", enc.getId());
                    encj.put("date", enc.getDate());
                    encj.put("createdMillis", enc.getDWCDateAddedLong());
                    encj.put("occurrenceId", enc.getOccurrenceID());
                    if (enc.hasMarkedIndividual()) {
                        indivIds.add(enc.getIndividualID());
                        encj.put("individualId", enc.getIndividualID());
                        encj.put("individualDisplayName", enc.getDisplayName());
                    }
                    // The JSON key is numberMediaAssets and the UI labels the
                    // column "image count", so it must reflect the number of
                    // MediaAssets uploaded for this encounter — not the
                    // annotation count. numAnnotations can inflate post-
                    // detection (multiple objects per image) and is zero
                    // pre-detection, neither of which match user expectation.
                    List<MediaAsset> encMedia = enc.getMedia();
                    encj.put("numberMediaAssets", encMedia.size());
                    // Issue #1795: lets the task page show which image(s) each encounter came from
                    encj.put("mediaAssetFilenames", new JSONArray(imageFilenames(encMedia)));
                    User sub = enc.getSubmitterUser(myShepherd);
                    if (sub != null)
                        encj.put("submitter", sub.infoJSONObject(myShepherd));
                }
                encArr.put(encj);
            }
            jt.put("encounters", encArr);
            jt.put("numberMarkedIndividuals", indivIds.size());
        }
        return jt;
    }
}
