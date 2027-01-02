package org.ecocean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import javax.jdo.Query;
import javax.servlet.http.HttpServletRequest;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPostgresContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * The name filter of the classic encounter search, run through real DataNucleus and Postgres the
 * way the results table and the map run it: from the query string alone, without parameters.
 */
@Testcontainers
class EncounterQueryNameFilterDbTest {
    @Container
    static final PostgreSQLContainer<?> db = new PostgreSQLContainer<>("postgres:15-alpine");

    static TestPostgresContext context;

    @BeforeAll static void setUp() throws Exception {
        context = TestPostgresContext.open(db);
        context.configuration().setProperty("releaseDateFormat", "yyyy-MM-dd");
        Shepherd sh = new Shepherd(TestPostgresContext.CONTEXT, context.properties);
        sh.setAction("EncounterQueryNameFilterDbTest.setUp");
        try {
            sh.beginDBTransaction();
            User mervi = sh.getOrCreateUserByEmailAddress("mervi@example.test", "Mervi Seal");
            User brien = sh.getOrCreateUserByEmailAddress("sean@example.test", "Sean O'Brien");
            store(sh, "text-only", "Mervi Seal");
            store(sh, "linked-photographer", null).addPhotographer(mervi);
            store(sh, "linked-submitter", null).addSubmitter(mervi);
            store(sh, "linked-inform-other", null).addInformOther(mervi);
            Encounter all = store(sh, "text-and-linked", "Mervi Seal");
            all.addPhotographer(mervi);
            all.addPhotographer(brien);
            all.addSubmitter(mervi);
            all.addInformOther(mervi);
            store(sh, "apostrophe-text", "Pat O'Brien");
            store(sh, "apostrophe-linked", null).addPhotographer(brien);
            store(sh, "backslash-text", "Back\\slash");
            store(sh, "quote-text", "Pat \"Paddy\" Doe");
            store(sh, "plus-text", "jane+seals@example.test");
            store(sh, "percent-text", "100% Seals (WWF)");
            store(sh, "someone-else", "Jane Doe");
            store(sh, "no-name", null);
            assertTrue(sh.commitDBTransactionWithStatus());
        } finally {
            sh.rollbackAndClose();
        }
    }

    @AfterAll static void close() {
        if (context != null) context.close();
    }

    private static Encounter store(Shepherd sh, String id, String photographerName) {
        Encounter enc = new Encounter();
        enc.setCatalogNumber(id);
        enc.setPhotographerName(photographerName);
        sh.getPM().makePersistent(enc);
        return enc;
    }

    // sorted ids, duplicates kept
    private static List<String> search(String name) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getParameter("nameField")).thenReturn(name);
        when(request.getParameterNames()).thenReturn(Collections.emptyEnumeration());
        String jdoql = EncounterQueryProcessor.queryStringBuilder(request, new StringBuffer(),
            new HashMap<String, Object>());
        // the results table sends the query through RestServlet, which decodes it once more
        assertEquals(jdoql, URLDecoder.decode(jdoql, StandardCharsets.UTF_8));
        Shepherd sh = new Shepherd(TestPostgresContext.CONTEXT, context.properties);
        sh.setAction("EncounterQueryNameFilterDbTest.search");
        try {
            sh.beginDBTransaction();
            Query query = sh.getPM().newQuery(jdoql);
            List<String> ids = new ArrayList<String>();
            for (Object enc : (Collection)query.execute()) {
                ids.add(((Encounter)enc).getCatalogNumber());
            }
            query.closeAll();
            ids.sort(null);
            return ids;
        } finally {
            sh.rollbackAndClose();
        }
    }

    @Test void findsTheNameInTheTextFieldAndInLinkedUsersOnce() {
        assertEquals(List.of("linked-inform-other", "linked-photographer", "linked-submitter",
            "text-and-linked", "text-only"), search("mervi SEAL"));
    }

    @Test void findsLinkedUsersByEmailAddress() {
        assertEquals(List.of("linked-inform-other", "linked-photographer", "linked-submitter",
            "text-and-linked"), search("mervi@example"));
    }

    @Test void findsANameWithAnApostrophe() {
        assertEquals(List.of("apostrophe-linked", "apostrophe-text", "text-and-linked"),
            search("O'Brien"));
    }

    @Test void findsANameWithADoubleQuote() {
        assertEquals(List.of("quote-text"), search("paddy\" doe"));
    }

    @Test void findsANameWithABackslash() {
        assertEquals(List.of("backslash-text"), search("back\\slash"));
    }

    @Test void findsAnEmailAddressWithAPlus() {
        assertEquals(List.of("plus-text"), search("jane+seals@"));
    }

    @Test void findsANameWithAPercentSignAndOneParenthesis() {
        assertEquals(List.of("percent-text"), search("100% seals (w"));
    }
}
