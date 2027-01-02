package org.ecocean.api;

import java.io.IOException;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.ServletException;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.json.JSONArray;
import org.json.JSONObject;

import org.ecocean.api.bulk.BulkValidatorException;
import org.ecocean.Annotation;
import org.ecocean.Base;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.media.AssetStore;
import org.ecocean.media.MediaAsset;
import org.ecocean.media.MediaAssetFactory;
import org.ecocean.MarkedIndividual;
import org.ecocean.Occurrence;
import org.ecocean.OpenSearch;
import org.ecocean.resumableupload.UploadServlet;
import org.ecocean.servlet.IndividualAddEncounter;
import org.ecocean.servlet.ReCAPTCHA;
import org.ecocean.servlet.ServletUtilities;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.ShepherdPMF;
import org.ecocean.User;
import org.ecocean.Util;

// note: this is for use on any Base object (MarkedIndividual, Encounter, Occurrence)
public class BaseObject extends ApiBase {
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
    throws ServletException, IOException {
        doPost(request, response);
    }

    protected void doPatch(HttpServletRequest request, HttpServletResponse response)
    throws ServletException, IOException {
        doPost(request, response);
    }

    protected void doPost(HttpServletRequest request, HttpServletResponse response)
    throws ServletException, IOException {
        String uri = request.getRequestURI();
        if ((request.getContextPath() + "/api/v3/occurrences/info/detail").equals(uri)) {
            new OccurrenceDetail().handle(request, response);
            return;
        }
        String[] args = uri.substring(8).split("/");

        if (args.length < 1) throw new ServletException("Bad path");
        // System.out.println("args => " + java.util.Arrays.toString(args));

        JSONObject payload = null;
        JSONArray payloadArray = null;
        String requestMethod = request.getMethod();
        if (requestMethod.equals("POST")) {
            payload = ServletUtilities.jsonFromHttpServletRequest(request);
        } else if (requestMethod.equals("PATCH")) {
            payloadArray = ServletUtilities.jsonArrayFromHttpServletRequest(request);
        }
        // GET is allowed through without user/captcha
        if (!requestMethod.equals("GET") && !ReCAPTCHA.sessionIsHuman(request)) {
            response.setStatus(401);
            response.setHeader("Content-Type", "application/json");
            response.getWriter().write("{\"success\": false}");
            return;
        }
/*
        if (!(args[0].equals("encounters") || args[0].equals("individuals") || args[0].equals("occurrences")))
            throw new ServletException("Bad class");
 */
        if (payload != null) payload.put("_class", args[0]);
        JSONObject rtn = null;
        if (requestMethod.equals("POST")) {
            rtn = processPost(request, args, payload);
        } else if (requestMethod.equals("PATCH")) {
            rtn = processPatch(request, args, payloadArray);
        } else if (requestMethod.equals("GET")) {
            rtn = processGet(request, args);
        } else {
            throw new ServletException("Invalid method");
        }
        int statusCode = rtn.optInt("statusCode", 500);

        response.setStatus(statusCode);
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Content-Type", "application/json");
        response.getWriter().write(rtn.toString());
    }

    protected JSONObject processPost(HttpServletRequest request, String[] args, JSONObject payload)
    throws ServletException, IOException {
        if (payload == null) throw new ServletException("empty payload");
        JSONObject rtn = new JSONObject();
        Encounter encounterForIA = null;
        rtn.put("success", false);

        Set<String> filenames = new HashSet<String>();
        JSONArray fnArr = payload.optJSONArray("assetFilenames");
        if (fnArr != null) {
            for (int i = 0; i < fnArr.length(); i++) {
                String fn = fnArr.optString(i, null);
                if (fn != null) filenames.add(fn);
            }
        }
        List<File> files = UploadedFiles.findFiles(request, payload.optString("submissionId", null),
            filenames);
        String context = ServletUtilities.getContext(request);
        Shepherd myShepherd = new Shepherd(context);
        myShepherd.setAction("api.BaseObject.processPost");
        myShepherd.beginDBTransaction();
        User currentUser = myShepherd.getUser(request);
        payload.put("_currentUser", currentUser); // hacky yes, but works. i am going to allow it.
        String langCode = ServletUtilities.getLanguageCode(request);

        // for background child assets, which has to be after all persisted
        List<Integer> maIds = new ArrayList<Integer>();
        Base obj = null;
        try {
            String cls = payload.optString("_class");
            switch (cls) {
            case "encounters":
                // we need to know the id ahead of time for the file strucure
                String encId = Util.generateUUID();
                payload.put("_id", encId);
                Map<File, MediaAsset> mas = makeMediaAssets(encId, files, myShepherd);
                JSONArray invalidFilesArr = new JSONArray();
                List<MediaAsset> validMAs = new ArrayList<MediaAsset>();
                for (File file : mas.keySet()) {
                    MediaAsset ma = mas.get(file);
                    if (ma == null) {
                        JSONObject el = new JSONObject();
                        el.put("filename", file.getName());
                        invalidFilesArr.put(el);
                    } else {
                        validMAs.add(ma);
                    }
                }
                rtn.put("invalidFiles", invalidFilesArr);
                if ((validMAs.size() < 1) && (currentUser == null)) {
                    JSONObject error = new JSONObject();
                    error.put("fieldName", "assetFilenames");
                    error.put("code", ApiException.ERROR_RETURN_CODE_REQUIRED);
                    throw new ApiException("anonymous submission requires valid files", error);
                }
                // might be better to create encounter first; in case it fails.
                // or should failing file/MA above happen first and block encounter?
                obj = Encounter.createFromApi(payload, files, myShepherd);
                Encounter enc = (Encounter)obj;
                myShepherd.getPM().makePersistent(enc);
                encounterForIA = enc;
                String txStr = enc.getTaxonomyString();
                JSONArray assetsArr = new JSONArray();
                ArrayList<Annotation> anns = new ArrayList<Annotation>();
                for (MediaAsset ma : validMAs) {
                    MediaAssetFactory.save(ma, myShepherd);
                    anns.add(new Annotation(txStr, ma));
                    JSONObject maj = new JSONObject();
                    maj.put("filename", ma.getFilename());
                    maj.put("id", ma.getId());
                    maj.put("uuid", ma.getUUID());
                    maj.put("url", ma.webURL());
                    assetsArr.put(maj);
                    maIds.add(ma.getIdInt());
                }
                rtn.put("assets", assetsArr);
                enc.setAnnotations(anns);
                // these are needed for display in results
                rtn.put("locationId", enc.getLocationID());
                rtn.put("submissionDate", enc.getDWCDateAdded());
                // The sighting detail route requires a researcher. Keep anonymous
                // confirmations and their encounter-only access unchanged.
                if (currentUser != null && request.isUserInRole("researcher"))
                    rtn.put("occurrenceId", enc.getOccurrenceID());
                break;
            case "occurrences":
                if (currentUser == null) {
                    rtn.put("statusCode", 401);
                    rtn.put("error", "access denied");
                } else {
                    obj = Occurrence.createFromApi(payload, files, myShepherd);
                }
                break;
            case "individuals":
                if (currentUser == null) {
                    rtn.put("statusCode", 401);
                    rtn.put("error", "access denied");
                } else {
                    obj = MarkedIndividual.createFromApi(payload, files, myShepherd);
                }
                break;
            case "annotations":
                if (currentUser == null) {
                    rtn.put("statusCode", 401);
                    rtn.put("error", "access denied");
                } else {
                    obj = Annotation.createFromApi(payload, files, myShepherd);
                    // Another animal on a shared photo can create a new encounter.
                    // Return the actual parent only when the researcher can open it.
                    if (obj instanceof Annotation && request.isUserInRole("researcher")) {
                        List<Encounter> parents = ((Annotation)obj).parentEncounters(myShepherd);
                        if (parents.size() == 1 &&
                            new RecordGrants(request, myShepherd, currentUser).authorized(parents.get(0)))
                            rtn.put("encounterId", parents.get(0).getId());
                    }
                }
                break;
            default:
                throw new ApiException("bad class");
            }
            // add for any flavor of Base
            if (obj != null) {
                rtn.put("id", obj.getId());
                rtn.put("class", cls);
                rtn.put("statusCode", 200);
                rtn.put("success", true);
            }
        } catch (ApiException apiEx) {
            System.out.println("BaseObject.processPost() returning 400 due to " + apiEx +
                " [errors=" + apiEx.getErrors() + "] on payload " + payload);
            rtn.put("statusCode", 400);
            rtn.put("errors", apiEx.getErrors());
            rtn.put("debug", apiEx.toString());
        }
        if ((obj != null) && (rtn.optInt("statusCode", 0) == 200)) {
            System.out.println("BaseObject.processPost() success (200) creating " + obj +
                " from payload " + payload);
            if (encounterForIA != null) { // encounter-specific needs
                myShepherd.commitDBTransaction();
                MediaAsset.updateStandardChildrenBackground(context, maIds);
                encounterForIA.sendToIA(myShepherd);
                encounterForIA.sendCreationEmails(myShepherd, langCode);
            } else {
                myShepherd.commitDBTransaction();
            }
            // not sure what this is for, but servlet/EncounterForm did it so guessing its important
            ShepherdPMF.getPMF(context).getDataStoreCache().evictAll();
        } else {
            myShepherd.rollbackDBTransaction();
        }
        myShepherd.closeDBTransaction();
        return rtn;
    }

    protected JSONObject processGet(HttpServletRequest request, String[] args)
    throws ServletException, IOException {
        JSONObject rtn = new JSONObject();

        rtn.put("success", false);
        rtn.put("statusCode", 500);
        String context = ServletUtilities.getContext(request);
        Shepherd myShepherd = new Shepherd(context);
        myShepherd.setAction("api.BaseObject.processGet");
        myShepherd.beginDBTransaction();

        try {
            User currentUser = myShepherd.getUser(request);
            Base obj = null;
            if ((args.length > 1) && Util.stringExists(args[1]))
                obj = Base.getByClassnameAndId(myShepherd, args[0], args[1]);
            if (obj == null) {
                rtn.put("statusCode", 404);
                rtn.put("error", "not found");
/*
    we now let jsonForApiGet() handle this, as some objects non-logged-in users can see
    part of. therefore, jsonForApiGet() must set statusCode/error as needed.

            } else if (!obj.canUserView(currentUser, myShepherd)) {
                rtn.put("statusCode", 401);
                rtn.put("error", "access denied");
 */
            } else {
                rtn = obj.jsonForApiGet(myShepherd, currentUser);
            }
        } catch (Exception ex) {
            ex.printStackTrace();
            rtn.put("error", ex.toString());
        } finally {
            myShepherd.rollbackAndClose();
        }
        return rtn;
    }

    protected JSONObject processPatch(HttpServletRequest request, String[] args,
        JSONArray payloadArray)
    throws ServletException, IOException {
        JSONObject rtn = new JSONObject();

        rtn.put("success", false);
        rtn.put("statusCode", 500);
        // handle this silly case without bothering all the rest
        if ((payloadArray == null) || (payloadArray.length() == 0)) {
            rtn.put("statusCode", 400);
            rtn.put("error", "empty payload array");
            return rtn;
        }
        String context = ServletUtilities.getContext(request);
        Shepherd myShepherd = new Shepherd(context);
        myShepherd.setAction("api.BaseObject.processPatch");
        myShepherd.beginDBTransaction();

        Base obj = null;
        String previousIndividualId = null;
        try {
            User currentUser = myShepherd.getUser(request);
            obj = null;
            if (args.length > 0) obj = Base.getByClassnameAndId(myShepherd, args[0], args[1]);
            if (obj == null) {
                rtn.put("statusCode", 404);
                rtn.put("error", "not found");
            } else if (!obj.canUserEdit(currentUser, myShepherd)) {
                rtn.put("statusCode", 401);
                rtn.put("error", "access denied");
            } else {
                if (obj instanceof Encounter)
                    previousIndividualId = individualId((Encounter)obj);
                rtn = obj.processPatch(payloadArray, currentUser, myShepherd);
                rtn.put("statusCode", 200);
                rtn.put("success", true);
            }
        } catch (ApiException bve) {
            // these are the typical 400 error that comes with invalid op/path/value etc
            rtn.put("statusCode", 400);
            JSONArray errors = bve.getErrors();
            // the price we pay for recycling these validations :(
            // we have to truncate the fieldname from bulk-flavor
            if (bve instanceof BulkValidatorException) {
                for (int i = 0; i < errors.length(); i++) {
                    try {
                        String fname = errors.getJSONObject(i).getString("fieldName");
                        int dot = fname.indexOf(".");
                        if (dot > -1)
                            errors.getJSONObject(i).put("fieldName", fname.substring(dot + 1));
                    } catch (org.json.JSONException jex) {}
                }
            }
            rtn.put("errors", errors);
        } catch (Exception ex) {
            ex.printStackTrace();
            rtn.put("error", ex.toString());
        } finally {
            if (rtn.optInt("statusCode", 500) == 200) {
                myShepherd.commitDBTransaction();
                if (obj != null) Util.merge(rtn, obj.afterPatch(myShepherd));
                myShepherd.closeDBTransaction();
                // this has to be done *after* db transaction closed, so background
                // stuff can be done (e.g. IA pipeline)
                if (obj != null) Util.merge(rtn, obj.afterPatchTransaction(context));
                if ((obj instanceof Encounter) && patchesIndividual(payloadArray))
                    sendIndividualEmails(request, args[1], previousIndividualId, context);
            } else {
                myShepherd.rollbackAndClose();
            }
        }
        return rtn;
    }

    private static String individualId(Encounter enc) {
        return (enc.getIndividual() == null) ? null : enc.getIndividual().getId();
    }

    private static boolean patchesIndividual(JSONArray payloadArray) {
        for (int i = 0; i < payloadArray.length(); i++) {
            JSONObject op = payloadArray.optJSONObject(i);
            if ((op != null) && "individualId".equals(op.optString("path", null))) return true;
        }
        return false;
    }

    // tells the people on the encounter (and on the individual's other encounters) that it was
    // identified. the patch is already saved, so a failure here is only logged. uses its own
    // shepherd, as the one of the patch is closed by now
    private void sendIndividualEmails(HttpServletRequest request, String encounterId,
        String previousIndividualId, String context) {
        Shepherd myShepherd = new Shepherd(context);

        myShepherd.setAction("api.BaseObject.sendIndividualEmails");
        myShepherd.beginDBTransaction();
        try {
            if (!CommonConfiguration.sendEmailNotifications(context)) return;
            Encounter enc = myShepherd.getEncounter(encounterId);
            if ((enc == null) || (enc.getIndividual() == null)) return;
            MarkedIndividual indiv = enc.getIndividual();
            if (indiv.getId().equals(previousIndividualId)) return;
            boolean isNew = (indiv.getNumEncounters() == 1);
            IndividualAddEncounter.sendEmails(request, indiv, isNew, enc, context,
                ServletUtilities.getLanguageCode(request));
        } catch (Exception ex) {
            System.out.println("sendIndividualEmails() failed on encounter " + encounterId + ": " +
                ex);
            ex.printStackTrace();
        } finally {
            myShepherd.rollbackAndClose();
        }
    }

    private Map<File, MediaAsset> makeMediaAssets(String encounterId, List<File> files,
        Shepherd myShepherd)
    throws ApiException {
        Map<File, MediaAsset> results = new HashMap<File, MediaAsset>();
        AssetStore astore = AssetStore.getDefault(myShepherd);

        for (File file : files) {
            if (!AssetStore.isValidImage(file)) {
                System.out.println("BaseObject.makeMediaAssets() failed isValidImage() on " + file);
                results.put(file, null);
                continue;
            }
            String sanitizedItemName = ServletUtilities.cleanFileName(file.getName());
            JSONObject sp = astore.createParameters(new File(Encounter.subdir(encounterId) +
                File.separator + sanitizedItemName));
            sp.put("userFilename", file.getName());
            System.out.println("makeMediaAssets(): file=" + file + " => " + sp);
            MediaAsset ma = new MediaAsset(astore, sp);
            ma.addLabel("_original");
            boolean valid = false;
            try {
                ma.copyIn(file);
                valid = ma.validateSourceImage();
                ma.updateMetadata();
                results.put(file, ma);
            } catch (IOException ioe) {
                System.out.println("BaseObject.makeMediaAssets() failed on " + file + ": " + ioe);
                ioe.printStackTrace();
                results.put(file, null);
            }
            if (!valid) {
                System.out.println("BaseObject.makeMediaAssets() failed on " + file +
                    ": failed validateSourceImage()");
                results.put(file, null);
            }
        }
        return results;
    }
}
