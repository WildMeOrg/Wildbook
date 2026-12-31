package org.ecocean.api.submission;

import java.net.URI;
import java.util.UUID;
import javax.servlet.http.HttpServletRequest;
import org.ecocean.CommonConfiguration;
import org.ecocean.User;
import org.ecocean.auth.FreshObjects;
import org.ecocean.servlet.ServletUtilities;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONObject;

/** The pilot supports root HTTPS installations only. Never derive an issuer from a request. */
public final class MobileSite {
    public static final String CLIENT = "wildbook-mobile";
    public static final String API = "/api/v3/mobile-submissions";
    public static final String CONTEXT = "context0";
    public static final String INITIAL_STATE = "unapproved";
    public final String instance;
    public final String installation;

    MobileSite(String instance, String installation) {
        try {
            URI uri = URI.create(instance);
            if (uri.getHost() == null || !instance.equals(instance.toLowerCase(java.util.Locale.ROOT)) || !instance.equals("https://" + uri.getHost()) ||
                    !UUID.fromString(installation).toString().equals(installation)) throw unavailable();
        } catch (NullPointerException | IllegalArgumentException e) { throw unavailable(); }
        this.instance = instance;
        this.installation = installation;
    }

    public static MobileSite config() {
        return new MobileSite(CommonConfiguration.getProperty("mobilePackInstanceUrl", CONTEXT),
            CommonConfiguration.getApiAccessProperty("mobileSubmissions.installationId", CONTEXT));
    }

    public static MobileSite forRequest(HttpServletRequest request) {
        MobileSite site = config();
        if (!CONTEXT.equals(ServletUtilities.getContext(request)) ||
                !request.getContextPath().isEmpty() || !request.isSecure() ||
                !site.instance.equalsIgnoreCase("https://" + request.getServerName()) || request.getServerPort() != 443)
            throw unavailable();
        return site;
    }

    public static boolean enabled() {
        return Boolean.parseBoolean(CommonConfiguration.getApiAccessProperty("mobileSubmissions.enabled", CONTEXT));
    }

    static long lifetime() {
        String configured = CommonConfiguration.getApiAccessProperty("jwtTtlSeconds", CONTEXT);
        if (configured == null || configured.isBlank()) return 1800;
        try {
            long seconds = Long.parseLong(configured.trim());
            if (seconds > 0) return Math.min(1800, seconds);
        } catch (NumberFormatException ignored) {}
        throw unavailable();
    }

    public String redirect() { return instance + "/wildbook-mobile/return"; }

    public JSONObject describe() {
        return new JSONObject().put("mobileProtocol", 1).put("installationId", installation)
            .put("instanceUrl", instance).put("stateAtImport", INITIAL_STATE);
    }

    static User human(Shepherd sh, String userId) {
        User user = FreshObjects.load(sh.getPM(), User.class, "uuid == :id", userId);
        if (user == null || user.isServiceAccount() || user.getUsername() == null ||
                user.getUsername().isBlank() || User.isUsernameAnonymous(user.getUsername()) ||
                "public".equalsIgnoreCase(user.getUsername().trim()))
            throw new SubmissionException(401, "AUTHENTICATION_REQUIRED", "Sign in to Wildbook again");
        return user;
    }

    /** Called for every authenticated mobile request, including reads after revocation. */
    public JSONObject account(String id, boolean writeToken, boolean mutation) {
        Shepherd sh = new Shepherd(CONTEXT);
        try {
            sh.beginDBTransaction();
            User user = human(sh, id);
            boolean enrolled = SubmissionPolicy.enrolled(sh, id);
            boolean enabled = enabled() && SubmissionPolicy.enabled(CONTEXT);
            if (mutation) {
                if (!enrolled) throw roleRequired();
                if (!writeToken) throw new SubmissionException(403, "RENEW_SIGN_IN", "Sign in again to enable uploads");
                if (!enabled) throw unavailable();
            }
            return describe().put("userId", id).put("username", user.getUsername())
                .put("hasRole", enrolled).put("writeToken", writeToken)
                .put("mobileEnabled", enabled).put("workerEnabled", SubmissionPolicy.workerEnabled(CONTEXT));
        } finally { sh.rollbackAndClose(); }
    }

    static SubmissionException roleRequired() {
        return new SubmissionException(403, "MOBILE_ROLE_REQUIRED", "Account requires the api-submission role");
    }

    static SubmissionException unavailable() {
        return new SubmissionException(503, "MOBILE_UNAVAILABLE", "Mobile submissions unavailable");
    }
}
