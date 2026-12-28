package org.ecocean.api;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import javax.servlet.http.*;
import org.ecocean.*;
import org.ecocean.export.MobilePackJobs;
import org.ecocean.export.MobilePackConfiguration;
import org.ecocean.servlet.ServletUtilities;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONArray;
import org.json.JSONObject;

/** Explicit administrator publication of selected data, independent of ordinary download exports. */
public class MobilePackExport extends ApiBase {
    @Override protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Cache-Control", "no-store");
        // A same-origin custom header prevents cross-site form submissions from publishing data.
        if (!"XMLHttpRequest".equals(request.getHeader("X-Requested-With"))) {
            response.sendError(403); return;
        }
        String context = ServletUtilities.getContext(request);
        Shepherd shepherd = new Shepherd(context);
        shepherd.beginDBTransaction();
        try {
            User user = shepherd.getUser(request);
            if (user == null || !user.isAdmin(shepherd)) { response.sendError(403); return; }
            byte[] bytes = request.getInputStream().readNBytes(4097);
            if (bytes.length > 4096) { response.sendError(413); return; }
            String raw = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
            JSONObject body = new JSONObject(raw);
            if (!body.optBoolean("confirmPublic", false)) { response.sendError(400, "Confirm public publication"); return; }
            String query = body.getString("searchQueryId");
            String taxonomy = body.getString("taxonomy").trim();
            String feature = body.getString("featureClass");
            String display = body.getString("displayName").trim();
            String packId = body.optString("packId", "pk-" + UUID.randomUUID());
            if (query.isBlank() || query.length() > 100 || taxonomy.isEmpty() || taxonomy.length() > 200 ||
                feature.isBlank() || feature.length() > 200 ||
                display.isEmpty() || display.length() > 200 || !packId.matches("pk-[a-zA-Z0-9_-]{1,37}")) {
                response.sendError(400); return;
            }
            // Recheck the exact choice before queueing. Return the current choices if the dialog is stale.
            JSONObject configuration = configuration(context);
            if (!configuration.getBoolean("enabled") ||
                !hasProfile(configuration.getJSONArray("profiles"), taxonomy, feature)) {
                response.setStatus(configuration.getBoolean("enabled") ? 422 : 503);
                response.getWriter().write(configuration.toString());
                return;
            }
            String instance = CommonConfiguration.getProperty("mobilePackInstanceUrl", context);
            MobilePackConfiguration.https(instance);
            JSONObject job = new JSONObject().put("owner", user.getUsername()).put("searchQueryId", query)
                .put("taxonomy", taxonomy).put("featureClass", feature).put("displayName", display)
                .put("packId", packId).put("instanceUrl", instance);
            String id = MobilePackJobs.submit(context, job);
            response.setStatus(202);
            response.getWriter().write(new JSONObject().put("jobId", id).put("packId", packId).toString());
        } catch (IllegalArgumentException | org.json.JSONException ex) {
            response.sendError(400, "Invalid mobile pack configuration or request");
        } finally { shepherd.rollbackAndClose(); }
    }

    private static boolean hasProfile(JSONArray profiles, String taxonomy, String feature) {
        for (int i = 0; i < profiles.length(); i++) {
            JSONObject profile = profiles.getJSONObject(i);
            if (taxonomy.equals(profile.getString("taxonomy")) && feature.equals(profile.getString("featureClass")))
                return true;
        }
        return false;
    }

    private static JSONObject configuration(String context) {
        List<String> issues = MobilePackJobs.publisherIssues(context);
        if (!issues.isEmpty()) return new JSONObject().put("enabled", false).put("setupIssues", issues);
        IAJsonProperties ia = IAJsonProperties.iaConfig();
        if (ia == null || ia.getJson() == null)
            return new JSONObject().put("enabled", false).put("setupIssues", List.of("IA.json"));
        return profiles(ia, CommonConfiguration.getIndexedPropertyValues("genusSpecies", context));
    }

    static JSONObject profiles(IAJsonProperties ia, List<String> siteTaxonomies) {
        JSONArray profiles = new JSONArray();
        JSONArray unavailable = new JSONArray();
        // IA's two-level list omits nested subspecies. Include the full site names and follow IA links.
        Set<String> names = new TreeSet<>(ia.getAllTaxonomyStrings());
        Set<String> missing = new TreeSet<>();
        for (String name : siteTaxonomies) {
            if (name != null && !name.isBlank()) missing.add(name);
        }
        names.addAll(missing);
        for (String taxonomy : names) {
            Object configured = ia.opt(taxonomy.replace(' ', '.') + "._mobile_packs");
            if (configured == null) continue;
            missing.remove(taxonomy);
            if (!(configured instanceof JSONObject) || ((JSONObject)configured).length() == 0) {
                unavailable.put(new JSONObject().put("label", taxonomy).put("fields", List.of("_mobile_packs")));
                continue;
            }
            JSONObject choices = (JSONObject)configured;
            for (String feature : new TreeSet<>(choices.keySet())) {
                String label = feature.isBlank() ? taxonomy : taxonomy + " — " + feature;
                List<String> fields = MobilePackConfiguration.invalidFields(choices.optJSONObject(feature), feature);
                if (fields.isEmpty()) {
                    profiles.put(new JSONObject().put("taxonomy", taxonomy).put("featureClass", feature)
                        .put("label", label));
                } else {
                    unavailable.put(new JSONObject().put("label", label).put("fields", fields));
                }
            }
        }
        return new JSONObject().put("enabled", true).put("profiles", profiles)
            .put("unavailableProfiles", unavailable).put("missingTaxonomies", missing);
    }

    @Override protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Cache-Control", "no-store");
        String context = ServletUtilities.getContext(request);
        Shepherd shepherd = new Shepherd(context);
        shepherd.beginDBTransaction();
        try {
            User user = shepherd.getUser(request);
            if (user == null) { response.sendError(403); return; }
            String id = request.getParameter("jobId");
            if (!user.isAdmin(shepherd)) {
                if (id == null) response.getWriter().write("{\"enabled\":false}");
                else response.sendError(403);
                return;
            }
            if (id == null) {
                response.getWriter().write(configuration(context).toString());
                return;
            }
            if (!id.matches("[a-f0-9-]{36}")) { response.sendError(400); return; }
            JSONObject job = MobilePackJobs.read(context, id);
            if (!user.getUsername().equals(job.getString("owner"))) { response.sendError(403); return; }
            JSONObject status = new JSONObject().put("jobId", id).put("packId", job.getString("packId"))
                .put("status", job.getString("status")).put("skippedCount", job.optInt("skippedCount"));
            if (job.has("message")) status.put("message", job.getString("message"));
            if (job.has("failedArtifact")) status.put("failedArtifact", job.getString("failedArtifact"));
            if (job.has("publication")) status.put("publication", job.getJSONObject("publication"));
            response.getWriter().write(status.toString());
        } catch (java.nio.file.NoSuchFileException ex) { response.sendError(404); }
        finally { shepherd.rollbackAndClose(); }
    }
}
