package org.ecocean.api.submission;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.ResourceBundle;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import org.apache.shiro.SecurityUtils;
import org.ecocean.User;
import org.ecocean.api.auth.JwtService;
import org.ecocean.security.SubmissionAuthenticationFilter;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONObject;

/** Browser consent uses Shiro. Token redemption has no cookie or password fallback. */
public final class MobileAuthorization extends HttpServlet {
    static final String AUTHORIZE = "/wildbook-mobile/authorize";
    static final String EXCHANGE = "/api/v3/mobile-auth";
    private static final String PENDING = MobileAuthorization.class.getName();
    private static final MobileCodes CODES = new MobileCodes();

    @Override protected void service(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "strict-origin");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Content-Security-Policy",
            "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
        try {
            MobileSite site = MobileSite.forRequest(request);
            String route = request.getServletPath();
            boolean get = "GET".equals(request.getMethod());
            if (!get && !"POST".equals(request.getMethod())) { response.setStatus(405); return; }
            if (EXCHANGE.equals(route)) {
                JwtService jwt = JwtService.fromConfig(MobileSite.CONTEXT);
                if (!jwt.isEnabled() || !jwt.canVerify()) throw MobileSite.unavailable();
                response.setContentType("application/json;charset=UTF-8");
                JSONObject result = get ? site.describe() : exchange(site, request, jwt);
                response.getWriter().write(result.toString());
            } else if (AUTHORIZE.equals(route)) {
                if (!SecurityUtils.getSubject().isAuthenticated()) throw MobileCodes.invalidGrant();
                if (get) consent(site, request, response);
                else answer(site, request, response);
            } else if (get && "/wildbook-mobile/return".equals(route)) {
                // Only reached when OS association fails. The fragment stays in the browser.
                response.setContentType("text/plain;charset=UTF-8");
                response.getWriter().write(copy(request.getLocale()).getString("returnFailed"));
            } else response.setStatus(404);
        } catch (RuntimeException e) {
            SubmissionException problem = e instanceof SubmissionException ?
                (SubmissionException)e : MobileSite.unavailable();
            if (AUTHORIZE.equals(request.getServletPath())) {
                response.setStatus(problem.status);
                response.setContentType("text/plain;charset=UTF-8");
                response.getWriter().write(copy(request.getLocale()).getString("tryAgain"));
            } else SubmissionAuthenticationFilter.error(response, problem);
        }
    }

    static JSONObject parameters(MobileSite site, HttpServletRequest request) {
        String state = request.getParameter("state");
        String challenge = request.getParameter("code_challenge");
        if (!MobileSite.CLIENT.equals(request.getParameter("client_id")) ||
                !site.redirect().equals(request.getParameter("redirect_uri")) ||
                !"code".equals(request.getParameter("response_type")) ||
                !"S256".equals(request.getParameter("code_challenge_method")) ||
                state == null || !state.matches("[A-Za-z0-9_-]{43}") ||
                challenge == null || !challenge.matches("[A-Za-z0-9_-]{43}"))
            throw MobileCodes.invalidGrant();
        String language = request.getParameter("ui_locales");
        return new JSONObject().put("state", state).put("challenge", challenge)
            .put("lang", language != null && language.matches("en|fr|es|de|it") ? language : "en");
    }

    private static JSONObject browserAccount(HttpServletRequest request) {
        Shepherd sh = new Shepherd(MobileSite.CONTEXT);
        try {
            sh.beginDBTransaction();
            User principal = sh.getUser(request);
            if (principal == null) throw MobileCodes.invalidGrant();
            User user = MobileSite.human(sh, principal.getId());
            return new JSONObject().put("id", user.getId()).put("name", user.getUsername());
        } finally { sh.rollbackAndClose(); }
    }

    private static ResourceBundle copy(Locale locale) {
        return ResourceBundle.getBundle("org.ecocean.submission.MobileConsent", locale,
            ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES));
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static void consent(MobileSite site, HttpServletRequest req, HttpServletResponse res) throws IOException {
        JSONObject pending = parameters(site, req);
        JSONObject account = browserAccount(req);
        String proof = MobileCodes.random(), lang = pending.getString("lang");
        ResourceBundle t = copy(Locale.forLanguageTag(lang));
        pending.put("account", account).put("proof", proof).put("installation", site.installation)
            .put("redirect", site.redirect()).put("until", System.currentTimeMillis() + 5 * 60_000);
        req.getSession().setAttribute(PENDING, pending.toString());
        res.setContentType("text/html;charset=UTF-8");
        res.getWriter().write("<!doctype html><html lang='" + lang + "'><meta charset='utf-8'>" +
            "<meta name='viewport' content='width=device-width,initial-scale=1'><title>Wildbook Mobile</title>" +
            "<style>body{font:1.1rem/1.5 system-ui;color:#173245;max-width:30rem;margin:auto;padding:1.5rem;" +
            "overflow-wrap:anywhere}button{font:inherit;display:block;width:100%;padding:.65rem;margin-top:1rem;" +
            "background:white;color:#173245;border:1px solid;border-radius:.7rem}" +
            "button:first-of-type{background:#006951;color:white}</style>" +
            "<main><h1>Wildbook Mobile</h1><strong>" + escape(account.getString("name")) +
            "</strong><br>" + escape(site.instance) + "<p>" + t.getString("permission") + "</p>" +
            "<form method='post' action='" + AUTHORIZE + "'>" +
            "<input type='hidden' name='proof' value='" + proof + "'>" +
            "<button name='action' value='allow'>" + t.getString("allow") + "</button>" +
            "<button name='action' value='switch'>" + t.getString("switch") + "</button>" +
            "<button name='action' value='deny'>" + t.getString("deny") + "</button></form></main></html>");
    }

    private static void answer(MobileSite site, HttpServletRequest req, HttpServletResponse res) {
        HttpSession session = req.getSession(false);
        if (session == null || !site.instance.equals(req.getHeader("Origin"))) throw MobileCodes.invalidGrant();
        JSONObject pending;
        synchronized (session) {
            String value = (String)session.getAttribute(PENDING);
            if (value == null) throw MobileCodes.invalidGrant();
            pending = new JSONObject(value);
            if (!MobileCodes.matches(pending.getString("proof"), req.getParameter("proof")))
                throw MobileCodes.invalidGrant();
            session.removeAttribute(PENDING);
        }
        JSONObject account = browserAccount(req);
        long now = System.currentTimeMillis();
        if (now >= pending.getLong("until") || !site.installation.equals(pending.getString("installation")) ||
                !site.redirect().equals(pending.getString("redirect")) ||
                !account.similar(pending.getJSONObject("account"))) throw MobileCodes.invalidGrant();
        String state = pending.getString("state"), challenge = pending.getString("challenge");
        String action = req.getParameter("action");
        String target;
        if ("switch".equals(action)) {
            SecurityUtils.getSubject().logout();
            target = site.instance + AUTHORIZE + "?client_id=" + MobileSite.CLIENT +
                "&response_type=code&redirect_uri=" + url(site.redirect()) +
                "&code_challenge_method=S256&state=" + state + "&code_challenge=" + challenge +
                "&ui_locales=" + pending.getString("lang");
        } else {
            String result = "error=access_denied";
            if ("allow".equals(action)) result = "code=" + CODES.issue(site, account.getString("id"),
                account.getString("name"), challenge, now);
            target = site.redirect() + "#" + result + "&state=" + state + "&iss=" + url(site.instance);
        }
        res.setStatus(303);
        res.setHeader("Location", target);
    }

    private static String url(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }

    private static JSONObject exchange(MobileSite site, HttpServletRequest req, JwtService jwt) throws IOException {
        byte[] body = req.getInputStream().readNBytes(1025);
        if (body.length > 1024 || req.getQueryString() != null) throw MobileCodes.invalidGrant();
        JSONObject json = SubmissionJson.parse(body);
        SubmissionJson.keys(json, "grant_type", "client_id", "redirect_uri", "code", "code_verifier");
        if (!"authorization_code".equals(json.opt("grant_type")) ||
                !MobileSite.CLIENT.equals(json.opt("client_id")) ||
                !site.redirect().equals(json.opt("redirect_uri"))) throw MobileCodes.invalidGrant();
        MobileCodes.Grant grant = CODES.redeem(site, json.optString("code"), json.optString("code_verifier"),
            System.currentTimeMillis());
        JSONObject status = site.account(grant.userId, false, false);
        if (!grant.username.equals(status.getString("username"))) throw MobileCodes.invalidGrant();
        boolean submit = status.getBoolean("hasRole") && status.getBoolean("mobileEnabled");
        long seconds = MobileSite.lifetime();
        String token = jwt.signMobile(grant.userId, site.instance, site.installation, seconds * 1000, submit);
        return status.put("writeToken", submit).put("token", token).put("expiresInSeconds", seconds);
    }
}
