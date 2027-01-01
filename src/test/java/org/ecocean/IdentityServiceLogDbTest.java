package org.ecocean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Properties;
import org.ecocean.identity.IdentityServiceLog;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPMFUtil;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Log and project lookups by ID through real DataNucleus and Postgres: any text is just a value. */
@Testcontainers
class IdentityServiceLogDbTest {
    private static final String QUOTED = "x\" || \"a\" == \"a";
    @Container
    static PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("wildbook_test")
            .withUsername("wildbook")
            .withPassword("wildbook");
    private static String projectId;

    @BeforeAll
    static void setUp() throws Exception {
        CommonConfiguration.initialize("context0", new Properties());
        Properties props = new Properties();
        props.setProperty("datanucleus.ConnectionUserName", postgres.getUsername());
        props.setProperty("datanucleus.ConnectionPassword", postgres.getPassword());
        props.setProperty("datanucleus.ConnectionDriverName", postgres.getDriverClassName());
        props.setProperty("datanucleus.ConnectionURL", postgres.getJdbcUrl());
        props.setProperty("datanucleus.schema.autoCreateTables", "true");
        TestPMFUtil.closePMF("context0");
        Shepherd sh = new Shepherd("context0", props);
        sh.beginDBTransaction();
        try {
            new IdentityServiceLog("task-1", "svc", "job-1", new JSONObject()).save(sh);
            new IdentityServiceLog("task-1", "svc", null, new JSONObject()).save(sh);
            new IdentityServiceLog("task-2", "svc", "job-2", new JSONObject()).save(sh);
            Project project = new Project("P-", "One");
            sh.getPM().makePersistent(project);
            projectId = project.getId();
            sh.commitDBTransaction();
        } finally {
            sh.closeDBTransaction();
        }
    }

    @AfterAll
    static void tearDown() {
        TestPMFUtil.closePMF("context0");
    }

    @Test void lookupsMatchOnlyTheGivenValue() {
        Shepherd sh = new Shepherd("context0");
        sh.beginDBTransaction();
        try {
            assertEquals(2, IdentityServiceLog.loadByTaskID("task-1", "svc", sh).size());
            assertEquals(0, IdentityServiceLog.loadByTaskID("task-1", "other", sh).size());
            assertEquals(1, IdentityServiceLog.loadByServiceJobID("svc", "job-2", sh).size());
            assertEquals(1, IdentityServiceLog.load("task-1", "svc", "job-1", sh).size());
            // a missing ID finds nothing, not the entries saved without one
            assertEquals(0, IdentityServiceLog.loadByTaskID(null, "svc", sh).size());
            assertEquals(0, IdentityServiceLog.loadByServiceJobID("svc", null, sh).size());
            assertEquals("One", sh.getProjectByUuid(" " + projectId + " ").getResearchProjectName());

            assertEquals(0, IdentityServiceLog.loadByTaskID(QUOTED, "svc", sh).size());
            assertEquals(0, IdentityServiceLog.loadByServiceJobID("svc", QUOTED, sh).size());
            assertEquals(0, IdentityServiceLog.load(QUOTED, "svc", QUOTED, sh).size());
            assertNull(sh.getProjectByUuid(QUOTED));
        } finally {
            sh.rollbackDBTransaction();
            sh.closeDBTransaction();
        }
    }
}
