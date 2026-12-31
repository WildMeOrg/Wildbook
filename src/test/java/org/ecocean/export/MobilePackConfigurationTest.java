package org.ecocean.export;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

class MobilePackConfigurationTest {
    @Test void acceptsTheDocumentedProfile() {
        MobilePackConfiguration profile = new MobilePackConfiguration(MobilePackArchiveTest.profile());
        assertEquals("horse+face", profile.featureClass());
        assertEquals(100, profile.model().getLong("sizeBytes"));
    }

    @Test void reportsAllInvalidFieldsWithoutIncludingTheirValues() {
        JSONObject profile = MobilePackArchiveTest.profile();
        JSONObject detector = profile.getJSONObject("mobileDetector");
        detector.put("downloadUrl", "https://private.example/a b?token=private");
        detector.remove("configUrl");
        detector.put("configSha256", "private");
        profile.getJSONObject("embeddingModel").put("inputSize", new JSONArray("[440,480]"));
        List<String> fields = MobilePackConfiguration.invalidFields(profile, "other");
        assertEquals(List.of("featureClass", "mobileDetector.downloadUrl", "mobileDetector.configUrl",
            "mobileDetector.configSha256", "embeddingModel.inputSize"), fields);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
            () -> new MobilePackConfiguration(profile, "other"));
        assertFalse(ex.getMessage().contains("private"));
        assertTrue(ex.getMessage().contains("mobileDetector.configUrl"));
    }

    @Test void missingSectionsAreReportedOnceAndWrongTypesDoNotThrow() {
        JSONObject profile = MobilePackArchiveTest.profile();
        profile.put("mobileDetector", false);
        profile.remove("embeddingModel");
        assertEquals(List.of("mobileDetector", "embeddingModel"),
            MobilePackConfiguration.invalidFields(profile, "horse+face"));
        assertEquals(List.of("_mobile_packs"), MobilePackConfiguration.invalidFields(null, "horse+face"));
    }

    @Test void rejectsStringNumbersThatTheRegistryWouldReject() {
        JSONObject stringSize = MobilePackArchiveTest.profile();
        stringSize.getJSONObject("embeddingModel").put("sizeBytes", "100");
        assertThrows(IllegalArgumentException.class, () -> new MobilePackConfiguration(stringSize));

        JSONObject stringDim = MobilePackArchiveTest.profile();
        stringDim.getJSONObject("embeddingModel").put("embeddingDim", "2152");
        assertThrows(IllegalArgumentException.class, () -> new MobilePackConfiguration(stringDim));

        JSONObject stringMean = MobilePackArchiveTest.profile();
        stringMean.getJSONObject("embeddingModel").getJSONObject("normalize")
            .put("mean", new JSONArray().put("0").put("0").put("0"));
        assertThrows(IllegalArgumentException.class, () -> new MobilePackConfiguration(stringMean));

        JSONObject fractionalSize = MobilePackArchiveTest.profile();
        fractionalSize.getJSONObject("mobileDetector").put("sizeBytes", 100.5);
        assertThrows(IllegalArgumentException.class, () -> new MobilePackConfiguration(fractionalSize));

        JSONObject stringInput = MobilePackArchiveTest.profile();
        stringInput.getJSONObject("embeddingModel").put("inputSize", new JSONArray().put("440").put("440"));
        assertThrows(IllegalArgumentException.class, () -> new MobilePackConfiguration(stringInput));

        JSONObject booleanDim = MobilePackArchiveTest.profile();
        booleanDim.getJSONObject("embeddingModel").put("embeddingDim", true);
        assertThrows(IllegalArgumentException.class, () -> new MobilePackConfiguration(booleanDim));
    }
}
