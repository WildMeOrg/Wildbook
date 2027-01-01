package org.ecocean.api;

import java.io.IOException;
import java.util.concurrent.Semaphore;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.OpenSearch;
import org.json.JSONArray;
import org.json.JSONObject;

/** Shared by token similarity lookups and token kNN searches, including stored query replays. */
final class TokenVectorLimit {
    private static final Semaphore SLOTS = new Semaphore(Math.max(1,
        (Integer)OpenSearch.getConfigurationValue("tokenVectorConcurrency", 2)));

    private TokenVectorLimit() {}

    static boolean requiresPermit(Object value) {
        if (value instanceof JSONObject) {
            JSONObject obj = (JSONObject)value;
            // Count scripted scoring and opaque wrapper queries conservatively.
            if (obj.has("knn") || obj.has("script_score") || obj.has("wrapper")) return true;
            for (String key : obj.keySet()) if (requiresPermit(obj.get(key))) return true;
        } else if (value instanceof JSONArray) {
            for (Object item : (JSONArray)value) if (requiresPermit(item)) return true;
        }
        return false;
    }

    static boolean acquire() {
        return SLOTS.tryAcquire();
    }

    static void busy(HttpServletResponse response) throws IOException {
        response.setStatus(429);
        response.setHeader("Retry-After", "2");
        response.setContentType("application/json; charset=UTF-8");
        response.getWriter().write("{\"error\":\"too many concurrent token vector searches\"}");
    }

    static void release() {
        SLOTS.release();
    }
}
