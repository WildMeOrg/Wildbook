package org.ecocean.api;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.jdo.JDOHelper;
import javax.servlet.http.HttpServletRequest;

import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.User;
import org.ecocean.shepherd.core.Shepherd;

/** Live permissions for one request. Large histories often repeat the same owner and location. */
final class IndividualAccess {
    final HttpServletRequest request;
    final Shepherd db;
    final User user;
    final boolean admin;
    final boolean researcher;
    final String project;
    final RecordGrants grants;
    private final Map<List<String>, Boolean> views = new HashMap<>();
    private final Map<List<String>, Boolean> positions = new HashMap<>();
    private final Map<String, Boolean> edits = new HashMap<>();
    private final Set<String> verified = new HashSet<>();
    private final Map<String, Boolean> partners = new HashMap<>();

    IndividualAccess(HttpServletRequest request, Shepherd db, User user) {
        this.request = request;
        this.db = db;
        this.user = user;
        grants = new RecordGrants(request, db, user);
        admin = user != null && request.isUserInRole("admin");
        researcher = admin || (user != null && request.isUserInRole("researcher"));
        project = RecordDetail.nameKey(user, db);
    }

    // A different application server can reassign or unlink an encounter
    // without invalidating DataNucleus's shared cache. Compare narrow scalar
    // rows once per individual and refresh only records that have changed.
    // A retrieveMode bypass alone does not cover lazy collection loads.
    private void verify(MarkedIndividual animal) {
        if (animal == null || !JDOHelper.isPersistent(animal) || !verified.add(animal.getId())) return;
        Map<String, Object[]> current = new HashMap<>();
        IndividualSightings.lookup(db, "SELECT e.\"CATALOGNUMBER\", e.\"SUBMITTERID\", e.\"LOCATIONID\"," +
            " e.\"MODIFIED\", a.\"VERSION\" FROM \"MARKEDINDIVIDUAL\" a" +
            " LEFT JOIN \"MARKEDINDIVIDUAL_ENCOUNTERS\" m ON m.\"INDIVIDUALID_OID\" = a.\"INDIVIDUALID\"" +
            " LEFT JOIN \"ENCOUNTER\" e ON e.\"CATALOGNUMBER\" = m.\"CATALOGNUMBER_EID\" WHERE a.\"INDIVIDUALID\"",
            List.of(animal.getId()), row -> current.put((String)row[0], row));
        if (current.isEmpty()) throw new IllegalStateException("Individual removed during authorization");
        Number version = (Number)current.values().iterator().next()[4];
        current.remove(null); // An encounterless profile still has a revision.
        if ((version != null && version.longValue() != animal.getVersion()) ||
            !linkedIds(animal).equals(current.keySet())) {
            db.getPM().refresh(animal);
            if (!linkedIds(animal).equals(current.keySet()))
                throw new IllegalStateException("Individual membership changed during authorization");
        }
        if (animal.getEncounters() == null) return;
        for (Encounter enc : animal.getEncounters()) {
            if (enc == null) continue;
            Object[] row = current.get(enc.getId());
            if (DetailEncounters.coarseRevision((String)row[3]) ||
                !Objects.equals(row[1], enc.getSubmitterID()) || !Objects.equals(row[2], enc.getLocationID()) ||
                !Objects.equals(row[3], enc.getDWCDateLastModified())) {
                db.getPM().refresh(enc);
                if (!Objects.equals(row[1], enc.getSubmitterID()) || !Objects.equals(row[2], enc.getLocationID()) ||
                    !Objects.equals(row[3], enc.getDWCDateLastModified()))
                    throw new IllegalStateException("Encounter changed during authorization");
            }
        }
    }

    private static Set<String> linkedIds(MarkedIndividual animal) {
        Set<String> ids = new HashSet<>();
        if (animal.getEncounters() != null)
            for (Encounter enc : animal.getEncounters()) if (enc != null) ids.add(enc.getId());
        return ids;
    }

    boolean view(Encounter enc) {
        if (enc == null) return false;
        if (admin) return true;
        return views.computeIfAbsent(Arrays.asList(enc.getSubmitterID(), enc.getLocationID()),
            key -> grants.canView(enc));
    }

    // The sighting join returns only the two live fields that determine view permission.
    // Resolve an encounter for unfamiliar owner/location pairs to reuse the same domain rule.
    boolean view(String id, String owner, String location) {
        if (admin) return true;
        Boolean cached = views.get(Arrays.asList(owner, location));
        if (cached != null) return cached;
        Encounter enc = db.getEncounter(id);
        if (enc == null) return false;
        if (!Objects.equals(owner, enc.getSubmitterID()) || !Objects.equals(location, enc.getLocationID()))
            db.getPM().refresh(enc);
        return Objects.equals(owner, enc.getSubmitterID()) &&
            Objects.equals(location, enc.getLocationID()) && view(enc);
    }

    boolean position(Encounter enc) {
        if (user == null || !view(enc)) return false;
        // The special WDP rule also depends on the particular animal and submitters.
        if ("wdp".equals(request.getRemoteUser()))
            return grants.authorized(enc);
        return positions.computeIfAbsent(Arrays.asList(enc.getSubmitterID(), enc.getLocationCode()),
            key -> grants.authorized(enc));
    }

    boolean samples(Encounter enc) {
        return researcher || (user != null && user.getUsername().equals(enc.getSubmitterID()));
    }

    // Files, project names and relationship notes require the full researcher view.
    boolean researchDetails(MarkedIndividual animal) {
        if (animal == null || !researcher) return false;
        if (admin) return true;
        verify(animal);
        return animal.getEncounters() != null && !animal.getEncounters().isEmpty() &&
            animal.getEncounters().stream().allMatch(this::view);
    }

    boolean edit(Encounter enc) {
        // Same per-owner rule as canUserPartially/FullyEditMarkedIndividual.
        return admin || (researcher && enc != null && edits.computeIfAbsent(enc.getSubmitterID(),
            grants::canEdit));
    }

    List<Encounter> visible(MarkedIndividual animal) {
        verify(animal);
        List<Encounter> visible = new ArrayList<>();
        if (animal.getEncounters() != null) {
            for (Encounter enc : animal.getEncounters()) {
                if (view(enc)) visible.add(enc);
            }
        }
        return visible;
    }

    // A diagram can include hundreds of peers. Test visibility by distinct
    // owner/location pair in batches without loading each peer's history.
    // Include individuals with no linked encounters, just like the profile.
    void checkPartners(Set<String> ids) {
        if (admin || ids.isEmpty()) return;
        ids.forEach(id -> partners.put(id, false));
        IndividualSightings.lookup(db, "SELECT a.\"INDIVIDUALID\", MIN(e.\"CATALOGNUMBER\")," +
            " e.\"SUBMITTERID\", e.\"LOCATIONID\", COUNT(m.\"INDIVIDUALID_OID\") FROM \"MARKEDINDIVIDUAL\" a" +
            " LEFT JOIN \"MARKEDINDIVIDUAL_ENCOUNTERS\" m ON m.\"INDIVIDUALID_OID\" = a.\"INDIVIDUALID\"" +
            " LEFT JOIN \"ENCOUNTER\" e ON e.\"CATALOGNUMBER\" = m.\"CATALOGNUMBER_EID\"" +
            " GROUP BY a.\"INDIVIDUALID\", e.\"SUBMITTERID\", e.\"LOCATIONID\" HAVING a.\"INDIVIDUALID\"",
            new ArrayList<>(ids), row -> {
                String id = (String)row[0];
                if (partners.get(id)) return;
                // A dangling legacy link must not make a restricted profile public.
                boolean allowed = row[1] == null ? ((Number)row[4]).longValue() == 0 :
                    view((String)row[1], (String)row[2], (String)row[3]);
                if (allowed) partners.put(id, true);
            });
    }

    boolean view(MarkedIndividual animal) {
        if (animal == null || admin) return animal != null;
        if (partners.containsKey(animal.getId())) return partners.get(animal.getId());
        verify(animal);
        return animal.getEncounters() == null || animal.getEncounters().isEmpty() ||
            animal.getEncounters().stream().anyMatch(this::view);
    }

    boolean edit(MarkedIndividual animal) {
        if (animal == null || !researcher) return false;
        if (admin) return true;
        verify(animal);
        return animal.getEncounters() != null && animal.getEncounters().stream().anyMatch(this::edit);
    }

    String name(MarkedIndividual animal) {
        String name = user == null ? animal.getDefaultName() : animal.getDisplayName(project);
        if (name == null && org.ecocean.CommonConfiguration.allowNicknames(db.getContext()))
            name = animal.getNickName();
        if (name == null) name = animal.getName(MarkedIndividual.NAMES_KEY_ALTERNATEID);
        return name == null ? animal.displayIndividualID() : name;
    }
}
