package org.ecocean.social;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class RelationshipEquivalenceTest {
    private static Relationship motherAndCalf() {
        Relationship rel = new Relationship();

        rel.setType("familial");
        rel.setMarkedIndividualName1("a");
        rel.setMarkedIndividualRole1("mother");
        rel.setMarkedIndividualName2("c");
        rel.setMarkedIndividualRole2("calf");
        return rel;
    }

    private static Relationship calfAndMother() {
        Relationship rel = new Relationship();

        rel.setType("familial");
        rel.setMarkedIndividualName1("c");
        rel.setMarkedIndividualRole1("calf");
        rel.setMarkedIndividualName2("a");
        rel.setMarkedIndividualRole2("mother");
        return rel;
    }

    @Test void sameDetailsAreEquivalent() {
        assertTrue(motherAndCalf().isEquivalentTo(motherAndCalf()));
        assertFalse(motherAndCalf().isEquivalentTo(null));
    }

    @Test void emptyTextCountsAsNotSet() {
        Relationship rel = motherAndCalf();

        rel.setRelatedSocialUnitName("");
        rel.setMarkedIndividual1DirectionalDescriptor("");
        assertTrue(rel.isEquivalentTo(motherAndCalf()));
    }

    @Test void orderOnlyMattersWhenItGoesOneWay() {
        assertTrue(motherAndCalf().isEquivalentTo(calfAndMother()));

        Relationship oneWay = motherAndCalf();
        Relationship otherWay = calfAndMother();
        oneWay.setBidirectional(false);
        otherWay.setBidirectional(false);
        assertFalse(oneWay.isEquivalentTo(otherWay));
    }

    @Test void swappedRolesAreDifferent() {
        Relationship rel = motherAndCalf();

        rel.setMarkedIndividualRole1("calf");
        rel.setMarkedIndividualRole2("mother");
        assertFalse(rel.isEquivalentTo(motherAndCalf()));
    }

    @Test void anyOtherDifferenceIsKept() {
        Relationship rel = motherAndCalf();
        rel.setType("social");
        assertFalse(rel.isEquivalentTo(motherAndCalf()), "type");

        rel = motherAndCalf();
        rel.setRelatedSocialUnitName("pod");
        assertFalse(rel.isEquivalentTo(motherAndCalf()), "social unit");

        rel = motherAndCalf();
        rel.setRelatedComments("seen together");
        assertFalse(rel.isEquivalentTo(motherAndCalf()), "comments");

        rel = motherAndCalf();
        rel.setStartTime(1000);
        assertFalse(rel.isEquivalentTo(motherAndCalf()), "start");

        rel = motherAndCalf();
        rel.setEndTime(1000);
        assertFalse(rel.isEquivalentTo(motherAndCalf()), "end");

        rel = motherAndCalf();
        rel.setBidirectional(false);
        assertFalse(rel.isEquivalentTo(motherAndCalf()), "direction");

        rel = motherAndCalf();
        rel.setMarkedIndividual1DirectionalDescriptor("leads");
        assertFalse(rel.isEquivalentTo(motherAndCalf()), "descriptor");
    }
}
