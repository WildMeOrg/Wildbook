package org.ecocean.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.ecocean.CommonConfiguration;
import org.ecocean.MarkedIndividual;
import org.ecocean.MultiValue;
import org.ecocean.Util;
import org.ecocean.servlet.IndividualSetTaxonomy;
import org.joda.time.DateTime;
import org.joda.time.LocalDate;
import org.json.JSONArray;
import org.json.JSONObject;

import static org.ecocean.api.RecordDetail.*;

/** Mutations run inside the detail handler's single, version-checked transaction. */
final class IndividualEditor {
    private IndividualEditor() {}

    static String date(Long millis) {
        return millis == null || millis == 0L || millis == -1L ? null :
            new DateTime(millis).toString("yyyy-MM-dd");
    }

    static Long dateValue(JSONObject edit, String field) {
        return dateValue(text(edit, field));
    }

    private static Long dateValue(String value) {
        if (value == null) return null;
        if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") || value.startsWith("0000-"))
            throw new IllegalArgumentException();
        long millis = LocalDate.parse(value).toDateTimeAtStartOfDay().getMillis();
        return millis == 0L ? 1L : millis;
    }

    static void checkDates(Long start, Long end) {
        if (start != null && end != null && end < start) throw new IllegalArgumentException();
    }

    // The existing timestamps and search index require a day. Keep the entered
    // precision in an observation only when a researcher supplied a year or month.
    // Never infer precision from an old January 1 date or apply stale metadata.
    static final String BIRTH = "verbatimBirthDate";
    static final String DEATH = "verbatimDeathDate";

    private static boolean partial(String value) {
        return value != null && value.matches("[0-9]{4}(-[0-9]{2})?");
    }

    private static String firstDay(String value) {
        if (!partial(value)) return value;
        return value + (value.length() == 4 ? "-01-01" : "-01");
    }

    static String lifeDate(MarkedIndividual animal, String key) {
        String stored = date(BIRTH.equals(key) ? animal.getTimeOfBirth() : animal.getTimeOfDeath());
        String original = animal.getDynamicPropertyValue(key);
        return partial(original) && firstDay(original).equals(stored) ? original : stored;
    }

    static boolean dateObservation(MarkedIndividual animal, String key) {
        return (BIRTH.equals(key) || DEATH.equals(key)) && partial(lifeDate(animal, key));
    }

    // The legacy setter replaces comma-space in other observations with semicolons.
    // Change only this key and preserve every other value, including embedded '='.
    private static String replace(String serialized, String key, String value) {
        StringBuilder next = new StringBuilder();
        if (serialized != null) {
            for (String pair : serialized.split(";")) {
                if (!pair.isEmpty() && !pair.startsWith(key + "=")) next.append(pair).append(';');
            }
        }
        if (value != null) next.append(key).append('=').append(value).append(';');
        return next.toString();
    }

    private static boolean fits(MarkedIndividual animal, String props) {
        String before = animal.getDynamicProperties();
        return props == null || props.length() <= 255 || (before != null && props.length() <= before.length());
    }

    static JSONObject update(MarkedIndividual animal, JSONObject edit, IndividualAccess access,
        boolean fullEdit, boolean researchDetails) {
        String message;
        String operation = required(edit, "operation");
        JSONObject result = status(200);
        switch (operation) {
            case "profile":
                return profile(animal, edit, access);
            case "taxonomy":
                if (!fullEdit || !CommonConfiguration.showProperty("showTaxonomy", access.db.getContext()))
                    return status(403);
                message = taxonomy(animal, required(edit, "taxonomy"), access);
                if (message == null) return result;
                result.put("notify", message);
                break;
            case "name":
                message = name(animal, edit, CommonConfiguration.allowNicknames(access.db.getContext()));
                result.put("refreshNames", true);
                break;
            case "property":
                String field = required(edit, "name");
                String value = text(edit, "value");
                if (field.contains("=") || field.contains(";") || (value != null && value.contains(";")))
                    throw new IllegalArgumentException();
                String before = animal.getDynamicPropertyValue(field);
                if (edit.optBoolean("create") && before != null)
                    return status(409).put("error", "duplicate");
                if (dateObservation(animal, field)) return status(400).put("error", "dateObservation");
                String props = replace(animal.getDynamicProperties(), field, value);
                if (!fits(animal, props)) return status(400).put("error", "propertiesTooLong");
                animal.setDynamicProperties(props);
                // The comment board is public on profiles with a public encounter.
                message = value == null ? "Removed observation" : "Updated observation";
                break;
            case "comment":
                message = required(edit, "comment");
                result.put("notify", message);
                break;
            case "removeFile":
                if (!researchDetails) return status(403);
                String file = required(edit, "file");
                if (animal.getDataFiles() == null || !animal.getDataFiles().contains(file)) return status(404);
                animal.removeDataFile(file);
                message = "Removed data file reference";
                break;
            case "membership":
                return IndividualNetwork.membership(animal, edit, access);
            case "relationship":
                return IndividualNetwork.relationship(animal, edit, access);
            default:
                return status(400);
        }
        animal.addComments(history(access.user, message));
        return result;
    }

    private static JSONObject profile(MarkedIndividual animal, JSONObject edit, IndividualAccess access) {
        JSONObject result = status(200);
        String sex = text(edit, "sex");
        if (sex != null && !sex.equals(animal.getSex()) &&
            !List.of("male", "female", "unknown").contains(sex))
            throw new IllegalArgumentException("sex");
        String birth = text(edit, "birth"), death = text(edit, "death");
        String oldBirth = lifeDate(animal, BIRTH), oldDeath = lifeDate(animal, DEATH);
        Long birthTime = dateValue(firstDay(birth)), deathTime = dateValue(firstDay(death));
        boolean birthChanged = !Objects.equals(oldBirth, birth);
        boolean deathChanged = !Objects.equals(oldDeath, death);
        if ((birthChanged || deathChanged) && birth != null && death != null) {
            // Reject incompatible intervals. A year can overlap a complete date.
            int precision = Math.min(birth.length(), death.length());
            if (birth.substring(0, precision).compareTo(death.substring(0, precision)) > 0)
                throw new IllegalArgumentException();
        }
        String precision = animal.getDynamicProperties();
        for (String key : List.of(BIRTH, DEATH)) {
            String value = BIRTH.equals(key) ? birth : death;
            boolean changed = BIRTH.equals(key) ? birthChanged : deathChanged;
            if (!changed || (!partial(value) && !dateObservation(animal, key))) continue;
            // A pre-existing user-defined observation must never be overwritten.
            if (animal.getDynamicPropertyValue(key) != null && !dateObservation(animal, key))
                return status(400).put("error", "dateObservation");
            precision = replace(precision, key, partial(value) ? value : null);
        }
        if (!fits(animal, precision)) return status(400).put("error", "dateStorage");
        if (!Objects.equals(precision, animal.getDynamicProperties())) animal.setDynamicProperties(precision);
        List<String> changes = new ArrayList<>();
        if (!Objects.equals(sex, animal.getSex())) {
            String note = change("Sex", animal.getSex(), sex);
            result.put("notify", note);
            changes.add(note);
            animal.setSex(sex);
        }
        if (birthChanged) {
            changes.add(change("Birth", oldBirth, birth));
            animal.setTimeOfBirth(birthTime == null ? 0 : birthTime);
        }
        if (deathChanged) {
            changes.add(change("Death", oldDeath, death));
            animal.setTimeOfDeath(deathTime == null ? 0 : deathTime);
        }
        if (!changes.isEmpty()) animal.addComments(history(access.user, String.join(". ", changes)));
        return result;
    }

    private static String taxonomy(MarkedIndividual animal, String value, IndividualAccess access) {
        String before = animal.getTaxonomyString();
        String[] parts;
        if (IndividualSetTaxonomy.FROM_ENCOUNTERS.equals(value)) {
            parts = MarkedIndividual.unanimousTaxonomyFromEncounters(animal.getEncounters());
            if (parts == null) throw new IllegalArgumentException();
        } else {
            value = value.replace('_', ' ').replaceAll("\\s+", " ").trim();
            if (value.equals(before)) return null;
            if (!access.db.isValidTaxonomyName(value)) throw new IllegalArgumentException();
            parts = Util.stringToGenusSpecificEpithet(value);
        }
        String epithet = parts.length > 1 ? parts[1] : null;
        String next = Util.taxonomyString(parts[0], epithet);
        if (Objects.equals(before, next)) return null;
        animal.setGenus(parts[0]);
        animal.setSpecificEpithet(epithet);
        return change("Taxonomy", before, next);
    }

    private static void checkKey(String key, boolean nicknames) {
        if (key.length() > 255 || key.contains(";") || !Util.stringExists(key)
            || MarkedIndividual.NAMES_KEY_LEGACYINDIVIDUALID.equals(key)
            || (!nicknames && MarkedIndividual.NAMES_KEY_NICKNAME.equals(key)))
            throw new IllegalArgumentException();
    }

    private static boolean publicName(String key) {
        return MultiValue.isDefault(key) || MarkedIndividual.NAMES_KEY_ALTERNATEID.equals(key);
    }

    // Keep name order: the first value is the current name in that context.
    static String name(MarkedIndividual animal, JSONObject edit, boolean nicknames) {
        boolean remove = edit.optBoolean("remove");
        String key = required(edit, "key");
        if ("Default".equalsIgnoreCase(key)) key = MultiValue.DEFAULT_KEY_VALUE;
        String value = remove ? null : required(edit, "value");
        String oldKey = edit.optString("oldKey", null);
        String old = edit.optString("oldValue", null);
        checkKey(key, nicknames);
        if (oldKey != null) checkKey(oldKey, nicknames);
        if ((old == null) != (oldKey == null) || (remove && oldKey == null) ||
            (value != null && (value.length() > 255 || value.contains(";"))))
            throw new IllegalArgumentException();
        MultiValue names = animal.getNames();
        if (names == null) {
            names = new MultiValue();
            animal.setNames(names);
        }
        JSONObject all = names.getValues() == null ? new JSONObject() : new JSONObject(names.getValues().toString());
        if (oldKey != null) {
            if (!all.has(oldKey)) throw new IllegalArgumentException();
            List<String> values = new ArrayList<>(names.getValuesByKey(oldKey));
            int index = values.indexOf(old);
            if (index < 0) throw new IllegalArgumentException();
            if (value != null && key.equals(oldKey)) {
                if (!old.equals(value) && values.contains(value)) throw new IllegalArgumentException();
                values.set(index, value);
            } else values.remove(index);
            if (values.isEmpty()) all.remove(oldKey);
            else all.put(oldKey, new JSONArray(values));
        }
        if (value != null && !key.equals(oldKey)) {
            List<String> values = all.has(key) ? new ArrayList<>(names.getValuesByKey(key)) : new ArrayList<>();
            if (values.contains(value)) throw new IllegalArgumentException();
            values.add(0, value);
            all.put(key, new JSONArray(values));
        }
        names.setValues(all);
        if (!publicName(key) || (oldKey != null && !publicName(oldKey)))
            return remove ? "Removed name" : "Updated name";
        return change("Name", oldKey == null ? null : oldKey + " = " + old, remove ? null : key + " = " + value);
    }
}
