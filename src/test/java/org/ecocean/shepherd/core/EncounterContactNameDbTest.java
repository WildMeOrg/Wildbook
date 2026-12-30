package org.ecocean.shepherd.core;

import org.ecocean.User;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers
class EncounterContactNameDbTest {
    @Container
    static final PostgreSQLContainer<?> db = new PostgreSQLContainer<>("postgres:15-alpine");

    static TestPostgresContext context;

    @BeforeAll static void open() throws Exception {
        context = TestPostgresContext.open(db);
    }

    @AfterAll static void close() {
        if (context != null) context.close();
    }

    private String linkContact(String email, String name) {
        Shepherd sh = new Shepherd(TestPostgresContext.CONTEXT, context.properties);
        sh.setAction("EncounterContactNameDbTest.linkContact");
        try {
            sh.beginDBTransaction();
            User user = sh.getOrCreateUserByEmailAddress(email, name);
            assertNotNull(user);
            String id = user.getId();
            assertTrue(sh.commitDBTransactionWithStatus());
            return id;
        } finally {
            sh.rollbackAndClose();
        }
    }

    private String savedName(String email) {
        Shepherd sh = new Shepherd(TestPostgresContext.CONTEXT, context.properties);
        sh.setAction("EncounterContactNameDbTest.savedName");
        try {
            sh.beginDBTransaction();
            return sh.getUserByEmailAddress(email).getFullName();
        } finally {
            sh.rollbackAndClose();
        }
    }

    @Test void aNewContactRetainsTheSuppliedName() {
        String email = "new-contact@example.test";
        assertNotNull(linkContact(email, "New Photographer"));
        assertEquals("New Photographer", savedName(email));
    }

    @Test void aReportCanLinkToButCannotRenameAnExistingAccount() {
        String email = "known-contact@example.test";
        String id = linkContact(email, "Known Photographer");
        assertEquals(id, linkContact(email, "Report Author"));
        assertEquals("Known Photographer", savedName(email));
    }

    @Test void aPrefilledUsernameDoesNotReplaceAMissingFullName() {
        String email = "no-full-name@example.test";
        String id = linkContact(email, null);
        assertEquals(id, linkContact(email, "reporter"));
        assertNull(savedName(email));
    }
}
