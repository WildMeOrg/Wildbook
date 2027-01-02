package org.ecocean;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.ecocean.shepherd.core.Shepherd;

/** Visibility decisions for one authorized, non-admin individual GET. */
final class IndividualApiView {
    final List<Encounter> visible = new ArrayList<>();
    final boolean partial;

    private final String focalId;
    private final User viewer;
    private final Shepherd db;
    private final Map<String, Boolean> individuals = new HashMap<>();
    private final Map<Encounter, Boolean> encounters = new IdentityHashMap<>();
    private final Set<List<String>> denied = new HashSet<>();
    private final Map<Occurrence, Set<MarkedIndividual>> sightings = new IdentityHashMap<>();

    IndividualApiView(MarkedIndividual focal, User viewer, Shepherd db) {
        this.focalId = focal.getId();
        this.viewer = viewer;
        this.db = db;
        List<Encounter> linked = focal.getEncounters();
        if (linked != null) {
            for (Encounter enc : linked) {
                if (canView(enc)) visible.add(enc);
            }
        }
        partial = linked == null || visible.size() != linked.size();
        individuals.put(focalId, !visible.isEmpty());
    }

    private boolean canView(Encounter enc) {
        return enc != null && encounters.computeIfAbsent(enc, this::checkEncounter);
    }

    private boolean checkEncounter(Encounter enc) {
        // Additional submitters are specific to one encounter. Only reuse denials of
        // the collaboration/location grant, never a positive decision across records.
        if (enc.isUserOwner(viewer)) return true;
        String owner = enc.getAssignedUsername();
        if (owner == null) return enc.canUserView(viewer, db);
        List<String> pair = Arrays.asList(owner, enc.getLocationID());
        if (denied.contains(pair)) return false;
        if (enc.canUserView(viewer, db)) return true;
        denied.add(pair);
        return false;
    }

    boolean includes(MarkedIndividual individual) {
        if (individual == null || !Util.stringExists(individual.getId())) return false;
        return individuals.computeIfAbsent(individual.getId(),
            id -> individual.hasVisibleEncounter(this::canView));
    }

    Set<MarkedIndividual> cooccurring(Occurrence sighting) {
        return sightings.computeIfAbsent(sighting, this::visiblePeersAt);
    }

    private Set<MarkedIndividual> visiblePeersAt(Occurrence sighting) {
        Set<MarkedIndividual> peers = new HashSet<>();
        if (sighting.getEncounters() == null) return peers;
        for (Encounter enc : sighting.getEncounters()) {
            if (enc == null) continue;
            MarkedIndividual peer = enc.getIndividual();
            if (peer == null || focalId.equals(peer.getId()) || peers.contains(peer)) continue;
            // A grant on a different sighting cannot establish a visible co-occurrence here.
            if (canView(enc) && includes(peer)) peers.add(peer);
        }
        return peers;
    }
}
