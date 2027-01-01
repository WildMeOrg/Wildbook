package org.ecocean.api;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.OpenSearch;
import org.ecocean.User;
import org.ecocean.Util;
import org.ecocean.security.WildbookTokenAuthenticationFilter;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONObject;

/** Token-only read API. No browser session or caller-supplied context fallback. */
public class SimilarityApi extends ApiBase {
    private static final int MAX_BODY_BYTES = 128 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    @Override protected void doPost(HttpServletRequest request, HttpServletResponse response)
    throws IOException {
        String context = (String)request.getAttribute(WildbookTokenAuthenticationFilter.TOKEN_CONTEXT_ATTR);
        String subject = (String)request.getAttribute(WildbookTokenAuthenticationFilter.TOKEN_SUBJECT_ATTR);
        if (!Boolean.TRUE.equals(request.getAttribute(WildbookTokenAuthenticationFilter.TOKEN_AUTH_ATTR))
            || !Util.stringExists(context) || !Util.stringExists(subject)) {
            error(response, 401, "read token required");
            return;
        }
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            error(response, 413, "request body too large");
            return;
        }
        AnnotationSimilarity lookup;
        try {
            lookup = new AnnotationSimilarity(JSON.readTree(body));
        } catch (IOException invalid) {
            error(response, 400, "invalid JSON");
            return;
        } catch (AnnotationSimilarity.Rejected invalid) {
            error(response, invalid.status, invalid.getMessage());
            return;
        }
        if (!TokenVectorLimit.acquire()) {
            TokenVectorLimit.busy(response);
            return;
        }
        JSONObject result;
        try {
            // Resolve the current role, then release the DB connection before doing search work.
            Shepherd db = new Shepherd(context);
            boolean admin;
            try {
                db.setAction("api.SimilarityApi.POST");
                db.beginDBTransaction();
                User user = db.getUser(request);
                if (user == null || !subject.equals(user.getId()))
                    throw new AnnotationSimilarity.Rejected(401, "unauthorized");
                admin = user.isAdmin(db);
            } finally {
                db.rollbackAndClose();
            }
            result = lookup.lookup(new OpenSearch(), subject, admin);
        } catch (AnnotationSimilarity.Rejected problem) {
            response.setStatus(problem.status);
            result = new JSONObject().put("error", problem.getMessage());
        } catch (IOException | RuntimeException failed) {
            // Backend exceptions can contain a request body, including the vector and ACL.
            System.err.println("SimilarityApi lookup failed (" + failed.getClass().getSimpleName() + ")");
            response.setStatus(503);
            result = new JSONObject().put("error", "similarity search unavailable");
        } finally {
            TokenVectorLimit.release();
        }
        response.setContentType("application/json; charset=UTF-8");
        response.getWriter().write(result.toString());
    }

    private static void error(HttpServletResponse response, int status, String message)
    throws IOException {
        response.setStatus(status);
        response.setContentType("application/json; charset=UTF-8");
        response.getWriter().write(new JSONObject().put("error", message).toString());
    }
}
