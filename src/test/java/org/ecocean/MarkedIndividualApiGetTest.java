package org.ecocean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.social.Membership;
import org.ecocean.social.Relationship;
import org.ecocean.social.SocialUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Exercise the actual v3 and index serializers with the same individuals and sightings. */
class MarkedIndividualApiGetTest {
    private final Shepherd sh = mock(Shepherd.class);
    private final User user = mock(User.class);
    private Encounter seen;
    private Encounter hidden;
    private Encounter peerHere;
    private MarkedIndividual indiv;
    private MarkedIndividual visiblePeer;
    private MarkedIndividual restrictedPeer;

    private Encounter encounter(String id, boolean visible) {
        Encounter enc = mock(Encounter.class);
        when(enc.getId()).thenReturn(id);
        when(enc.canUserView(user, sh)).thenReturn(visible);
        when(enc.getAllSubmitterIds(sh)).thenReturn(Set.of("submitter-" + id));
        when(enc.opensearchAclFields(sh)).thenReturn(new JSONObject()
            .put("submitterUserId", "owner-" + id).put("viewUsers", new JSONArray().put("viewer")));
        return enc;
    }

    private MarkedIndividual individual(String name, Encounter first, Encounter... more) {
        MarkedIndividual animal = new MarkedIndividual(name, first);
        when(first.getIndividual()).thenReturn(animal);
        for (Encounter enc : more) {
            animal.getEncounters().add(enc);
            when(enc.getIndividual()).thenReturn(animal);
        }
        return animal;
    }

    private void sighting(String id, Encounter... encounters) {
        Occurrence occ = new Occurrence(id);
        for (Encounter enc : encounters) {
            occ.addEncounter(enc);
            when(enc.getOccurrence(sh)).thenReturn(occ);
        }
    }

    @BeforeEach void setUp() {
        seen = encounter("seen", true);
        hidden = encounter("hidden", false);
        indiv = individual("Focal", seen, hidden);
        indiv.setSex("female");

        peerHere = encounter("peer-here", true);
        Encounter peerElsewhere = encounter("peer-elsewhere", false);
        visiblePeer = individual("Visible", peerHere, peerElsewhere);
        Encounter other = encounter("other", false);
        restrictedPeer = individual("Restricted", other);

        SocialUnit unit = new SocialUnit("Unit");
        unit.addMember(new Membership(indiv, "Adult"));
        unit.addMember(new Membership(restrictedPeer));
        unit.addMember(new Membership(visiblePeer));
        when(sh.getAllSocialUnitsForMarkedIndividual(indiv)).thenReturn(List.of(unit));
        when(sh.getAllRelationshipsForMarkedIndividual(indiv.getId())).thenReturn(
            new ArrayList<>(List.of(new Relationship("Family", indiv, restrictedPeer),
                new Relationship("Family", visiblePeer, indiv, "Offspring", "Parent"))));
        sighting("first", seen, peerHere, other);
        sighting("second", hidden, peerElsewhere);
    }

    private void assertVisibleNetwork(JSONObject out) {
        JSONArray ties = out.getJSONArray("relationships");
        assertEquals(1, ties.length());
        assertEquals(visiblePeer.getId(), ties.getJSONObject(0).getString("partnerId"));
        assertEquals("Offspring", ties.getJSONObject(0).getString("partnerRole"));
        JSONObject unit = out.getJSONArray("socialUnits").getJSONObject(0);
        assertEquals("Adult", unit.getString("role"));
        // Keep the existing nested arrays, order and correspondence between IDs and names.
        assertEquals(List.of(indiv.getId(), visiblePeer.getId()),
            unit.getJSONArray("memberIds").getJSONArray(0).toList());
        assertEquals(List.of(indiv.getDisplayName(), visiblePeer.getDisplayName()),
            unit.getJSONArray("memberNames").getJSONArray(0).toList());
        assertFalse(out.toString().contains(restrictedPeer.getId()));
        assertFalse(out.toString().contains("Restricted"));
    }

    @Test void nonAdminOnlyGetsTheEncountersTheyCanSee() throws Exception {
        JSONObject out = indiv.jsonForApiGet(sh, user);
        assertTrue(out.getBoolean("success"));
        assertEquals(200, out.getInt("statusCode"));
        assertEquals(List.of("seen"), out.getJSONArray("encounterIds").toList());
        assertEquals(1, out.getInt("numberEncounters"));
        for (String key : List.of("users", "submitterUserIds", "viewUsers", "locationGeoPoints",
            "cooccurrenceIndividualIds", "cooccurrenceIndividualMap", "numberOccurrences",
            "numberMediaAssets")) {
            assertFalse(out.has(key), key);
        }
        assertEquals("female", out.getString("sex"));
        assertVisibleNetwork(out);
        verify(hidden, never()).opensearchAclFields(sh);
        verify(hidden, never()).getOccurrence(sh);
    }

    @Test void fullFocalAccessStillChecksEachPeerAndSharedSighting() throws Exception {
        when(hidden.canUserView(user, sh)).thenReturn(true);
        JSONObject out = indiv.jsonForApiGet(sh, user);
        assertVisibleNetwork(out);
        assertEquals(2, out.getInt("numberOccurrences"));
        assertTrue(out.getJSONArray("submitterUserIds").toList().contains("owner-hidden"));
        assertFalse(out.has("viewUsers"));
        assertEquals(List.of(visiblePeer.getId()), out.getJSONArray("cooccurrenceIndividualIds").toList());
        assertEquals(1, out.getJSONObject("cooccurrenceIndividualMap").getInt(visiblePeer.getId()));
    }

    @Test void aNewRequestRechecksVisibility() throws Exception {
        assertVisibleNetwork(indiv.jsonForApiGet(sh, user));
        when(peerHere.canUserView(user, sh)).thenReturn(false);
        JSONObject next = indiv.jsonForApiGet(sh, user);
        assertEquals(0, next.getJSONArray("relationships").length());
        assertFalse(next.toString().contains(visiblePeer.getId()));
        assertFalse(next.toString().contains(visiblePeer.getDisplayName()));
    }

    @Test void eachVisibleFocalEncounterInTheSameSightingContributesOnce() throws Exception {
        when(hidden.canUserView(user, sh)).thenReturn(true);
        Encounter extra = encounter("extra-peer", true);
        visiblePeer.getEncounters().add(extra);
        when(extra.getIndividual()).thenReturn(visiblePeer);
        sighting("shared", seen, hidden, peerHere, extra);
        JSONObject out = indiv.jsonForApiGet(sh, user);
        assertEquals(1, out.getInt("numberOccurrences"));
        assertEquals(2, out.getJSONObject("cooccurrenceIndividualMap").getInt(visiblePeer.getId()));
        verify(peerHere).canUserView(user, sh);
    }

    @Test void additionalSubmitterAccessStaysWithItsEncounter() throws Exception {
        Encounter other = restrictedPeer.getEncounters().get(0);
        for (Encounter enc : List.of(seen, hidden, peerHere, other)) {
            when(enc.getAssignedUsername()).thenReturn("researcher");
            when(enc.getLocationID()).thenReturn("bay");
        }
        when(seen.isUserOwner(user)).thenReturn(true);
        when(peerHere.isUserOwner(user)).thenReturn(true);
        JSONObject out = indiv.jsonForApiGet(sh, user);
        assertEquals(List.of("seen"), out.getJSONArray("encounterIds").toList());
        assertVisibleNetwork(out);
        verify(hidden).canUserView(user, sh);
        verify(other, never()).canUserView(user, sh);
    }

    @Test void aDifferentLocationRequiresItsOwnDecision() throws Exception {
        when(hidden.getAssignedUsername()).thenReturn("researcher");
        when(peerHere.getAssignedUsername()).thenReturn("researcher");
        when(hidden.getLocationID()).thenReturn("bay");
        when(peerHere.getLocationID()).thenReturn("reef");
        assertVisibleNetwork(indiv.jsonForApiGet(sh, user));
    }

    @Test void aRelationshipWithNoResolvedPartnerIsOmitted() throws Exception {
        sh.getAllRelationshipsForMarkedIndividual(indiv.getId()).add(new Relationship());
        assertVisibleNetwork(indiv.jsonForApiGet(sh, user));
    }

    @Test void adminAndIndexKeepTheCompleteDocument() throws Exception {
        assertVisibleNetwork(indiv.jsonForApiGet(sh, user));
        JSONObject index = indiv.opensearchDocumentAsJSONObject(sh);
        when(user.isAdmin(sh)).thenReturn(true);
        JSONObject admin = indiv.jsonForApiGet(sh, user);
        assertTrue(index.has("viewUsers"));
        assertFalse(admin.has("viewUsers"));
        for (JSONObject out : List.of(index, admin)) {
            assertEquals(2, out.getJSONArray("encounterIds").length());
            assertTrue(out.has("users"));
            assertTrue(out.getJSONArray("submitterUserIds").toList().contains("owner-hidden"));
            assertEquals(2, out.getJSONArray("relationships").length());
            assertTrue(out.getJSONArray("socialUnits").toString().contains(restrictedPeer.getId()));
            assertEquals(2, out.getJSONObject("cooccurrenceIndividualMap").getInt(visiblePeer.getId()));
            assertEquals(1, out.getJSONObject("cooccurrenceIndividualMap").getInt(restrictedPeer.getId()));
        }
    }

    @Test void usersWithNoVisibleEncountersAreDeniedBeforeSerialization() throws Exception {
        when(seen.canUserView(user, sh)).thenReturn(false);
        assertEquals(401, indiv.jsonForApiGet(sh, user).getInt("statusCode"));
        assertEquals(401, indiv.jsonForApiGet(sh, null).getInt("statusCode"));
        assertEquals(401, new MarkedIndividual().jsonForApiGet(sh, user).getInt("statusCode"));
        verify(sh, never()).getAllSocialUnitsForMarkedIndividual(indiv);
    }

    @Test void accessLostBeforeRenderingIsDenied() throws Exception {
        when(seen.canUserView(user, sh)).thenReturn(true, false);
        JSONObject out = indiv.jsonForApiGet(sh, user);
        assertFalse(out.getBoolean("success"));
        assertEquals(401, out.getInt("statusCode"));
        verify(sh, never()).getAllSocialUnitsForMarkedIndividual(indiv);
    }
}
