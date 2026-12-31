package org.ecocean;

import com.fasterxml.jackson.core.JsonFactory;
import java.io.StringWriter;
import javax.servlet.http.HttpServletRequest;
import org.ecocean.api.ApiException;
import org.ecocean.security.Collaboration;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MobileEncounterReviewTest {
    final Shepherd sh = mock(Shepherd.class);
    final String submitter = Util.generateUUID();

    private User user(String id, boolean admin) {
        User user = mock(User.class);
        when(user.getId()).thenReturn(id);
        when(user.isAdmin(sh)).thenReturn(admin);
        when(user.getUsername()).thenReturn("review-" + id);
        return user;
    }

    private Encounter observation() {
        Encounter enc = new Encounter(false);
        enc.setSkipAutoIndexing(true);
        enc.recordMobileOrigin(submitter);
        enc.setTaxonomyFromString("Salamandra salamandra");
        enc.setSex("male");
        enc.setYear(2025);
        return enc;
    }

    @Test void onlyAnIndependentHumanAdminCanApproveEvenIfAnOrdinarySetterRuns() throws Exception {
        Encounter enc = observation();
        Annotation ann = new Annotation();
        ann.setMatchAgainst(true);
        enc.addAnnotation(ann);
        assertFalse(ann.getMatchAgainst());
        ann.setMatchAgainst(true);
        assertFalse(ann.getMatchAgainst());
        assertThrows(IllegalStateException.class, () -> enc.setState("approved"));
        assertThrows(ApiException.class, () -> enc.approveMobile(user(submitter, true), sh));
        assertThrows(ApiException.class, () -> enc.approveMobile(user(Util.generateUUID(), false), sh));
        User service = user(Util.generateUUID(), true);
        when(service.isServiceAccount()).thenReturn(true);
        assertThrows(ApiException.class, () -> enc.approveMobile(service, sh));
        User reviewer = user(Util.generateUUID(), true);
        enc.approveMobile(reviewer, sh);
        assertEquals("approved", enc.getState());
        assertTrue(ann.getMatchAgainst());
        enc.setState(null);
        assertTrue(enc.awaitingMobileReview());
        assertFalse(ann.getMatchAgainst());
        enc.approveMobile(reviewer, sh);
        enc.setIndividual(new MarkedIndividual());
        assertEquals("unapproved", enc.getState());
        assertFalse(ann.getMatchAgainst());
        enc.approveMobile(reviewer, sh);
        enc.setSex("female");
        assertTrue(enc.awaitingMobileReview());
        assertThrows(IllegalStateException.class, () -> new Encounter(false).mergeDataFrom(enc));
        Encounter ordinary = new Encounter(false);
        ordinary.setState("approved");
        assertFalse(ordinary.awaitingMobileReview());
    }

    @Test void relinkInEitherOrderWithholdsEvidenceFromTheDestination() throws Exception {
        for (boolean inverseFirst : new boolean[]{true, false}) {
            Encounter enc = observation();
            MarkedIndividual original = new MarkedIndividual();
            original.setSkipAutoIndexing(true);
            enc.setIndividual(original);
            original.addEncounter(enc);
            enc.approveMobile(user(Util.generateUUID(), true), sh);
            MarkedIndividual next = new MarkedIndividual();
            next.setSkipAutoIndexing(true);
            if (inverseFirst) next.addEncounter(enc);
            enc.setIndividual(next);
            if (!inverseFirst) next.addEncounter(enc);
            assertTrue(original.removeEncounter(enc));
            assertSame(next, enc.getIndividual());
            assertTrue(enc.awaitingMobileReview());
            assertNull(next.getTaxonomyString());
            assertNotEquals("male", next.getSex());
            assertEquals(0, next.siblingCount());
            next.removeEncounter(enc);
            assertEquals(0, next.siblingCount());
            next.addEncounterNoCommit(enc);
            assertEquals(0, next.siblingCount());
        }
    }

    @Test void splittingAnimalsNeverInheritsApprovalOrLosesTheMatchingHold() throws Exception {
        Encounter enc = observation();
        User reviewer = user(Util.generateUUID(), true);
        enc.approveMobile(reviewer, sh);
        Encounter other = enc.cloneWithoutAnnotations(sh);
        other.setSkipAutoIndexing(true);
        assertTrue(other.awaitingMobileReview());
        assertThrows(ApiException.class, () -> other.approveMobile(user(submitter, true), sh));
        Annotation box = new Annotation();
        box.setId(Util.generateUUID());
        box.setMatchAgainst(true);
        enc.addAnnotations(java.util.List.of(box));
        assertTrue(enc.awaitingMobileReview());
        assertFalse(box.getMatchAgainst());
        enc.removeAnnotation(box);
        assertFalse(box.getMatchAgainst());
        other.addAnnotation(box);
        assertFalse(box.getMatchAgainst());
        enc.approveMobile(reviewer, sh);
        assertFalse(box.getMatchAgainst());
        other.approveMobile(reviewer, sh);
        assertTrue(box.getMatchAgainst());
    }

    @Test void patchChecksRevisionAndReviewerBeforeLiftingHold() throws Exception {
        Encounter enc = observation();
        User reviewer = user(Util.generateUUID(), true);
        JSONObject patch = new JSONObject().put("op","replace").put("path","state").put("value","approved")
            .put("mobileReviewRevision", enc.mobileReviewRevision());
        enc.setSex("female");
        assertThrows(ApiException.class, () -> org.ecocean.api.patch.EncounterPatchValidator.applyPatch(enc, patch, reviewer, sh));
        patch.put("mobileReviewRevision", enc.mobileReviewRevision());
        assertThrows(ApiException.class, () -> org.ecocean.api.patch.EncounterPatchValidator.applyPatch(enc, patch, user(submitter,true), sh));
        assertThrows(ApiException.class, () -> org.ecocean.api.patch.EncounterPatchValidator.applyPatch(enc, patch, user(Util.generateUUID(),false), sh));
        org.ecocean.api.patch.EncounterPatchValidator.applyPatch(enc, patch, reviewer, sh);
        assertFalse(enc.awaitingMobileReview());
    }

    @Test void pendingLinkIsRealButDoesNotConveyTraitsAccessOrCounts() throws Exception {
        Encounter enc = observation();
        MarkedIndividual target = new MarkedIndividual();
        target.setSkipAutoIndexing(true);
        enc.setIndividual(target);
        target.addEncounter(enc);
        assertSame(target, enc.getIndividual());
        assertTrue(target.getEncounters().contains(enc));
        assertFalse(target.wasSightedInYear(2025));
        assertEquals(0, target.refreshNumberEncounters());
        HttpServletRequest req = mock(HttpServletRequest.class);
        assertFalse(Collaboration.canUserAccessMarkedIndividual(target, req));
        assertFalse(Collaboration.canUserPartiallyEditMarkedIndividual(target, req));
        assertFalse(Collaboration.canUserFullyEditMarkedIndividual(target, req));
        assertFalse(target.canUserView(user(submitter, false), sh));
        StringWriter out = new StringWriter();
        try (var g = new JsonFactory().createGenerator(out)) {
            g.writeStartObject();
            target.writeAclFields(g, sh);
            g.writeEndObject();
        }
        JSONObject acl = new JSONObject(out.toString());
        assertFalse(acl.getBoolean("publiclyReadable"));
        assertTrue(acl.getJSONArray("submitterUserIds").isEmpty());
        Encounter ordinary = new Encounter(false);
        ordinary.setSkipAutoIndexing(true);
        target.addEncounter(ordinary);
        assertNull(target.setTaxonomyFromEncounters(true));
        assertNotEquals("male", target.setSexFromEncounters(true));
        assertEquals(1, target.refreshNumberEncounters());
        enc.approveMobile(user(Util.generateUUID(), true), sh);
        assertEquals(2, target.refreshNumberEncounters());
        enc.setState("unapproved");
        assertEquals(1, target.refreshNumberEncounters());
    }
}
