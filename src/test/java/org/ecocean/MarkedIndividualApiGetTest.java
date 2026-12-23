package org.ecocean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Vector;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The v3 individual GET returns its search document, which lists every encounter; a non-admin
 * only gets the encounters they can see.
 */
class MarkedIndividualApiGetTest {
    private Shepherd sh;
    private User user;
    private Encounter seen;
    private Encounter hidden;
    private MarkedIndividual indiv;

    @BeforeEach void setUp() throws Exception {
        sh = mock(Shepherd.class);
        user = mock(User.class);
        seen = mock(Encounter.class);
        hidden = mock(Encounter.class);
        when(seen.getId()).thenReturn("seen");
        when(hidden.getId()).thenReturn("hidden");
        when(seen.canUserView(user, sh)).thenReturn(true);
        when(hidden.canUserView(user, sh)).thenReturn(false);
        indiv = spy(new MarkedIndividual());
        doReturn(new Vector<Encounter>(List.of(seen, hidden))).when(indiv).getEncounters();
        JSONObject doc = new JSONObject();
        doc.put("encounterIds", new JSONArray(List.of("seen", "hidden")));
        doc.put("numberEncounters", 2);
        doc.put("users", new JSONArray(List.of("owner-of-hidden")));
        doc.put("locationGeoPoints", new JSONArray());
        doc.put("cooccurrenceIndividualIds", new JSONArray());
        doc.put("sex", "female");
        doReturn(doc).when(indiv).opensearchDocumentAsJSONObject(any(Shepherd.class));
    }

    @Test void nonAdminOnlyGetsTheEncountersTheyCanSee() throws Exception {
        JSONObject out = indiv.jsonForApiGet(sh, user);
        assertTrue(out.getBoolean("success"));
        assertEquals(1, out.getJSONArray("encounterIds").length());
        assertEquals("seen", out.getJSONArray("encounterIds").getString(0));
        assertEquals(1, out.getInt("numberEncounters"));
        assertFalse(out.has("users"));
        assertFalse(out.has("locationGeoPoints"));
        assertEquals("female", out.getString("sex"));
    }

    @Test void adminGetsTheWholeDocument() throws Exception {
        when(user.isAdmin(sh)).thenReturn(true);
        JSONObject out = indiv.jsonForApiGet(sh, user);
        assertEquals(2, out.getJSONArray("encounterIds").length());
        assertTrue(out.has("users"));
    }
}
