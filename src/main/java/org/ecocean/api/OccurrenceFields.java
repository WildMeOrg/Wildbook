package org.ecocean.api;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.ecocean.Encounter;
import org.ecocean.Observation;
import org.ecocean.Occurrence;
import org.ecocean.User;
import org.ecocean.Util;
import org.json.JSONArray;
import org.json.JSONObject;

import static org.ecocean.api.RecordDetail.*;

/** Validation and audit entries for the sighting sidebar. The caller holds the parent lock. */
final class OccurrenceFields {
    private OccurrenceFields() {}

    private static final Pattern DATE = Pattern.compile(
        "(\\d{4})(?:-(\\d{2})(?:-(\\d{2})(?:[ T](\\d{2}):(\\d{2}))?)?)?");

    static void date(Occurrence occ, Encounter enc, JSONObject edit, User viewer) {
        String date = text(edit, "date");
        String verbatim = text(edit, "verbatimEventDate");
        if (verbatim != null && verbatim.length() > 255) throw new IllegalArgumentException();
        String previous = enc.getYear() > 0 ? enc.getDate() : null;
        String message = change("Date", previous, date) + ". " +
            change("Verbatim event date", enc.getVerbatimEventDate(), verbatim);
        // A verbatim-only edit must leave historical date components and milliseconds alone.
        if (!Objects.equals(date, previous)) {
            if (date == null) enc.zeroOutDate();
            else setDate(enc, date);
            occ.setDateTimeLong(enc.getDateInMilliseconds());
        }
        enc.setVerbatimEventDate(verbatim);
        enc.addComments(history(viewer, message));
        enc.touchForIndexing();
    }

    private static void setDate(Encounter enc, String date) {
        Matcher match = DATE.matcher(date);
        if (!match.matches()) throw new IllegalArgumentException();
        int year = Integer.parseInt(match.group(1));
        Integer month = match.group(2) == null ? null : Integer.valueOf(match.group(2));
        Integer day = match.group(3) == null ? null : Integer.valueOf(match.group(3));
        Integer hour = match.group(4) == null ? null : Integer.valueOf(match.group(4));
        if (year < 1 || Util.dateIsInFuture(year, month, day)) throw new IllegalArgumentException();
        try {
            LocalDate.of(year, month == null ? 1 : month, day == null ? 1 : day);
            if (hour != null) LocalTime.of(hour, Integer.parseInt(match.group(5)));
        } catch (DateTimeException invalid) {
            throw new IllegalArgumentException(invalid);
        }
        enc.zeroOutDate();
        enc.setYear(year);
        if (month != null) enc.setMonth(month);
        if (day != null) enc.setDay(day);
        if (hour != null) {
            enc.setHour(hour);
            enc.setMinutes(match.group(5));
        }
    }

    static Integer count(JSONObject edit, String field) {
        String value = text(edit, field);
        if (value == null) return null;
        int count = Integer.parseInt(value);
        if (count < 0) throw new IllegalArgumentException(field);
        return count;
    }

    private static String normalized(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    // Address observations by their stable IDs. A rename or a label swap should
    // retain creation metadata. Omitted entries, including legacy duplicates, survive.
    static JSONObject observations(Occurrence occ, JSONObject edit, User viewer) {
        JSONArray changes = edit.getJSONArray("changes");
        String comment = text(edit, "comment");
        if (changes.length() == 0 && comment == null) return status(400);
        Map<String, Observation> existing = new HashMap<>();
        for (Observation item : occ.getObservationArrayList()) {
            if (item != null && item.getID() != null) existing.put(item.getID(), item);
        }
        Set<String> touched = new HashSet<>();
        Set<String> incoming = new HashSet<>();
        Set<String> unchanged = new HashSet<>();
        List<String> messages = new ArrayList<>();
        List<Observation> additions = new ArrayList<>();
        for (int i = 0; i < changes.length(); i++) {
            JSONObject item = changes.getJSONObject(i);
            String id = item.has("id") ? required(item, "id") : null;
            if (id != null && (!existing.containsKey(id) || !touched.add(id))) return status(409);
            if (item.optBoolean("remove")) {
                if (id == null) return status(400);
                continue;
            }
            String name = required(item, "name"), value = required(item, "value");
            if (name.length() > 255 || value.length() > 2048) return status(400);
            String label = normalized(name);
            // Two historic observations can already have this label. Correcting
            // their values by ID is safe. Creating another duplicate is not.
            if (id != null && label.equals(normalized(existing.get(id).getName()))) unchanged.add(label);
            else if (!incoming.add(label)) return status(409).put("error", "duplicate");
        }
        for (Observation item : occ.getObservationArrayList()) {
            if (item != null && !touched.contains(item.getID()) && incoming.contains(normalized(item.getName())))
                return status(409).put("error", "duplicate");
        }
        if (!java.util.Collections.disjoint(incoming, unchanged))
            return status(409).put("error", "duplicate");
        // Validate the whole set before mutating any persistent row.
        for (int i = 0; i < changes.length(); i++) {
            JSONObject item = changes.getJSONObject(i);
            Observation before = existing.get(item.optString("id").trim());
            if (item.optBoolean("remove")) {
                messages.add(change("Observation " + before.getName(), before.getValue(), null));
                occ.getObservationArrayList().remove(before);
                continue;
            }
            String name = required(item, "name"), value = required(item, "value");
            if (before == null) {
                additions.add(new Observation(name, value, occ, occ.getId()));
                messages.add(change("Observation " + name, null, value));
            } else {
                if (!name.equals(before.getName()))
                    messages.add(change("Observation label", before.getName(), name));
                messages.add(change("Observation " + name, before.getValue(), value));
                before.setName(name);
                before.setValue(value);
                before.setDateLastModifiedMilli();
            }
        }
        // Append after removals and renames to avoid replacement by label in addObservation.
        for (Observation addition : additions) occ.getObservationArrayList().add(addition);
        if (comment != null) messages.add(comment);
        occ.addComments(history(viewer, String.join("\n", messages)));
        return status(200);
    }
}
