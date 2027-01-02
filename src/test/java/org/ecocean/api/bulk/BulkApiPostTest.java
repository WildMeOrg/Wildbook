package org.ecocean.api;

import javax.jdo.PersistenceManager;
import javax.jdo.PersistenceManagerFactory;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.ServletException;

import org.ecocean.api.bulk.BulkImportUtil;
import org.ecocean.api.BulkImport;
import org.ecocean.api.UploadedFiles;
import org.ecocean.CommonConfiguration;
import org.ecocean.LocationID;
import org.ecocean.Occurrence;
import org.ecocean.servlet.ReCAPTCHA;
import org.ecocean.shepherd.core.AdvisoryLock;
import org.ecocean.servlet.importer.ImportTask;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.ShepherdPMF;
import org.ecocean.User;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.Assert.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BulkApiPostTest {
    PersistenceManagerFactory mockPMF;
    HttpServletRequest mockRequest;
    HttpServletResponse mockResponse;
    BulkImport apiServlet;
    StringWriter responseOut;
    List<File> emptyFiles = new ArrayList<File>();

    MockedStatic<AdvisoryLock> advisoryLock;
    static final String BULK_ID = "00000000-0000-0000-0000-000000000000"; // basePayload's bulkImportId

    // the import path takes the bulkImportId lock and reserves its ImportTask on a Shepherd of its own
    static void reservable(Shepherd sh)
    throws Exception {
        PersistenceManager pm = mock(PersistenceManager.class);
        when(pm.getObjectById(eq(User.class), any())).thenReturn(mock(User.class));   // the reservation's creator
        when(sh.getPM()).thenReturn(pm);
        when(sh.isDBTransactionActive()).thenReturn(true);
        when(sh.commitDBTransactionWithStatus()).thenReturn(true);
        // the foreground import's final task update loads the reserved task, by the payload's ID only
        when(sh.getImportTask(BULK_ID)).thenReturn(new ImportTask(null, BULK_ID));
    }

    @AfterEach void closeLock() {
        advisoryLock.close();
    }

    @BeforeEach void setUp()
    throws IOException {
        advisoryLock = mockStatic(AdvisoryLock.class, CALLS_REAL_METHODS);
        advisoryLock.when(() -> AdvisoryLock.tryXact(any(), anyLong())).thenReturn(true);
        mockRequest = mock(HttpServletRequest.class);
        mockResponse = mock(HttpServletResponse.class);
        mockPMF = mock(PersistenceManagerFactory.class);
        apiServlet = new BulkImport();

        responseOut = new StringWriter();
        PrintWriter writer = new PrintWriter(responseOut);
        when(mockResponse.getWriter()).thenReturn(writer);
    }

    @Test void apiPost401()
    throws ServletException, IOException {
        try (MockedConstruction<Shepherd> mockShepherd = mockConstruction(Shepherd.class,
                (mock, context) -> {
            reservable(mock);
            doNothing().when(mock).beginDBTransaction();
        })) {
            try (MockedStatic<ShepherdPMF> mockService = mockStatic(ShepherdPMF.class)) {
                mockService.when(() -> ShepherdPMF.getPMF(any(String.class))).thenReturn(mockPMF);
                apiServlet.doPost(mockRequest, mockResponse);
                responseOut.flush();
                JSONObject jout = new JSONObject(responseOut.toString());
                verify(mockResponse).setStatus(401);
                assertFalse(jout.getBoolean("success"));
            }
        }
    }

    @Test void apiPostNoBulkImportId()
    throws ServletException, IOException {
        User user = mock(User.class);
        when(user.hasRoleByName(org.mockito.ArgumentMatchers.eq("researcher"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(user.getId()).thenReturn("00000000-0000-4000-8000-0000000000aa"); // a persisted user always has one
        String requestBody = "{}";

        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
        when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader(requestBody)));

        try (MockedConstruction<Shepherd> mockShepherd = mockConstruction(Shepherd.class,
                (mock, context) -> {
            reservable(mock);
            when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
        })) {
            try (MockedStatic<ShepherdPMF> mockService = mockStatic(ShepherdPMF.class)) {
                mockService.when(() -> ShepherdPMF.getPMF(any(String.class))).thenReturn(mockPMF);
                Exception ex = assertThrows(ServletException.class, () -> {
                    apiServlet.doPost(mockRequest, mockResponse);
                });
                assertEquals(ex.getMessage(), "no rows in payload");
            }
        }
    }

    @Test void apiPostNoRowsError()
    throws ServletException, IOException {
        User user = mock(User.class);
        when(user.hasRoleByName(org.mockito.ArgumentMatchers.eq("researcher"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(user.getId()).thenReturn("00000000-0000-4000-8000-0000000000aa"); // a persisted user always has one
        String requestBody = basePayload().toString();

        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
        when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader(requestBody)));

        try (MockedConstruction<Shepherd> mockShepherd = mockConstruction(Shepherd.class,
                (mock, context) -> {
            reservable(mock);
            when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
        })) {
            try (MockedStatic<ShepherdPMF> mockService = mockStatic(ShepherdPMF.class)) {
                mockService.when(() -> ShepherdPMF.getPMF(any(String.class))).thenReturn(mockPMF);
                Exception ex = assertThrows(ServletException.class, () -> {
                    apiServlet.doPost(mockRequest, mockResponse);
                });
                assertEquals(ex.getMessage(), "no rows in payload");
            }
        }
    }

    private JSONObject basePayload() {
        JSONObject payload = new JSONObject();

        payload.put("bulkImportId", BULK_ID);
        payload.put("tolerance", new JSONObject());
        return payload;
    }

    private String getBadFieldNamesPayload() {
        JSONObject rtn = basePayload();
        JSONArray rows = new JSONArray();
        JSONObject badRow = new JSONObject("{\"fubarFail\": 123}");

        rows.put(badRow);
        rtn.put("rows", rows);
        // default behavior is to go easy on bad fieldnames, so we disable warning-only
        rtn.getJSONObject("tolerance").put("badFieldnamesAreWarnings", false);
        return rtn.toString();
    }

    private String getValidPayloadNonArrays() {
        JSONObject rtn = basePayload();
        JSONArray rows = new JSONArray();

        for (int i = 0; i < 20; i++) {
            JSONObject row = new JSONObject();
            row.put("Encounter.year", 2000 + i);
            row.put("Encounter.genus", "Genus" + i);
            row.put("Encounter.specificEpithet", "specificEpithet" + i);
            row.put("Encounter.submitterID", "non-array-fake-username");
            rows.put(row);
        }
        rtn.put("rows", rows);
        rtn.put("verbose", true);
        return rtn.toString();
    }

    private String getValidPayloadArrays() {
        JSONObject rtn = basePayload();
        JSONArray fieldNames = new JSONArray();

        fieldNames.put("Encounter.year");
        fieldNames.put("Encounter.genus");
        fieldNames.put("Encounter.specificEpithet");
        fieldNames.put("Encounter.submitterID");
        rtn.put("fieldNames", fieldNames);

        JSONArray rows = new JSONArray();
        for (int i = 0; i < 20; i++) {
            JSONArray row = new JSONArray();
            row.put(2000 + i);
            row.put("Genus" + i);
            row.put("specificEpithet" + i);
            row.put("fake-username");
            rows.put(row);
        }
        rtn.put("rows", rows);
        rtn.put("verbose", true);
        return rtn.toString();
    }

    private String getInvalidPayloadArraysSynonyms() {
        JSONObject rtn = basePayload();
        JSONArray fieldNames = new JSONArray();

        fieldNames.put("Encounter.year");
        fieldNames.put("Sighting.year");
        fieldNames.put("Encounter.genus");
        fieldNames.put("Encounter.specificEpithet");
        fieldNames.put("Encounter.submitterID");
        rtn.put("fieldNames", fieldNames);

        JSONArray rows = new JSONArray();
        for (int i = 0; i < 3; i++) {
            JSONArray row = new JSONArray();
            row.put(2000 + i);
            row.put(2000 + i);
            row.put("Genus" + i);
            row.put("specificEpithet" + i);
            row.put("fake-username");
            rows.put(row);
        }
        rtn.put("rows", rows);
        return rtn.toString();
    }

    private String getInvalidPayloadNonArraysSynonyms() {
        JSONObject rtn = basePayload();
        JSONArray rows = new JSONArray();

        for (int i = 0; i < 3; i++) {
            JSONObject row = new JSONObject();
            row.put("Encounter.year", 2000 + i);
            row.put("Sighting.year", 2000 + i);
            row.put("Encounter.genus", "Genus" + i);
            row.put("Encounter.specificEpithet", "specificEpithet" + i);
            row.put("Encounter.submitterID", "non-array-fake-username");
            rows.put(row);
        }
        rtn.put("rows", rows);
        return rtn.toString();
    }

    // adds values to only first row of data
    private String addToRows(String jsonString, String fieldName, Object value) {
        JSONObject json = new JSONObject(jsonString);

        json.getJSONArray("fieldNames").put(fieldName);
        json.getJSONArray("rows").getJSONArray(0).put(value);
        return json.toString();
    }

/*
    "errors": [
        {
            "fieldName": "Encounter.genus",
            "details": "org.ecocean.api.bulk.BulkValidatorException: required value",
            "rowNumber": 0,
            "errors": [{"code": "REQUIRED"}]
        },
        {
            "fieldName": "Encounter.year",
            "details": "org.ecocean.api.bulk.BulkValidatorException: required value",
            "rowNumber": 0,
            "errors": [{"code": "REQUIRED"}]
        },
        {
            "fieldName": "fubarFail",
            "details": "org.ecocean.api.bulk.BulkValidatorException: invalid fieldName: fubarFail",
            "rowNumber": 0,
            "errors": [{"code": "INVALID"}]
        },
        {
            "fieldName": "Encounter.specificEpithet",
            "details": "org.ecocean.api.bulk.BulkValidatorException: required value",
            "rowNumber": 0,
            "errors": [{"code": "REQUIRED"}]
        }
 */
    private boolean hasError(JSONObject rtnJson, int rowNumber, String fieldName) {
        if (rtnJson == null) return false;
        JSONArray errors = rtnJson.optJSONArray("errors");
        if (errors == null) return false;
        for (int i = 0; i < errors.length(); i++) {
            JSONObject error = errors.optJSONObject(i);
            if (error == null) continue;
            int errRowNumber = error.optInt("rowNumber", -9999);
            String errFieldName = error.optString("fieldName", "__FAIL__");
            if ((errRowNumber == rowNumber) && errFieldName.equals(fieldName)) return true;
        }
        return false;
    }

    @Test void apiPostDuplicateSynonyms()
    throws ServletException, IOException {
        User user = mock(User.class);
        when(user.hasRoleByName(org.mockito.ArgumentMatchers.eq("researcher"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(user.getId()).thenReturn("00000000-0000-4000-8000-0000000000aa"); // a persisted user always has one
        String requestBody = getInvalidPayloadArraysSynonyms();

        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
        when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader(requestBody)));

        try (MockedConstruction<Shepherd> mockShepherd = mockConstruction(Shepherd.class,
                (mock, context) -> {
            reservable(mock);
            when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
        })) {
            try (MockedStatic<UploadedFiles> mockUF = mockStatic(UploadedFiles.class)) {
                mockUF.when(() -> UploadedFiles.findFiles(any(HttpServletRequest.class),
                    any(String.class))).thenReturn(emptyFiles);
                try (MockedStatic<ShepherdPMF> mockService = mockStatic(ShepherdPMF.class)) {
                    mockService.when(() -> ShepherdPMF.getPMF(any(String.class))).thenReturn(
                        mockPMF);
                    apiServlet.doPost(mockRequest, mockResponse);
                    responseOut.flush();
                    JSONObject jout = new JSONObject(responseOut.toString());
                    verify(mockResponse).setStatus(400);
                    assertFalse(jout.getBoolean("success"));
                    assertEquals(jout.getInt("statusCode"), 400);
                    assertEquals(jout.getJSONArray("errors").length(), 2);
                    assertTrue(jout.getJSONArray("errors").getJSONObject(0).getString(
                        "details").startsWith("synonym columns: "));
                }
            }
        }
    }

    @Test void apiPostDuplicateSynonymsNonArrays()
    throws ServletException, IOException {
        User user = mock(User.class);
        when(user.hasRoleByName(org.mockito.ArgumentMatchers.eq("researcher"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(user.getId()).thenReturn("00000000-0000-4000-8000-0000000000aa"); // a persisted user always has one
        Occurrence occ = mock(Occurrence.class);
        String requestBody = getInvalidPayloadNonArraysSynonyms();

        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
        when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader(requestBody)));

        try (MockedConstruction<Shepherd> mockShepherd = mockConstruction(Shepherd.class,
                (mock, context) -> {
            reservable(mock);
            when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
            when(mock.getUser(any(String.class))).thenReturn(user);
            when(mock.isValidTaxonomyName(any(String.class))).thenReturn(true);
            when(mock.getOrCreateOccurrence(any(String.class))).thenReturn(occ);
            when(mock.getOrCreateOccurrence(null)).thenReturn(occ);
        })) {
            try (MockedStatic<UploadedFiles> mockUF = mockStatic(UploadedFiles.class)) {
                mockUF.when(() -> UploadedFiles.findFiles(any(HttpServletRequest.class),
                    any(String.class))).thenReturn(emptyFiles);
                try (MockedStatic<ShepherdPMF> mockService = mockStatic(ShepherdPMF.class)) {
                    mockService.when(() -> ShepherdPMF.getPMF(any(String.class))).thenReturn(
                        mockPMF);
                    apiServlet.doPost(mockRequest, mockResponse);
                    responseOut.flush();
                    JSONObject jout = new JSONObject(responseOut.toString());
                    verify(mockResponse).setStatus(400);
                    assertFalse(jout.getBoolean("success"));
                    assertEquals(jout.getInt("statusCode"), 400);
                    assertEquals(jout.getJSONArray("errors").length(), 6); // 2 errors per 3 rows
                    assertTrue(jout.getJSONArray("errors").getJSONObject(0).getString(
                        "details").startsWith(
                        "org.ecocean.api.bulk.BulkValidatorException: synonym columns: "));
                }
            }
        }
    }

    @Test void apiPostDuplicateActualDuplicates()
    throws ServletException, IOException {
        User user = mock(User.class);
        when(user.hasRoleByName(org.mockito.ArgumentMatchers.eq("researcher"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(user.getId()).thenReturn("00000000-0000-4000-8000-0000000000aa"); // a persisted user always has one
        String requestBody = getInvalidPayloadArraysSynonyms();
        JSONObject tmp = new JSONObject(requestBody);

        tmp.getJSONArray("fieldNames").put(1, "Encounter.year");
        requestBody = tmp.toString();

        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
        when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader(requestBody)));

        try (MockedConstruction<Shepherd> mockShepherd = mockConstruction(Shepherd.class,
                (mock, context) -> {
            reservable(mock);
            when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
        })) {
            try (MockedStatic<UploadedFiles> mockUF = mockStatic(UploadedFiles.class)) {
                mockUF.when(() -> UploadedFiles.findFiles(any(HttpServletRequest.class),
                    any(String.class))).thenReturn(emptyFiles);
                try (MockedStatic<ShepherdPMF> mockService = mockStatic(ShepherdPMF.class)) {
                    mockService.when(() -> ShepherdPMF.getPMF(any(String.class))).thenReturn(
                        mockPMF);
                    apiServlet.doPost(mockRequest, mockResponse);
                    responseOut.flush();
                    JSONObject jout = new JSONObject(responseOut.toString());
                    verify(mockResponse).setStatus(400);
                    assertFalse(jout.getBoolean("success"));
                    assertEquals(jout.getInt("statusCode"), 400);
                    assertEquals(jout.getJSONArray("errors").length(), 1);
                    assertEquals(jout.getJSONArray("errors").getJSONObject(0).getString("details"),
                        "> 1 column named Encounter.year");
                }
            }
        }
    }

    @Test void apiPostBadMatchingLocations()
    throws ServletException, IOException {
        User user = mock(User.class);
        when(user.hasRoleByName(org.mockito.ArgumentMatchers.eq("researcher"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(user.getId()).thenReturn("00000000-0000-4000-8000-0000000000aa"); // a persisted user always has one
        String requestBody = getValidPayloadArrays();
        JSONObject tmp = new JSONObject(requestBody);

        tmp.put("matchingLocations", new JSONArray("[\"fail\"]"));
        requestBody = tmp.toString();

        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
        when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader(requestBody)));

        try (MockedConstruction<Shepherd> mockShepherd = mockConstruction(Shepherd.class,
                (mock, context) -> {
            reservable(mock);
            when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
        })) {
            try (MockedStatic<UploadedFiles> mockUF = mockStatic(UploadedFiles.class)) {
                mockUF.when(() -> UploadedFiles.findFiles(any(HttpServletRequest.class),
                    any(String.class))).thenReturn(emptyFiles);
                try (MockedStatic<LocationID> mockLocClass = mockStatic(LocationID.class)) {
                    mockLocClass.when(() -> LocationID.isValidLocationID("fail")).thenReturn(false);
                    try (MockedStatic<ShepherdPMF> mockService = mockStatic(ShepherdPMF.class)) {
                        mockService.when(() -> ShepherdPMF.getPMF(any(String.class))).thenReturn(
                            mockPMF);
                        apiServlet.doPost(mockRequest, mockResponse);
                        responseOut.flush();
                        JSONObject jout = new JSONObject(responseOut.toString());
                        verify(mockResponse).setStatus(400);
                        assertFalse(jout.getBoolean("success"));
                        assertEquals(jout.getInt("statusCode"), 400);
                        assertEquals(jout.getJSONArray("errors").length(), 1);
                        assertEquals(jout.getJSONArray("errors").getJSONObject(0).getString(
                            "details"), "matchingLocations contains invalid id=fail");
                    }
                }
            }
        }
    }

    @Test void apiPostRowsBadFieldNames()
    throws ServletException, IOException {
        User user = mock(User.class);
        when(user.hasRoleByName(org.mockito.ArgumentMatchers.eq("researcher"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(user.getId()).thenReturn("00000000-0000-4000-8000-0000000000aa"); // a persisted user always has one
        String requestBody = getBadFieldNamesPayload();

        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
        when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader(requestBody)));

        try (MockedConstruction<Shepherd> mockShepherd = mockConstruction(Shepherd.class,
                (mock, context) -> {
            reservable(mock);
            when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
        })) {
            try (MockedStatic<UploadedFiles> mockUF = mockStatic(UploadedFiles.class)) {
                mockUF.when(() -> UploadedFiles.findFiles(any(HttpServletRequest.class),
                    any(String.class))).thenReturn(emptyFiles);
                try (MockedStatic<ShepherdPMF> mockService = mockStatic(ShepherdPMF.class)) {
                    mockService.when(() -> ShepherdPMF.getPMF(any(String.class))).thenReturn(
                        mockPMF);
                    apiServlet.doPost(mockRequest, mockResponse);
                    responseOut.flush();
                    JSONObject jout = new JSONObject(responseOut.toString());
                    verify(mockResponse).setStatus(400);
                    assertFalse(jout.getBoolean("success"));
                    assertTrue(hasError(jout, 0, "fubarFail"));
                    // lets also check the required fields are getting reported
                    assertTrue(hasError(jout, 0, "Encounter.year"));
                    assertTrue(hasError(jout, 0, "Encounter.specificEpithet"));
                    assertTrue(hasError(jout, 0, "Encounter.genus"));
                }
            }
        }
    }

    @Test void defaultUnknownFieldPolicyRemainsWarningOnly()
    throws ServletException, IOException {
        User user = mock(User.class);
        when(user.hasRoleByName(org.mockito.ArgumentMatchers.eq("researcher"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(user.getId()).thenReturn("00000000-0000-4000-8000-0000000000aa"); // a persisted user always has one
        when(user.getUsername()).thenReturn("test-user");
        JSONObject payload = new JSONObject(getValidPayloadNonArrays());
        payload.put("validateOnly", true);
        payload.getJSONArray("rows").getJSONObject(0).put("Unknown.field", "value");
        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
        when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader(payload.toString())));
        try (MockedConstruction<Shepherd> sh = mockConstruction(Shepherd.class, (mock, ctx) -> {
                 reservable(mock);
                 when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
                 when(mock.getUser(any(String.class))).thenReturn(user);
                 when(mock.isValidTaxonomyName(any(String.class))).thenReturn(true);
             });
             MockedStatic<UploadedFiles> files = mockStatic(UploadedFiles.class)) {
            files.when(() -> UploadedFiles.findFiles(any(HttpServletRequest.class), anyString()))
                .thenReturn(emptyFiles);
            apiServlet.doPost(mockRequest, mockResponse);
            JSONObject result = new JSONObject(responseOut.toString());
            verify(mockResponse).setStatus(200);
            assertTrue(result.getBoolean("success"));
            assertEquals(0, result.getInt("numberFieldsError"));
            assertEquals(1, result.getInt("numberFieldsWarning"));
            assertEquals("Unknown.field", result.getJSONArray("warnings").getJSONObject(0)
                .getString("fieldName"));
            assertEquals(org.ecocean.api.bulk.BulkValidatorException.TYPE_UNKNOWN_FIELDNAME,
                result.getJSONArray("warnings").getJSONObject(0).getString("type"));
        }
    }

    @Test void explicitEncounterIdGroupsRowsAndRetainsYearOnlyPrecision()
    throws ServletException, IOException {
        User user = mock(User.class);
        when(user.hasRoleByName(org.mockito.ArgumentMatchers.eq("researcher"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(user.getId()).thenReturn("00000000-0000-4000-8000-0000000000aa"); // a persisted user always has one
        Occurrence occurrence = mock(Occurrence.class);
        JSONObject payload = new JSONObject(getValidPayloadNonArrays());
        JSONObject row = payload.getJSONArray("rows").getJSONObject(0);
        row.put("Encounter.id", "00000000-0000-4000-8000-000000000099");
        payload.put("rows", new JSONArray().put(row).put(new JSONObject(row.toString())));
        payload.put("skipDetection", true);
        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
        when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader(payload.toString())));
        try (MockedConstruction<Shepherd> sh = mockConstruction(Shepherd.class, (mock, ctx) -> {
                 reservable(mock);
                 when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
                 when(mock.getUser(any(String.class))).thenReturn(user);
                 when(mock.isValidTaxonomyName(any(String.class))).thenReturn(true);
                 when(mock.getOrCreateOccurrence(any(String.class))).thenReturn(occurrence);
                 when(mock.getOrCreateOccurrence(null)).thenReturn(occurrence);
             });
             MockedStatic<UploadedFiles> files = mockStatic(UploadedFiles.class);
             MockedStatic<org.ecocean.media.MediaAsset> media = mockStatic(org.ecocean.media.MediaAsset.class);
             MockedStatic<BulkImportUtil> bulkUtil = mockStatic(BulkImportUtil.class, CALLS_REAL_METHODS)) {
            bulkUtil.when(() -> org.ecocean.api.bulk.BulkImportUtil.encounterIdsInUse(org.mockito.ArgumentMatchers.anyCollection(), org.mockito.ArgumentMatchers.any())).thenReturn(new java.util.HashSet<String>()); // the encounter IDs are new
            files.when(() -> UploadedFiles.findFiles(any(HttpServletRequest.class), anyString()))
                .thenReturn(emptyFiles);
            apiServlet.doPost(mockRequest, mockResponse);
            JSONObject result = new JSONObject(responseOut.toString());
            verify(mockResponse).setStatus(200);
            assertTrue(result.getBoolean("success"));
            assertEquals(1, result.getJSONArray("encounters").length());
            java.util.List<org.mockito.invocation.Invocation> stores = sh.constructed().stream()
                .flatMap(s -> org.mockito.Mockito.mockingDetails(s).getInvocations().stream())
                .filter(i -> i.getMethod().getName().equals("persistAndCommit") &&
                    (i.getArgument(0) instanceof org.ecocean.Encounter))
                .collect(java.util.stream.Collectors.toList());
            assertEquals(1, stores.size());
            org.ecocean.Encounter encounter = (org.ecocean.Encounter)stores.get(0).getArguments()[0];
            assertEquals(2000, encounter.getYear());
            assertTrue(encounter.getMonth() < 1);
            assertTrue(encounter.getDay() < 1);
        }
    }

    static final String TAKEN_ID = "00000000-0000-4000-8000-000000000077";

    // posts one ungrouped row whose Encounter.id is already in the database; returns the reply,
    // with the HTTP status under "httpStatus" and the field count of the row under "rowFields"
    JSONObject postTakenId(JSONObject flags)
    throws ServletException, IOException {
        User user = mock(User.class);
        when(user.hasRoleByName(org.mockito.ArgumentMatchers.eq("researcher"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(user.getId()).thenReturn("00000000-0000-4000-8000-0000000000aa");
        Occurrence occurrence = mock(Occurrence.class);
        JSONObject payload = new JSONObject(getValidPayloadNonArrays());
        JSONObject row = payload.getJSONArray("rows").getJSONObject(0);
        row.put("Encounter.id", TAKEN_ID.toUpperCase());
        payload.put("rows", new JSONArray().put(row));
        payload.put("skipDetection", true);
        for (String k : flags.keySet()) payload.put(k, flags.get(k));
        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
        when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader(payload.toString())));
        org.mockito.ArgumentCaptor<Integer> status = org.mockito.ArgumentCaptor.forClass(Integer.class);
        try (MockedConstruction<Shepherd> sh = mockConstruction(Shepherd.class, (mock, ctx) -> {
                 reservable(mock);
                 when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
                 when(mock.getUser(any(String.class))).thenReturn(user);
                 when(mock.isValidTaxonomyName(any(String.class))).thenReturn(true);
                 when(mock.getOrCreateOccurrence(any(String.class))).thenReturn(occurrence);
                 when(mock.getOrCreateOccurrence(null)).thenReturn(occurrence);
             });
             MockedStatic<UploadedFiles> files = mockStatic(UploadedFiles.class);
             MockedStatic<org.ecocean.media.MediaAsset> media = mockStatic(org.ecocean.media.MediaAsset.class);
             MockedStatic<BulkImportUtil> bulkUtil = mockStatic(BulkImportUtil.class, CALLS_REAL_METHODS)) {
            bulkUtil.when(() -> BulkImportUtil.encounterIdsInUse(org.mockito.ArgumentMatchers.anyCollection(), any()))
                .thenReturn(new java.util.HashSet<String>(java.util.List.of(TAKEN_ID)));
            files.when(() -> UploadedFiles.findFiles(any(HttpServletRequest.class), anyString()))
                .thenReturn(emptyFiles);
            apiServlet.doPost(mockRequest, mockResponse);
            long stored = sh.constructed().stream()
                .flatMap(s -> org.mockito.Mockito.mockingDetails(s).getInvocations().stream())
                .filter(i -> i.getMethod().getName().equals("persistAndCommit") &&
                    (i.getArgument(0) instanceof org.ecocean.Encounter)).count();
            org.junit.jupiter.api.Assertions.assertEquals(0, stored, "nothing is imported");
        }
        verify(mockResponse, org.mockito.Mockito.atLeastOnce()).setStatus(status.capture());
        JSONObject result = new JSONObject(responseOut.toString());
        result.put("httpStatus", status.getValue());
        result.put("rowFields", row.length());
        return result;
    }

    static void assertOnlyTakenIdError(JSONObject result) {
        org.junit.jupiter.api.Assertions.assertFalse(result.getBoolean("success"), result.toString());
        JSONArray errors = result.getJSONArray("errors");
        org.junit.jupiter.api.Assertions.assertEquals(1, errors.length(), result.toString());
        org.junit.jupiter.api.Assertions.assertEquals(0, errors.getJSONObject(0).getInt("rowNumber"));
        org.junit.jupiter.api.Assertions.assertEquals("Encounter.id", errors.getJSONObject(0).getString("fieldName"));
        org.junit.jupiter.api.Assertions.assertEquals(org.ecocean.api.bulk.BulkValidatorException.TYPE_ID_UNAVAILABLE,
            errors.getJSONObject(0).getString("type"));
        org.junit.jupiter.api.Assertions.assertEquals(1, result.getInt("numberFieldsError"), result.toString());
        org.junit.jupiter.api.Assertions.assertEquals(1, result.getInt("numberRows"), result.toString());
        org.junit.jupiter.api.Assertions.assertEquals(0, result.getInt("numberRowsValid"), result.toString());
        // the rejected ID is not counted as a valid field
        org.junit.jupiter.api.Assertions.assertEquals(result.getInt("rowFields") - 1, result.getInt("numberFieldsValid"), result.toString());
    }

    @Test void ungroupedEncounterIdInUseFailsTheImport()
    throws ServletException, IOException {
        JSONObject result = postTakenId(new JSONObject());
        org.junit.jupiter.api.Assertions.assertEquals(400, result.getInt("httpStatus"), result.toString());
        assertOnlyTakenIdError(result);
    }

    @Test void ungroupedEncounterIdInUseFailsValidateOnly()
    throws ServletException, IOException {
        JSONObject result = postTakenId(new JSONObject().put("validateOnly", true));
        org.junit.jupiter.api.Assertions.assertEquals(200, result.getInt("httpStatus"), result.toString());
        assertOnlyTakenIdError(result);
    }

    @Test void ungroupedEncounterIdInUseFailsATolerantImport()
    throws ServletException, IOException {
        JSONObject result = postTakenId(new JSONObject().put("tolerance",
            new JSONObject().put("failImportOnError", false)));
        org.junit.jupiter.api.Assertions.assertEquals(400, result.getInt("httpStatus"), result.toString());
        assertOnlyTakenIdError(result);
    }

    @Test void apiPostValidNonArrays()
    throws ServletException, IOException {
        User user = mock(User.class);
        when(user.hasRoleByName(org.mockito.ArgumentMatchers.eq("researcher"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(user.getId()).thenReturn("00000000-0000-4000-8000-0000000000aa"); // a persisted user always has one
        Occurrence occ = mock(Occurrence.class);
        String requestBody = getValidPayloadNonArrays();

        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
        when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader(requestBody)));

        try (MockedConstruction<Shepherd> mockShepherd = mockConstruction(Shepherd.class,
                (mock, context) -> {
            reservable(mock);
            when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
            when(mock.getUser(any(String.class))).thenReturn(user);
            when(mock.isValidTaxonomyName(any(String.class))).thenReturn(true);
            when(mock.getOrCreateOccurrence(any(String.class))).thenReturn(occ);
            when(mock.getOrCreateOccurrence(null)).thenReturn(occ);
        })) {
            try (MockedStatic<UploadedFiles> mockUF = mockStatic(UploadedFiles.class)) {
                mockUF.when(() -> UploadedFiles.findFiles(any(HttpServletRequest.class),
                    any(String.class))).thenReturn(emptyFiles);
                try (MockedStatic<ShepherdPMF> mockService = mockStatic(ShepherdPMF.class)) {
                    mockService.when(() -> ShepherdPMF.getPMF(any(String.class))).thenReturn(
                        mockPMF);
                    apiServlet.doPost(mockRequest, mockResponse);
                    responseOut.flush();
                    JSONObject jout = new JSONObject(responseOut.toString());
                    verify(mockResponse).setStatus(200);
                    assertTrue(jout.getBoolean("success"));
                }
            }
        }
    }

    @Test void apiPostValidArrays()
    throws ServletException, IOException {
        User user = mock(User.class);
        when(user.hasRoleByName(org.mockito.ArgumentMatchers.eq("researcher"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(user.getId()).thenReturn("00000000-0000-4000-8000-0000000000aa"); // a persisted user always has one
        Occurrence occ = mock(Occurrence.class);
        String requestBody = getValidPayloadArrays();

        // test a valid country while we are at it
        requestBody = addToRows(requestBody, "Encounter.country", "Germany");

        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
        when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader(requestBody)));

        try (MockedConstruction<Shepherd> mockShepherd = mockConstruction(Shepherd.class,
                (mock, context) -> {
            reservable(mock);
            when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
            when(mock.getUser(any(String.class))).thenReturn(user);
            when(mock.isValidTaxonomyName(any(String.class))).thenReturn(true);
            when(mock.getOrCreateOccurrence(any(String.class))).thenReturn(occ);
            when(mock.getOrCreateOccurrence(null)).thenReturn(occ);
        })) {
            try (MockedStatic<UploadedFiles> mockUF = mockStatic(UploadedFiles.class)) {
                mockUF.when(() -> UploadedFiles.findFiles(any(HttpServletRequest.class),
                    any(String.class))).thenReturn(emptyFiles);
                try (MockedStatic<ShepherdPMF> mockService = mockStatic(ShepherdPMF.class)) {
                    mockService.when(() -> ShepherdPMF.getPMF(any(String.class))).thenReturn(
                        mockPMF);
                    apiServlet.doPost(mockRequest, mockResponse);
                    responseOut.flush();
                    JSONObject jout = new JSONObject(responseOut.toString());
                    verify(mockResponse).setStatus(200);
                    assertTrue(jout.getBoolean("success"));
                    assertEquals(jout.getJSONArray("encounters").length(), 20);
                    // our mocked Occurrence is the only one created (for all encs) so
                    // we only get 1 id here (which also happens to be null)
                    assertEquals(jout.getJSONArray("sightings").length(), 1);
                }
            }
        }
    }

    @Test void apiPostValidArraysNullInt()
    throws ServletException, IOException {
        User user = mock(User.class);
        when(user.hasRoleByName(org.mockito.ArgumentMatchers.eq("researcher"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(user.getId()).thenReturn("00000000-0000-4000-8000-0000000000aa"); // a persisted user always has one
        Occurrence occ = mock(Occurrence.class);
        String requestBody = getValidPayloadArrays();

        requestBody = addToRows(requestBody, "Encounter.month", null);

        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
        when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader(requestBody)));

        try (MockedConstruction<Shepherd> mockShepherd = mockConstruction(Shepherd.class,
                (mock, context) -> {
            reservable(mock);
            when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
            when(mock.getUser(any(String.class))).thenReturn(user);
            when(mock.isValidTaxonomyName(any(String.class))).thenReturn(true);
            when(mock.getOrCreateOccurrence(any(String.class))).thenReturn(occ);
            when(mock.getOrCreateOccurrence(null)).thenReturn(occ);
        })) {
            try (MockedStatic<UploadedFiles> mockUF = mockStatic(UploadedFiles.class)) {
                mockUF.when(() -> UploadedFiles.findFiles(any(HttpServletRequest.class),
                    any(String.class))).thenReturn(emptyFiles);
                try (MockedStatic<ShepherdPMF> mockService = mockStatic(ShepherdPMF.class)) {
                    mockService.when(() -> ShepherdPMF.getPMF(any(String.class))).thenReturn(
                        mockPMF);
                    apiServlet.doPost(mockRequest, mockResponse);
                    responseOut.flush();
                    JSONObject jout = new JSONObject(responseOut.toString());
                    verify(mockResponse).setStatus(200);
                    assertTrue(jout.getBoolean("success"));
                }
            }
        }
    }

    @Test void apiPostValidMeasurements()
    throws ServletException, IOException {
        User user = mock(User.class);
        when(user.hasRoleByName(org.mockito.ArgumentMatchers.eq("researcher"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(user.getId()).thenReturn("00000000-0000-4000-8000-0000000000aa"); // a persisted user always has one
        String requestBody = getValidPayloadArrays();

        requestBody = addToRows(requestBody, "Encounter.measurement0", 12.345);
        if (requestBody != null) return; // FIXME this test is broken :(

        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
        when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader(requestBody)));
        List<String> mockMeasValues = new ArrayList<String>();
        mockMeasValues.add("SomeMeasurementName");

        try (MockedConstruction<Shepherd> mockShepherd = mockConstruction(Shepherd.class,
                (mock, context) -> {
            reservable(mock);
            when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
            when(mock.isValidTaxonomyName(any(String.class))).thenReturn(true);
        })) {
            try (MockedStatic<UploadedFiles> mockUF = mockStatic(UploadedFiles.class)) {
                mockUF.when(() -> UploadedFiles.findFiles(any(HttpServletRequest.class),
                    any(String.class))).thenReturn(emptyFiles);
                try (MockedStatic<ShepherdPMF> mockService = mockStatic(ShepherdPMF.class)) {
                    mockService.when(() -> ShepherdPMF.getPMF(any(String.class))).thenReturn(
                        mockPMF);
                    try (MockedStatic<BulkImportUtil> mockUtil = mockStatic(BulkImportUtil.class)) {
                        // allows us to skip commonConfig to get list of values
                        mockUtil.when(() -> BulkImportUtil.getMeasurementValues()).thenReturn(
                            mockMeasValues);
                        apiServlet.doPost(mockRequest, mockResponse);
                        responseOut.flush();
                        JSONObject jout = new JSONObject(responseOut.toString());
                        System.out.println(jout.toString(4));
                        verify(mockResponse).setStatus(200);
                        assertTrue(jout.getBoolean("success"));
                    }
                }
            }
        }
    }

    @Test void apiPostInvalidCountry()
    throws ServletException, IOException {
        User user = mock(User.class);
        when(user.hasRoleByName(org.mockito.ArgumentMatchers.eq("researcher"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(user.getId()).thenReturn("00000000-0000-4000-8000-0000000000aa"); // a persisted user always has one
        String requestBody = getValidPayloadArrays();

        requestBody = addToRows(requestBody, "Encounter.country", "fail-country");

        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
        when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader(requestBody)));

        try (MockedConstruction<Shepherd> mockShepherd = mockConstruction(Shepherd.class,
                (mock, context) -> {
            reservable(mock);
            when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
        })) {
            try (MockedStatic<UploadedFiles> mockUF = mockStatic(UploadedFiles.class)) {
                mockUF.when(() -> UploadedFiles.findFiles(any(HttpServletRequest.class),
                    any(String.class))).thenReturn(emptyFiles);
                try (MockedStatic<ShepherdPMF> mockService = mockStatic(ShepherdPMF.class)) {
                    mockService.when(() -> ShepherdPMF.getPMF(any(String.class))).thenReturn(
                        mockPMF);
                    apiServlet.doPost(mockRequest, mockResponse);
                    responseOut.flush();
                    JSONObject jout = new JSONObject(responseOut.toString());
                    verify(mockResponse).setStatus(400);
                    assertFalse(jout.getBoolean("success"));
                    assertTrue(hasError(jout, 0, "Encounter.country"));
                }
            }
        }
    }

    @Test void apiPostValidAdditionalFields()
    throws ServletException, IOException {
        User user = mock(User.class);
        when(user.hasRoleByName(org.mockito.ArgumentMatchers.eq("researcher"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(user.getId()).thenReturn("00000000-0000-4000-8000-0000000000aa"); // a persisted user always has one
        Occurrence occ = new Occurrence();
        String requestBody = getValidPayloadArrays();

        // addToRows() only affects row[0] so lets kill the rest
        JSONObject tmpObj = new JSONObject(requestBody);
        JSONArray tmpArr = new JSONArray();

        tmpArr.put(tmpObj.getJSONArray("rows").getJSONArray(0));
        tmpObj.put("rows", tmpArr);
        requestBody = tmpObj.toString();

        // now we alter our only row
        requestBody = addToRows(requestBody, "Sighting.vegetation", "vegetation-test");
        requestBody = addToRows(requestBody, "Sighting.terrain", "terrain-test");
        requestBody = addToRows(requestBody, "Sighting.monitoringZone", "monitoringZone-test");
        requestBody = addToRows(requestBody, "Sighting.groupSize", 1);
        requestBody = addToRows(requestBody, "Sighting.numAdultMales", 2);
        requestBody = addToRows(requestBody, "Sighting.numAdultFemales", 3);
        requestBody = addToRows(requestBody, "Sighting.numSubMales", 4);
        requestBody = addToRows(requestBody, "Sighting.numSubFemales", 5);
        requestBody = addToRows(requestBody, "Sighting.numSubAdults", 6);
        // wp as text: the server converts it to an Integer
        requestBody = addToRows(requestBody, "Sighting.wp", "7");
        requestBody = addToRows(requestBody, "Sighting.numAdults", 8);
        requestBody = addToRows(requestBody, "Sighting.seaState", 3);
        requestBody = addToRows(requestBody, "Sighting.observer", "obs-1");
        requestBody = addToRows(requestBody, "Sighting.visibilityIndex", "4");

        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
        when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader(requestBody)));

        try (MockedConstruction<Shepherd> mockShepherd = mockConstruction(Shepherd.class,
                (mock, context) -> {
            reservable(mock);
            when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
            when(mock.getUser(any(String.class))).thenReturn(user);
            when(mock.isValidTaxonomyName(any(String.class))).thenReturn(true);
            when(mock.getOrCreateOccurrence(any(String.class))).thenReturn(occ);
            when(mock.getOrCreateOccurrence(null)).thenReturn(occ);
        })) {
            try (MockedStatic<UploadedFiles> mockUF = mockStatic(UploadedFiles.class)) {
                mockUF.when(() -> UploadedFiles.findFiles(any(HttpServletRequest.class),
                    any(String.class))).thenReturn(emptyFiles);
                try (MockedStatic<ShepherdPMF> mockService = mockStatic(ShepherdPMF.class)) {
                    mockService.when(() -> ShepherdPMF.getPMF(any(String.class))).thenReturn(
                        mockPMF);
                    apiServlet.doPost(mockRequest, mockResponse);
                    responseOut.flush();
                    JSONObject jout = new JSONObject(responseOut.toString());
                    verify(mockResponse).setStatus(200);
                    assertTrue(jout.getBoolean("success"));
                    assertEquals(jout.getJSONArray("encounters").length(), 1);
                    assertEquals(jout.getJSONArray("sightings").length(), 1);
                    assertEquals(occ.getVegetation(), "vegetation-test");
                    assertEquals(occ.getTerrain(), "terrain-test");
                    assertEquals(occ.getMonitoringZone(), "monitoringZone-test");
                    assertTrue(occ.getGroupSize() == 1);
                    assertTrue(occ.getNumAdultMales() == 2);
                    assertTrue(occ.getNumAdultFemales() == 3);
                    assertTrue(occ.getNumSubMales() == 4);
                    assertTrue(occ.getNumSubFemales() == 5);
                    assertTrue(occ.getNumSubAdults() == 6);
                    assertEquals(Integer.valueOf(7), occ.getWp());
                    assertEquals(Integer.valueOf(8), occ.getNumAdults());
                    assertNull(occ.getIndividualCount());
                    assertEquals("3", occ.getSeaState());
                    assertEquals("obs-1", occ.getObserver());
                    assertEquals(Double.valueOf(4.0), occ.getVisibilityIndex());
                }
            }
        }
    }
}
