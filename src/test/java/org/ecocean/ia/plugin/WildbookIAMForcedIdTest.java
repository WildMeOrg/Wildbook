package org.ecocean.ia.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.ecocean.Annotation;
import org.ecocean.RestClient;
import org.ecocean.cache.QueryCacheFactory;
import org.ecocean.ia.IA;
import org.ecocean.ia.plugin.WildbookIAM.WbiaRegisterOutcome;
import org.ecocean.ia.plugin.WildbookIAM.WbiaRegisterRequest;
import org.ecocean.identity.IBEISIA;
import org.ecocean.media.MediaAsset;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.stubbing.Answer;

/** Spec §4.2.5: the poller and the identify-time registration force the same identifier end to end. */
class WildbookIAMForcedIdTest {

    static final String ANN_ID = "11111111-1111-1111-1111-111111111111";
    static final String ACM_ID = "22222222-2222-2222-2222-222222222222";
    static final String MA_ACM = "33333333-3333-3333-3333-333333333333";

    static WbiaRegisterRequest dto(String annotationId, String acmId) {
        return new WbiaRegisterRequest(annotationId, acmId, MA_ACM, new int[] { 1, 2, 3, 4 },
            0.0d, "guitarfish", "____", "https://x/img.jpg", null, null, null);
    }

    static JSONObject echo(String uuid) {
        return new JSONObject().put("status", new JSONObject().put("success", true))
            .put("response", new JSONArray().put(WildbookIAM.toFancyUUID(uuid)));
    }

    // every RestClient.post made inside withWbia (reset per call)
    static final List<URL> POST_URLS = new ArrayList<URL>();
    static final List<JSONObject> POST_BODIES = new ArrayList<JSONObject>();

    interface Body { void run() throws Exception; }

    static Answer<JSONObject> reply(final JSONObject r) {
        return inv -> r;
    }

    // IA.getProperty answers the two WBIA endpoints (plain mock); WildbookIAM is a PARTIAL static
    // mock through a custom Answer (the two id-list fetches are answered, everything else —
    // toFancyUUID, buildForcedRequestMap, validateForcedResponse, validMediaAsset — runs real);
    // RestClient.post is answered by `post`; the query cache is a plain mock.
    static void withWbia(List<String> knownAnnots, List<String> knownImages, Answer<JSONObject> post, Body body)
    throws Exception {
        POST_URLS.clear();
        POST_BODIES.clear();
        try (MockedStatic<IA> ia = mockStatic(IA.class);
             MockedStatic<WildbookIAM> iam = mockStatic(WildbookIAM.class, inv -> {
                 String m = inv.getMethod().getName();
                 if (m.equals("iaAnnotationIdsStrict")) return knownAnnots;
                 if (m.equals("iaImageIdsStrict")) return knownImages;
                 return inv.callRealMethod();
             });
             MockedStatic<RestClient> rest = mockStatic(RestClient.class);
             MockedStatic<QueryCacheFactory> qc = mockStatic(QueryCacheFactory.class)) {
            ia.when(() -> IA.getProperty(anyString(), eq("IBEISIARestUrlAddAnnotations"))).thenReturn("http://wbia/api/annot/json/");
            ia.when(() -> IA.getProperty(anyString(), eq("IBEISIARestUrlAddImages"))).thenReturn("http://wbia/api/image/json/");
            rest.when(() -> RestClient.post(any(URL.class), any(JSONObject.class))).thenAnswer(inv -> {
                POST_URLS.add(inv.getArgument(0));
                POST_BODIES.add(inv.getArgument(1));
                return post.answer(inv);
            });
            body.run();
        }
    }

    @Test void forcedIdIsTheAcmIdWhenPresentElseTheAnnotationId() {
        assertEquals(ACM_ID, dto(ANN_ID, ACM_ID).forcedId);
        assertEquals(ANN_ID, dto(ANN_ID, null).forcedId);
        assertEquals(ANN_ID, dto(ANN_ID, "  ").forcedId);
    }

    @Test void presenceIsCheckedOnTheForcedIdOnly() throws Exception {
        WildbookIAM plugin = new WildbookIAM("context0");
        // present under the acmId: already registered, no POST
        withWbia(Arrays.asList(ACM_ID), Arrays.asList(MA_ACM), reply(echo(ACM_ID)), () -> {
            assertEquals(WbiaRegisterOutcome.REGISTERED_ALREADY_PRESENT, plugin.registerOneByDto(dto(ANN_ID, ACM_ID)));
            assertEquals(0, POST_BODIES.size(), "already present: no POST");
        });
        // present only under the annotation id: NOT evidence the acmId is registered -> POST the acmId
        withWbia(Arrays.asList(ANN_ID), Arrays.asList(MA_ACM), reply(echo(ACM_ID)), () -> {
            assertEquals(WbiaRegisterOutcome.REGISTERED_OK, plugin.registerOneByDto(dto(ANN_ID, ACM_ID)));
        });
    }

    @Test void postBodyCarriesTheAcmIdAndAMismatchedEchoIsRejected() throws Exception {
        WildbookIAM plugin = new WildbookIAM("context0");
        final JSONObject[] captured = new JSONObject[1];
        withWbia(new ArrayList<String>(), Arrays.asList(MA_ACM), inv -> {
            captured[0] = inv.getArgument(1);
            return echo(ANN_ID);   // WBIA echoes the wrong id
        }, () -> {
            assertEquals(WbiaRegisterOutcome.RESPONSE_BAD, plugin.registerOneByDto(dto(ANN_ID, ACM_ID)));
            JSONObject sent = captured[0].getJSONArray("annot_uuid_list").getJSONObject(0);
            assertEquals(ACM_ID, WildbookIAM.fromFancyUUID(sent));
        });
        withWbia(new ArrayList<String>(), Arrays.asList(MA_ACM), reply(echo(ACM_ID)), () -> {
            assertEquals(WbiaRegisterOutcome.REGISTERED_OK, plugin.registerOneByDto(dto(ANN_ID, ACM_ID)));
        });
    }

    // ---- wbiaEligibilityReason ----

    static MediaAsset validAsset() throws Exception {
        MediaAsset ma = mock(MediaAsset.class);
        when(ma.getAcmId()).thenReturn(MA_ACM);
        when(ma.isMimeTypeMajor("image")).thenReturn(true);
        when(ma.getWidth()).thenReturn(100.0);
        when(ma.getHeight()).thenReturn(100.0);
        when(ma.webURL()).thenReturn(new URL("http://x/img.jpg"));
        when(ma.isValidImageForIA()).thenReturn(null);
        return ma;
    }

    static Annotation validAnnotation(MediaAsset ma) {
        Annotation ann = mock(Annotation.class);
        when(ann.getId()).thenReturn(ANN_ID);
        when(ann.getAcmId()).thenReturn(ACM_ID);
        when(ann.getMediaAsset()).thenReturn(ma);
        return ann;
    }

    @Test void eligibilityReasonIsNullForAWellFormedPendingAnnotation() throws Exception {
        MediaAsset ma = validAsset();
        Annotation ann = validAnnotation(ma);
        try (MockedStatic<IBEISIA> ibeis = mockStatic(IBEISIA.class)) {
            ibeis.when(() -> IBEISIA.validForIdentification(any(Annotation.class))).thenReturn(true);
            assertNull(WildbookIAM.wbiaEligibilityReason(ann));
        }
    }

    @Test void eligibilityReasonNamesEachFailure() throws Exception {
        assertEquals("null annotation", WildbookIAM.wbiaEligibilityReason(null));
        Annotation noAsset = mock(Annotation.class);
        when(noAsset.getId()).thenReturn(ANN_ID);
        assertEquals("missing media asset", WildbookIAM.wbiaEligibilityReason(noAsset));

        try (MockedStatic<IBEISIA> ibeis = mockStatic(IBEISIA.class)) {
            ibeis.when(() -> IBEISIA.validForIdentification(any(Annotation.class))).thenReturn(false);
            assertTrue(WildbookIAM.wbiaEligibilityReason(validAnnotation(validAsset())).startsWith("validForIdentification"));
            ibeis.when(() -> IBEISIA.validForIdentification(any(Annotation.class))).thenReturn(true);

            MediaAsset corrupt = validAsset();
            when(corrupt.isValidImageForIA()).thenReturn(Boolean.FALSE);
            assertTrue(WildbookIAM.wbiaEligibilityReason(validAnnotation(corrupt)).startsWith("MediaAsset.isValidImageForIA"));

            MediaAsset notImage = validAsset();
            when(notImage.isMimeTypeMajor("image")).thenReturn(false);
            assertTrue(WildbookIAM.wbiaEligibilityReason(validAnnotation(notImage)).startsWith("MediaAsset failed validMediaAsset"));

            Annotation noAcmAnn = validAnnotation(validAsset());
            when(noAcmAnn.getAcmId()).thenReturn(null);
            assertNull(WildbookIAM.wbiaEligibilityReason(noAcmAnn), "blank acmId falls back to the uuid id");

            Annotation badAcm = validAnnotation(validAsset());
            when(badAcm.getAcmId()).thenReturn("not-a-uuid");
            assertTrue(WildbookIAM.wbiaEligibilityReason(badAcm).startsWith("annotation forced id"));

            MediaAsset noAcm = validAsset();
            when(noAcm.getAcmId()).thenReturn(null);
            assertTrue(WildbookIAM.wbiaEligibilityReason(validAnnotation(noAcm)).startsWith("media asset acmId"));
        }
    }

    // ---- registerImageForced ----

    @Test void registerImageForcedSucceedsWhenPresentOrWhenWbiaEchoesTheAcmId() throws Exception {
        WildbookIAM plugin = new WildbookIAM("context0");
        MediaAsset ma = validAsset();
        when(ma.getUUID()).thenReturn("44444444-4444-4444-4444-444444444444");
        withWbia(new ArrayList<String>(), Arrays.asList(MA_ACM), reply(null), () -> {
            assertTrue(plugin.registerImageForced(ma), "already present: no POST needed");
            assertEquals(0, POST_BODIES.size(), "already present: no POST");
        });
        withWbia(new ArrayList<String>(), new ArrayList<String>(), reply(echo(MA_ACM)), () -> {
            assertTrue(plugin.registerImageForced(ma));
            assertEquals(1, POST_BODIES.size());
            assertTrue(POST_URLS.get(0).getPath().contains("/api/image/json/"));
            assertEquals(MA_ACM, WildbookIAM.fromFancyUUID(
                POST_BODIES.get(0).getJSONArray("image_uuid_list").getJSONObject(0)));
        });
        withWbia(new ArrayList<String>(), new ArrayList<String>(), reply(echo(ACM_ID)), () -> {
            assertFalse(plugin.registerImageForced(ma), "a mismatched echo is a failure");
        });
        MediaAsset noAcm = validAsset();
        when(noAcm.getAcmId()).thenReturn(null);
        assertFalse(plugin.registerImageForced(noAcm));
        assertFalse(plugin.registerImageForced(null));
    }

    // ---- sendMediaAssets batches (issue #1713) ----

    static List<Integer> postedBatchSizes() {
        List<Integer> sizes = new ArrayList<Integer>();
        for (JSONObject body : POST_BODIES) sizes.add(body.getJSONArray("image_uuid_list").length());
        return sizes;
    }

    @Test void skippedLastAssetDoesNotLoseTheAssetsQueuedBeforeIt() throws Exception {
        WildbookIAM plugin = new WildbookIAM("context0") {
            @Override public List<String> iaImageIds() { return Arrays.asList(ACM_ID); }
        };
        MediaAsset corrupt = validAsset();
        when(corrupt.isValidImageForIA()).thenReturn(Boolean.FALSE);
        MediaAsset notImage = validAsset();
        when(notImage.isMimeTypeMajor("image")).thenReturn(false);
        MediaAsset known = validAsset();
        when(known.getAcmId()).thenReturn(ACM_ID);
        for (MediaAsset last : Arrays.asList(corrupt, notImage, known)) {
            MediaAsset good = validAsset();
            when(good.getAcmId()).thenReturn(null);
            when(good.getUUID()).thenReturn(ANN_ID);
            withWbia(null, null, reply(echo(MA_ACM)), () -> {
                JSONObject rtn = plugin.sendMediaAssets(new ArrayList<MediaAsset>(Arrays.asList(good, last)), true);
                assertEquals(Arrays.asList(1), postedBatchSizes());
                assertEquals(ANN_ID, WildbookIAM.fromFancyUUID(
                    POST_BODIES.get(0).getJSONArray("image_uuid_list").getJSONObject(0)));
                verify(good).setAcmId(MA_ACM);
                assertEquals(1, rtn.getJSONArray("batchResults").length());
            });
        }
    }

    @Test void otherBatchBoundariesAreUnchanged() throws Exception {
        WildbookIAM plugin = new WildbookIAM("context0");
        MediaAsset good = validAsset();
        MediaAsset corrupt = validAsset();
        when(corrupt.isValidImageForIA()).thenReturn(Boolean.FALSE);
        // the first batch ends at index 30, so it holds 31
        ArrayList<MediaAsset> full = new ArrayList<MediaAsset>(Collections.nCopies(31, good));
        ArrayList<MediaAsset> two = new ArrayList<MediaAsset>(Collections.nCopies(32, good));
        ArrayList<MediaAsset> fullThenCorrupt = new ArrayList<MediaAsset>(full);
        fullThenCorrupt.add(corrupt);
        ArrayList<MediaAsset> corruptAtBoundary = new ArrayList<MediaAsset>(two);
        corruptAtBoundary.set(30, corrupt);
        withWbia(null, null, reply(echo(MA_ACM)), () -> {
            plugin.sendMediaAssets(full, false);
            assertEquals(Arrays.asList(31), postedBatchSizes());
            POST_BODIES.clear();
            plugin.sendMediaAssets(two, false);
            assertEquals(Arrays.asList(31, 1), postedBatchSizes());
            POST_BODIES.clear();
            plugin.sendMediaAssets(fullThenCorrupt, false);
            assertEquals(Arrays.asList(31), postedBatchSizes(), "nothing queued after the full batch: no empty POST");
            POST_BODIES.clear();
            plugin.sendMediaAssets(corruptAtBoundary, false);
            assertEquals(Arrays.asList(31), postedBatchSizes());
            POST_BODIES.clear();
            JSONObject rtn = plugin.sendMediaAssets(new ArrayList<MediaAsset>(Arrays.asList(corrupt)), false);
            assertTrue(POST_BODIES.isEmpty());
            assertEquals(0, rtn.getJSONArray("batchResults").length());
        });
    }
}
