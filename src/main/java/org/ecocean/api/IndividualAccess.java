package org.ecocean.api;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;

import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.User;
import org.ecocean.security.Collaboration;
import org.ecocean.servlet.ServletUtilities;
import org.ecocean.shepherd.core.Shepherd;

/** Live permissions for one request. Large histories often repeat the same owner and location. */
final class IndividualAccess {
    final HttpServletRequest request;
    final Shepherd db;
    final User user;
    final boolean admin;
    final boolean researcher;
    final String project;
    private final Map<List<String>, Boolean> views = new HashMap<>();
    private final Map<List<String>, Boolean> positions = new HashMap<>();
    private final Map<String, Boolean> edits = new HashMap<>();
    private final Map<String, Boolean> partners = new HashMap<>();

    IndividualAccess(HttpServletRequest request, Shepherd db, User user) {
        this.request = request;
        this.db = db;
        this.user = user;
        admin = user != null && request.isUserInRole("admin");
        researcher = admin || (user != null && request.isUserInRole("researcher"));
        project = RecordDetail.nameKey(user, db);
    }

    boolean view(Encounter enc) {
        if (enc == null) return false;
        if (admin) return true;
        return views.computeIfAbsent(Arrays.asList(enc.getSubmitterID(), enc.getLocationID()),
            key -> user == null ? enc.isPubliclyReadable() : enc.canUserAccess(request));
    }

    // The sighting join returns only the two live fields that determine view permission.
    // Resolve an encounter for unfamiliar owner/location pairs to reuse the same domain rule.
    boolean view(String id, String owner, String location) {
        if (admin) return true;
        Boolean cached = views.get(Arrays.asList(owner, location));
        if (cached != null) return cached;
        Encounter enc = db.getEncounter(id);
        return enc != null && java.util.Objects.equals(owner, enc.getSubmitterID()) &&
            java.util.Objects.equals(location, enc.getLocationID()) && view(enc);
    }

    boolean position(Encounter enc) {
        if (user == null || !view(enc)) return false;
        // The special WDP rule also depends on the particular animal and submitters.
        if ("wdp".equals(request.getRemoteUser()))
            return ServletUtilities.isUserAuthorizedForEncounter(enc, request, db);
        return positions.computeIfAbsent(Arrays.asList(enc.getSubmitterID(), enc.getLocationCode()),
            key -> ServletUtilities.isUserAuthorizedForEncounter(enc, request, db));
    }

    boolean samples(Encounter enc) {
        return researcher || (user != null && user.getUsername().equals(enc.getSubmitterID()));
    }

    boolean notes(MarkedIndividual animal) {
        return researcher && (admin || (animal.getEncounters() != null &&
            !animal.getEncounters().isEmpty() && animal.getEncounters().stream().allMatch(this::view)));
    }

    boolean edit(Encounter enc) {
        // Same per-owner rule as canUserPartially/FullyEditMarkedIndividual.
        return admin || (researcher && enc != null && edits.computeIfAbsent(enc.getSubmitterID(),
            owner -> Collaboration.canEditEncounter(enc, request)));
    }

    List<Encounter> visible(MarkedIndividual animal) {
        List<Encounter> visible = new ArrayList<>();
        if (animal.getEncounters() != null) {
            for (Encounter enc : animal.getEncounters()) {
                if (view(enc)) visible.add(enc);
            }
        }
        return visible;
    }

    boolean view(MarkedIndividual animal) {
        return animal != null && (admin || partners.computeIfAbsent(animal.getId(),
            // The live and indexed profile gates both allow encounterless animals.
            // This permits viewing the profile, without granting edit or file access.
            key -> animal.getEncounters() == null || animal.getEncounters().isEmpty() ||
                animal.getEncounters().stream().anyMatch(this::view)));
    }

    boolean edit(MarkedIndividual animal) {
        return animal != null && (admin || (animal.getEncounters() != null &&
            animal.getEncounters().stream().anyMatch(this::edit)));
    }

    String name(MarkedIndividual animal) {
        String name = user == null ? animal.getDefaultName() : animal.getDisplayName(project);
        if (name == null && org.ecocean.CommonConfiguration.allowNicknames(db.getContext()))
            name = animal.getNickName();
        if (name == null) name = animal.getName(MarkedIndividual.NAMES_KEY_ALTERNATEID);
        return name == null ? animal.displayIndividualID() : name;
    }
}
