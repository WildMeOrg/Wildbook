package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import javax.servlet.http.HttpServletRequest;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.User;
import org.ecocean.genetics.MitochondrialDNAAnalysis;
import org.ecocean.genetics.TissueSample;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.social.Relationship;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

class IndividualDetailTest {
    private final MarkedIndividual animal = new MarkedIndividual();
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final Shepherd db = mock(Shepherd.class);
    private final User viewer = mock(User.class);

    private IndividualAccess access() {
        when(viewer.getUsername()).thenReturn("owner");
        when(request.isUserInRole("researcher")).thenReturn(true);
        return new IndividualAccess(request, db, viewer);
    }

    @Test void annotationsRequireValidNontrivialDimensionsAndKeepTheRotation() {
        JSONObject box = new JSONObject().put("x", 15).put("y", 5)
            .put("width", 70).put("height", 120).put("theta", Math.PI / 2);
        assertNotNull(IndividualMedia.box(box, 200, 100));
        assertEquals(Math.PI / 2, IndividualMedia.box(box, 100, 200).getDouble("theta"));
        assertNotNull(IndividualMedia.box(box.put("x", -1), 100, 200));
        assertNull(IndividualMedia.box(box.put("x", -500), 100, 200));
        assertNotNull(IndividualMedia.box(box.put("x", 450).put("y", -50)
            .put("width", 100).put("height", 600), 1000, 500));
        assertNull(IndividualMedia.box(new JSONObject().put("width", 100).put("height", 200), 100, 200));
        assertTrue(IndividualMedia.plainTag("Fluke"));
        for (String invalid : List.of("profilephoto", "NoProfilePhoto", "Right Side", "<html>", "A\nB"))
            assertFalse(IndividualMedia.plainTag(invalid));
    }

    @Test void partialEditorsCannotRemoveNotesThatAreHiddenFromThem() {
        Relationship tie = new Relationship();
        assertTrue(IndividualNetwork.canRemove(tie, false));
        tie.setRelatedComments("Research notes");
        assertFalse(IndividualNetwork.canRemove(tie, false));
        assertTrue(IndividualNetwork.canRemove(tie, true));
    }

    @Test void removalStopsIfTheRelationshipDisappearsOrChangesPartnerAfterLookup() {
        when(request.isUserInRole("admin")).thenReturn(true);
        IndividualAccess access = access();
        MarkedIndividual peer = new MarkedIndividual();
        Relationship tie = new Relationship("family", animal, peer);
        var pm = mock(javax.jdo.PersistenceManager.class);
        when(db.getPM()).thenReturn(pm);
        when(db.getMarkedIndividual(peer.getId())).thenReturn(peer);
        when(db.getAllRelationshipsReferencing(animal)).thenReturn(List.of(tie));
        JSONObject remove = new JSONObject().put("remove", true)
            .put("relationshipId", "1").put("partnerId", peer.getId());
        try (var ids = mockStatic(MarkedIndividualInfo.class);
            var locks = mockStatic(RelationshipPermissions.class)) {
            ids.when(() -> MarkedIndividualInfo.relationshipDatastoreId(tie)).thenReturn("1");
            locks.when(() -> RelationshipPermissions.lockAndRefresh(db, tie))
                .thenThrow(new javax.jdo.JDOObjectNotFoundException())
                .thenAnswer(call -> { tie.setIndividual2(new MarkedIndividual()); return null; });
            assertEquals(404, IndividualNetwork.relationship(animal, remove, access).getInt("statusCode"));
            assertEquals(409, IndividualNetwork.relationship(animal, remove, access).getInt("statusCode"));
            verify(pm, never()).deletePersistent(tie);
        }
    }

    @Test void uploadAndConcurrentCommentBothSurvive(@TempDir Path dir) throws Exception {
        concurrentUpload("comment", dir);
    }

    @Test void differentFilenamesSurviveConcurrentUploads(@TempDir Path dir) throws Exception {
        concurrentUpload("different", dir);
    }

    @Test void noUploadOverwritesAConcurrentFile(@TempDir Path dir) throws Exception {
        concurrentUpload("duplicate", dir);
    }

    @Test void revokingAccessDuringUploadPreventsTheWrite(@TempDir Path dir) throws Exception {
        concurrentUpload("denied", dir);
    }

    private void concurrentUpload(String change, Path dir) throws Exception {
        access();
        when(request.getHeader("X-Requested-With")).thenReturn("XMLHttpRequest");
        when(request.isUserInRole("admin")).thenReturn(true);
        var response = mock(javax.servlet.http.HttpServletResponse.class);
        var body = new java.io.StringWriter();
        when(response.getWriter()).thenReturn(new java.io.PrintWriter(body));
        var pm = mock(javax.jdo.PersistenceManager.class);
        var lock = mock(javax.jdo.Query.class);
        when(pm.newQuery("javax.jdo.query.SQL", IndividualDetail.LOCK)).thenReturn(lock);
        animal.setId("slow");
        var id = mock(com.oreilly.servlet.multipart.ParamPart.class);
        when(id.isParam()).thenReturn(true);
        when(id.getName()).thenReturn("individual");
        when(id.getStringValue()).thenReturn("slow");
        var version = mock(com.oreilly.servlet.multipart.ParamPart.class);
        when(version.isParam()).thenReturn(true);
        when(version.getName()).thenReturn("version");
        when(version.getStringValue()).thenReturn(Long.toString(animal.getVersion()));
        var file = mock(com.oreilly.servlet.multipart.FilePart.class);
        when(file.isFile()).thenReturn(true);
        when(file.getName()).thenReturn("file");
        when(file.getFileName()).thenReturn("notes.csv");
        try (var config = mockStatic(org.ecocean.CommonConfiguration.class);
             var parser = mockConstruction(com.oreilly.servlet.multipart.MultipartParser.class,
                 (p, c) -> when(p.readNextPart()).thenReturn(id, version, file, null));
             var managers = mockConstruction(Shepherd.class, (sh, c) -> {
                 when(sh.getContext()).thenReturn("context0");
                 when(sh.getUser(request)).thenReturn(viewer);
                 when(sh.getMarkedIndividual("slow")).thenReturn(animal);
                 when(sh.getPM()).thenReturn(pm);
                 when(sh.commitDBTransactionWithStatus()).thenReturn(true);
             })) {
            config.when(() -> org.ecocean.CommonConfiguration.isCatalogEditable("context0")).thenReturn(true);
            config.when(() -> org.ecocean.CommonConfiguration.getDataDirectory(null, "context0")).thenReturn(dir.toFile());
            when(file.writeTo(any(java.io.OutputStream.class))).thenAnswer(call -> {
                assertEquals(1, managers.constructed().size());
                verify(managers.constructed().get(0)).rollbackAndClose();
                verifyNoInteractions(lock);
                if ("denied".equals(change)) when(request.isUserInRole("researcher")).thenReturn(false);
                if ("duplicate".equals(change)) animal.addDataFile("notes.csv");
                if ("different".equals(change)) animal.addDataFile("survey.csv");
                animal.addComments("Another editor saved during the upload");
                call.getArgument(0, java.io.OutputStream.class).write(42);
                return 1L;
            });
            IndividualFiles.upload(request, response);
            verify(lock).execute("slow");
            boolean saved = "comment".equals(change) || "different".equals(change);
            if ("denied".equals(change)) verify(response).setStatus(403);
            if ("duplicate".equals(change)) {
                verify(response).setStatus(409);
                assertEquals("duplicateFile", new JSONObject(body.toString()).getString("error"));
            }
            if (saved) {
                assertTrue(new JSONObject(body.toString()).getBoolean("success"));
                assertTrue(animal.getDataFiles().contains("notes.csv"));
                if ("different".equals(change)) assertTrue(animal.getDataFiles().contains("survey.csv"));
                assertTrue(animal.getComments().contains("Another editor"));
                assertFalse(animal.getComments().contains("notes.csv"));
            }
            verify(managers.constructed().get(1)).rollbackAndClose();
            try (var files = Files.list(dir.resolve("WEB-INF/individuals/slow"))) {
                assertEquals(saved ? 1 : 0, files.count());
            }
        }
    }

    @Test void twoRapidProfileEditsHaveDistinctRevisions() {
        animal.addComments("one");
        long version = animal.getVersion();
        animal.addComments("two");
        assertTrue(animal.getVersion() > version);
    }

    @Test void encounterlessAnimalIsReadableButDoesNotGrantPrivateAccess() {
        IndividualAccess access = access();
        assertTrue(access.view(animal));
        assertTrue(new IndividualAccess(request, db, null).view(animal));
        assertFalse(access.edit(animal));
        assertFalse(access.researchDetails(animal));
    }

    @Test void replacingAnUnlinkedFileRetainsTheOldCopy(@TempDir Path directory) throws Exception {
        Path first = Files.writeString(directory.resolve("target.bin"), "former");
        Path next = Files.writeString(directory.resolve("incoming.bin"), "replacement");
        IndividualFiles.install(next, first);
        assertEquals("replacement", Files.readString(first));
        try (var files = Files.list(directory)) {
            List<Path> archived = files.filter(p -> !p.equals(first)).collect(java.util.stream.Collectors.toList());
            assertEquals(1, archived.size());
            assertEquals("former", Files.readString(archived.get(0)));
        }
    }

    @Test void nameEditsKeepOrderingAndCannotOverwriteLegacyIdentifiers() {
        animal.addName("Aruna");
        animal.addName("Old name");
        JSONObject edit = new JSONObject().put("key", "*").put("value", "Morning")
            .put("oldKey", "*").put("oldValue", "Aruna");
        IndividualEditor.name(animal, edit, true);
        assertEquals(List.of("Morning", "Old name"), animal.getNamesList());
        IndividualEditor.name(animal, new JSONObject().put("key", "Default").put("value", "New"), true);
        assertEquals("New", animal.getDefaultName());
        assertEquals("Updated name", IndividualEditor.name(animal,
            new JSONObject().put("key","private-catalog").put("value","private-id"), true));
        assertThrows(IllegalArgumentException.class, () -> IndividualEditor.name(animal,
            new JSONObject().put("key", MarkedIndividual.NAMES_KEY_LEGACYINDIVIDUALID).put("value","x"), true));
        assertThrows(IllegalArgumentException.class, () -> IndividualEditor.name(animal,
            new JSONObject().put("key","Nickname").put("value","x"), false));
    }

    @Test void observationsPreserveEmbeddedPunctuationAndCheckCapacity() {
        animal.setDynamicProperties("site=a, b=c;count=1;");
        JSONObject edit = new JSONObject().put("operation", "property").put("name", "count").put("value", "0");
        IndividualAccess access = access();
        assertTrue(IndividualEditor.update(animal, edit, access, true, true).getBoolean("success"));
        assertEquals("a, b=c", IndividualDetail.properties(animal.getDynamicProperties())
            .getJSONObject(0).getString("value"));
        assertEquals("0", animal.getDynamicPropertyValue("count"));
        assertEquals(409, IndividualEditor.update(animal, edit.put("create", true), access, true, true)
            .getInt("statusCode"));
        edit.put("create", false).put("value", "x".repeat(256));
        assertEquals(400, IndividualEditor.update(animal, edit, access, true, true).getInt("statusCode"));
        assertEquals("0", animal.getDynamicPropertyValue("count"));
    }

    @Test void validatesDatesAndTaxonomyBeforeChangingProfile() {
        IndividualAccess access = access();
        JSONObject edit = new JSONObject().put("operation", "profile").put("sex", "female")
            .put("birth", "2020-02-29").put("death", "2018-06-15");
        assertThrows(IllegalArgumentException.class, () -> IndividualEditor.update(animal, edit, access, false, true));
        edit.put("death", "");
        assertTrue(IndividualEditor.update(animal, edit, access, false, true).getBoolean("success"));
        assertEquals("2020-02-29", IndividualEditor.date(animal.getTimeOfBirth()));
        assertEquals(403, IndividualEditor.update(animal, new JSONObject().put("operation","taxonomy")
            .put("taxonomy","Mobula alfredi"), access, false, true).getInt("statusCode"));
        assertNull(animal.getTaxonomyString());
    }

    @Test void partialLifeDatesRetainTheirPrecisionAndExactDatesReplaceIt() {
        IndividualAccess access = access();
        JSONObject edit = new JSONObject().put("operation", "profile").put("sex", "female")
            .put("birth", "2010-04").put("death", "2010");
        animal.setDynamicProperties("region=a, b;");
        assertTrue(IndividualEditor.update(animal, edit, access, true, true).getBoolean("success"));
        assertEquals("2010-04", IndividualEditor.lifeDate(animal, IndividualEditor.BIRTH));
        assertEquals("2010", IndividualEditor.lifeDate(animal, IndividualEditor.DEATH));
        assertEquals("2010-04-01", IndividualEditor.date(animal.getTimeOfBirth()));
        edit.put("death", "2010-03");
        assertThrows(IllegalArgumentException.class,
            () -> IndividualEditor.update(animal, edit, access, true, true));
        edit.put("birth", "2010-04-01").put("death", "");
        assertTrue(IndividualEditor.update(animal, edit, access, true, true).getBoolean("success"));
        assertEquals("2010-04-01", IndividualEditor.lifeDate(animal, IndividualEditor.BIRTH));
        assertNull(IndividualEditor.lifeDate(animal, IndividualEditor.DEATH));
        assertEquals("region=a, b;", animal.getDynamicProperties());
        animal.setDynamicProperties("verbatimBirthDate=Spring;");
        edit.put("birth", "2011");
        assertEquals("dateObservation",
            IndividualEditor.update(animal, edit, access, true, true).getString("error"));
        assertEquals("Spring", animal.getDynamicPropertyValue("verbatimBirthDate"));
        assertEquals("2010-04-01", IndividualEditor.lifeDate(animal, IndividualEditor.BIRTH));
    }

    @Test void invalidIndexCoordinatesFallBackToValidZeros() {
        Encounter enc = mock(Encounter.class);
        when(enc.getDecimalLatitudeAsDouble()).thenReturn(0.0);
        when(enc.getDecimalLongitudeAsDouble()).thenReturn(0.0);
        JSONObject doc = new JSONObject().put("locationGeoPoint", new JSONObject().put("lat",91).put("lon",200));
        JSONObject point = IndividualDetail.position(enc, doc);
        assertEquals(0, point.getDouble("lat"));
        assertEquals(0, point.getDouble("lng"));
        assertFalse(point.getBoolean("approximate"));
    }

    @Test void obsoleteSampleBackReferencesNeverProducePrivateLinks() {
        Encounter enc = mock(Encounter.class);
        when(enc.getId()).thenReturn("public-id");
        TissueSample sample = new TissueSample("obsolete-id","T1");
        sample.addGeneticAnalysis(new MitochondrialDNAAnalysis("A1","D2","obsolete-id","T1"));
        when(enc.getTissueSamples()).thenReturn(List.of(sample));
        JSONArray rows = IndividualSamples.read(List.of(enc));
        assertFalse(rows.toString().contains("obsolete-id"));
        assertEquals("D2", rows.getJSONObject(0).getJSONArray("analyses").getJSONObject(0).getString("haplotype"));
    }

    @Test void fileNamesCannotEscapeStorageOrInjectHeaders() {
        assertTrue(IndividualFiles.segment("Técnica 3.csv"));
        for (String name : List.of("..", "../t.csv", "a/b", "a\\b", "data\r\n.txt", "C:x", ""))
            assertFalse(IndividualFiles.segment(name));
    }

    @Test void clearingARelationshipCommentRemovesItsPreviousContents() {
        Relationship rel = new Relationship();
        rel.setRelatedComments("old");
        rel.setRelatedComments(null);
        assertNull(rel.getRelatedComments());
    }
}
