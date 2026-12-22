package org.ecocean;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import javax.servlet.http.HttpServletRequest;
import org.datanucleus.api.rest.orgjson.JSONArray;
import org.datanucleus.api.rest.orgjson.JSONObject;
import org.ecocean.shepherd.core.Shepherd;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** The fixed set of fields in a row of the encounter search results table. */
class EncounterSearchResultJsonTest {
    private static final Set<String> COMMON = Set.of("catalogNumber", "occurrenceID",
        "otherCatalogNumbers", "year", "month", "day", "hour", "minutes", "submitterID",
        "dwcDateAdded", "dwcDateAddedLong", "modified");

    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final Shepherd shepherd = mock(Shepherd.class);

    private Encounter encounter(boolean access) {
        Encounter enc = spy(new Encounter());
        doReturn(access).when(enc).canUserAccess(any(HttpServletRequest.class));
        enc.setCatalogNumber("enc-1");
        enc.setOccurrenceID("occ-1");
        enc.setOtherCatalogNumbers("alt-1");
        enc.setYear(2026);
        enc.setMonth(3);
        enc.setDay(4);
        enc.setHour(5);
        enc.setMinutes("06");
        enc.setSubmitterID("owner");
        enc.setDWCDateAdded("2026-03-05");
        enc.setDWCDateAdded(Long.valueOf(1000));
        enc.setDWCDateLastModified("2026-03-06");
        enc.setLocationID("loc-1");
        enc.setGenus("Genus");
        enc.setSpecificEpithet("species");
        User user = new User("someone@example.org", "user-1");
        enc.addSubmitter(user);
        MarkedIndividual indiv = mock(MarkedIndividual.class);
        when(indiv.getIndividualID()).thenReturn("ind-1");
        when(indiv.getDisplayName((Object)null)).thenReturn("Default");
        when(indiv.getDisplayName((Object)"PRJ-")).thenReturn("Project");
        enc.setIndividual(indiv);
        return enc;
    }

    private static Set<String> keys(JSONObject row) {
        Set<String> keys = new TreeSet<>();
        row.keys().forEachRemaining(k -> keys.add((String)k));
        return keys;
    }

    private JSONArray rows(Encounter... encs) throws Exception {
        return Encounter.searchResultsJson(List.of(encs).iterator(), request, shepherd);
    }

    @Test void rowHasExactlyTheTableFields() throws Exception {
        JSONObject row = rows(encounter(true)).getJSONObject(0);
        Set<String> expected = new TreeSet<>(COMMON);
        expected.addAll(Set.of("locationID", "genus", "specificEpithet", "individualID",
            "displayName"));
        assertEquals(expected, keys(row));
        assertEquals("enc-1", row.getString("catalogNumber"));
        assertEquals("Default", row.getString("displayName"));
    }

    @Test void preferredProjectNamesTheIndividual() throws Exception {
        User user = mock(User.class);
        when(user.getProjectIdForPreferredContext()).thenReturn("project-1");
        Project project = mock(Project.class);
        when(project.getProjectIdPrefix()).thenReturn("PRJ-");
        when(request.getUserPrincipal()).thenReturn(() -> "someone");
        when(shepherd.getUser("someone")).thenReturn(user);
        when(shepherd.getProject("project-1")).thenReturn(project);
        assertEquals("Project", rows(encounter(true)).getJSONObject(0).getString("displayName"));
    }

    @Test void rowWithoutAccessLeavesOutLocationTaxonomyAndIndividual() throws Exception {
        Set<String> expected = new TreeSet<>(COMMON);
        expected.add("_sanitized");
        assertEquals(expected, keys(rows(encounter(false)).getJSONObject(0)));
    }

    @Test void accessIsDecidedOncePerOwnerAndLocation() throws Exception {
        Encounter first = encounter(true);
        Encounter same = encounter(true);
        Encounter otherOwner = encounter(false);
        otherOwner.setSubmitterID("other");
        Encounter otherLocation = encounter(false);
        otherLocation.setLocationID("loc-2");
        JSONArray rows = rows(first, same, otherOwner, otherLocation);
        verify(same, never()).canUserAccess(any(HttpServletRequest.class));
        assertFalse(rows.getJSONObject(1).has("_sanitized"));
        assertTrue(rows.getJSONObject(2).has("_sanitized"));
        assertTrue(rows.getJSONObject(3).has("_sanitized"));
    }

    @Test void noResultsGivesNoRows() throws Exception {
        assertEquals(0, rows().length());
    }
}
