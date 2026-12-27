package org.ecocean.api;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import javax.jdo.FetchPlan;
import javax.jdo.JDOObjectNotFoundException;
import javax.jdo.Query;
import javax.servlet.http.HttpServletRequest;
import org.ecocean.CommonConfiguration;
import org.ecocean.MarkedIndividual;
import org.ecocean.User;
import org.ecocean.security.LocationRoleAccess;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.social.Relationship;

/** Apply the Individuals page's edit grants to the classic relationship handlers. */
public final class RelationshipPermissions {
    private RelationshipPermissions() {}

    public static boolean canSave(HttpServletRequest request, Shepherd db, Relationship stored,
        MarkedIndividual first, MarkedIndividual second) {
        if (first == null || second == null || first.getId() == null || second.getId() == null ||
            first.getId().equals(second.getId())) return false;
        return allowed(request, db, stored, Set.of(first.getId(), second.getId()));
    }

    public static boolean canDelete(HttpServletRequest request, Shepherd db, Relationship stored) {
        return stored != null && allowed(request, db, stored, Set.of());
    }

    private static boolean allowed(HttpServletRequest request, Shepherd db, Relationship stored,
        Set<String> proposed) {
        if (request.getUserPrincipal() == null || !request.isUserInRole("researcher") ||
            !CommonConfiguration.isCatalogEditable(db.getContext())) return false;
        User viewer = db.getUser(request);
        if (viewer == null || User.isUsernameAnonymous(viewer.getUsername())) return false;

        if (!proposed.isEmpty()) lockIndividuals(db, proposed);
        Set<String> affected = new HashSet<>();
        boolean checkNotes = false;
        if (stored != null) {
            lockAndRefresh(db, stored);
            // Old rows can contain only the stored IDs. Never trust request parameters here.
            MarkedIndividual one = stored.getMarkedIndividual1();
            MarkedIndividual two = stored.getMarkedIndividual2();
            if (one == null) one = db.getMarkedIndividual(stored.getMarkedIndividualName1());
            if (two == null) two = db.getMarkedIndividual(stored.getMarkedIndividualName2());
            if (one == null || two == null) return false;
            affected.add(one.getId());
            affected.add(two.getId());
            // Metadata edits retain notes. Deletion or moving the notes to another pair
            // requires full researcher visibility of the individuals involved.
            checkNotes = !affected.equals(proposed) && stored.getRelatedComments() != null &&
                !stored.getRelatedComments().isBlank();
        }
        affected.addAll(proposed);
        if (request.isUserInRole("admin")) return true;
        RecordGrants grants = new RecordGrants(request, db, viewer);

        // Read live owners for the original and proposed pair in one query. A cached
        // encounter list or a stale search index must not grant permission to write.
        Set<String> editable = new HashSet<>();
        Query query = db.getPM().newQuery(MarkedIndividual.class,
            ":ids.contains(individualID) && encounters.contains(enc)");
        try {
            query.declareVariables("org.ecocean.Encounter enc");
            query.setResult("distinct individualID, enc.submitterID, enc.locationID");
            query.setIgnoreCache(true);
            for (Object[] row : (Collection<Object[]>)query.execute(affected)) {
                String owner = (String)row[1];
                // A location role can reveal encounters but does not grant profile edits.
                if (grants.canEdit(owner)) editable.add((String)row[0]);
                if (checkNotes && !grants.canViewOwner(owner) &&
                    !LocationRoleAccess.requestHasLocationRole(request, (String)row[2])) return false;
            }
            return editable.containsAll(affected);
        } finally {
            query.closeAll();
        }
    }

    // A save may update foreign keys. Like IndividualDetail, lock the target profiles
    // in ID order before the relationship, even if the form lists them in reverse.
    private static void lockIndividuals(Shepherd db, Set<String> ids) {
        Query lock = db.getPM().newQuery(MarkedIndividual.class, "individualID == :id");
        try {
            lock.setResult("individualID");
            lock.setSerializeRead(true);
            lock.setIgnoreCache(true);
            for (String id : new TreeSet<>(ids))
                if (((Collection<?>)lock.execute(id)).isEmpty())
                    throw new JDOObjectNotFoundException("Individual no longer exists");
        } finally {
            lock.closeAll();
        }
    }

    // Keep the pair we authorize from changing before the write commits.
    static void lockAndRefresh(Shepherd db, Relationship stored) {
        Query lock = db.getPM().newQuery(Relationship.class, "this == :stored");
        try {
            lock.setResult("type");
            lock.setSerializeRead(true);
            lock.setIgnoreCache(true);
            if (((Collection<?>)lock.execute(stored)).isEmpty())
                throw new JDOObjectNotFoundException("Relationship no longer exists");
            // Plain refresh skips lazy fields. Loading them afterwards can restore a
            // previous partner or empty notes from DataNucleus's shared object cache.
            FetchPlan plan = db.getPM().getFetchPlan();
            Set<String> groups = new HashSet<>(plan.getGroups());
            try {
                plan.addGroup(FetchPlan.DEFAULT).addGroup("relationshipWrite");
                db.getPM().refresh(stored);
            } finally {
                plan.setGroups(groups);
            }
        } finally {
            lock.closeAll();
        }
    }
}
