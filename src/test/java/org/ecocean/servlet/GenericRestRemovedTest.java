package org.ecocean.servlet;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** The generic REST servlets are gone: nothing is mapped to every path below /api or /LightRest. */
class GenericRestRemovedTest {
    @Test void genericRestServletsAreNotMapped() throws Exception {
        String xml = Files.readString(Path.of("src/main/webapp/WEB-INF/web.xml"));
        assertFalse(xml.contains("<url-pattern>/api/*</url-pattern>"));
        assertFalse(xml.contains("<url-pattern>/LightRest/*</url-pattern>"));
        assertFalse(xml.contains("org.ecocean.servlet.RestServlet<"));
        assertFalse(xml.contains("LightRestServlet"));
    }
}
