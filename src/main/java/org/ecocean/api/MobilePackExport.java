package org.ecocean.api;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import javax.servlet.http.*;
import org.ecocean.*;
import org.ecocean.export.MobilePackArchive;
import org.ecocean.export.MobilePackArchive.Exporter;
import org.ecocean.export.MobilePackJobs;
import org.ecocean.export.MobilePackConfiguration;
import org.ecocean.export.MobilePackPublisher;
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
        String owner;
        String ownerId;
        Exporter exporter;
        Shepherd shepherd = new Shepherd(context);
        shepherd.beginDBTransaction();
        try {
            User user = shepherd.getUser(request);
            if (user == null || !user.isAdmin(shepherd)) { response.sendError(403); return; }
            owner = user.getUsername();
            ownerId = user.getId();
            exporter = Exporter.forAccount(owner, user.getEmailAddress());
        } finally { shepherd.rollbackAndClose(); }
        // Do not hold a database transaction while querying the registry.
        try {
            byte[] bytes = request.getInputStream().readNBytes(4097);
            if (bytes.length > 4096) { response.sendError(413); return; }
            String raw = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
            JSONObject body = new JSONObject(raw);
            String action = body.optString("action", "publish");
            if ("lookup".equals(action)) {
                lookup(context, body.getString("prefix").trim(), response);
                return;
            }
            if (!"publish".equals(action)) { response.sendError(400); return; }
            if (!body.optBoolean("confirmPublic", false)) { response.sendError(400, "Confirm public publication"); return; }
            String query = body.getString("searchQueryId");
            String taxonomy = body.getString("taxonomy").trim();
            String feature = body.getString("featureClass");
            String display = body.getString("displayName").trim();
            boolean update = body.has("packId") || body.has("expectedCode") || body.has("expectedRevision");
            String packId = update ? body.getString("packId") : "pk-" + UUID.randomUUID();
            if (query.isBlank() || query.length() > 100 || taxonomy.isEmpty() || taxonomy.length() > 200 ||
                feature.isBlank() || feature.length() > 200 ||
                display.isEmpty() || display.length() > 200 ||
                (update && !MobilePackPublisher.validTarget(packId, body.optString("expectedCode"), body.opt("expectedRevision")))) {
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
            if (ownerId == null || ownerId.isBlank()) { response.sendError(403); return; }
            // The client confirms the address it displayed. Only the account supplies the public value.
            if (exporter == null || !exporter.email.equals(body.opt("confirmedExporterEmail"))) {
                response.setStatus(409);
                response.getWriter().write("{\"error\":\"confirmExporterEmail\"}");
                return;
            }
            if (!Integer.valueOf(MobilePackArchive.MAX_REFERENCE_PHOTOS).equals(body.opt("confirmedReferenceLimit"))) {
                response.setStatus(409);
                response.getWriter().write("{\"error\":\"confirmReferenceLimit\"}");
                return;
            }
            String instance = CommonConfiguration.getProperty("mobilePackInstanceUrl", context);
            MobilePackConfiguration.https(instance);
            JSONObject job = new JSONObject().put("owner", owner).put("searchQueryId", query)
                .put("ownerId", ownerId).put("exporterEmailHash", exporter.emailHash())
                .put("confirmedReferenceLimit", MobilePackArchive.MAX_REFERENCE_PHOTOS)
                .put("taxonomy", taxonomy).put("featureClass", feature).put("displayName", display)
                .put("packId", packId).put("instanceUrl", instance);
            if (update) job.put("expectedCode", body.getString("expectedCode"))
                .put("expectedRevision", body.getLong("expectedRevision"));
            String id;
            try { id = MobilePackJobs.submit(context, job); }
            catch (IOException ex) {
                // No durable job was accepted. Keep paths, settings and request contents off the response.
                if (!job.has("jobId"))
                    System.err.println("Mobile pack queue startup failed (" + ex.getClass().getSimpleName() + ")");
                response.setStatus(503);
                response.getWriter().write("{\"error\":\"queueUnavailable\"}");
                return;
            }
            response.setStatus(202);
            response.getWriter().write(new JSONObject().put("jobId", id).put("packId", packId).toString());
        } catch (IllegalArgumentException | org.json.JSONException ex) {
            response.sendError(400, "Invalid mobile pack configuration or request");
        }
    }

    private static void lookup(String context, String prefix, HttpServletResponse response) throws IOException {
        if (!MobilePackPublisher.validPrefix(prefix)) { response.sendError(400); return; }
        if (!MobilePackJobs.enabled(context)) { response.sendError(503); return; }
        JSONArray packs;
        try {
            packs = new MobilePackPublisher(context).lookup(
                CommonConfiguration.getProperty("mobilePackInstanceUrl", context), prefix);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            response.sendError(503); return;
        } catch (IOException | IllegalArgumentException | org.json.JSONException ex) {
            // A rejected publisher token is a site setup problem, not an admin session denial.
            response.sendError(502, "Pack lookup unavailable"); return;
        }
        response.getWriter().write(new JSONObject().put("packs", packs).toString());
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
                        .put("species", choices.getJSONObject(feature).getString("species"))
                        .put("label", label));
                } else {
                    unavailable.put(new JSONObject().put("label", label).put("fields", fields));
                }
            }
        }
        return new JSONObject().put("enabled", true).put("profiles", profiles)
            .put("maxReferencePhotos", MobilePackArchive.MAX_REFERENCE_PHOTOS)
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
                JSONObject choices = configuration(context);
                Exporter exporter = Exporter.forAccount(user.getUsername(), user.getEmailAddress());
                if (choices.getBoolean("enabled") && exporter != null) choices.put("exporterEmail", exporter.email);
                response.getWriter().write(choices.toString());
                return;
            }
            if (!id.matches("[a-f0-9-]{36}")) { response.sendError(400); return; }
            JSONObject job = MobilePackJobs.read(context, id);
            if (!user.getUsername().equals(job.getString("owner")) ||
                (job.has("ownerId") && !job.getString("ownerId").equals(user.getId()))) {
                response.sendError(403); return;
            }
            JSONObject status = new JSONObject().put("jobId", id).put("packId", job.getString("packId"))
                .put("status", job.getString("status")).put("skippedCount", job.optInt("skippedCount"));
            if (job.has("pendingReviewCount")) status.put("pendingReviewCount", job.getInt("pendingReviewCount"));
            if (job.has("message")) status.put("message", job.getString("message"));
            if (job.has("failedArtifact")) status.put("failedArtifact", job.getString("failedArtifact"));
            if (job.optBoolean("referencesChanged")) status.put("referencesChanged", true);
            if (job.has("missingReferences")) status.put("missingReferences", job.getJSONArray("missingReferences"));
            if (job.has("publication")) status.put("publication", job.getJSONObject("publication"));
            response.getWriter().write(status.toString());
        } catch (java.nio.file.NoSuchFileException ex) { response.sendError(404); }
        finally { shepherd.rollbackAndClose(); }
    }
}
