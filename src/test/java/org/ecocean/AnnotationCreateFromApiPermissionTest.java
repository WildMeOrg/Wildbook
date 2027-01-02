package org.ecocean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.util.ArrayList;
import javax.jdo.PersistenceManager;
import org.ecocean.api.ApiException;
import org.ecocean.media.MediaAsset;
import org.ecocean.media.MediaAssetFactory;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/** POST /api/v3/annotations changes an encounter, so it needs edit rights on that encounter. */
class AnnotationCreateFromApiPermissionTest {
    @Test void userWhoCannotEditTheEncounterCannotAnnotateIt() {
        Shepherd sh = mock(Shepherd.class);
        PersistenceManager pm = mock(PersistenceManager.class);
        Encounter enc = mock(Encounter.class);
        User user = mock(User.class);
        when(sh.getPM()).thenReturn(pm);
        when(sh.getEncounter("enc-1")).thenReturn(enc);
        when(enc.canUserEdit(user, sh)).thenReturn(false);
        JSONObject payload = new JSONObject().put("mediaAssetId", 7).put("x", 1).put("y", 1)
            .put("width", 10).put("height", 10).put("iaClass", "whale_fluke")
            .put("viewpoint", "left").put("encounterId", "enc-1").put("_currentUser", user);
        try (MockedStatic<MediaAssetFactory> maf = mockStatic(MediaAssetFactory.class)) {
            maf.when(() -> MediaAssetFactory.load(anyInt(), any(Shepherd.class)))
                .thenReturn(mock(MediaAsset.class));
            ApiException ex = assertThrows(ApiException.class,
                () -> Annotation.createFromApi(payload, new ArrayList<File>(), sh));
            assertEquals(ApiException.ERROR_RETURN_CODE_FORBIDDEN,
                ex.getErrors().getJSONObject(0).getString("code"));
            assertEquals("user cannot modify this encounter", ex.getMessage());
        }
        verify(pm, never()).makePersistent(any());
    }

    @Test void userWhoCannotEditTheAssetsEncounterCannotAnnotateIt() {
        Shepherd sh = mock(Shepherd.class);
        PersistenceManager pm = mock(PersistenceManager.class);
        Encounter enc = mock(Encounter.class);
        User user = mock(User.class);
        when(sh.getPM()).thenReturn(pm);
        when(sh.getEncounter("enc-1")).thenReturn(enc);
        when(enc.canUserEdit(user, sh)).thenReturn(true);
        JSONObject payload = new JSONObject().put("mediaAssetId", 7).put("x", 1).put("y", 1)
            .put("width", 10).put("height", 10).put("iaClass", "whale_fluke")
            .put("viewpoint", "left").put("encounterId", "enc-1").put("_currentUser", user);
        try (MockedStatic<MediaAssetFactory> maf = mockStatic(MediaAssetFactory.class);
            MockedStatic<Encounter> encs = mockStatic(Encounter.class)) {
            encs.when(() -> Encounter.findAllShowing(any(), any()))
                .thenReturn(java.util.List.of(mock(Encounter.class)));
            maf.when(() -> MediaAssetFactory.load(anyInt(), any(Shepherd.class)))
                .thenReturn(mock(MediaAsset.class));
            ApiException ex = assertThrows(ApiException.class,
                () -> Annotation.createFromApi(payload, new ArrayList<File>(), sh));
            assertEquals(ApiException.ERROR_RETURN_CODE_FORBIDDEN,
                ex.getErrors().getJSONObject(0).getString("code"));
            assertEquals("user cannot modify this encounter", ex.getMessage());
        }
        verify(pm, never()).makePersistent(any());
    }
}
