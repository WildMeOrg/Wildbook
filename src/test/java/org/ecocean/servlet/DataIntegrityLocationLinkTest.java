package org.ecocean.servlet;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The link from the data integrity page to the duplicate location ID report. The report is for
 * administrators only, so the link belongs in the part of the page that only they see, and its
 * text must exist in every supported language: a missing key would show as "null".
 *
 * Static file reads only -- paths are relative to the module root, Maven's test working dir.
 */
class DataIntegrityLocationLinkTest {
    private static final String[] KEYS = {
        "check4locationIDs", "locationIDsDescription", "duplicateLocationIDs"
    };

    // from the admin check to the scriptlet that closes it, whatever the spacing or line endings
    private static final Pattern ADMIN_SECTION = Pattern.compile(
        "isUserInRole\\s*\\(\\s*\"admin\"\\s*\\)(.*?)<%\\s*\\}\\s*%>", Pattern.DOTALL);
    private static final String TARGET = "/react/admin/LocationIDCheck";

    private static String page()
    throws IOException {
        return Files.readString(Path.of("src/main/webapp/appadmin/dataIntegrity.jsp"),
                StandardCharsets.ISO_8859_1);
    }

    private static Properties bundle(String langCode)
    throws IOException {
        Properties props = new Properties();

        try (InputStream in = Files.newInputStream(Path.of("src/main/resources/bundles", langCode,
                "dataIntegrity.properties"))) {
            props.load(in);
        }
        return props;
    }

    @Test void linkIsOnlyInTheAdminSection()
    throws IOException {
        String page = page();
        Matcher adminSection = ADMIN_SECTION.matcher(page);
        boolean linked = false;

        while (adminSection.find()) {
            linked = linked || adminSection.group(1).contains(TARGET);
        }
        assertTrue(linked, "the report link must be inside the admin section");
        assertEquals(page.indexOf(TARGET), page.lastIndexOf(TARGET),
            "the report must be linked once");
    }

    @Test void linkTextComesFromTheLanguageBundle()
    throws IOException {
        String page = page();

        for (String key : KEYS) {
            assertTrue(Pattern.compile("getProperty\\(\\s*\"" + key + "\"\\s*\\)").matcher(
                page).find(), key);
        }
        assertEquals("Duplicate Location IDs", bundle("en").getProperty("duplicateLocationIDs"));
    }

    @Test void everyLanguageHasTheText()
    throws IOException {
        for (String langCode : new String[] { "en", "de", "es", "fr", "it" }) {
            Properties props = bundle(langCode);
            for (String key : KEYS) {
                String text = props.getProperty(key);
                assertNotNull(text, langCode + " " + key);
                assertFalse(text.isBlank(), langCode + " " + key);
            }
            // the line before the new keys must not have been joined to them
            assertFalse(props.getProperty("clickHere").contains("check4locationIDs"), langCode);
        }
    }
}
