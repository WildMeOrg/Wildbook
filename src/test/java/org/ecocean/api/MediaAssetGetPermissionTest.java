package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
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
import org.ecocean.media.MediaAsset;
import org.ecocean.media.MediaAssetFactory;
import org.ecocean.shepherd.core.Shepherd;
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
    }

    @Test void userWhoCanSeeItsEncounterGetsIt() throws Exception {
        JSONObject out = get(true);
        verify(response).setStatus(200);
        assertTrue(out.has("url"));
    }
}
