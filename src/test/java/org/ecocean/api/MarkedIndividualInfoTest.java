package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.security.Principal;
import java.util.Properties;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import java.util.ArrayList;
import org.ecocean.Annotation;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.Occurrence;
import org.ecocean.Role;
import org.ecocean.User;
import org.ecocean.genetics.TissueSample;
import org.ecocean.Keyword;
import org.ecocean.media.Feature;
import org.ecocean.media.FeatureType;
import org.ecocean.media.MediaAsset;
import org.ecocean.media.MediaAssetMetadata;
import org.ecocean.media.URLAssetStore;
import org.ecocean.servlet.ServletUtilities;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPMFUtil;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import org.mockito.MockedConstruction;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Status-code tests for GET /api/v3/individuals/info/social-data.
 *
 * Uses Testcontainers for real Postgres + real ACL evaluation; Shepherd is
 * intercepted via MockedConstruction so that direct doGet() works without
 * a live Wildbook deployment, while all ACL-path methods delegate to a real
 * Shepherd backed by the test container.
 */
@Testcontainers
class MarkedIndividualInfoTest {

    @Container
    static PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("wildbook_test")
            .withUsername("wildbook")
            .withPassword("wildbook");

    static Properties props;
    static String seededIndivId;
    static User seededOwner;
    static String seededOwnerUsername;
    static User stranger;
    static String strangerUsername;
    static String indivWithTissueAndAnnotId;
    // individual with mixed encounters: one private (owner-only) + one public
    static String mixedIndivId;

    // occurringWith security test fields
    // focalOwner is reused as the focal individual's owner (seededOwner)
    // focalIndivIdInSharedOcc: focal owned by focalOwner; companion encounter owned by stranger
    static String focalIndivIdInSharedOcc;
    static String hiddenCompanionDisplayName;
    // focalIndivIdWithViewableCompanion: focal + companion both viewable by focalOwner
    static String focalIndivIdWithViewableCompanion;
    static String viewableCompanionDisplayName;
    // alias so test methods read naturally (same object as seededOwner)
    static User focalOwner;

    // relationship test fields
    static String focalIndivWithViewableRel;
    static String focalIndivWithHiddenPartnerRel;
    static String hiddenPartnerId;

    // large-individual memoization test fields
    // focal with 3 own encounters in a large occurrence (4 co-occurring encounters by stranger)
    // + a relationship to a partner with 3 encounters (all owned by focalOwner → all viewable)
    static String largeFocalIndivId;
    static int largeFocalExpectedEncCount;  // encounters owner can view
    static int largeFocalExpectedRelCount;  // relationships with viewable partner

    @BeforeAll
    static void setUp() throws Exception {
        Properties cc = new Properties();
        cc.setProperty("collaborationSecurityEnabled", "true");
        CommonConfiguration.initialize("context0", cc);

        props = new Properties();
        props.setProperty("datanucleus.ConnectionUserName", postgres.getUsername());
        props.setProperty("datanucleus.ConnectionPassword", postgres.getPassword());
        props.setProperty("datanucleus.ConnectionDriverName", postgres.getDriverClassName());
        props.setProperty("datanucleus.ConnectionURL", postgres.getJdbcUrl());
        props.setProperty("datanucleus.schema.autoCreateTables", "true");
        TestPMFUtil.closePMF("context0");

        // Seed data: owner user, an encounter they own, and an individual.
        // Also seed a stranger user with no access.
        Shepherd sh = new Shepherd("context0", props);
        try {
            sh.beginDBTransaction();

            // Create owner user
            seededOwnerUsername = "owner_user";
            String salt = ServletUtilities.getSalt().toHex();
            String hashed = ServletUtilities.hashAndSaltPassword("password", salt);
            seededOwner = new User(seededOwnerUsername, hashed, salt);
            sh.getPM().makePersistent(seededOwner);
            // Assign researcher role
            Role ownerRole = new Role(seededOwnerUsername, "researcher");
            sh.getPM().makePersistent(ownerRole);

            // Create stranger user (no collaboration with owner)
            strangerUsername = "stranger_user";
            String salt2 = ServletUtilities.getSalt().toHex();
            String hashed2 = ServletUtilities.hashAndSaltPassword("password", salt2);
            stranger = new User(strangerUsername, hashed2, salt2);
            sh.getPM().makePersistent(stranger);
            Role strangerRole = new Role(strangerUsername, "researcher");
            sh.getPM().makePersistent(strangerRole);

            // Create encounter owned by owner (private to owner)
            Encounter enc = new Encounter();
            enc.setSubmitterID(seededOwnerUsername);
            sh.storeNewEncounter(enc);

            // seededIndivId: private individual (only owner can view; stranger sees 403)
            MarkedIndividual indiv = new MarkedIndividual("TestIndividual", enc);
            sh.storeNewMarkedIndividual(indiv);
            seededIndivId = indiv.getId();

            // mixedIndivId: one private encounter (owner) + one public encounter (null submitter).
            // Owner sees 2 encounters; stranger can view the individual via the public encounter
            // but still sees only 1 encounter (the public one).
            Encounter encPrivate2 = new Encounter();
            encPrivate2.setSubmitterID(seededOwnerUsername);
            sh.storeNewEncounter(encPrivate2);
            Encounter encPublic = new Encounter();
            // submitterID intentionally left null so isUsernameAnonymous(null)==true
            sh.storeNewEncounter(encPublic);
            MarkedIndividual mixedIndiv = new MarkedIndividual("MixedIndividual", encPublic);
            mixedIndiv.addEncounter(encPrivate2);
            sh.storeNewMarkedIndividual(mixedIndiv);
            mixedIndivId = mixedIndiv.getId();

            // Create an individual whose single encounter has both a TissueSample and an Annotation.
            Encounter encTA = new Encounter();
            encTA.setSubmitterID(seededOwnerUsername);
            TissueSample ts = new TissueSample(null, "sample-001");
            encTA.addTissueSample(ts);
            sh.getPM().makePersistent(ts);
            // Use empty feature list to avoid FeatureType.initAll() requirement
            Annotation ann = new Annotation("test-species", new ArrayList<Feature>());
            sh.storeNewAnnotation(ann);
            encTA.addAnnotation(ann);
            sh.storeNewEncounter(encTA);

            MarkedIndividual indivTA = new MarkedIndividual("TissueAnnotIndividual", encTA);
            sh.storeNewMarkedIndividual(indivTA);
            indivWithTissueAndAnnotId = indivTA.getId();

            // focalOwner alias
            focalOwner = seededOwner;

            // --- occurringWith security test: hidden companion ---
            // Focal encounter owned by seededOwner; companion encounter owned by stranger.
            // seededOwner cannot view stranger's encounter (no collaboration).
            Encounter focalEncHidden = new Encounter();
            focalEncHidden.setSubmitterID(seededOwnerUsername);
            sh.storeNewEncounter(focalEncHidden);

            Encounter hiddenCompanionEnc = new Encounter();
            hiddenCompanionEnc.setSubmitterID(strangerUsername);
            sh.storeNewEncounter(hiddenCompanionEnc);

            hiddenCompanionDisplayName = "HiddenCompanion";
            MarkedIndividual hiddenCompanionIndiv = new MarkedIndividual(hiddenCompanionDisplayName,
                hiddenCompanionEnc);
            // set back-reference so coEnc.getIndividual() works when loaded from occurrence
            hiddenCompanionEnc.setIndividual(hiddenCompanionIndiv);
            sh.storeNewMarkedIndividual(hiddenCompanionIndiv);

            MarkedIndividual focalIndivHidden = new MarkedIndividual("FocalForHiddenOcc",
                focalEncHidden);
            focalEncHidden.setIndividual(focalIndivHidden);
            sh.storeNewMarkedIndividual(focalIndivHidden);
            focalIndivIdInSharedOcc = focalIndivHidden.getId();

            Occurrence occHidden = new Occurrence("occ-hidden-companion-001");
            occHidden.addEncounterAndUpdateIt(focalEncHidden);
            occHidden.addEncounterAndUpdateIt(hiddenCompanionEnc);
            sh.storeNewOccurrence(occHidden);

            // --- occurringWith viewable companion test ---
            // Both focal and companion encounters owned by seededOwner (fully viewable).
            Encounter focalEncViewable = new Encounter();
            focalEncViewable.setSubmitterID(seededOwnerUsername);
            sh.storeNewEncounter(focalEncViewable);

            Encounter viewableCompanionEnc = new Encounter();
            viewableCompanionEnc.setSubmitterID(seededOwnerUsername);
            sh.storeNewEncounter(viewableCompanionEnc);

            viewableCompanionDisplayName = "ViewableCompanion";
            MarkedIndividual viewableCompanionIndiv = new MarkedIndividual(viewableCompanionDisplayName,
                viewableCompanionEnc);
            // set back-reference so coEnc.getIndividual() works when loaded from occurrence
            viewableCompanionEnc.setIndividual(viewableCompanionIndiv);
            sh.storeNewMarkedIndividual(viewableCompanionIndiv);

            MarkedIndividual focalIndivViewable = new MarkedIndividual("FocalForViewableOcc",
                focalEncViewable);
            focalEncViewable.setIndividual(focalIndivViewable);
            sh.storeNewMarkedIndividual(focalIndivViewable);
            focalIndivIdWithViewableCompanion = focalIndivViewable.getId();

            Occurrence occViewable = new Occurrence("occ-viewable-companion-001");
            occViewable.addEncounterAndUpdateIt(focalEncViewable);
            occViewable.addEncounterAndUpdateIt(viewableCompanionEnc);
            sh.storeNewOccurrence(occViewable);

            // --- relationship test: viewable partner ---
            // focal individual with encounter owned by seededOwner; partner also owned by seededOwner
            Encounter relFocalEnc = new Encounter();
            relFocalEnc.setSubmitterID(seededOwnerUsername);
            sh.storeNewEncounter(relFocalEnc);
            MarkedIndividual relFocal = new MarkedIndividual("RelFocal", relFocalEnc);
            sh.storeNewMarkedIndividual(relFocal);
            focalIndivWithViewableRel = relFocal.getId();

            Encounter viewablePartnerEnc = new Encounter();
            viewablePartnerEnc.setSubmitterID(seededOwnerUsername);
            sh.storeNewEncounter(viewablePartnerEnc);
            MarkedIndividual viewablePartner = new MarkedIndividual("ViewablePartner", viewablePartnerEnc);
            sh.storeNewMarkedIndividual(viewablePartner);

            org.ecocean.social.Relationship viewableRel = new org.ecocean.social.Relationship(
                "mother-calf", relFocal, viewablePartner, "mother", "calf");
            sh.getPM().makePersistent(viewableRel);

            // --- relationship test: hidden partner (owned by stranger, not viewable by focalOwner) ---
            Encounter hiddenRelFocalEnc = new Encounter();
            hiddenRelFocalEnc.setSubmitterID(seededOwnerUsername);
            sh.storeNewEncounter(hiddenRelFocalEnc);
            MarkedIndividual hiddenRelFocal = new MarkedIndividual("HiddenRelFocal", hiddenRelFocalEnc);
            sh.storeNewMarkedIndividual(hiddenRelFocal);
            focalIndivWithHiddenPartnerRel = hiddenRelFocal.getId();

            Encounter hiddenPartnerEnc = new Encounter();
            hiddenPartnerEnc.setSubmitterID(strangerUsername);
            sh.storeNewEncounter(hiddenPartnerEnc);
            MarkedIndividual hiddenPartner = new MarkedIndividual("HiddenPartner", hiddenPartnerEnc);
            sh.storeNewMarkedIndividual(hiddenPartner);
            hiddenPartnerId = hiddenPartner.getId();

            org.ecocean.social.Relationship hiddenRel = new org.ecocean.social.Relationship(
                "associate", hiddenRelFocal, hiddenPartner);
            sh.getPM().makePersistent(hiddenRel);

            // --- large-individual memoization test ---
            // Focal individual has 3 encounters (all owned by seededOwner, all viewable).
            // They all appear in one large occurrence that also contains 4 companion encounters:
            //   2 owned by seededOwner (viewable → appear in occurringWith)
            //   2 owned by stranger    (not viewable → suppressed by encCanView memoization)
            // The focal also has one relationship to a partner with 3 encounters (all owner-owned).
            // This exercises the encCanView + occCache + partnerCanView memoized paths.

            // Focal encounters (all viewable by owner)
            Encounter lfe1 = new Encounter(); lfe1.setSubmitterID(seededOwnerUsername); sh.storeNewEncounter(lfe1);
            Encounter lfe2 = new Encounter(); lfe2.setSubmitterID(seededOwnerUsername); sh.storeNewEncounter(lfe2);
            Encounter lfe3 = new Encounter(); lfe3.setSubmitterID(seededOwnerUsername); sh.storeNewEncounter(lfe3);

            MarkedIndividual largeFocal = new MarkedIndividual("LargeFocal", lfe1);
            largeFocal.addEncounter(lfe2);
            largeFocal.addEncounter(lfe3);
            lfe1.setIndividual(largeFocal);
            lfe2.setIndividual(largeFocal);
            lfe3.setIndividual(largeFocal);
            sh.storeNewMarkedIndividual(largeFocal);
            largeFocalIndivId = largeFocal.getId();
            largeFocalExpectedEncCount = 3; // owner sees all 3 focal encounters

            // 2 viewable companion encounters (owned by seededOwner)
            Encounter lce1 = new Encounter(); lce1.setSubmitterID(seededOwnerUsername); sh.storeNewEncounter(lce1);
            Encounter lce2 = new Encounter(); lce2.setSubmitterID(seededOwnerUsername); sh.storeNewEncounter(lce2);
            MarkedIndividual largeCompanionA = new MarkedIndividual("LargeCompanionA", lce1);
            lce1.setIndividual(largeCompanionA);
            sh.storeNewMarkedIndividual(largeCompanionA);
            MarkedIndividual largeCompanionB = new MarkedIndividual("LargeCompanionB", lce2);
            lce2.setIndividual(largeCompanionB);
            sh.storeNewMarkedIndividual(largeCompanionB);

            // 2 hidden companion encounters (owned by stranger — not viewable by owner)
            Encounter lch1 = new Encounter(); lch1.setSubmitterID(strangerUsername); sh.storeNewEncounter(lch1);
            Encounter lch2 = new Encounter(); lch2.setSubmitterID(strangerUsername); sh.storeNewEncounter(lch2);
            MarkedIndividual largeHiddenC = new MarkedIndividual("LargeHiddenC", lch1);
            lch1.setIndividual(largeHiddenC);
            sh.storeNewMarkedIndividual(largeHiddenC);
            MarkedIndividual largeHiddenD = new MarkedIndividual("LargeHiddenD", lch2);
            lch2.setIndividual(largeHiddenD);
            sh.storeNewMarkedIndividual(largeHiddenD);

            // Large occurrence: focal encounters + all 4 companions (3+4=7 total)
            Occurrence largeOcc = new Occurrence("occ-large-memoization-001");
            largeOcc.addEncounterAndUpdateIt(lfe1);
            largeOcc.addEncounterAndUpdateIt(lfe2);
            largeOcc.addEncounterAndUpdateIt(lfe3);
            largeOcc.addEncounterAndUpdateIt(lce1);
            largeOcc.addEncounterAndUpdateIt(lce2);
            largeOcc.addEncounterAndUpdateIt(lch1);
            largeOcc.addEncounterAndUpdateIt(lch2);
            sh.storeNewOccurrence(largeOcc);

            // Relationship partner with 3 encounters (all owner-owned → viewable)
            Encounter lpe1 = new Encounter(); lpe1.setSubmitterID(seededOwnerUsername); sh.storeNewEncounter(lpe1);
            Encounter lpe2 = new Encounter(); lpe2.setSubmitterID(seededOwnerUsername); sh.storeNewEncounter(lpe2);
            Encounter lpe3 = new Encounter(); lpe3.setSubmitterID(seededOwnerUsername); sh.storeNewEncounter(lpe3);
            MarkedIndividual largePartner = new MarkedIndividual("LargePartner", lpe1);
            largePartner.addEncounter(lpe2);
            largePartner.addEncounter(lpe3);
            sh.storeNewMarkedIndividual(largePartner);
            largeFocalExpectedRelCount = 1;

            org.ecocean.social.Relationship largeRel = new org.ecocean.social.Relationship(
                "associate", largeFocal, largePartner);
            sh.getPM().makePersistent(largeRel);

            sh.commitDBTransaction();
        } catch (Exception e) {
            sh.rollbackDBTransaction();
            throw e;
        } finally {
            sh.closeDBTransaction();
        }
    }

    @AfterAll
    static void tearDown() {
        TestPMFUtil.closePMF("context0");
    }

    /**
     * Invokes doGet with a mocked request/response pair. The Shepherd
     * constructed inside doGet is intercepted via MockedConstruction so that
     * direct doGet() works without a live Wildbook deployment. ACL-relevant
     * methods are pre-fetched from a real Shepherd backed by the test container
     * BEFORE entering MockedConstruction (to avoid recursive interception of
     * inner {@code new Shepherd(...)} calls), then returned as pre-loaded values.
     * This drives real ACL evaluation on real domain objects (canUserView runs
     * against the real MarkedIndividual + Encounter data).
     *
     * @param authUser the User that should appear authenticated (null = anonymous)
     * @param idParam  the ?id= query parameter value
     */
    static JSONObject invoke(User authUser, String idParam) throws Exception {
        // Determine the username from the authUser object. We use seededOwnerUsername /
        // strangerUsername (stored before JDO PM close) when possible to avoid JDO
        // detached-field access issues on the closed-PM User objects.
        final String lookupUsername;
        if (authUser == null) {
            lookupUsername = null;
        } else if (authUser == seededOwner) {
            lookupUsername = seededOwnerUsername;
        } else if (authUser == stranger) {
            lookupUsername = strangerUsername;
        } else {
            lookupUsername = authUser.getUsername();
        }

        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse resp = mock(HttpServletResponse.class);
        StringWriter out = new StringWriter();
        when(resp.getWriter()).thenReturn(new PrintWriter(out));
        when(req.getRequestURI()).thenReturn("/api/v3/individuals/info/social-data");
        when(req.getParameter("id")).thenReturn(idParam);
        // getContext() falls back to "context0" when servletContext is null
        when(req.getServletContext()).thenReturn(null);
        when(req.getContextPath()).thenReturn("");
        when(req.getCookies()).thenReturn(null);
        when(req.getServerName()).thenReturn("localhost");
        when(req.getParameter("context")).thenReturn(null);

        // Wire getUserPrincipal so that Shepherd.getUsername(request) resolves correctly.
        // We use the pre-resolved lookupUsername to avoid JDO detachment issues.
        if (authUser != null && lookupUsername != null) {
            Principal principal = mock(Principal.class);
            when(principal.toString()).thenReturn(lookupUsername);
            when(req.getUserPrincipal()).thenReturn(principal);
        } else {
            when(req.getUserPrincipal()).thenReturn(null);
        }

        // Open a real Shepherd BEFORE MockedConstruction and keep it open for the duration
        // of doGet() so that JDO-managed objects (MarkedIndividual.encounters, Encounter fields)
        // are still accessible when canUserView() traverses them.
        // We must NOT call new Shepherd() inside the MockedConstruction configurator lambda
        // because MockedConstruction intercepts ALL new Shepherd() calls in the JVM.
        final Shepherd backingShepherd = new Shepherd("context0", props);
        backingShepherd.beginDBTransaction();
        try {
            final User resolvedUser = (lookupUsername == null) ? null
                : backingShepherd.getUser(lookupUsername);
            final java.util.List<Role> resolvedRoles =
                (resolvedUser == null) ? java.util.Collections.emptyList()
                : backingShepherd.getAllRolesForUserInContext(lookupUsername, "context0");

            // Intercept new Shepherd("context0") so doGet can run without the real app DB.
            // All ACL-relevant methods delegate to the open backingShepherd.
            try (MockedConstruction<Shepherd> mockShepherd = mockConstruction(Shepherd.class,
                    (mock, ctx) -> {
                        // no-op lifecycle (backingShepherd manages the real transaction)
                        doNothing().when(mock).setAction(anyString());
                        doNothing().when(mock).beginDBTransaction();
                        doNothing().when(mock).rollbackDBTransaction();
                        doNothing().when(mock).closeDBTransaction();
                        when(mock.getContext()).thenReturn("context0");

                        // Return user from the open backing shepherd
                        when(mock.getUser(any(HttpServletRequest.class))).thenReturn(resolvedUser);

                        // Delegate individual lookup to the open backing shepherd
                        // (JDO objects are live because backingShepherd's PM is still open)
                        when(mock.getMarkedIndividual(anyString())).thenAnswer(inv -> {
                            String id = (String) inv.getArgument(0);
                            if (id == null) return null;
                            return backingShepherd.getMarkedIndividual(id.trim());
                        });

                        // Return pre-fetched roles (drives user.isAdmin(shepherd))
                        when(mock.getAllRolesForUserInContext(anyString(), anyString()))
                            .thenReturn(resolvedRoles);

                        // Expose the backing PM so Collaboration.collaborationBetweenUsers()
                        // (called via Encounter.canUserAccess -> canCollaborate) can run
                        // its JDO queries without a null PM.
                        when(mock.getPM()).thenReturn(backingShepherd.getPM());

                        // Delegate doesUserHaveRole (used inside collaborationBetweenUsers)
                        when(mock.doesUserHaveRole(anyString(), anyString(), anyString()))
                            .thenAnswer(inv -> backingShepherd.doesUserHaveRole(
                                inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)));

                        // Delegate getOccurrence so occurringWith can load co-occurrences
                        when(mock.getOccurrence(anyString()))
                            .thenAnswer(inv -> backingShepherd.getOccurrence(
                                (String) inv.getArgument(0)));
                        when(mock.getOccurrence(any(Encounter.class)))
                            .thenAnswer(inv -> backingShepherd.getOccurrence(
                                (Encounter) inv.getArgument(0)));
                        // Delegate getAllRelationshipsForMarkedIndividual
                        when(mock.getAllRelationshipsForMarkedIndividual(anyString()))
                            .thenAnswer(inv -> backingShepherd.getAllRelationshipsForMarkedIndividual(
                                (String) inv.getArgument(0)));
                    })) {

                new MarkedIndividualInfo().doGet(req, resp);
            }
        } finally {
            backingShepherd.rollbackDBTransaction();
            backingShepherd.closeDBTransaction();
        }

        String body = out.toString();
        assertFalse(body.isEmpty(), "Response body must not be empty");
        return new JSONObject(body);
    }

    @Test
    void anonymousIs401() throws Exception {
        JSONObject j = invoke(null, "any-id");
        assertEquals(401, j.optInt("statusCode", -1),
            "Anonymous request must return 401; got: " + j);
    }

    @Test
    void blankIdIs400() throws Exception {
        JSONObject j = invoke(seededOwner, "");
        assertEquals(400, j.optInt("statusCode", -1),
            "Blank id must return 400; got: " + j);
    }

    @Test
    void unknownIdIs404() throws Exception {
        JSONObject j = invoke(seededOwner, "00000000-0000-0000-0000-000000000000");
        assertEquals(404, j.optInt("statusCode", -1),
            "Unknown id must return 404; got: " + j);
    }

    @Test
    void notViewableIs403() throws Exception {
        // stranger has no collaboration with owner, so cannot view the seeded individual
        JSONObject j = invoke(stranger, seededIndivId);
        assertEquals(403, j.optInt("statusCode", -1),
            "Non-viewable individual must return 403; got: " + j);
    }

    @Test
    void viewableReturns200WithArrays() throws Exception {
        JSONObject j = invoke(seededOwner, seededIndivId);
        assertEquals(200, j.optInt("statusCode", -1),
            "Owner must get 200; got: " + j);
        assertTrue(j.has("encounters"), "Response must have 'encounters' array");
        assertTrue(j.has("relationships"), "Response must have 'relationships' array");
    }

    @Test
    void onlyViewableEncountersReturned() throws Exception {
        // mixedIndiv has one private (owner-only) + one public encounter.
        // Owner sees both; stranger (no collab) sees only the public one.
        JSONObject asOwner = invoke(seededOwner, mixedIndivId);
        JSONObject asStranger = invoke(stranger, mixedIndivId);
        assertTrue(asOwner.getJSONArray("encounters").length()
                   > asStranger.getJSONArray("encounters").length());
    }

    @Test
    void dataTypesBothWhenTissueAndAnnotation() throws Exception {
        JSONObject j = invoke(seededOwner, indivWithTissueAndAnnotId);
        String dt = j.getJSONArray("encounters").getJSONObject(0).getString("dataTypes");
        assertEquals("both", dt);
    }

    @Test
    void occurringWithExcludesNonViewableCompanion() throws Exception {
        JSONObject j = invoke(focalOwner, focalIndivIdInSharedOcc);
        org.json.JSONArray encs = j.getJSONArray("encounters");
        for (int i = 0; i < encs.length(); i++) {
            String ow = encs.getJSONObject(i).optString("occurringWith", "");
            assertFalse(ow.contains(hiddenCompanionDisplayName),
                "non-viewable companion must not leak into occurringWith");
        }
    }

    @Test
    void occurringWithIncludesViewableCompanion() throws Exception {
        JSONObject j = invoke(focalOwner, focalIndivIdWithViewableCompanion);
        String ow = j.getJSONArray("encounters").getJSONObject(0).optString("occurringWith", "");
        assertTrue(ow.contains(viewableCompanionDisplayName));
    }

    @Test void relationshipIdRoundTripsThroughGetObjectById() throws Exception {
        JSONObject j = invoke(focalOwner, focalIndivWithViewableRel);
        // _id is the numeric datastore key (stripped of the "[OID]..." suffix).
        // DataNucleus getObjectById(Class, Object) accepts the numeric string for increment-strategy tables.
        // Note: getObjectById(Class, fullOIDString) would fail because it tries to parse the string
        // as a Long — the "[OID]..." suffix is only valid for the no-class 1-arg getObjectById overload.
        String id = j.getJSONArray("relationships").getJSONObject(0).getString("_id");
        Shepherd s = new Shepherd("context0", props);
        s.beginDBTransaction();
        try {
            org.ecocean.social.Relationship rel =
                (org.ecocean.social.Relationship) s.getPM()
                    .getObjectById(org.ecocean.social.Relationship.class, id);
            assertNotNull(rel, "emitted _id must resolve the same Relationship the legacy "
                + "edit/remove path resolves");
        } finally { s.rollbackAndClose(); }
    }

    @Test void relationshipToNonViewablePartnerOmitted() throws Exception {
        JSONObject j = invoke(focalOwner, focalIndivWithHiddenPartnerRel);
        // only the viewable-partner relationship is present
        org.json.JSONArray rels = j.getJSONArray("relationships");
        for (int i = 0; i < rels.length(); i++) {
            String pid = rels.getJSONObject(i).getJSONObject("partner").getString("individualID");
            assertNotEquals(hiddenPartnerId, pid);
        }
    }

    /**
     * Large-individual memoization test.
     *
     * Focal has 3 owner-viewable encounters in a 7-encounter occurrence (4 companions:
     * 2 viewable + 2 hidden).  A relationship to a partner with 3 encounters exercises
     * partnerCanView memoization.  The test asserts:
     *   1. HTTP 200.
     *   2. Exactly {@code largeFocalExpectedEncCount} (3) encounters returned.
     *   3. occurringWith on every returned encounter includes the 2 viewable companions
     *      but NOT the 2 hidden ones (hidden names start with "LargeHidden").
     *   4. Exactly {@code largeFocalExpectedRelCount} (1) relationship returned.
     *   5. The relationship partner is "LargePartner".
     */
    @Test void largeIndividualAssemblesCorrectly() throws Exception {
        JSONObject j = invoke(focalOwner, largeFocalIndivId);
        assertEquals(200, j.optInt("statusCode"),
            "Owner must get 200 for large focal; got: " + j);

        org.json.JSONArray encs = j.getJSONArray("encounters");
        assertEquals(largeFocalExpectedEncCount, encs.length(),
            "Owner must see exactly all 3 focal encounters");

        // Every returned encounter must include the 2 viewable companions and exclude hidden ones
        for (int i = 0; i < encs.length(); i++) {
            String ow = encs.getJSONObject(i).optString("occurringWith", "");
            assertTrue(ow.contains("LargeCompanionA"),
                "occurringWith must include viewable companion A; enc[" + i + "].occurringWith=" + ow);
            assertTrue(ow.contains("LargeCompanionB"),
                "occurringWith must include viewable companion B; enc[" + i + "].occurringWith=" + ow);
            assertFalse(ow.contains("LargeHiddenC"),
                "occurringWith must NOT include hidden companion C; enc[" + i + "].occurringWith=" + ow);
            assertFalse(ow.contains("LargeHiddenD"),
                "occurringWith must NOT include hidden companion D; enc[" + i + "].occurringWith=" + ow);
        }

        org.json.JSONArray rels = j.getJSONArray("relationships");
        assertEquals(largeFocalExpectedRelCount, rels.length(),
            "Owner must see exactly 1 relationship");
        String partnerDisplayName = rels.getJSONObject(0).getJSONObject("partner").optString("displayName", "");
        assertEquals("LargePartner", partnerDisplayName,
            "Relationship partner must be LargePartner");
    }

    // Exercise the real joins and permission checks used by the React projection.
    // Each test owns a transaction and rolls it back, including fixture changes.
    @Test void alternateBookmarksAreLiteralAndAmbiguousNamesDoNotPickAnAnimal() {
        Shepherd db = new Shepherd("context0", props);
        try {
            db.beginDBTransaction();
            String alias = "R%_+?\"26";
            MarkedIndividual first = db.getMarkedIndividual(mixedIndivId);
            first.addNameByKey(MarkedIndividual.NAMES_KEY_ALTERNATEID, alias);
            db.getPM().flush();
            HttpServletRequest request = mock(HttpServletRequest.class);
            when(request.getParameter("number")).thenReturn(alias);
            when(request.getParameter("section")).thenReturn("companions");
            IndividualDetail handler = new IndividualDetail();
            assertEquals(first.getId(), handler.process(request, db, null, null).getString("id"));
            MarkedIndividual second = db.getMarkedIndividual(seededIndivId);
            second.addNameByKey(MarkedIndividual.NAMES_KEY_ALTERNATEID, alias);
            db.getPM().flush();
            assertEquals(404, handler.process(request, db, null, null).getInt("statusCode"));
        } finally {
            db.rollbackAndClose();
        }
    }

    @Test void detailCountsDistinctReadableSightingsIncludingJoinOnlyImports() {
        Shepherd db = new Shepherd("context0", props);
        try {
            db.beginDBTransaction();
            MarkedIndividual animal = db.getMarkedIndividual(largeFocalIndivId);
            for (Encounter enc : animal.getEncounters()) enc.setOccurrenceID(null);
            db.getPM().flush();
            HttpServletRequest request = mock(HttpServletRequest.class);
            when(request.getUserPrincipal()).thenReturn(() -> seededOwnerUsername);
            when(request.getRemoteUser()).thenReturn(seededOwnerUsername);
            when(request.isUserInRole("researcher")).thenReturn(true);
            when(request.getParameter("id")).thenReturn(largeFocalIndivId);
            when(request.getParameter("section")).thenReturn("companions");
            JSONObject json = new IndividualDetail().process(request, db, db.getUser(seededOwnerUsername), null);
            assertEquals(200, json.getInt("statusCode"));
            org.json.JSONArray peers = json.getJSONArray("companions");
            assertEquals(2, peers.length());
            assertFalse(peers.toString().contains("LargeHidden"));
            for (int i = 0; i < peers.length(); i++)
                assertEquals(1, peers.getJSONObject(i).getJSONArray("sightings").length());
        } finally {
            db.rollbackAndClose();
        }
    }

    @Test void onePublicEncounterSharesCommentsWithoutSharingFilesPrivateLocationsOrLabData() throws Exception {
        Shepherd db = new Shepherd("context0", props);
        try (MockedConstruction<org.ecocean.OpenSearch> search =
             mockConstruction(org.ecocean.OpenSearch.class, (mock, ctx) ->
                when(mock.getRestResponse(any())).thenReturn("{\"docs\":[]}"))) {
            db.beginDBTransaction();
            HttpServletRequest request = mock(HttpServletRequest.class);
            when(request.getParameter("id")).thenReturn(mixedIndivId);
            MarkedIndividual mixed = db.getMarkedIndividual(mixedIndivId);
            mixed.addComments("Individual history");
            IndividualDetail handler = new IndividualDetail();
            JSONObject json = handler.process(request, db, null, null);
            assertEquals(200, json.getInt("statusCode"));
            assertTrue(json.getBoolean("partial"));
            assertFalse(json.getBoolean("editable"));
            assertFalse(json.has("files"));
            assertTrue(json.getBoolean("showComments"));
            assertTrue(json.getString("comments").contains("Individual history"));
            assertEquals(1, json.getJSONArray("encounters").length());
            JSONObject enc = json.getJSONArray("encounters").getJSONObject(0);
            for (String field : java.util.List.of("locationId", "verbatimLocality", "point", "haplotype"))
                assertFalse(enc.has(field));
            JSONObject signedIn = handler.process(request, db, db.getUser(strangerUsername), null);
            assertEquals(json.getString("comments"), signedIn.getString("comments"));
            assertFalse(signedIn.has("files"));
            assertFalse(signedIn.getBoolean("editable"));
            for (String section : java.util.List.of("network", "connections", "memberships", "samples")) {
                when(request.getParameter("section")).thenReturn(section);
                assertEquals(401, handler.process(request, db, null, null).getInt("statusCode"));
            }
        } finally {
            db.rollbackAndClose();
        }
    }

    @Test void onlyAnAdminCanReadTheCommentBoardOfAnEncounterlessProfile() {
        Shepherd db = new Shepherd("context0", props);
        try {
            db.beginDBTransaction();
            MarkedIndividual animal = new MarkedIndividual();
            animal.setId("empty-profile");
            animal.setSkipAutoIndexing(true);
            animal.addComments("Unlinked history");
            db.getPM().makePersistent(animal);
            db.getPM().flush();
            HttpServletRequest request = mock(HttpServletRequest.class);
            when(request.getParameter("id")).thenReturn(animal.getId());
            IndividualDetail handler = new IndividualDetail();
            JSONObject guest = handler.process(request, db, null, null);
            assertEquals(200, guest.getInt("statusCode"));
            assertFalse(guest.getBoolean("showComments"));
            assertFalse(guest.has("comments"));
            when(request.isUserInRole("researcher")).thenReturn(true);
            User user = db.getUser(seededOwnerUsername);
            JSONObject researcher = handler.process(request, db, user, null);
            assertFalse(researcher.getBoolean("showComments"));
            assertFalse(researcher.has("comments"));
            when(request.isUserInRole("admin")).thenReturn(true);
            JSONObject admin = handler.process(request, db, user, null);
            assertTrue(admin.getBoolean("showComments"));
            assertTrue(admin.getString("comments").contains("Unlinked history"));
        } finally {
            db.rollbackAndClose();
        }
    }

    @Test void aReassignmentOutsideTheApplicationRevokesAccessOnTheNextRead() throws Exception {
        String encounterId;
        Shepherd seed = new Shepherd("context0", props);
        try {
            seed.beginDBTransaction();
            Encounter enc = new Encounter();
            enc.setSubmitterID(seededOwnerUsername);
            enc.setSkipAutoIndexing(true);
            enc.setCatalogNumber("test-reassignment");
            encounterId = enc.getId();
            MarkedIndividual animal = new MarkedIndividual("Reassigned", enc);
            animal.setId("test-reassigned");
            animal.setSkipAutoIndexing(true);
            enc.setIndividual(animal);
            seed.getPM().makePersistent(animal);
            assertTrue(seed.commitDBTransactionWithStatus());
        } finally {
            seed.rollbackAndClose();
        }
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getParameter("id")).thenReturn("test-reassigned");
        when(request.getParameter("section")).thenReturn("companions");
        when(request.getUserPrincipal()).thenReturn(() -> seededOwnerUsername);
        when(request.getRemoteUser()).thenReturn(seededOwnerUsername);
        when(request.isUserInRole("researcher")).thenReturn(true);
        for (boolean revoked : new boolean[]{ false, true }) {
            if (revoked) {
                try (java.sql.Connection con = java.sql.DriverManager.getConnection(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                    java.sql.PreparedStatement change = con.prepareStatement(
                        "UPDATE \"ENCOUNTER\" SET \"SUBMITTERID\" = ? WHERE \"CATALOGNUMBER\" = ?")) {
                    change.setString(1, strangerUsername);
                    change.setString(2, encounterId);
                    assertEquals(1, change.executeUpdate());
                }
            }
            Shepherd db = new Shepherd("context0", props);
            try {
                db.beginDBTransaction();
                JSONObject result = new IndividualDetail().process(request, db, db.getUser(seededOwnerUsername), null);
                assertEquals(revoked ? 403 : 200, result.getInt("statusCode"));
                IndividualAccess access = new IndividualAccess(request, db, db.getUser(seededOwnerUsername));
                access.checkPartners(java.util.Set.of("test-reassigned"));
                assertEquals(!revoked, access.view(db.getMarkedIndividual("test-reassigned")));
            } finally {
                db.rollbackAndClose();
            }
        }
        // An unlinked encounter no longer grants access to the profile history.
        // Reuse the warmed cache, as when a second host merges or moves a record.
        try (java.sql.Connection con = java.sql.DriverManager.getConnection(
            postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            java.sql.PreparedStatement unlink = con.prepareStatement(
                "DELETE FROM \"MARKEDINDIVIDUAL_ENCOUNTERS\" WHERE \"INDIVIDUALID_OID\" = ?")) {
            unlink.setString(1, "test-reassigned");
            assertEquals(1, unlink.executeUpdate());
        }
        Shepherd db = new Shepherd("context0", props);
        try {
            db.beginDBTransaction();
            when(request.getParameter("section")).thenReturn(null);
            JSONObject profile = new IndividualDetail().process(request, db, db.getUser(seededOwnerUsername), null);
            assertFalse(profile.getBoolean("showComments"));
            assertFalse(profile.getBoolean("editable"));
            assertEquals(0, profile.getJSONArray("encounters").length());
        } finally {
            db.rollbackAndClose();
        }
    }

    private static void linkPhoto(Shepherd db, Encounter enc, MediaAsset asset, FeatureType type, int x) {
        Feature box = new Feature(type, new JSONObject().put("x", x).put("y", 5)
            .put("width", 80).put("height", 120).put("theta", 0.3));
        asset.addFeature(box);
        Annotation annotation = new Annotation(null, box);
        annotation.setSkipAutoIndexing(true);
        box.setAnnotation(annotation);
        db.getPM().makePersistentAll(asset, annotation);
        enc.addAnnotation(annotation);
    }

    @Test void reloadingAfterAConflictReturnsCurrentProfileAndSharedAssetRevisions() throws Exception {
        Shepherd seed = new Shepherd("context0", props);
        try {
            seed.beginDBTransaction();
            Encounter enc = new Encounter();
            enc.setSubmitterID(seededOwnerUsername);
            enc.setSkipAutoIndexing(true);
            enc.setCatalogNumber("test-version");
            MarkedIndividual animal = new MarkedIndividual("Versioned", enc);
            animal.setId("versioned-photo");
            animal.setSkipAutoIndexing(true);
            enc.setIndividual(animal);
            URLAssetStore store = new URLAssetStore("revision-store");
            FeatureType type = new FeatureType("test.revision");
            seed.getPM().makePersistentAll(animal, store, type);
            MediaAsset asset = store.create("https://example.org/revision");
            asset.setSkipAutoIndexing(true);
            asset.addLabel("_original");
            linkPhoto(seed, enc, asset, type, 5);
            assertTrue(seed.commitDBTransactionWithStatus());
        } finally {
            seed.rollbackAndClose();
        }
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getParameter("id")).thenReturn("versioned-photo");
        when(request.getRemoteUser()).thenReturn(seededOwnerUsername);
        when(request.isUserInRole("researcher")).thenReturn(true);
        int assetId = 0;
        long version = 0, revision = 0;
        try (MockedConstruction<org.ecocean.OpenSearch> search = mockConstruction(org.ecocean.OpenSearch.class)) {
            for (boolean reloading : new boolean[]{ false, true }) {
                if (reloading) {
                    try (java.sql.Connection con = java.sql.DriverManager.getConnection(
                        postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                        java.sql.Statement change = con.createStatement()) {
                        assertEquals(1, change.executeUpdate("UPDATE \"MEDIAASSET\" SET \"REVISION\" = \"REVISION\" + 1" +
                            " WHERE \"ID\" = " + assetId));
                        assertEquals(1, change.executeUpdate("UPDATE \"MARKEDINDIVIDUAL\" SET \"VERSION\" = \"VERSION\" + 1" +
                            " WHERE \"INDIVIDUALID\" = 'versioned-photo'"));
                    }
                }
                Shepherd db = new Shepherd("context0", props);
                try {
                    db.beginDBTransaction();
                    JSONObject profile = new IndividualDetail().process(request, db, db.getUser(seededOwnerUsername), null);
                    JSONObject photo = profile.getJSONArray("photos").getJSONObject(0);
                    if (reloading) {
                        assertEquals(version + 1, profile.getLong("version"));
                        assertEquals(revision + 1, photo.getLong("assetVersion"));
                    } else {
                        version = profile.getLong("version");
                        revision = photo.getLong("assetVersion");
                        assetId = photo.getInt("assetId");
                    }
                } finally {
                    db.rollbackAndClose();
                }
            }
        }
    }

    @Test void galleryPagesUseLiveLinksExclusionsAndIndividualBoxesDuringAnIndexOutage() throws Exception {
        Shepherd db = new Shepherd("context0", props);
        try (MockedConstruction<org.ecocean.OpenSearch> search =
             mockConstruction(org.ecocean.OpenSearch.class, (mock, ctx) ->
                when(mock.getRestResponse(any())).thenThrow(new java.io.IOException()))) {
            db.beginDBTransaction();
            MarkedIndividual animal = db.getMarkedIndividual(seededIndivId);
            Encounter owner = animal.getEncounters().firstElement();
            Encounter sibling = db.getMarkedIndividual(hiddenPartnerId).getEncounters().firstElement();
            Encounter publicEnc = db.getMarkedIndividual(mixedIndivId).getEncounters().stream()
                .filter(e -> e.getSubmitterID() == null).findFirst().orElseThrow();
            owner.setLivingStatus("alive");
            owner.setDistinguishingScar("Notched fluke");
            FeatureType box = new FeatureType("org.ecocean.boundingBox");
            URLAssetStore store = new URLAssetStore("test-photos");
            Keyword star = new Keyword("ProfilePhoto");
            Keyword exclude = new Keyword("noprofilephoto");
            db.getPM().makePersistentAll(box, store, star, exclude);
            java.util.List<MediaAsset> images = new ArrayList<>();
            for (int i = 1; i <= 27; i++) {
                MediaAsset asset = store.create("https://example.org/" + i);
                asset.addLabel("_original");
                asset.setSkipAutoIndexing(true);
                MediaAssetMetadata metadata = new MediaAssetMetadata();
                metadata.getData().put("attributes", new JSONObject().put("width", 400).put("height", 300)
                    .put("contentType", i == 27 ? "video/mp4" : "image/jpeg"));
                asset.setMetadata(metadata);
                if (i == 25 || i == 26) asset.addKeyword(star);
                if (i == 26) asset.addKeyword(exclude);
                linkPhoto(db, owner, asset, box, 16);
                if (i == 1) {
                    linkPhoto(db, sibling, asset, box, 201);
                } else if (i == 2) {
                    linkPhoto(db, publicEnc, asset, box, 215);
                }
                images.add(asset);
                db.getPM().flush();
            }
            MediaAsset first = images.get(0);
            HttpServletRequest request = mock(HttpServletRequest.class);
            when(request.getUserPrincipal()).thenReturn(() -> seededOwnerUsername);
            when(request.getRemoteUser()).thenReturn(seededOwnerUsername);
            when(request.isUserInRole("researcher")).thenReturn(true);
            when(request.getParameter("id")).thenReturn(seededIndivId);
            User viewer = db.getUser(seededOwnerUsername);
            IndividualDetail handler = new IndividualDetail();
            // Two peers may use the same group image. Both get a preview,
            // without borrowing a private image from another sighting.
            Encounter another = db.getMarkedIndividual(focalIndivIdWithViewableCompanion)
                .getEncounters().firstElement();
            linkPhoto(db, another, images.get(1), box, 244);
            db.getPM().flush();
            JSONObject preview1 = new JSONObject();
            JSONObject preview2 = new JSONObject();
            IndividualMedia.previews(java.util.Map.of(publicEnc.getId(), preview1, another.getId(), preview2),
                new IndividualAccess(request, db, viewer));
            assertEquals("https://example.org/2", preview1.getString("image"));
            assertEquals(preview1.getString("image"), preview2.getString("image"));

            JSONObject profile = handler.process(request, db, viewer, null);
            assertEquals(25, profile.getInt("photoCount"));
            assertEquals(24, profile.getJSONArray("photos").length());
            JSONObject portrait = profile.getJSONObject("portrait");
            assertEquals(images.get(24).getIdInt(), portrait.getInt("assetId"));
            assertEquals(400, portrait.getInt("width"));
            assertEquals(300, portrait.getInt("height"));
            assertEquals(16, portrait.getJSONArray("boxes").getJSONObject(0).getInt("x"));
            assertFalse(portrait.has("editable"));
            assertEquals("alive", profile.getString("livingStatus"));
            assertEquals("Notched fluke", profile.getJSONArray("scars").getString(0));
            JSONObject shared = profile.getJSONArray("photos").getJSONObject(0);
            assertFalse(shared.getBoolean("editable"));
            assertEquals(1, shared.getJSONArray("boxes").length());
            assertEquals(16, shared.getJSONArray("boxes").getJSONObject(0).getInt("x"));
            when(request.getParameter("section")).thenReturn("gallery");
            when(request.getParameter("page")).thenReturn("1");
            JSONObject page = handler.process(request, db, viewer, null);
            assertEquals(1, page.getJSONArray("photos").length());
            assertTrue(page.getJSONArray("photos").getJSONObject(0).getBoolean("representative"));
            when(request.getParameter("section")).thenReturn("photo");
            when(request.getParameter("encounterId")).thenReturn(owner.getId());
            when(request.getParameter("assetId")).thenReturn(Integer.toString(first.getIdInt()));
            assertFalse(handler.process(request, db, viewer, null).getJSONObject("photo").has("tags"));
            JSONObject edit = new JSONObject().put("operation", "representative").put("add", true)
                .put("version", animal.getVersion()).put("encounterId", owner.getId()).put("assetId", first.getIdInt())
                .put("assetVersion", first.getVersion());
            assertEquals(403, handler.process(request, db, viewer, edit).getInt("statusCode"));
            // A portrait belongs only to this individual. It cannot override an exclusion.
            edit.put("operation", "portrait");
            assertTrue(handler.process(request, db, viewer, edit).getBoolean("success"));
            db.getPM().flush();
            when(request.getParameter("section")).thenReturn(null);
            portrait = handler.process(request, db, viewer, null).getJSONObject("portrait");
            assertEquals(first.getIdInt(), portrait.getInt("assetId"));
            assertEquals(1, portrait.getJSONArray("boxes").length());
            assertEquals(16, portrait.getJSONArray("boxes").getJSONObject(0).getInt("x"));
            first.addKeyword(exclude);
            db.getPM().flush();
            assertEquals(images.get(24).getIdInt(), handler.process(request, db, viewer, null).getJSONObject("portrait").getInt("assetId"));
            when(request.getParameter("section")).thenReturn("photo");
            assertEquals(404, handler.process(request, db, viewer, null).getInt("statusCode"));

            HttpServletRequest guest = mock(HttpServletRequest.class);
            when(guest.getParameter("id")).thenReturn(mixedIndivId);
            JSONObject publicPhoto = handler.process(guest, db, null, null).getJSONObject("portrait");
            assertEquals(images.get(1).getIdInt(), publicPhoto.getInt("assetId"));
            assertEquals(java.util.Set.of("assetId", "url"), publicPhoto.keySet());
            when(guest.getParameter("section")).thenReturn("photo");
            when(guest.getParameter("assetId")).thenReturn(Integer.toString(images.get(1).getIdInt()));
            when(guest.getParameter("encounterId")).thenReturn(publicEnc.getId());
            JSONObject anon = handler.process(guest, db, null, null).getJSONObject("photo");
            assertFalse(anon.getBoolean("editable"));
            for (String field : java.util.List.of("boxes", "tags", "locationId", "verbatimEventDate"))
                assertFalse(anon.has(field));
            when(guest.getParameter("encounterId")).thenReturn(owner.getId());
            assertEquals(404, handler.process(guest, db, null, null).getInt("statusCode"));
        } finally {
            db.rollbackAndClose();
        }
    }
}
