package org.ecocean.api.submission;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import org.apache.commons.codec.digest.DigestUtils;

/** Short-lived one-time PKCE grants. A restart or a different backend fails closed. */
final class MobileCodes {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private final Map<String, Grant> codes = new HashMap<>();

    static final class Grant {
        final String site, userId, username, challenge, redirect;
        final long expires;
        Grant(MobileSite site, String userId, String username, String challenge, long expires) {
            this.site = site.installation;
            this.redirect = site.redirect();
            this.userId = userId;
            this.username = username;
            this.challenge = challenge;
            this.expires = expires;
        }
    }

    static String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return ENCODER.encodeToString(bytes);
    }

    static boolean matches(String expected, String supplied) {
        return expected != null && supplied != null && MessageDigest.isEqual(
            expected.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8));
    }

    synchronized String issue(MobileSite site, String userId, String username, String challenge, long now) {
        codes.values().removeIf(c -> now >= c.expires || c.userId.equals(userId));
        if (codes.size() >= 1024) throw MobileSite.unavailable();
        String code = random();
        codes.put(DigestUtils.sha256Hex(code), new Grant(site, userId, username, challenge, now + 90_000));
        return code;
    }

    synchronized Grant redeem(MobileSite site, String code, String verifier, long now) {
        if (code == null || verifier == null || !verifier.matches("[A-Za-z0-9._~-]{43,128}"))
            throw invalidGrant();
        String key = DigestUtils.sha256Hex(code);
        Grant grant = codes.get(key);
        if (grant == null || now >= grant.expires || !site.installation.equals(grant.site) ||
                !site.redirect().equals(grant.redirect) ||
                !matches(grant.challenge, ENCODER.encodeToString(DigestUtils.sha256(verifier))))
            throw invalidGrant();
        codes.remove(key);
        return grant;
    }

    static SubmissionException invalidGrant() {
        return new SubmissionException(401, "INVALID_GRANT", "Sign in to Wildbook again");
    }
}
