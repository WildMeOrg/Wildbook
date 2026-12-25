package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.ecocean.Encounter;
import org.ecocean.Observation;
import org.ecocean.Occurrence;
import org.ecocean.User;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

class OccurrenceFieldsTest {
    final Occurrence occ = new Occurrence("sighting");
    final Encounter enc = new Encounter();
    final User viewer = mock(User.class);

    void setDate(String value) {
        OccurrenceFields.date(occ, enc, new JSONObject().put("date", value)
            .put("verbatimEventDate", "spring"), viewer);
    }

    @Test void dateRetainsItsActualPrecisionAndInvalidDatesDoNotChangeIt() {
        setDate("2024-02-29 00:05");
        assertEquals("2024-02-29 00:05", enc.getDate());
        assertEquals("spring", enc.getVerbatimEventDate());
        for (String invalid : List.of("2023-02-29", "2020-13", "2099", "0000", "2020-01-02 24:00")) {
            assertThrows(IllegalArgumentException.class, () -> setDate(invalid));
            assertEquals("2024-02-29 00:05", enc.getDate());
        }
        for (String date : List.of("2020-02-10", "2011-03", "1999")) {
            setDate(date);
            assertEquals(date, enc.getDate());
            assertEquals(enc.getDateInMilliseconds(), occ.getDateTimeLong());
        }
        setDate("");
        assertNull(occ.getDateTimeLong());
        assertNull(enc.getDateInMilliseconds());
    }

    @Test void verbatimOnlyEditLeavesOriginalMillisecondPrecisionIntact() {
        enc.setDateInMilliseconds(1688327723123L);
        occ.setDateTimeLong(1688327723123L);
        long previous = enc.getDateInMilliseconds();
        setDate(enc.getDate());
        assertEquals(previous, enc.getDateInMilliseconds());
        assertEquals(1688327723123L, occ.getDateTimeLong());
    }

    @Test void countsAcceptExplicitZeroAndRejectNegativeFractionalOrOverflowValues() {
        assertEquals(0, OccurrenceFields.count(new JSONObject().put("numAdults", "0"), "numAdults"));
        for (String invalid : List.of("-1", "0.5", "2147483648"))
            assertThrows(IllegalArgumentException.class, () ->
                OccurrenceFields.count(new JSONObject().put("numAdults", invalid), "numAdults"));
    }

    @Test void existingDuplicateLabelsAllowValueChangesButNoNewCollisions() {
        Observation one = new Observation("Weather", "Clear", occ, occ.getId());
        Observation two = new Observation("Weather", "Rain", occ, occ.getId());
        occ.addObservation(one);
        occ.getObservationArrayList().add(two);
        JSONArray changes = new JSONArray().put(new JSONObject()
            .put("id", one.getID()).put("name", "Weather").put("value", "Cloudy"));
        JSONObject edit = new JSONObject().put("changes", changes).put("comment", "");
        assertTrue(OccurrenceFields.observations(occ, edit, viewer).getBoolean("success"));
        assertEquals("Cloudy", one.getValue());
        assertEquals("Rain", two.getValue());
        changes.put(new JSONObject().put("name", " WEATHER ").put("value", "Stormy"));
        assertEquals("duplicate", OccurrenceFields.observations(occ, edit, viewer).getString("error"));
    }

    @Test void batchChangesPreserveMetadataAndHistoryAndNeverReplaceAnotherProperty() {
        when(viewer.getUsername()).thenReturn("owner");
        Observation one = new Observation("Weather", "Clear", occ, occ.getId());
        Observation two = new Observation("Wind", "NW", occ, occ.getId());
        occ.addObservation(one);
        occ.addObservation(two);
        occ.setComments("Field notes");
        long added = one.getDateAddedMilli();
        JSONObject rename = new JSONObject().put("id", one.getID()).put("name", " wind ").put("value", "SE");
        JSONArray changes = new JSONArray().put(rename);
        JSONObject edit = new JSONObject().put("changes", changes).put("comment", "<script>bad</script>");
        assertEquals("duplicate", OccurrenceFields.observations(occ, edit, viewer).getString("error"));
        assertEquals("Weather", one.getName());
        assertEquals("Field notes", occ.getCommentsExport());
        changes.put(new JSONObject().put("id", two.getID()).put("remove", true));
        changes.put(new JSONObject().put("name", "Weather").put("value", "Sunny"));
        assertTrue(OccurrenceFields.observations(occ, edit, viewer).getBoolean("success"));
        assertSame(one, occ.getObservationByName("WIND"));
        assertEquals(added, one.getDateAddedMilli());
        assertEquals("SE", one.getValue());
        assertNull(occ.getObservationByID(two.getID()));
        assertEquals("Sunny", occ.getObservationByName("Weather").getValue());
        assertTrue(occ.getCommentsExport().startsWith("Field notes"));
        assertTrue(occ.getCommentsExport().contains("&lt;script&gt;"));
        assertEquals(409, OccurrenceFields.observations(occ, edit, viewer).getInt("statusCode"));
    }
}
