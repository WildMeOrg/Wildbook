package org.ecocean.api;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.jdo.Query;

import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.Util;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.social.Membership;
import org.ecocean.social.Relationship;
import org.ecocean.social.SocialUnit;
import org.json.JSONArray;
import org.json.JSONObject;

import static org.ecocean.api.IndividualEditor.*;
import static org.ecocean.api.RecordDetail.*;

/** Shared sightings are evidence of co-occurrence, never inferred relationships. */
final class IndividualNetwork {
    private IndividualNetwork() {}

    static JSONObject read(MarkedIndividual animal, IndividualAccess access, JSONObject result, String section) {
        boolean details = !"connections".equals(section);
        boolean groupsOnly = "memberships".equals(section);
        if (!details) result.put("editable", false);
        List<SocialUnit> units = units(animal, access);
        // Group editing does not need the relationship table's partner histories or haplotypes.
        List<Relationship> ties = groupsOnly ? List.of() : access.db.getAllRelationshipsReferencing(animal);
        Set<String> ids = new LinkedHashSet<>();
        for (SocialUnit unit : units)
            for (Membership member : unit.getAllMembers())
                if (member.getMarkedIndividual() != null) ids.add(member.getMarkedIndividual().getId());
        for (Relationship rel : ties) ids.add(partnerId(rel, animal));
        ids.remove(animal.getId());
        ids.remove(null);
        access.checkPartners(ids);

        JSONArray memberships = new JSONArray();
        for (SocialUnit unit : units) {
            JSONArray members = new JSONArray();
            for (Membership member : unit.getAllMembers()) {
                MarkedIndividual peer = member.getMarkedIndividual();
                if (peer == null || animal.getId().equals(peer.getId()) || !access.view(peer)) continue;
                members.put(identity(peer, access).put("role", member.getRole())
                    .put("start", member.getStartDate()).put("end", member.getEndDate()));
            }
            boolean first = true;
            for (Membership member : unit.getMembershipsForMarkedIndividual(animal)) {
                memberships.put(new JSONObject().put("id", member.getId()).put("group", unit.getSocialUnitName())
                    .put("role", member.getRole()).put("start", member.getStartDate())
                    .put("end", member.getEndDate()).put("members", first ? members : new JSONArray()));
                first = false;
            }
        }
        result.put("memberships", memberships);
        if (!groupsOnly) result.put("relationships", relationships(animal, ties, access, details));
        if (result.optBoolean("editable")) {
            String context = access.db.getContext();
            result.put("roles", CommonConfiguration.getIndexedPropertyValues("relationshipRole", context))
                .put("types", CommonConfiguration.getIndexedPropertyValues("relationshipType", context));
        }
        return result;
    }

    private static List<SocialUnit> units(MarkedIndividual animal, IndividualAccess access) {
        Query<SocialUnit> query = access.db.getPM().newQuery(SocialUnit.class,
            "members.contains(member) && member.mi == :animal");
        query.declareVariables("org.ecocean.social.Membership member");
        try {
            return new ArrayList<>((Collection<SocialUnit>)query.execute(animal));
        } finally {
            query.closeAll();
        }
    }

    static JSONObject identity(MarkedIndividual animal, IndividualAccess access) {
        return new JSONObject().put("id", animal.getId()).put("name", access.name(animal))
            .put("sex", animal.getSex());
    }

    private static String firstId(Relationship rel) {
        return rel.getMarkedIndividual1() == null ? rel.getMarkedIndividualName1() :
            rel.getMarkedIndividual1().getId();
    }

    private static String secondId(Relationship rel) {
        return rel.getMarkedIndividual2() == null ? rel.getMarkedIndividualName2() :
            rel.getMarkedIndividual2().getId();
    }

    private static String partnerId(Relationship rel, MarkedIndividual animal) {
        String id = animal.getId();
        if (id.equals(firstId(rel))) return secondId(rel);
        if (id.equals(secondId(rel))) return firstId(rel);
        return null;
    }

    private static JSONArray relationships(MarkedIndividual animal, List<Relationship> ties,
        IndividualAccess access, boolean details) {
        JSONArray rows = new JSONArray();
        Map<String, JSONObject> partners = new LinkedHashMap<>();
        List<Encounter> visible = new ArrayList<>();
        boolean showNotes = details && access.researchDetails(animal);
        for (Relationship rel : ties) {
            String id = partnerId(rel, animal);
            if (!Util.stringExists(id) || id.equals(animal.getId())) continue;
            MarkedIndividual peer = access.db.getMarkedIndividual(id);
            if (!access.view(peer)) continue;
            JSONObject partner = partners.computeIfAbsent(id, key -> {
                if (!details) return identity(peer, access);
                if (access.researcher) visible.addAll(access.visible(peer));
                String alternate = peer.getName(MarkedIndividual.NAMES_KEY_ALTERNATEID);
                return identity(peer, access).put("alternateId", alternate == null ? peer.getAlternateID() : alternate)
                    .put("nickname", CommonConfiguration.allowNicknames(access.db.getContext()) ? peer.getNickName() : null)
                    .put("showNotes", showNotes && access.researchDetails(peer)).put("editable", access.edit(peer));
            });
            boolean first = animal.getId().equals(firstId(rel));
            rows.put(new JSONObject().put("id", MarkedIndividualInfo.relationshipDatastoreId(rel))
                .put("partner", partner).put("type", rel.getType()).put("group", rel.getRelatedSocialUnitName())
                .put("role", first ? rel.getMarkedIndividualRole1() : rel.getMarkedIndividualRole2())
                .put("partnerRole", first ? rel.getMarkedIndividualRole2() : rel.getMarkedIndividualRole1())
                .put("descriptor", first ? rel.getMarkedIndividual1DirectionalDescriptor() :
                    rel.getMarkedIndividual2DirectionalDescriptor())
                .put("partnerDescriptor", first ? rel.getMarkedIndividual2DirectionalDescriptor() :
                    rel.getMarkedIndividual1DirectionalDescriptor())
                .put("direction", !Boolean.FALSE.equals(rel.getBidirectional()) ? "both" :
                    (first ? "out" : "in"))
                .put("start", date(rel.getStartTime())).put("end", date(rel.getEndTime()))
                .put("removable", details && partner.optBoolean("editable") &&
                    canRemove(rel, partner.optBoolean("showNotes")))
                .put("comments", partner.optBoolean("showNotes") ? rel.getRelatedComments() : null));
        }
        // An individual-level haplotype may have come from a private encounter.
        Map<String, JSONObject> docs = DetailEncounters.indexed(visible, "haplotype");
        Map<String, Set<String>> haplotypes = new LinkedHashMap<>();
        for (Encounter enc : visible) {
            JSONObject doc = docs.get(enc.getId());
            String value = doc != null && doc.has("haplotype") ? doc.optString("haplotype", null) : enc.getHaplotype();
            if (Util.stringExists(value) && partners.containsKey(enc.getIndividualID()))
                haplotypes.computeIfAbsent(enc.getIndividualID(), key -> new LinkedHashSet<>()).add(value);
        }
        haplotypes.forEach((id, values) -> partners.get(id).put("haplotypes", values));
        return rows;
    }

    private static SocialUnit lockedUnit(String name, IndividualAccess access) {
        // Different animals can update the same unit or create it concurrently.
        lock(access.db, "SELECT 1 FROM pg_advisory_xact_lock(hashtext('SocialUnit'), hashtext(?))", name);
        SocialUnit unit = access.db.getSocialUnit(name);
        if (unit != null) access.db.getPM().refresh(unit);
        return unit;
    }

    private static boolean canUse(SocialUnit unit, IndividualAccess access) {
        return unit == null || access.admin || unit.getAllMembers().isEmpty() ||
            unit.getAllMembers().stream().anyMatch(m -> access.view(m.getMarkedIndividual()));
    }

    private static boolean hasRelationships(String name, IndividualAccess access) {
        Query<Relationship> query = access.db.getPM().newQuery(Relationship.class,
            "relatedSocialUnitName == :name");
        query.setRange(0, 1);
        try {
            return !((Collection<?>)query.execute(name)).isEmpty();
        } finally {
            query.closeAll();
        }
    }

    static JSONObject membership(MarkedIndividual animal, JSONObject edit, IndividualAccess access) {
        String name = required(edit, "group");
        if (name.length() > 100) return status(400);
        SocialUnit unit = lockedUnit(name, access);
        String id = edit.optString("membershipId", null);
        boolean remove = edit.optBoolean("remove");
        Membership member = null;
        if (id != null) {
            if (unit == null) return status(404);
            for (Membership existing : unit.getMembershipsForMarkedIndividual(animal))
                if (id.equals(existing.getId())) member = existing;
            if (member == null) return status(404);
        } else {
            if (remove) return status(400);
            if (!canUse(unit, access)) return status(403);
            if (unit != null && !unit.getMembershipsForMarkedIndividual(animal).isEmpty())
                return status(409).put("error", "duplicate");
        }
        if (remove) {
            // SocialUnit.removeMember commits internally and always picks the first membership.
            unit.getAllMembers().remove(member);
            access.db.getPM().deletePersistent(member);
            if (unit.getAllMembers().isEmpty() && !hasRelationships(name, access))
                access.db.getPM().deletePersistent(unit);
        } else {
            Long start = dateValue(edit, "start");
            Long end = dateValue(edit, "end");
            checkDates(start, end);
            String role = text(edit, "role");
            if (role != null && role.length() > 128) return status(400);
            if (member == null) {
                member = new Membership(animal, role, start, end);
                if (unit == null) unit = new SocialUnit(name);
                unit.addMember(member);
                access.db.getPM().makePersistent(unit);
            } else {
                member.setRole(role);
                member.setStartDate(start);
                member.setEndDate(end);
            }
        }
        animal.addComments(history(access.user, remove ? "Removed social unit membership" : "Updated social unit membership"));
        return status(200);
    }

    // Existing values can legitimately predate the configured vocabulary.
    private static boolean allowed(List<String> choices, String value, String before) {
        return java.util.Objects.equals(value, before) ||
            (value != null && (choices.isEmpty() || choices.contains(value)));
    }

    static boolean canRemove(Relationship rel, boolean showNotes) {
        return showNotes || rel.getRelatedComments() == null || rel.getRelatedComments().isBlank();
    }

    // Advisory check for the picker. Read distinct live owners without loading the two
    // histories or trusting search results. The write rechecks permissions under lock.
    static JSONObject relationshipAccess(Shepherd db, RecordGrants grants, String id, String other) {
        Set<String> editable = new LinkedHashSet<>();
        IndividualSightings.lookup(db, "SELECT DISTINCT a.\"INDIVIDUALID\", e.\"SUBMITTERID\"" +
            " FROM \"MARKEDINDIVIDUAL\" a" +
            " LEFT JOIN \"MARKEDINDIVIDUAL_ENCOUNTERS\" m ON m.\"INDIVIDUALID_OID\" = a.\"INDIVIDUALID\"" +
            " LEFT JOIN \"ENCOUNTER\" e ON e.\"CATALOGNUMBER\" = m.\"CATALOGNUMBER_EID\"" +
            " WHERE a.\"INDIVIDUALID\"", List.of(id, other), row -> {
                if (grants.canEdit((String)row[1])) editable.add((String)row[0]);
            });
        // Echo only the submitted IDs. Hidden and nonexistent partners look identical.
        return status(200).put("id", id).put("partnerId", other)
            .put("editable", editable.contains(id))
            .put("partnerEditable", editable.contains(id) && editable.contains(other));
    }

    static JSONObject relationship(MarkedIndividual animal, JSONObject edit, IndividualAccess access) {
        String other = required(edit, "partnerId");
        if (other.equals(animal.getId())) return status(400);
        MarkedIndividual peer = access.db.getMarkedIndividual(other);
        if (peer != null) access.db.getPM().refresh(peer);
        // IndividualDetail has already checked the focal animal. Both ends must be editable.
        if (!access.view(peer) || !access.edit(peer))
            return status(403).put("error", "relationshipPartner");
        String id = edit.optString("relationshipId", null);
        boolean remove = edit.optBoolean("remove");
        List<Relationship> existing = access.db.getAllRelationshipsReferencing(animal);
        Relationship rel = null;
        if (id != null) {
            for (Relationship candidate : existing) {
                if (id.equals(MarkedIndividualInfo.relationshipDatastoreId(candidate)) &&
                    other.equals(partnerId(candidate, animal))) rel = candidate;
            }
            if (rel == null) return status(404);
            // The classic handler can change partners. Recheck the pair under the same lock.
            try {
                RelationshipPermissions.lockAndRefresh(access.db, rel);
            } catch (javax.jdo.JDOObjectNotFoundException removed) {
                return status(404);
            }
            if (!other.equals(partnerId(rel, animal))) return status(409);
        }
        if (remove) {
            if (rel == null) return status(400);
            if (!canRemove(rel, access.researchDetails(animal) && access.researchDetails(peer)))
                return status(403).put("error", "relationshipNotes");
            access.db.getPM().deletePersistent(rel);
        } else {
            Long start = dateValue(edit, "start");
            Long end = dateValue(edit, "end");
            checkDates(start, end);
            for (String field : List.of("type", "group", "role", "partnerRole", "descriptor", "partnerDescriptor")) {
                if (edit.getString(field).length() > 100) return status(400);
            }
            if (edit.has("comments") && (!access.researchDetails(animal) || !access.researchDetails(peer)))
                return status(403).put("error", "relationshipNotes");
            String direction = required(edit, "direction");
            if (!List.of("both", "in", "out").contains(direction)) return status(400);
            boolean first = "out".equals(direction) || ("both".equals(direction) &&
                (rel == null || animal.getId().equals(firstId(rel))));
            String context = access.db.getContext();
            boolean wasFirst = rel == null || animal.getId().equals(firstId(rel));
            List<String> types = CommonConfiguration.getIndexedPropertyValues("relationshipType", context);
            List<String> roles = CommonConfiguration.getIndexedPropertyValues("relationshipRole", context);
            String old1 = rel == null ? null : rel.getMarkedIndividualRole1();
            String old2 = rel == null ? null : rel.getMarkedIndividualRole2();
            if (!allowed(types, required(edit, "type"), rel == null ? null : rel.getType()) ||
                !allowed(roles, text(edit, "role"), wasFirst ? old1 : old2) ||
                !allowed(roles, text(edit, "partnerRole"), wasFirst ? old2 : old1) ||
                (rel == null && (text(edit, "role") == null || text(edit, "partnerRole") == null)))
                return status(400);
            String group = text(edit, "group");
            if (group != null) {
                SocialUnit unit = lockedUnit(group, access);
                if ((rel == null || !group.equals(rel.getRelatedSocialUnitName())) && !canUse(unit, access))
                    return status(403).put("error", "relationshipUnit");
                // Naming a unit must resolve to a real record. Membership is a
                // separate observation and is never inferred from a relationship.
                if (unit == null) access.db.getPM().makePersistent(new SocialUnit(group));
            }
            if (rel == null) rel = new Relationship();
            rel.setIndividual1(first ? animal : peer);
            rel.setIndividual2(first ? peer : animal);
            rel.setType(required(edit, "type"));
            rel.setRelatedSocialUnitName(group);
            rel.setMarkedIndividualRole1(text(edit, first ? "role" : "partnerRole"));
            rel.setMarkedIndividualRole2(text(edit, first ? "partnerRole" : "role"));
            rel.setMarkedIndividual1DirectionalDescriptor(text(edit, first ? "descriptor" : "partnerDescriptor"));
            rel.setMarkedIndividual2DirectionalDescriptor(text(edit, first ? "partnerDescriptor" : "descriptor"));
            if (edit.has("comments")) rel.setRelatedComments(text(edit, "comments"));
            rel.setBidirectional("both".equals(direction));
            rel.setStartTime(start == null ? -1L : start);
            rel.setEndTime(end == null ? -1L : end);
            for (Relationship otherRel : existing) {
                if (otherRel != rel && rel.isEquivalentTo(otherRel))
                    return status(409).put("error", "duplicate");
            }
            if (id == null) access.db.getPM().makePersistent(rel);
        }
        String action = remove ? "Removed relationship" : "Updated relationship";
        animal.addComments(history(access.user, action));
        peer.setVersion();
        return status(200);
    }
}
