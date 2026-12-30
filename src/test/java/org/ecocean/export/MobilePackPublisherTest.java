package org.ecocean.export;

import static org.junit.jupiter.api.Assertions.*;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MobilePackPublisherTest {
    @TempDir Path directory;

    private static JSONObject descriptor() {
        return new JSONObject().put("packId", "pk-one").put("version", "1");
    }

    private Exception publishAgainst(int status) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/publications", exchange -> {
            byte[] body = "{\"error\":\"nope\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            // The public constructor validates the configured HTTPS base; the package-private one takes
            // the base as given so an in-process http server can stand in for the registry.
            MobilePackPublisher publisher = new MobilePackPublisher(
                "http://127.0.0.1:" + server.getAddress().getPort(), "secret");
            Path archive = Files.write(directory.resolve("pack.zip"), new byte[] {1, 2, 3});
            return assertThrows(Exception.class, () -> publisher.publish(descriptor(), archive));
        } finally {
            server.stop(0);
        }
    }

    @Test void mapsRegistryStatusesToActionableMessages() throws Exception {
        Exception conflict = publishAgainst(409);
        assertTrue(conflict instanceof IllegalArgumentException, conflict.toString());
        assertTrue(conflict.getMessage().startsWith("The pack registry reports a newer release"), conflict.getMessage());

        Exception forbidden = publishAgainst(403);
        assertTrue(forbidden instanceof IllegalArgumentException, forbidden.toString());
        assertTrue(forbidden.getMessage().startsWith("The pack registry rejected the publisher token"), forbidden.getMessage());

        Exception invalid = publishAgainst(400);
        assertTrue(invalid instanceof IllegalArgumentException, invalid.toString());
        assertTrue(invalid.getMessage().startsWith("The pack registry rejected the release metadata"), invalid.getMessage());

        Exception missing = publishAgainst(422);
        assertTrue(missing instanceof IllegalArgumentException, missing.toString());
        assertTrue(missing.getMessage().startsWith("The pack registry reports the uploaded archive or the released embedding model is missing"), missing.getMessage());

        Exception failure = publishAgainst(500);
        assertTrue(failure instanceof IOException, failure.toString());
        assertEquals("Pack registry returned HTTP 500", failure.getMessage());
    }

    @Test void lookupAndUpdatesUseDedicatedAuthenticatedRoutes() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String site = "https://wildbook.example";
        JSONObject match = new JSONObject().put("packId", "pk-one").put("code", "ABCD2345")
            .put("displayName", "Horses").put("species", "horse").put("featureClass", "horse+face")
            .put("revision", 2).put("uploadUrl", "private");
        AtomicReference<String> auth = new AtomicReference<>();
        AtomicReference<JSONObject> sent = new AtomicReference<>();
        server.createContext("/api/v1/publications/lookup", exchange -> {
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            sent.set(new JSONObject(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            byte[] body = new JSONObject().put("instanceUrl", site).put("packs", new JSONArray().put(match))
                .toString().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/api/v1/publications/update", exchange -> {
            sent.set(new JSONObject(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            exchange.sendResponseHeaders(409, -1);
            exchange.close();
        });
        server.start();
        try {
            MobilePackPublisher publisher = new MobilePackPublisher(
                "http://127.0.0.1:" + server.getAddress().getPort(), "secret");
            for (String prefix : new String[] { "pk-o", "ab", "abcd-2345" }) {
                JSONObject result = publisher.lookup(site, prefix).getJSONObject(0);
                assertEquals("Bearer secret", auth.get());
                assertEquals(prefix, sent.get().getString("prefix"));
                assertEquals(site, sent.get().getString("instanceUrl"));
                assertEquals("pk-one", result.getString("packId"));
                assertFalse(result.has("uploadUrl"));
            }
            assertThrows(IOException.class, () -> publisher.lookup("https://other.example", "pk-"));
            assertThrows(IllegalArgumentException.class, () -> publisher.lookup(site, "../pk-one"));
            assertFalse(MobilePackPublisher.validTarget("pk-one", "ABCD2345", "2"));
            assertFalse(MobilePackPublisher.validTarget("pk-one", "ABCD2345", true));
            JSONObject update = descriptor().put("expectedRevision", 2).put("expectedCode", "ABCD2345");
            IllegalArgumentException conflict = assertThrows(IllegalArgumentException.class,
                () -> publisher.publish(update, directory.resolve("unused")));
            assertTrue(conflict.getMessage().contains("Find it again"));
            assertEquals(2, sent.get().getInt("expectedRevision"));
            assertEquals("ABCD2345", sent.get().getString("expectedCode"));
        } finally { server.stop(0); }
    }

    @Test void sha256HelpersUseCommonsCodec() throws Exception {
        Path file = Files.write(directory.resolve("bytes"), "abc".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", MobilePackArtifacts.sha256(file));
        assertEquals("wb-" + org.apache.commons.codec.digest.DigestUtils.sha256Hex("https://one.example\nA-001"),
            MobilePackJobs.scopedIdentity("https://one.example", "A-001"));
    }
}
