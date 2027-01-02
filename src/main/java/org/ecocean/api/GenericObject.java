package org.ecocean.api;

import java.io.IOException;
import java.net.URL;
import java.util.Arrays;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.ServletException;

import org.json.JSONArray;
import org.json.JSONObject;

import org.ecocean.Annotation;
import org.ecocean.Encounter;
import org.ecocean.ia.Task;
import org.ecocean.media.Feature;
import org.ecocean.media.MediaAsset;
import org.ecocean.media.MediaAssetFactory;
import org.ecocean.servlet.ServletUtilities;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.User;

// note: this is for use on any non-Base object
// see api/BaseObject if object extends Base.java
public class GenericObject extends ApiBase {
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
    throws ServletException, IOException {
        String context = ServletUtilities.getContext(request);
        // normally false for GET, but some deep behavior creates objects on-the-fly
        // and therefore needs to commit to db
        boolean commitShepherd = false;
        Shepherd myShepherd = new Shepherd(context);

        myShepherd.setAction("api.GenericObject.doGet");
        myShepherd.beginDBTransaction();

        String uri = request.getRequestURI();
        String[] args = uri.substring(8).split("/");
        if (args.length < 1) throw new ServletException("bad path");
        JSONObject rtn = new JSONObject();
        rtn.put("success", false);
        try {
            User currentUser = myShepherd.getUser(request);
            switch (args[0]) {
            case "media-assets":
                if (currentUser == null) {
                    rtn.put("statusCode", 401);
                    rtn.put("error", "access denied");
                } else {
                    MediaAsset ma = null;
                    try {
                        ma = MediaAssetFactory.load(Integer.parseInt(args[1]), myShepherd);
                    } catch (Exception ex) {
                        throw new ApiException(ex.toString());
                    }
                    if (ma == null) {
                        rtn.put("statusCode", 404);
                        rtn.put("error", "not found");
                    } else {
                        // Seeing one encounter grants access to the photo. Check each annotation
                        // separately before reading its features or returning encounter metadata.
                        boolean admin = currentUser.isAdmin(myShepherd);
                        Map<Encounter, Boolean> visible = new IdentityHashMap<>();
                        JSONArray janns = new JSONArray();
                        for (Annotation ann : ma.getAnnotations()) {
                            Encounter enc = ann.findEncounter(myShepherd);
                            if (!admin && (enc == null || !visible.computeIfAbsent(enc,
                                e -> e.canUserView(currentUser, myShepherd)))) continue;
                            JSONObject jann = new JSONObject();
                            if (ann.getFeatures() != null) {
                                for (Feature ft : ann.getFeatures()) {
                                    if (ft.isUnity()) {
                                        jann.put("trivial", true);
                                        jann.put("x", 0);
                                        jann.put("y", 0);
                                        jann.put("width", (int)ma.getWidth());
                                        jann.put("height", (int)ma.getHeight());
                                    } else {
                                        // basically if we have more than one feature, only one wins
                                        JSONObject params = ft.getParameters();
                                        if (params != null) jann = new JSONObject(params.toString());
                                    }
                                }
                            }
                            if (enc != null) {
                                jann.put("encounterId", enc.getId());
                                jann.put("encounterTaxonomy", enc.getTaxonomyString());
                            }
                            jann.put("id", ann.getId());
                            janns.put(jann);
                        }
                        if (!admin && janns.length() == 0) {
                            rtn.put("statusCode", 401);
                            rtn.put("error", "access denied");
                            break;
                        }
                        URL url;
                        try {
                            url = ma.safeURL(myShepherd, request);
                        } catch (Exception ex) {
                            throw new ApiException(ex.toString());
                        }
                        rtn.put("success", true);
                        rtn.put("statusCode", 200);
                        rtn.put("url", url.toString());
                        rtn.put("width", ma.getWidth());
                        rtn.put("height", ma.getHeight());
                        rtn.put("rotationInfo", ma.getRotationInfo());
                        rtn.put("annotations", janns);
                    }
                }
                break;
            case "tasks":
                if (currentUser == null) {
                    rtn.put("statusCode", 401);
                    rtn.put("error", "access denied");
                } else {
                    if ((args.length > 2) && ("match-results".equals(args[2]))) {
                        Task task = myShepherd.getTask(args[1]);
                        if (task == null) {
                            rtn.put("statusCode", 404);
                            rtn.put("error", "not found");
                        } else {
                            // right now we replicate legacy functionality and allow access to anyone
                            // based on task id only, rather than blocking based on task.canUserAccess()
                            int prospectsSize = org.ecocean.ia.MatchResult.DEFAULT_PROSPECTS_CUTOFF;
                            Set<String> projectIds = null;
                            String[] pvals = request.getParameterValues("projectId");
                            if ((pvals != null) && (pvals.length > 0))
                                projectIds = new HashSet<String>(Arrays.asList(
                                    request.getParameterValues("projectId")));
                            try {
                                // note: negative size means all of them (no cutoff)
                                prospectsSize = Integer.parseInt(request.getParameter(
                                    "prospectsSize"));
                            } catch (NumberFormatException ex) {}
                            rtn.put("prospectsSize", prospectsSize);
                            JSONObject mrJson = task.matchResultsJson(prospectsSize, projectIds,
                                myShepherd,
                                new org.ecocean.ia.MatchResultViewer(currentUser, myShepherd));
                            rtn.put("projectIds", projectIds);
                            rtn.put("matchResultsRoot", mrJson);
                            rtn.put("success", true);
                            rtn.put("statusCode", 200);
                            // this means we created on-the-fly some MatchResult(s) that need persisting
                            commitShepherd = (mrJson != null) &&
                                mrJson.optBoolean("_commitShepherd", false);
                            if (commitShepherd) myShepherd.commitDBTransaction();
                        }
                    } else {
                        throw new ApiException("invalid tasks operation");
                    }
                }
                break;
            default:
                throw new ApiException("bad class");
            }
        } catch (ApiException apiEx) {
            rtn.put("statusCode", 400);
            rtn.put("errors", apiEx.getErrors());
            rtn.put("debug", apiEx.toString());
        } finally {
            if (commitShepherd) {
                myShepherd.closeDBTransaction();
            } else {
                myShepherd.rollbackAndClose();
            }
        }
        response.setStatus(rtn.optInt("statusCode", 500));
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Content-Type", "application/json");
        response.getWriter().write(rtn.toString());
    }

    protected void doPost(HttpServletRequest request, HttpServletResponse response)
    throws ServletException, IOException {
        throw new ServletException("not yet supported");
    }
}
