package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.Annotation;
import org.ecocean.Encounter;
import org.ecocean.User;
import org.ecocean.media.Feature;
import org.ecocean.media.MediaAsset;
import org.ecocean.media.MediaAssetFactory;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

/** GET /api/v3/media-assets/{id} is only for users who can see one of the asset's encounters. */
class MediaAssetGetPermissionTest {
    private HttpServletRequest request;
    private HttpServletResponse response;
    private StringWriter body;
    private MediaAsset ma;
    private Encounter enc;
    private User user;

    @BeforeEach void setUp() throws Exception {
        request = mock(HttpServletRequest.class);
        response = mock(HttpServletResponse.class);
        body = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        when(request.getRequestURI()).thenReturn("/api/v3/media-assets/7");
        user = mock(User.class);
        enc = mock(Encounter.class);
        Annotation ann = mock(Annotation.class);
        when(ann.findEncounter(any(Shepherd.class))).thenReturn(enc);
        List<Annotation> anns = new ArrayList<Annotation>();
        anns.add(ann);
        ma = mock(MediaAsset.class);
        when(ma.getAnnotations()).thenReturn(new ArrayList<Annotation>(anns));
        when(ma.safeURL(any(Shepherd.class), any(HttpServletRequest.class))).thenReturn(
            new URL("https://example.org/a.jpg"));
    }

    private JSONObject get(boolean canViewEncounter) throws Exception {
        when(enc.canUserView(any(User.class), any(Shepherd.class))).thenReturn(canViewEncounter);
        try (MockedStatic<MediaAssetFactory> maf = mockStatic(MediaAssetFactory.class);
            MockedConstruction<Shepherd> sh = mockConstruction(Shepherd.class, (mock, ctx) -> {
                when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
            })) {
            maf.when(() -> MediaAssetFactory.load(anyInt(), any(Shepherd.class))).thenReturn(ma);
            new GenericObject().doGet(request, response);
        }
        return new JSONObject(body.toString());
    }

    @Test void userWhoCannotSeeAnyOfItsEncountersIsRefused() throws Exception {
        JSONObject out = get(false);
        verify(response).setStatus(401);
        assertFalse(out.getBoolean("success"));
        assertFalse(out.has("url"));
        verify(ma, never()).safeURL(any(Shepherd.class), any(HttpServletRequest.class));
    }

    @Test void userWhoCanSeeItsEncounterGetsIt() throws Exception {
        JSONObject out = get(true);
        verify(response).setStatus(200);
        assertTrue(out.has("url"));
    }

    private Annotation addOtherEncounter(boolean canView) {
        Encounter other = mock(Encounter.class);
        when(other.canUserView(any(User.class), any(Shepherd.class))).thenReturn(canView);
        when(other.getId()).thenReturn("other-encounter");
        when(other.getTaxonomyString()).thenReturn("other-taxon");
        Annotation ann = mock(Annotation.class);
        when(ann.findEncounter(any(Shepherd.class))).thenReturn(other);
        when(ann.getId()).thenReturn("other-annotation");
        ma.getAnnotations().add(0, ann);
        return ann;
    }

    @Test void sharedPhotoIncludesOnlyAnnotationsOfVisibleEncounters() throws Exception {
        Annotation restricted = addOtherEncounter(false);
        ma.getAnnotations().add(mock(Annotation.class));  // no resolvable encounter
        when(enc.getId()).thenReturn("visible");
        JSONObject out = get(true);
        verify(response).setStatus(200);
        assertTrue(out.has("url"));
        JSONArray shown = out.getJSONArray("annotations");
        assertEquals(1, shown.length());
        assertEquals("visible", shown.getJSONObject(0).getString("encounterId"));
        assertFalse(out.toString().contains("other-"));
        verify(restricted, never()).getFeatures();
    }

    @Test void bothAnnotationsRemainForAViewerOfBothEncounters() throws Exception {
        addOtherEncounter(true);
        JSONArray shown = get(true).getJSONArray("annotations");
        assertEquals(2, shown.length());
        assertEquals("other-annotation", shown.getJSONObject(0).getString("id"));
        assertEquals("other-taxon", shown.getJSONObject(0).getString("encounterTaxonomy"));
    }

    @Test void visibleGeometryIsPreservedWithoutModifyingFeatureMetadata() throws Exception {
        Annotation ann = ma.getAnnotations().get(0);
        Feature feature = mock(Feature.class);
        JSONObject params = new JSONObject().put("width", 25).put("height", 10);
        when(feature.getParameters()).thenReturn(params);
        ArrayList<Feature> features = new ArrayList<>();
        features.add(feature);
        when(ann.getFeatures()).thenReturn(features);
        when(ann.getId()).thenReturn("visible-annotation");
        when(enc.getId()).thenReturn("visible");
        JSONObject box = get(true).getJSONArray("annotations").getJSONObject(0);
        assertEquals("visible", box.getString("encounterId"));
        assertEquals("visible-annotation", box.getString("id"));
        assertEquals(25, box.getInt("width"));
        assertEquals(10, box.getInt("height"));
        assertFalse(params.has("id"));
        assertFalse(params.has("encounterId"));
    }

    @Test void twoAnnotationsOfOneEncounterShareAVisibilityDecision() throws Exception {
        Annotation another = mock(Annotation.class);
        when(another.findEncounter(any(Shepherd.class))).thenReturn(enc);
        ma.getAnnotations().add(another);
        assertEquals(2, get(true).getJSONArray("annotations").length());
        verify(enc).canUserView(any(User.class), any(Shepherd.class));
    }

    @Test void adminsRetainUnlinkedAnnotations() throws Exception {
        when(user.isAdmin(any(Shepherd.class))).thenReturn(true);
        ma.getAnnotations().add(mock(Annotation.class));
        assertEquals(2, get(false).getJSONArray("annotations").length());
    }
}
