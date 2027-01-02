package org.ecocean.api.submission;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.UUID;
import io.jsonwebtoken.JwtException;
import org.ecocean.api.auth.JwtService;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MobileAuthorizationTest {
    static final String SITE = "https://example.org", ID = UUID.randomUUID().toString();
    static final String ACCOUNT = UUID.randomUUID().toString();
    static final MobileSite site = new MobileSite(SITE, ID);
    // Public S256 example from RFC 7636 Appendix B.
    static final String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
    static final String challenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";

    @Test void originAndInstallationAreRequired() {
        for (String uri : new String[] {"http://example.org", "https://u@example.org",
                "https://example.org/?a", "https://example.org/#", "https://example.org/path", ""})
            assertThrows(SubmissionException.class, () -> new MobileSite(uri, ID));
        assertThrows(SubmissionException.class, () -> new MobileSite(SITE, null));
        assertEquals(SITE + "/wildbook-mobile/return", site.redirect());
    }

    @Test void codesAreBoundToSiteAccountChallengeAndAreSingleUse() {
        MobileCodes codes = new MobileCodes();
        String k = codes.issue(site, ACCOUNT, "field", challenge, 1000);
        assertThrows(SubmissionException.class, () -> codes.redeem(site, k, challenge, 1001));
        assertThrows(SubmissionException.class, () -> codes.redeem(new MobileSite("https://example.net", ID), k, verifier, 1001));
        assertEquals(ACCOUNT, codes.redeem(site, k, verifier, 1001).userId);
        assertThrows(SubmissionException.class, () -> codes.redeem(site, k, verifier, 1001));
        String old = codes.issue(site, ACCOUNT, "field", challenge, 1000);
        assertThrows(SubmissionException.class, () -> codes.redeem(site, old, verifier, 91000));
    }

    @Test void nativeAndIntegrationCredentialsAreMutuallyExclusive() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        JwtService jwt = JwtService.fromBase64Keys(Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()),
            Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()), "unit", "unit");
        String mobile = jwt.signMobile(ACCOUNT, SITE, ID, 60_000, true);
        assertEquals(ACCOUNT, jwt.verifyMobile(mobile, SITE, ID).getPayload().getSubject());
        assertThrows(JwtException.class, () -> jwt.verify(mobile));
        assertThrows(JwtException.class, () -> jwt.verifySubmission(mobile));
        assertThrows(JwtException.class, () -> jwt.verifyMobile(mobile, SITE, UUID.randomUUID().toString()));
        assertThrows(JwtException.class, () -> jwt.verifyMobile(mobile, "https://example.net", ID));
        String ordinary = jwt.signSubmission(ACCOUNT, "context0", 60_000, SubmissionPolicy.WRITE);
        assertThrows(JwtException.class, () -> jwt.verifyMobile(ordinary, SITE, ID));
    }
}
