package org.ecocean.servlet;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Pages pass request values to queries as parameters, and never take a query from the request. */
class JspQueryParametersTest {
    private static final Path PAGES = Paths.get("src/main/webapp");
    private static final Pattern VALUE_IN_QUERY = Pattern.compile(
        "==\\s*\\\\?['\"]+\\s*\\+\\s*request\\.getParameter");
    private static final Pattern QUERY_FROM_REQUEST = Pattern.compile(
        "newQuery\\(\\s*request\\.getParameter|" +
        "(?i:jdoqlString|queryString)\\s*=\\s*request\\.getParameter");

    @Test void requestValuesAreQueryParameters() throws Exception {
        List<Path> pages;
        try (Stream<Path> files = Files.walk(PAGES)) {
            pages = files.filter(p -> p.toString().endsWith(".jsp")).collect(Collectors.toList());
        }
        assertTrue(pages.size() > 50);
        for (Path page : pages) {
            String text = new String(Files.readAllBytes(page), "ISO-8859-1");
            assertFalse(VALUE_IN_QUERY.matcher(text).find(), page.toString());
            assertFalse(QUERY_FROM_REQUEST.matcher(text).find(), page.toString());
        }
    }

    @Test void theCheckRecognizesBothForms() {
        assertTrue(VALUE_IN_QUERY.matcher(
            "f=\" && x == '\"+request.getParameter(\"x\")+\"'\";").find());
        assertTrue(QUERY_FROM_REQUEST.matcher(
            "pm.newQuery(request.getParameter(\"q\"))").find());
    }
}
