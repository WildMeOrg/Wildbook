package org.ecocean.api.patch;

import javax.jdo.PersistenceManager;

import org.ecocean.Annotation;
import org.ecocean.api.ApiException;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.media.MediaAsset;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.User;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class EncounterPatchValidatorTest {
    Shepherd mockShepherd;
    PersistenceManager mockPM;
    Encounter mockEnc;
    User mockUser;
    java.util.HashMap<Integer, String> savedNamesCache;

    @SuppressWarnings("unchecked")
    private java.util.HashMap<Integer, String> namesCache()
    throws Exception {
        java.lang.reflect.Field f = MarkedIndividual.class.getDeclaredField("NAMES_CACHE");

        f.setAccessible(true);
        return (java.util.HashMap<Integer, String>)f.get(null);
    }

    @BeforeEach void setUp()
    throws Exception {
        mockShepherd = mock(Shepherd.class);
        mockPM = mock(PersistenceManager.class);
        mockEnc = mock(Encounter.class);
        mockUser = mock(User.class);
        when(mockShepherd.getPM()).thenReturn(mockPM);
        when(mockEnc.getGenus()).thenReturn("Carcharodon");
        when(mockEnc.getSpecificEpithet()).thenReturn("carcharias");
        // real addName() during the create path touches the global names cache
        savedNamesCache = new java.util.HashMap<Integer, String>(namesCache());
    }

    @org.junit.jupiter.api.AfterEach void tearDown()
    throws Exception {
        namesCache().clear();
        namesCache().putAll(savedNamesCache);
    }

    private JSONObject individualIdPatch(Object value) {
        JSONObject patch = new JSONObject();

        patch.put("op", "replace");
        patch.put("path", "individualId");
        patch.put("value", value);
        return patch;
    }

    private JSONObject newIndividualNamePatch(String name) {
        JSONObject value = new JSONObject();

        value.put("type", "name");
        value.put("value", name);
        return individualIdPatch(value);
    }

    @Test void typedNameAttachesExistingIndividual()
    throws ApiException {
        MarkedIndividual existing = mock(MarkedIndividual.class);

        when(existing.getId()).thenReturn("11111111-2222-3333-4444-555555555555");
        when(existing.canUserView(mockUser, mockShepherd)).thenReturn(true);
        // no PK match for the human-readable name
        when(mockShepherd.getMarkedIndividual("GNS-2620")).thenReturn(null);
        try (MockedStatic<MarkedIndividual> mockedIndiv = mockStatic(MarkedIndividual.class, CALLS_REAL_METHODS)) {
            mockedIndiv.when(() -> MarkedIndividual.findByExactName(mockShepherd, "GNS-2620",
                "Carcharodon", "carcharias")).thenReturn(
                new ArrayList<>(Arrays.asList(existing)));
            JSONObject res = EncounterPatchValidator.applyPatch(mockEnc,
                individualIdPatch("GNS-2620"), mockUser, mockShepherd);
            // the *existing* individual must be attached...
            verify(mockEnc).applyPatchOp(eq("individualId"), same(existing), eq("replace"));
            // ...no new individual persisted...
            verify(mockPM, never()).makePersistent(any(MarkedIndividual.class));
            // ...and the resolved id is reported so clients can chain by uuid
            assertEquals("11111111-2222-3333-4444-555555555555", res.optString("individualId"));
        }
    }

    @Test void ambiguousNameThrowsConflict() {
        MarkedIndividual one = mock(MarkedIndividual.class);
        MarkedIndividual two = mock(MarkedIndividual.class);

        when(mockShepherd.getMarkedIndividual("GNS-2620")).thenReturn(null);
        try (MockedStatic<MarkedIndividual> mockedIndiv = mockStatic(MarkedIndividual.class, CALLS_REAL_METHODS)) {
            mockedIndiv.when(() -> MarkedIndividual.findByExactName(any(Shepherd.class),
                anyString(), any(), any())).thenReturn(
                new ArrayList<>(Arrays.asList(one, two)));
            assertThrows(ApiException.class, () -> {
                EncounterPatchValidator.applyPatch(mockEnc, individualIdPatch("GNS-2620"),
                    mockUser, mockShepherd);
            });
            verify(mockPM, never()).makePersistent(any(MarkedIndividual.class));
        }
    }

    @Test void unknownNameCreatesNewIndividual()
    throws ApiException {
        when(mockShepherd.getMarkedIndividual("GNS-9999")).thenReturn(null);
        try (MockedStatic<MarkedIndividual> mockedIndiv = mockStatic(MarkedIndividual.class, CALLS_REAL_METHODS)) {
            mockedIndiv.when(() -> MarkedIndividual.findByExactName(any(Shepherd.class),
                anyString(), any(), any())).thenReturn(new ArrayList<MarkedIndividual>());
            JSONObject res = EncounterPatchValidator.applyPatch(mockEnc,
                individualIdPatch("GNS-9999"), mockUser, mockShepherd);
            ArgumentCaptor<Object> persisted = ArgumentCaptor.forClass(Object.class);
            verify(mockPM).makePersistent(persisted.capture());
            assertTrue(persisted.getValue() instanceof MarkedIndividual);
            MarkedIndividual created = (MarkedIndividual)persisted.getValue();
            assertTrue(created.hasName("GNS-9999"));
            assertNotNull(res.optString("individualId", null));
        }
    }

    @Test void semicolonNameRejected() {
        when(mockShepherd.getMarkedIndividual("GNS;2620")).thenReturn(null);
        try (MockedStatic<MarkedIndividual> mockedIndiv = mockStatic(MarkedIndividual.class,
            CALLS_REAL_METHODS)) {
            assertThrows(ApiException.class, () -> {
                EncounterPatchValidator.applyPatch(mockEnc, individualIdPatch("GNS;2620"),
                    mockUser, mockShepherd);
            });
            mockedIndiv.verify(() -> MarkedIndividual.findByExactName(any(Shepherd.class),
                anyString(), any(), any()), never());
            verify(mockPM, never()).makePersistent(any(MarkedIndividual.class));
        }
    }

    @Test void pkMatchSkipsNameLookup()
    throws ApiException {
        MarkedIndividual existing = mock(MarkedIndividual.class);

        when(existing.getId()).thenReturn("aaaa1111-2222-3333-4444-555555555555");
        when(existing.canUserView(mockUser, mockShepherd)).thenReturn(true);
        when(mockShepherd.getMarkedIndividual("aaaa1111-2222-3333-4444-555555555555")).thenReturn(
            existing);
        try (MockedStatic<MarkedIndividual> mockedIndiv = mockStatic(MarkedIndividual.class, CALLS_REAL_METHODS)) {
            EncounterPatchValidator.applyPatch(mockEnc,
                individualIdPatch("aaaa1111-2222-3333-4444-555555555555"), mockUser, mockShepherd);
            mockedIndiv.verify(() -> MarkedIndividual.findByExactName(any(Shepherd.class),
                anyString(), any(), any()), never());
            verify(mockEnc).applyPatchOp(eq("individualId"), same(existing), eq("replace"));
            verify(mockPM, never()).makePersistent(any(MarkedIndividual.class));
        }
    }

    @Test void newNameRejectsNameInUse()
    throws ApiException {
        MarkedIndividual existing = mock(MarkedIndividual.class);

        when(mockShepherd.getMarkedIndividual("GNS-2620")).thenReturn(null);
        try (MockedStatic<MarkedIndividual> mockedIndiv = mockStatic(MarkedIndividual.class,
                CALLS_REAL_METHODS)) {
            mockedIndiv.when(() -> MarkedIndividual.findByExactName(mockShepherd, "GNS-2620",
                "Carcharodon", "carcharias")).thenReturn(new ArrayList<>(Arrays.asList(existing)));
            ApiException ex = assertThrows(ApiException.class, () -> {
                EncounterPatchValidator.applyPatch(mockEnc, newIndividualNamePatch("GNS-2620"),
                mockUser, mockShepherd);
            });
            assertEquals(ApiException.ERROR_RETURN_CODE_DUPLICATE,
                ex.getErrors().getJSONObject(0).getString("code"));
            verify(mockEnc, never()).applyPatchOp(anyString(), any(), anyString());
            verify(mockPM, never()).makePersistent(any(MarkedIndividual.class));
        }
    }

    @Test void newNameRejectsIdInUse()
    throws ApiException {
        MarkedIndividual existing = mock(MarkedIndividual.class);

        when(mockShepherd.getMarkedIndividual("aaaa1111-2222-3333-4444-555555555555")).thenReturn(
            existing);
        try (MockedStatic<MarkedIndividual> mockedIndiv = mockStatic(MarkedIndividual.class,
                CALLS_REAL_METHODS)) {
            ApiException ex = assertThrows(ApiException.class, () -> {
                EncounterPatchValidator.applyPatch(mockEnc,
                newIndividualNamePatch("aaaa1111-2222-3333-4444-555555555555"), mockUser,
                mockShepherd);
            });
            assertEquals(ApiException.ERROR_RETURN_CODE_DUPLICATE,
                ex.getErrors().getJSONObject(0).getString("code"));
            verify(mockPM, never()).makePersistent(any(MarkedIndividual.class));
        }
    }

    @Test void newNameCreatesIndividual()
    throws ApiException {
        when(mockShepherd.getMarkedIndividual("GNS-9999")).thenReturn(null);
        try (MockedStatic<MarkedIndividual> mockedIndiv = mockStatic(MarkedIndividual.class,
                CALLS_REAL_METHODS)) {
            mockedIndiv.when(() -> MarkedIndividual.findByExactName(any(Shepherd.class),
                anyString(), any(), any())).thenReturn(new ArrayList<MarkedIndividual>());
            JSONObject res = EncounterPatchValidator.applyPatch(mockEnc,
                newIndividualNamePatch(" GNS-9999 "), mockUser, mockShepherd);
            ArgumentCaptor<Object> persisted = ArgumentCaptor.forClass(Object.class);
            verify(mockPM).makePersistent(persisted.capture());
            MarkedIndividual created = (MarkedIndividual)persisted.getValue();
            assertTrue(created.hasName("GNS-9999"));
            assertNotNull(res.optString("individualId", null));
        }
    }

    @Test void newNameRequiresValue()
    throws ApiException {
        try (MockedStatic<MarkedIndividual> mockedIndiv = mockStatic(MarkedIndividual.class,
                CALLS_REAL_METHODS)) {
            assertThrows(ApiException.class, () -> {
                EncounterPatchValidator.applyPatch(mockEnc, newIndividualNamePatch("  "), mockUser,
                mockShepherd);
            });
            verify(mockPM, never()).makePersistent(any(MarkedIndividual.class));
        }
    }

    private JSONObject removeAnnotationPatch(String annId) {
        JSONObject patch = new JSONObject();

        patch.put("op", "remove");
        patch.put("path", "annotations");
        patch.put("value", annId);
        return patch;
    }

    // mockEnc holds onAsset on ma; removing an annotation takes it out of that list, as the
    // real prepareForDeletion() does, so a check made before the removal sees the wrong state
    private Annotation annotationToRemove(String annId, MediaAsset ma, List<Annotation> onAsset) {
        Annotation removed = mock(Annotation.class);

        onAsset.add(removed);
        when(mockEnc.getAnnotation(annId)).thenReturn(removed);
        when(removed.getMediaAsset()).thenReturn(ma);
        when(mockEnc.getAnnotations(ma)).thenAnswer(inv -> new ArrayList<Annotation>(onAsset));
        doAnswer(inv -> {
            onAsset.remove(removed);
            return null;
        }).when(removed).prepareForDeletion(mockShepherd, mockEnc);
        return removed;
    }

    // the photo still has another annotation on this encounter, so it stays attached
    // without a whole-image placeholder
    @Test void removingOneOfSeveralAnnotationsOnAPhotoAddsNoPlaceholder()
    throws Exception {
        MediaAsset ma = mock(MediaAsset.class);
        List<Annotation> onAsset = new ArrayList<Annotation>();

        onAsset.add(mock(Annotation.class));
        Annotation removed = annotationToRemove("ann-1", ma, onAsset);

        EncounterPatchValidator.applyPatch(mockEnc, removeAnnotationPatch("ann-1"), mockUser,
            mockShepherd);

        verify(mockEnc, never()).addAnnotation(any(Annotation.class));
        verify(mockPM).deletePersistent(removed);
    }

    // the last annotation linking the photo to the encounter: the placeholder keeps the photo
    @Test void removingTheLastAnnotationOnAPhotoAddsAPlaceholder()
    throws Exception {
        MediaAsset ma = mock(MediaAsset.class);
        Annotation removed = annotationToRemove("ann-1", ma, new ArrayList<Annotation>());

        EncounterPatchValidator.applyPatch(mockEnc, removeAnnotationPatch("ann-1"), mockUser,
            mockShepherd);

        verify(mockEnc).addAnnotation(any(Annotation.class));
        verify(mockPM).deletePersistent(removed);
    }

    @Test void existingIndividualTheUserCannotSeeIsRefused()
    throws ApiException {
        MarkedIndividual hidden = mock(MarkedIndividual.class);

        when(mockShepherd.getMarkedIndividual("hidden-id")).thenReturn(hidden);
        when(hidden.canUserView(mockUser, mockShepherd)).thenReturn(false);
        ApiException ex = assertThrows(ApiException.class, () -> {
            EncounterPatchValidator.applyPatch(mockEnc, individualIdPatch("hidden-id"), mockUser,
                mockShepherd);
        });
        assertEquals(ApiException.ERROR_RETURN_CODE_FORBIDDEN,
            ex.getErrors().getJSONObject(0).getString("code"));
        assertEquals("user cannot modify this individual", ex.getMessage());
        verify(mockEnc, never()).applyPatchOp(eq("individualId"), any(), anyString());
    }

    @Test void existingIndividualFoundByNameTheUserCannotSeeIsRefused()
    throws ApiException {
        MarkedIndividual hidden = mock(MarkedIndividual.class);

        when(mockShepherd.getMarkedIndividual("GNS-2620")).thenReturn(null);
        when(hidden.canUserView(mockUser, mockShepherd)).thenReturn(false);
        try (MockedStatic<MarkedIndividual> mockedIndiv = mockStatic(MarkedIndividual.class,
            CALLS_REAL_METHODS)) {
            mockedIndiv.when(() -> MarkedIndividual.findByExactName(mockShepherd, "GNS-2620",
                "Carcharodon", "carcharias")).thenReturn(new ArrayList<>(Arrays.asList(hidden)));
            assertThrows(ApiException.class, () -> {
                EncounterPatchValidator.applyPatch(mockEnc, individualIdPatch("GNS-2620"),
                    mockUser, mockShepherd);
            });
            verify(mockEnc, never()).applyPatchOp(eq("individualId"), any(), anyString());
        }
    }
}
