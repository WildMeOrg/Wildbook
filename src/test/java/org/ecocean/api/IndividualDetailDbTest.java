package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.DriverManager;
import java.util.List;
import java.util.Properties;
import org.ecocean.CommonConfiguration;
import org.ecocean.MarkedIndividual;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPMFUtil;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class IndividualDetailDbTest {
    @Container static final PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:15-alpine");
    static final String CTX = "context0";

    @AfterAll static void close() {
        TestPMFUtil.closePMF(CTX);
    }

    @Test void legacyListsResolveCompleteUnambiguousIdentifiersOnly() throws Exception {
        CommonConfiguration.initialize(CTX, new Properties());
        TestPMFUtil.closePMF(CTX);
        Properties props = new Properties();
        props.setProperty("datanucleus.ConnectionUserName", postgres.getUsername());
        props.setProperty("datanucleus.ConnectionPassword", postgres.getPassword());
        props.setProperty("datanucleus.ConnectionDriverName", postgres.getDriverClassName());
        props.setProperty("datanucleus.ConnectionURL", postgres.getJdbcUrl());
        props.setProperty("datanucleus.schema.autoCreateTables", "true");
        Shepherd db = new Shepherd(CTX, props);
        try {
            db.beginDBTransaction();
            for (String id : List.of("one", "two")) {
                MarkedIndividual animal = new MarkedIndividual();
                animal.setId(id);
                animal.setSkipAutoIndexing(true);
                animal.setAlternateID("modern-" + id);
                db.getPM().makePersistent(animal);
            }
            assertTrue(db.commitDBTransactionWithStatus());
        } finally {
            db.rollbackAndClose();
        }
        // Populate the historic column directly. Current setters use MultiValue.
        try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(),
                postgres.getUsername(), postgres.getPassword());
            var statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE \"MARKEDINDIVIDUAL\" SET \"ALTERNATEID\" = " +
                "'A-3125, 54; Jack Smith | shared' WHERE \"INDIVIDUALID\" = 'one'");
            statement.executeUpdate("UPDATE \"MARKEDINDIVIDUAL\" SET \"ALTERNATEID\" = " +
                "'other; shared' WHERE \"INDIVIDUALID\" = 'two'");
        }
        db = new Shepherd(CTX, props);
        try {
            db.beginDBTransaction();
            for (String id : List.of("12", "Jack", "shared", "%", "_"))
                assertNull(IndividualDetail.byLegacyNumber(db, id), id);
            for (String id : List.of("A-3125", "54", "Jack Smith", "modern-one"))
                assertEquals("one", IndividualDetail.byLegacyNumber(db, id).getId(), id);
        } finally {
            db.rollbackAndClose();
        }
    }
}
