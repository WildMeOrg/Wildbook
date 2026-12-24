package org.ecocean.api;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.LinkedHashSet;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.apache.commons.lang3.StringEscapeUtils;
import org.ecocean.CommonConfiguration;
import org.ecocean.Project;
import org.ecocean.User;
import org.ecocean.Util;
import org.ecocean.security.Collaboration;
import org.ecocean.servlet.ServletUtilities;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Request-scoped JSON handler for the detail views under the existing v3 servlet mappings. */
abstract class RecordDetail {
    abstract JSONObject process(HttpServletRequest request, Shepherd db, User viewer,
        JSONObject edit);

    void afterCommit(JSONObject result, HttpServletRequest request, Shepherd db) {}

    final void handle(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control", "private, no-store");
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json");
        boolean writing = "PATCH".equals(request.getMethod());
        JSONObject result;
        Shepherd db = new Shepherd(ServletUtilities.getContext(request));
        db.setAction("api." + getClass().getSimpleName());
        try {
            db.beginDBTransaction();
            User viewer = request.getUserPrincipal() == null ? null : db.getUser(request);
            if (viewer == null && (writing || request.getUserPrincipal() != null)) {
                result = status(401);
            } else if (writing && !catalogEditable(request, db, viewer)) {
                result = status(403);
            } else if (writing && (request.getContentType() == null ||
                !"application/json".equalsIgnoreCase(request.getContentType().split(";")[0]))) {
                result = status(415);
            } else if (!writing && !"GET".equals(request.getMethod())) {
                result = status(405);
            } else {
                JSONObject edit = writing ? ServletUtilities.jsonFromHttpServletRequest(request) : null;
                result = process(request, db, viewer, edit);
                if (writing && result.optBoolean("success")) {
                    if (!db.commitDBTransactionWithStatus()) result = status(500);
                    else {
                        try {
                            afterCommit(result, request, db);
                        } catch (RuntimeException notificationFailure) {
                            // The write already committed. A retry would duplicate it.
                            notificationFailure.printStackTrace();
                        }
                    }
                }
            }
        } catch (JSONException | IllegalArgumentException invalid) {
            if (!writing) invalid.printStackTrace();
            result = status(writing ? 400 : 500);
        } catch (Exception ex) {
            ex.printStackTrace();
            result = status(500);
        } finally {
            db.rollbackAndClose();
        }
        response.setStatus(result.getInt("statusCode"));
        response.getWriter().write(result.toString());
    }

    // Lock the parent before loading it. Concurrent edits must compare the version
    // committed by the preceding writer, including when only a child row changed.
    static void lock(Shepherd db, String selectForUpdate, String id) {
        javax.jdo.Query query = db.getPM().newQuery("javax.jdo.query.SQL", selectForUpdate);
        try {
            query.execute(id);
        } finally {
            query.closeAll();
        }
    }

    static String change(String label, Object before, Object after) {
        return label + ": " + java.util.Objects.toString(before, "—") + " → " +
            java.util.Objects.toString(after, "—");
    }

    static JSONObject status(int code) {
        return new JSONObject().put("success", code == 200).put("statusCode", code);
    }

    static boolean catalogEditable(HttpServletRequest request, Shepherd db, User viewer) {
        return viewer != null && request.isUserInRole("researcher") &&
            CommonConfiguration.isCatalogEditable(db.getContext());
    }

    static JSONObject denied(User viewer, Collection<String> owners, Shepherd db) {
        if (viewer == null) return status(401);
        JSONArray contacts = new JSONArray();
        if (owners == null || owners.isEmpty()) return status(403).put("contacts", contacts);
        List<Collaboration> collaborations = Collaboration.collaborationsForUser(db, viewer.getUsername());
        for (String name : new LinkedHashSet<>(owners)) {
            if (!Util.stringExists(name) || name.equals(viewer.getUsername())) continue;
            User owner = db.getUser(name);
            if (owner == null) continue;
            Collaboration existing = Collaboration.findCollaborationWithUser(name, collaborations);
            contacts.put(new JSONObject().put("username", name)
                .put("displayName", owner.getDisplayName())
                .put("state", existing == null ? null : existing.getState()));
        }
        return status(403).put("contacts", contacts);
    }

    // Resolve the user's preferred naming context once, even for large groups.
    static String nameKey(User viewer, Shepherd db) {
        if (viewer == null || !Util.stringExists(viewer.getProjectIdForPreferredContext()))
            return null;
        Project project = db.getProject(viewer.getProjectIdForPreferredContext());
        return project == null ? null : project.getProjectIdPrefix();
    }

    static String text(JSONObject edit, String field) {
        String value = edit.getString(field).trim();
        if (value.length() > 10000) throw new IllegalArgumentException(field);
        return value.isEmpty() ? null : value;
    }

    static String required(JSONObject edit, String field) {
        String value = text(edit, field);
        if (value == null) throw new IllegalArgumentException(field);
        return value;
    }

    static String history(User viewer, String message) {
        return "<p><em>" + StringEscapeUtils.escapeHtml4(viewer.getUsername()) + " on " +
            new java.util.Date() + "</em><br>" + StringEscapeUtils.escapeHtml4(message) + "</p>";
    }
}
