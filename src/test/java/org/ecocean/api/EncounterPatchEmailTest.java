package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import javax.jdo.PersistenceManagerFactory;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.servlet.IndividualAddEncounter;
import org.ecocean.servlet.ReCAPTCHA;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.ShepherdPMF;
import org.ecocean.User;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

/**
 * Setting an encounter's individual through PATCH sends the identification emails (#1887).
 */
class EncounterPatchEmailTest {
    private static final String ENC_ID = "00000000-0000-0000-0000-000000000000";
    private Encounter enc;
    private boolean notificationsOn = true;
    private RuntimeException emailFailure = null;

    @BeforeEach void setUp() {
        enc = new Encounter();
        enc.setId(ENC_ID);
        enc.setSubmitterID("ownerUser");
    }

    private static MarkedIndividual individual(String id, int numEncounters) {
        MarkedIndividual indiv = mock(MarkedIndividual.class);

        when(indiv.getId()).thenReturn(id);
        when(indiv.getNumEncounters()).thenReturn(numEncounters);
        return indiv;
    }

    private interface Check { void on(MockedStatic<IndividualAddEncounter> emails); }

    private void patch(String op, MarkedIndividual indiv, Check check) throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        StringWriter out = new StringWriter();
        User owner = mock(User.class);
        JSONObject patchOp = new JSONObject().put("op", op).put("path", "individualId");

        if (!"remove".equals(op)) patchOp.put("value", indiv.getId());
        String indivId = indiv.getId();
        when(owner.getUsername()).thenReturn("ownerUser");
        when(response.getWriter()).thenReturn(new PrintWriter(out));
        when(request.getRequestURI()).thenReturn("/api/v3/encounters/" + ENC_ID);
        when(request.getMethod()).thenReturn("PATCH");
        when(request.getReader()).thenReturn(new BufferedReader(new StringReader("[" + patchOp +
            "]")));
        try (MockedConstruction<Shepherd> sh = mockConstruction(Shepherd.class, (mock, ctx) -> {
                 when(mock.getEncounter(any(String.class))).thenReturn(enc);
                 when(mock.getMarkedIndividual(indivId)).thenReturn(indiv);
                 when(mock.getUser(any(HttpServletRequest.class))).thenReturn(owner);
             });
             MockedStatic<ShepherdPMF> pmf = mockStatic(ShepherdPMF.class);
             MockedStatic<ReCAPTCHA> captcha = mockStatic(ReCAPTCHA.class);
             MockedStatic<CommonConfiguration> conf = mockStatic(CommonConfiguration.class,
                 CALLS_REAL_METHODS);
             MockedStatic<IndividualAddEncounter> emails = mockStatic(
                 IndividualAddEncounter.class)) {
            pmf.when(() -> ShepherdPMF.getPMF(any(String.class))).thenReturn(mock(
                PersistenceManagerFactory.class));
            captcha.when(() -> ReCAPTCHA.sessionIsHuman(any(HttpServletRequest.class)))
                .thenReturn(true);
            conf.when(() -> CommonConfiguration.sendEmailNotifications(anyString()))
                .thenReturn(notificationsOn);
            if (emailFailure != null)
                emails.when(() -> IndividualAddEncounter.sendEmails(any(), any(), anyBoolean(),
                    any(), any(), any())).thenThrow(emailFailure);
            new BaseObject().doPatch(request, response);
            verify(response).setStatus(200);
            assertEquals(true, new JSONObject(out.toString()).getBoolean("success"));
            check.on(emails);
        }
    }

    private Check sent(MarkedIndividual indiv, boolean isNew) {
        return emails -> emails.verify(() -> IndividualAddEncounter.sendEmails(any(), eq(indiv),
                eq(isNew), eq(enc), anyString(), anyString()));
    }

    private Check nothingSent() {
        return emails -> emails.verify(() -> IndividualAddEncounter.sendEmails(any(), any(),
                anyBoolean(), any(), any(), any()), never());
    }

    @Test void aNewIndividualIsAnnounced() throws Exception {
        MarkedIndividual indiv = individual("new-indiv", 1);

        patch("replace", indiv, sent(indiv, true));
    }

    @Test void aResightingIsAnnounced() throws Exception {
        MarkedIndividual indiv = individual("known-indiv", 3);

        patch("replace", indiv, sent(indiv, false));
    }

    @Test void settingTheSameIndividualAgainSendsNothing() throws Exception {
        MarkedIndividual indiv = individual("known-indiv", 3);

        enc.setIndividual(indiv);
        patch("replace", indiv, nothingSent());
    }

    @Test void removingTheIndividualSendsNothing() throws Exception {
        MarkedIndividual indiv = individual("known-indiv", 3);

        enc.setIndividual(indiv);
        patch("remove", indiv, nothingSent());
    }

    @Test void nothingIsSentWhenNotificationsAreOff() throws Exception {
        notificationsOn = false;
        patch("replace", individual("new-indiv", 1), nothingSent());
    }

    @Test void anEmailFailureDoesNotFailThePatch() throws Exception {
        MarkedIndividual indiv = individual("known-indiv", 3);

        emailFailure = new RuntimeException("mail is down");
        patch("replace", indiv, emails -> assertEquals(indiv, enc.getIndividual()));
    }
}
