package org.ecocean;

import org.ecocean.Annotation;
import org.ecocean.media.*;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import static org.junit.Assert.*;

class AnnotationTest {
/*
    to create a (real) MediaAsset or a Feature we need to have a Shepherd!
    TODO: extend to this with mockito/Shepherd
    https://semaphoreci.com/community/tutorials/stubbing-and-mocking-with-mockito-2-and-junit
 */
    @Test void createAnnotation() {
        AssetStore store = null; // see note above
        MediaAsset ma = new MediaAsset(store, null);
        Annotation ann = new Annotation("species", ma);

        assertNotNull(ann);
        assertTrue(ann.isTrivial());
        assertEquals(ann.getMediaAsset(), ma);
    }

    @Test void comparisons() {
        Annotation a1 = new Annotation();
        Annotation a2 = new Annotation();
        a1.setIAClass("foo");
        a2.setIAClass("bar");
        assertFalse(a1.equalsIAClass(a2));
        a2.setIAClass("foo");
        assertTrue(a1.equalsIAClass(a2));

        AssetStore store = null;
        MediaAsset ma = new MediaAsset(store, null);

        FeatureType ftype = new FeatureType("org.ecocean.boundingBox");
        JSONObject p1 = new JSONObject();
        p1.put("x", 1);
        p1.put("y", 2);
        p1.put("width", 3);
        p1.put("height", 4);
        p1.put("theta", 5);
        Feature ft1 = new Feature(ftype, p1);
        JSONObject p2 = new JSONObject(p1.toString());
        Feature ft2 = new Feature(ftype, p2);
        ma.addFeature(ft1);
        ma.addFeature(ft2);

        Annotation a3 = new Annotation("species", ft1);
        Annotation a4 = new Annotation("species", ft2);
        assertTrue(a3.equalsBbox(a4));
        assertTrue(a3.equalsTheta(a4));
        assertTrue(a3.equalsShape(a4));

        p2.put("height", 100);
        ft2.setParameters(p2);
        assertFalse(a3.equalsShape(a4));

        assertTrue(a3.equalsViewpoint(a4));
        a3.setViewpoint("foo");
        assertFalse(a3.equalsViewpoint(a4));
    }

    // ml-service migration v2 (commit #4): WBIA registration fields

    @Test void mlServiceFieldsDefaultToNull() {
        Annotation ann = new Annotation();
        assertNull(ann.getWbiaRegistered());
        assertEquals(0, ann.getWbiaRegisterAttempts());
        assertFalse(ann.isWbiaRegistered());
    }

    @Test void isWbiaRegisteredOnlyTrueWhenExplicitlyTrue() {
        Annotation ann = new Annotation();
        assertFalse(ann.isWbiaRegistered());                  // null
        ann.setWbiaRegistered(Boolean.FALSE);
        assertFalse(ann.isWbiaRegistered());                  // pending
        ann.setWbiaRegistered(Boolean.TRUE);
        assertTrue(ann.isWbiaRegistered());                   // acknowledged
        ann.setWbiaRegistered(null);
        assertFalse(ann.isWbiaRegistered());                  // back to null
    }

    @Test void incrementWbiaRegisterAttempts() {
        Annotation ann = new Annotation();
        assertEquals(0, ann.getWbiaRegisterAttempts());
        ann.incrementWbiaRegisterAttempts();
        assertEquals(1, ann.getWbiaRegisterAttempts());
        ann.incrementWbiaRegisterAttempts();
        ann.incrementWbiaRegisterAttempts();
        assertEquals(3, ann.getWbiaRegisterAttempts());
    }

    // Codex review caveat: setVersion() uses System.currentTimeMillis(), so
    // two setter calls in the same millisecond produce the same version.
    // Sleep between to make the test reliable.
    @Test void mlServiceSettersBumpVersion() throws InterruptedException {
        Annotation ann = new Annotation();
        long v0 = ann.getVersion();
        Thread.sleep(2);
        ann.setWbiaRegistered(Boolean.TRUE);
        long v1 = ann.getVersion();
        assertTrue("setWbiaRegistered should bump version", v1 > v0);
        Thread.sleep(2);
        ann.incrementWbiaRegisterAttempts();
        long v2 = ann.getVersion();
        assertTrue("incrementWbiaRegisterAttempts should bump version", v2 > v1);
    }

    // A MediaAsset shared by multiple encounters (e.g. one image imported on
    // several bulk-import rows) carries one trivial placeholder per encounter.
    // The manual-annotation cleanup must only ever consume the placeholder
    // belonging to the encounter being annotated -- picking another
    // encounter's placeholder deletes its feature while leaving it attached,
    // stranding a featureless annotation there and dropping the image from
    // that encounter.
    @Test void findTrivialPlaceholderScopedToEncounter() {
        AssetStore store = null;
        MediaAsset ma = new MediaAsset(store, null);
        Annotation trivialA = new Annotation("species", ma);
        Annotation trivialB = new Annotation("species", ma);
        // in-memory only: set the feature->annotation back-references that JDO
        // maintains for persistent objects, so an (incorrect) asset-wide
        // search would see both trivials and this test can catch it
        trivialA.getFeatures().get(0).setAnnotation(trivialA);
        trivialB.getFeatures().get(0).setAnnotation(trivialB);
        Encounter encA = new Encounter();
        encA.addAnnotation(trivialA);
        Encounter encB = new Encounter();
        encB.addAnnotation(trivialB);

        assertEquals(trivialA, Annotation.findTrivialPlaceholder(encA, ma));
        assertEquals(trivialB, Annotation.findTrivialPlaceholder(encB, ma));
    }

    @Test void findTrivialPlaceholderNoneOnEncounter() {
        AssetStore store = null;
        MediaAsset ma = new MediaAsset(store, null);
        Annotation otherEncsTrivial = new Annotation("species", ma);
        otherEncsTrivial.getFeatures().get(0).setAnnotation(otherEncsTrivial);
        Encounter owner = new Encounter();
        owner.addAnnotation(otherEncsTrivial);
        Encounter encWithoutTrivial = new Encounter();

        // must NOT fall back to another encounter's placeholder
        assertNull(Annotation.findTrivialPlaceholder(encWithoutTrivial, ma));
    }

    // multiple placeholders on one encounter is malformed data, but lock in
    // the intentional selection rule (last one wins, matching the historical
    // asset-wide scan)
    @Test void findTrivialPlaceholderKeepsLastOfMultiple() {
        AssetStore store = null;
        MediaAsset ma = new MediaAsset(store, null);
        Annotation first = new Annotation("species", ma);
        Annotation second = new Annotation("species", ma);
        first.getFeatures().get(0).setAnnotation(first);
        second.getFeatures().get(0).setAnnotation(second);
        Encounter enc = new Encounter();
        enc.addAnnotation(first);
        enc.addAnnotation(second);

        assertEquals(second, Annotation.findTrivialPlaceholder(enc, ma));
    }

    @Test void findTrivialPlaceholderNullEncounterSearchesAsset() {
        AssetStore store = null;
        MediaAsset ma = new MediaAsset(store, null);
        Annotation trivial = new Annotation("species", ma);

        // in-memory only: set the feature->annotation back-reference that JDO
        // maintains for persistent objects (MediaAsset.getAnnotations() walks it)
        trivial.getFeatures().get(0).setAnnotation(trivial);

        assertEquals(trivial, Annotation.findTrivialPlaceholder(null, ma));
        assertNull(Annotation.findTrivialPlaceholder(null, new MediaAsset(store, null)));
    }

    // a whole-image annotation that is a match candidate (e.g. a spot crop) is
    // real data: manual-annotation cleanup must not consume it as a placeholder
    @Test void findTrivialPlaceholderSkipsMatchableWholeImageAnnotation() {
        AssetStore store = null;
        MediaAsset ma = new MediaAsset(store, null);
        Annotation placeholder = new Annotation("species", ma);
        Annotation matchable = new Annotation("species", ma);
        placeholder.getFeatures().get(0).setAnnotation(placeholder);
        matchable.getFeatures().get(0).setAnnotation(matchable);
        matchable.setMatchAgainst(true);
        Encounter enc = new Encounter();
        enc.addAnnotation(placeholder);
        enc.addAnnotation(matchable);

        assertEquals(placeholder, Annotation.findTrivialPlaceholder(enc, ma));

        Encounter onlyMatchable = new Encounter();
        onlyMatchable.addAnnotation(matchable);
        assertNull(Annotation.findTrivialPlaceholder(onlyMatchable, ma));
    }

    // matching can be switched off on a spot crop; it still carries its iaClass
    // and acmId, and is still not a placeholder
    @Test void findTrivialPlaceholderSkipsClassedOrRegisteredWholeImageAnnotation() {
        AssetStore store = null;
        MediaAsset ma = new MediaAsset(store, null);
        Annotation classed = new Annotation("species", ma);
        Annotation registered = new Annotation("species", ma);
        classed.getFeatures().get(0).setAnnotation(classed);
        registered.getFeatures().get(0).setAnnotation(registered);
        classed.setIAClass("whaleshark");
        registered.setAcmId("acm-1");
        Encounter enc = new Encounter();
        enc.addAnnotation(classed);
        enc.addAnnotation(registered);

        assertFalse(classed.getMatchAgainst());
        assertFalse(registered.getMatchAgainst());
        assertNull(Annotation.findTrivialPlaceholder(enc, ma));
    }
}
