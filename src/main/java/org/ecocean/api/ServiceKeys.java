package org.ecocean.api;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.ecocean.Organization;
import org.ecocean.User;
import org.ecocean.Util;
import org.ecocean.auth.ServiceKey;
import org.ecocean.auth.ServiceKeyCredential;
import org.ecocean.auth.ServiceKeyException;
import org.ecocean.auth.ServiceKeyStore;
import org.ecocean.security.SameOriginCheck;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Service key management:
 *   GET    /api/v3/service-keys/organizations              organizations the caller can manage
 *   GET    /api/v3/service-keys/mine                       live keys that read as the caller
 *   GET    /api/v3/organizations/{orgId}/service-keys        list
 *   POST   /api/v3/organizations/{orgId}/service-keys        create {"label","scopes":[...],"days",
 *                                                             "readAsCreator"}
 *   DELETE /api/v3/organizations/{orgId}/service-keys/{keyId} revoke one (idempotent); also allowed,
 *                                                             without managing the organization, to
 *                                                             the creator of a key that reads as them
 *   DELETE /api/v3/organizations/{orgId}/service-keys        revoke all
 * Every request needs a fresh HTTP Basic credential, checked here; a session cookie alone is never
 * enough (Shiro maps these paths to anon). Mutations refuse a foreign Origin.
 */
public class ServiceKeys extends ApiBase {
    private static final String CONTEXT = "context0";
    private static final int MAX_BODY_CHARS = 16 * 1024;

    /** A parsed request path. */
    private static final class Route {
        final boolean discovery;
        final boolean mine;
        final String orgId;
        final String keyId;

        Route(boolean discovery, String orgId, String keyId) {
            this(discovery, false, orgId, keyId);
        }

        Route(boolean discovery, boolean mine, String orgId, String keyId) {
            this.discovery = discovery; this.mine = mine; this.orgId = orgId; this.keyId = keyId;
        }
    }

    @Override protected void doGet(HttpServletRequest request, HttpServletResponse response)
        throws IOException {
        handle("GET", request, response);
    }

    @Override protected void doPost(HttpServletRequest request, HttpServletResponse response)
        throws IOException {
        handle("POST", request, response);
    }

    @Override protected void doDelete(HttpServletRequest request, HttpServletResponse response)
        throws IOException {
        handle("DELETE", request, response);
    }

    /** ApiBase routes PATCH here and would otherwise answer it with an empty 200; no key route takes it. */
    @Override protected void doPatch(HttpServletRequest request, HttpServletResponse response)
        throws IOException {
        handle("PATCH", request, response);
    }

    /**
     * Whether {@code basicUser} may manage {@code org}'s service keys: site admins, and orgAdmin
     * holders for organizations they are a direct member of. Deliberately not
     * {@code Organization.canManage}, which also admits orgSuper, and not parent organizations:
     * keep all key-management authorization here.
     */
    protected boolean canManage(Shepherd sh, User basicUser, Organization org) {
        if (basicUser.isAdmin(sh)) return true;
        return basicUser.hasRoleByName(Organization.ROLE_MANAGER, sh) && org.hasMember(basicUser);
    }

    private void handle(String method, HttpServletRequest request, HttpServletResponse response)
        throws IOException {
        response.setHeader("Cache-Control", "no-store");
        // The installed wildcard mapping covers organization membership as well.
        // Keep this session-only endpoint separate from all Basic-auth key routes.
        if ("/api/v3/organizations".equals(request.getServletPath()) &&
            "/memberships".equals(request.getPathInfo())) {
            OrganizationMemberships.serve(method, request, response);
            return;
        }
        Route route = route(request.getServletPath(), request.getPathInfo());
        if (route == null) {
            writeError(response, 404, "not found");
            return;
        }
        boolean getOnly = route.discovery || route.mine;
        boolean allowed = getOnly ? "GET".equals(method)
            : route.keyId != null ? "DELETE".equals(method)
            : "GET".equals(method) || "POST".equals(method) || "DELETE".equals(method);
        if (!allowed) {
            response.setHeader("Allow", getOnly ? "GET" : route.keyId != null ? "DELETE" : "GET, POST, DELETE");
            writeError(response, 405, "method not allowed");
            return;
        }
        if (!"GET".equals(method) && !SameOriginCheck.allows(request)) {
            System.out.println("ServiceKeys " + method + " DENIED (foreign origin) ip=" + request.getRemoteAddr());
            writeError(response, 403, "origin not allowed");
            return;
        }
        String[] cred = parseBasic(request.getHeader("Authorization"));
        if (cred == null) {
            writeError(response, 401, "basic credentials required");
            return;
        }

        Shepherd myShepherd = new Shepherd(CONTEXT);
        myShepherd.setAction("api.ServiceKeys." + method);
        myShepherd.beginDBTransaction();
        try {
            User user = Util.stringExists(cred[0]) ? myShepherd.getUser(cred[0]) : null;
            // service accounts can never manage keys, whatever checkPassword says
            if (user == null || user.isServiceAccount() || !user.checkPassword(cred[1])) {
                System.out.println("ServiceKeys DENIED (bad credentials) ip=" + request.getRemoteAddr());
                writeError(response, 401, "invalid credentials");
                return;
            }
            if (route.discovery) {
                JSONArray orgs = new JSONArray();
                // site admins see every organization; everyone else only their direct ones
                List<Organization> candidates = user.isAdmin(myShepherd)
                    ? myShepherd.getAllOrganizationsStrict() : myShepherd.getAllOrganizationsForUser(user);
                for (Organization org : candidates) {
                    if (!canManage(myShepherd, user, org)) continue;
                    orgs.put(new JSONObject().put("id", org.getId())
                        .put("name", org.getName() == null ? JSONObject.NULL : org.getName()));
                }
                writeJson(response, 200, new JSONObject().put("organizations", orgs));
                return;
            }
            if (route.mine) {
                JSONArray keys = new JSONArray();
                for (ServiceKey key : ServiceKeyStore.listReadingAs(myShepherd, user.getId())) {
                    // the caller may not manage the organization, so its id comes with each key
                    keys.put(ServiceKeyStore.toJson(myShepherd, key)
                        .put("organizationId", key.getOrganizationId()));
                }
                writeJson(response, 200, new JSONObject().put("keys", keys));
                return;
            }
            Organization org = ServiceKeyStore.organization(myShepherd, route.orgId);
            if (org == null) {
                writeError(response, 404, "organization not found");
                return;
            }
            // a key that reads as its creator is theirs to withdraw, one key at a time, even
            // after they stop managing the organization
            boolean ownReadAsKey = route.keyId != null && "DELETE".equals(method)
                && ServiceKeyStore.readsAs(myShepherd, org.getId(), route.keyId, user.getId());
            if (!ownReadAsKey && !canManage(myShepherd, user, org)) {
                System.out.println("ServiceKeys " + method + " DENIED (not allowed) user=" + user.getId()
                    + " org=" + org.getId());
                writeError(response, 403, "not allowed to manage this organization's service keys");
                return;
            }
            // the acting admin's user id (fits the 36-char column whatever the username's length)
            String by = user.getId();
            if ("GET".equals(method)) {
                JSONArray keys = new JSONArray();
                for (ServiceKey key : ServiceKeyStore.list(myShepherd, org.getId()))
                    keys.put(ServiceKeyStore.toJson(myShepherd, key));
                writeJson(response, 200, new JSONObject().put("keys", keys));
            } else if ("POST".equals(method)) {
                create(request, response, myShepherd, org, user);
            } else if (route.keyId != null) {
                if (!ServiceKeyStore.revoke(myShepherd, org.getId(), route.keyId, by)) {
                    writeError(response, 404, "service key not found");
                    return;
                }
                if (!commit(myShepherd, response)) return;
                System.out.println("ServiceKeys revoked key=" + route.keyId + " org=" + org.getId()
                    + " by user=" + user.getId());
                writeJson(response, 200, new JSONObject().put("keyId", route.keyId).put("revoked", true));
            } else {
                int n = ServiceKeyStore.revokeAll(myShepherd, org.getId(), by);
                if (!commit(myShepherd, response)) return;
                System.out.println("ServiceKeys revoked all org=" + org.getId() + " count=" + n
                    + " by user=" + user.getId());
                writeJson(response, 200, new JSONObject().put("revoked", n));
            }
        } catch (ServiceKeyException ex) {
            writeError(response, ex.status, ex.getMessage());
        } catch (Exception ex) {
            System.out.println("ServiceKeys " + method + " failed: " + ex.getClass().getName());
            writeError(response, 500, "service key request failed");
        } finally {
            myShepherd.rollbackAndClose();
        }
    }

    private void create(HttpServletRequest request, HttpServletResponse response, Shepherd myShepherd,
        Organization org, User user) throws IOException {
        JSONObject body;
        try {
            String text = readBody(request);
            body = text.trim().isEmpty() ? new JSONObject() : new JSONObject(text);
        } catch (JSONException ex) {
            writeError(response, 400, "request body must be a JSON object");
            return;
        }
        Object labelValue = body.opt("label");
        if (labelValue != null && labelValue != JSONObject.NULL && !(labelValue instanceof String)) {
            writeError(response, 400, "label must be a string");
            return;
        }
        String label = labelValue instanceof String ? (String)labelValue : null;
        Set<String> scopes = new LinkedHashSet<>();
        Object scopeValue = body.opt("scopes");
        if (scopeValue != null && scopeValue != JSONObject.NULL) {
            if (!(scopeValue instanceof JSONArray)) {
                writeError(response, 400, "scopes must be an array of strings");
                return;
            }
            JSONArray arr = (JSONArray)scopeValue;
            for (int i = 0; i < arr.length(); i++) {
                if (!(arr.get(i) instanceof String)) {
                    writeError(response, 400, "scopes must be an array of strings");
                    return;
                }
                scopes.add((String)arr.get(i));
            }
        }
        if (scopes.isEmpty()) {
            writeError(response, 400, "at least one scope is required");
            return;
        }
        int days = ServiceKeyStore.DEFAULT_DAYS;
        Object daysValue = body.opt("days");
        if (daysValue != null && daysValue != JSONObject.NULL) {
            if (!(daysValue instanceof Integer) && !(daysValue instanceof Long)) {
                writeError(response, 400, "days must be a whole number");
                return;
            }
            long d = ((Number)daysValue).longValue();
            if (d < ServiceKeyStore.MIN_DAYS || d > ServiceKeyStore.MAX_DAYS) {
                writeError(response, 400, "days must be between " + ServiceKeyStore.MIN_DAYS + " and "
                    + ServiceKeyStore.MAX_DAYS);
                return;
            }
            days = (int)d;
        }
        Object readAsValue = body.opt("readAsCreator");
        if (readAsValue != null && readAsValue != JSONObject.NULL && !(readAsValue instanceof Boolean)) {
            writeError(response, 400, "readAsCreator must be true or false");
            return;
        }
        boolean readAsCreator = Boolean.TRUE.equals(readAsValue);
        ServiceKeyCredential.Issued issued = ServiceKeyStore.create(myShepherd, org, label, scopes, days,
            user.getId(), readAsCreator);
        ServiceKey key = ServiceKeyStore.get(myShepherd, org.getId(), issued.keyId);
        if (key == null) throw new IllegalStateException("created key not readable");
        JSONObject out = ServiceKeyStore.toJson(myShepherd, key);
        out.put("key", issued.plaintext);
        out.put("organizationId", org.getId());
        if (!commit(myShepherd, response)) return;
        System.out.println("ServiceKeys created key=" + issued.keyId + " org=" + org.getId() + " by user="
            + user.getId() + (readAsCreator ? " readAsCreator" : ""));
        writeJson(response, 201, out);
    }

    private boolean commit(Shepherd myShepherd, HttpServletResponse response) throws IOException {
        if (myShepherd.commitDBTransactionWithStatus()) return true;
        writeError(response, 500, "service key change failed");
        return false;
    }

    /** null for any path this servlet does not serve. */
    private static Route route(String servletPath, String pathInfo) {
        if (servletPath == null || pathInfo == null) return null;
        String[] parts = pathInfo.split("/", -1);
        // parts[0] is the empty string before the leading slash
        if (parts.length < 2 || !parts[0].isEmpty()) return null;
        if (servletPath.equals("/api/v3/service-keys")) {
            if (parts.length != 2) return null;
            if (parts[1].equals("organizations")) return new Route(true, null, null);
            if (parts[1].equals("mine")) return new Route(false, true, null, null);
            return null;
        }
        if (!servletPath.equals("/api/v3/organizations")) return null;
        if (parts.length < 3 || parts[1].isEmpty() || !parts[2].equals("service-keys")) return null;
        if (parts.length == 3) return new Route(false, parts[1], null);
        if (parts.length == 4 && !parts[3].isEmpty()) return new Route(false, parts[1], parts[3]);
        return null;
    }

    private static String readBody(HttpServletRequest request) throws IOException {
        StringBuilder sb = new StringBuilder();
        BufferedReader reader = request.getReader();
        if (reader == null) return "";
        char[] buf = new char[2048];
        int n;
        while ((n = reader.read(buf)) != -1) {
            sb.append(buf, 0, n);
            if (sb.length() > MAX_BODY_CHARS) throw new ServiceKeyException(413, "request body too large");
        }
        return sb.toString();
    }

    private static void writeJson(HttpServletResponse response, int code, JSONObject body)
        throws IOException {
        response.setStatus(code);
        response.setContentType("application/json");
        response.getWriter().write(body.toString());
    }

    private static void writeError(HttpServletResponse response, int code, String message)
        throws IOException {
        writeJson(response, code, new JSONObject().put("success", false).put("error", message));
    }
}
