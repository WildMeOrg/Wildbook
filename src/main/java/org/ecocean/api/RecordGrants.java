package org.ecocean.api;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import javax.jdo.Query;
import javax.servlet.http.HttpServletRequest;
import org.ecocean.Encounter;
import org.ecocean.User;
import org.ecocean.security.Collaboration;
import org.ecocean.security.LocationRoleAccess;
import org.ecocean.servlet.ServletUtilities;
import org.ecocean.shepherd.core.Shepherd;

/**
 * Request-scoped version of Wildbook's collaboration rules. A grant must not
 * outlive its transaction or be read from a cached or detached JDO object.
 */
final class RecordGrants {
    private final HttpServletRequest request;
    private final Shepherd db;
    private final User viewer;
    private final String username;
    private Map<String, String> states;

    RecordGrants(HttpServletRequest request, Shepherd db, User viewer) {
        this.request = request;
        this.db = db;
        this.viewer = viewer;
        username = viewer == null ? null : viewer.getUsername();
    }

    String state(String owner) {
        if (User.isUsernameAnonymous(owner) || User.isUsernameAnonymous(username) ||
            username.equals(owner)) return null;
        if (states == null) {
            Map<String, String> current = new HashMap<>();
            Query query = db.getPM().newQuery(Collaboration.class, "username1 == :u || username2 == :u");
            try {
                query.setResult("username1, username2, state");
                query.setIgnoreCache(true);
                for (Object[] row : (Collection<Object[]>)query.execute(username)) {
                    String other = (String)(username.equals(row[0]) ? row[1] : row[0]);
                    String value = row[2] == null ? Collaboration.STATE_INITIALIZED : (String)row[2];
                    current.merge(other, value, RecordGrants::commonGrant);
                }
            } finally {
                query.closeAll();
            }
            if (request.isUserInRole("orgAdmin")) addOrganizationGrants(current);
            states = current;
        }
        return states.get(owner);
    }

    // Legacy pairs can have two rows. Keep only permissions shared by both.
    static String commonGrant(String a, String b) {
        if (a.equals(b)) return a;
        if (Collaboration.STATE_REJECTED.equals(a) || Collaboration.STATE_REJECTED.equals(b))
            return Collaboration.STATE_REJECTED;
        if (readable(a) && readable(b)) return Collaboration.STATE_APPROVED;
        return Collaboration.STATE_INITIALIZED;
    }

    private static boolean readable(String state) {
        return Collaboration.STATE_APPROVED.equals(state) || Collaboration.STATE_EDIT_PRIV.equals(state);
    }

    // Query both sides of the live membership join. A cached User or Organization
    // may still have members removed by a different application server.
    private void addOrganizationGrants(Map<String, String> current) {
        Query query = db.getPM().newQuery(User.class,
            "organizations.contains(org) && org.members.contains(manager) && manager.uuid == :managerId");
        try {
            query.setResult("distinct username");
            query.setIgnoreCache(true);
            for (String member : (Collection<String>)query.execute(viewer.getId())) {
                if (!User.isUsernameAnonymous(member)) current.put(member, Collaboration.STATE_EDIT_PRIV);
            }
        } finally {
            query.closeAll();
        }
    }

    boolean canViewOwner(String owner) {
        if (User.isUsernameAnonymous(owner) || !Collaboration.securityEnabled(db.getContext())) return true;
        if (viewer == null) return false;
        if (request.isUserInRole("admin") || owner.equals(username)) return true;
        return readable(state(owner));
    }

    boolean canView(Encounter enc) {
        if (viewer == null) return enc.isPubliclyReadable();
        return canViewOwner(enc.getSubmitterID()) ||
            LocationRoleAccess.requestHasLocationRole(request, enc.getLocationID());
    }

    boolean canEdit(String owner) {
        if (viewer == null) return false;
        return request.isUserInRole("admin") || (owner != null && owner.equals(username)) ||
            Collaboration.STATE_EDIT_PRIV.equals(state(owner));
    }

    boolean authorized(Encounter enc) {
        // Keep the shared, stricter location, org admin, public and WDP rules.
        return ServletUtilities.isUserAuthorizedForEncounter(enc, request, db,
            () -> canEdit(enc.getSubmitterID()));
    }
}
