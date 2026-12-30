package org.ecocean;

import static org.junit.jupiter.api.Assertions.*;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

class EncounterPatchLogTest {
    private static JSONArray patchResults(String op, String path, Object value) {
        JSONObject patch = new JSONObject();

        patch.put("op", op);
        patch.put("path", path);
        if (value != null) patch.put("value", value);
        JSONObject result = new JSONObject();
        result.put("_patch", patch);
        return new JSONArray().put(result);
    }

    @Test void historyEntryNamesTheUser() {
        Encounter enc = new Encounter();
        User user = new User("jdoe", "pw", "salt");

        user.setFullName("Jane Doe");

        enc._log(patchResults("replace", "locationId", "Reef"), user);

        String history = enc.getRComments();
        assertTrue(history.contains("Jane Doe modified <b>locationId</b>"), history);
        assertTrue(history.contains("and value <b>Reef</b>"), history);
    }

    @Test void historyEntryFallsBackToUsername() {
        Encounter enc = new Encounter();
        User user = new User("jdoe", "pw", "salt");

        enc._log(patchResults("remove", "sex", null), user);

        assertTrue(enc.getRComments().contains("jdoe modified <b>sex</b>"), enc.getRComments());
    }

    @Test void historyEntryEscapesTheUserName() {
        Encounter enc = new Encounter();
        User user = new User("jdoe", "pw", "salt");

        user.setFullName("<img src=x onerror=alert(1)>");

        enc._log(patchResults("replace", "sex", "female"), user);

        String history = enc.getRComments();
        assertFalse(history.contains("<img"), history);
        assertTrue(history.contains("&lt;img src=x onerror=alert(1)&gt; modified"), history);
    }

    @Test void historyEntryWithoutUserIsUnchanged() {
        Encounter enc = new Encounter();

        enc._log(patchResults("replace", "sex", "female"), null);

        assertTrue(enc.getRComments().contains("</i> modified <b>sex</b>"), enc.getRComments());
    }
}
