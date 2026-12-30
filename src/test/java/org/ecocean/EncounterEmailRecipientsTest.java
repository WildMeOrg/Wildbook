package org.ecocean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ThreadPoolExecutor;
import javax.servlet.http.HttpServletRequest;
import org.ecocean.servlet.IndividualAddEncounter;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.ShepherdProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

/**
 * Who gets which email when an encounter is submitted or identified (#1887).
 */
class EncounterEmailRecipientsTest {
    private Encounter enc;
    private final ThreadPoolExecutor executor = mock(ThreadPoolExecutor.class);

    private static List<User> user(String email) {
        User user = mock(User.class);
        List<User> users = new ArrayList<>();

        when(user.getEmailAddress()).thenReturn(email);
        when(user.getReceiveEmails()).thenReturn(true);
        users.add(user);
        return users;
    }

    @BeforeEach void setUp() {
        enc = new Encounter();
        enc.setId("enc-id");
        enc.setSubmitters(user("submitter@example.org"));
        enc.setInformOthers(user("informed@example.org"));
    }

    // runs the code and returns "language recipient template" of every email it creates
    private Set<String> emailsFrom(Runnable code) {
        Set<String> emails = new TreeSet<>();

        try (MockedStatic<CommonConfiguration> conf = mockStatic(CommonConfiguration.class);
             MockedStatic<ShepherdProperties> props = mockStatic(ShepherdProperties.class);
             MockedStatic<MailThreadExecutorService> mail = mockStatic(
                 MailThreadExecutorService.class);
             MockedStatic<NotificationMailer> tags = mockStatic(NotificationMailer.class,
                 CALLS_REAL_METHODS);
             MockedConstruction<NotificationMailer> mailers = mockConstruction(
                 NotificationMailer.class, (mock, ctx) -> emails.add(ctx.arguments().get(1) + " " +
                 ctx.arguments().get(2) + " " + ctx.arguments().get(3)))) {
            conf.when(() -> CommonConfiguration.sendEmailNotifications(anyString()))
                .thenReturn(true);
            conf.when(() -> CommonConfiguration.getServerURI(any(Shepherd.class)))
                .thenReturn(URI.create("https://wildbook.example.org"));
            conf.when(() -> CommonConfiguration.getNewSubmissionEmail(anyString()))
                .thenReturn("submissions@example.org");
            conf.when(() -> CommonConfiguration.getAutoEmailAddress(anyString()))
                .thenReturn("webmaster@example.org");
            props.when(() -> ShepherdProperties.getProperties(anyString(), anyString(),
                anyString())).thenReturn(new Properties());
            mail.when(() -> MailThreadExecutorService.getExecutorService()).thenReturn(executor);
            tags.when(() -> NotificationMailer.createBasicTagMap(any(Encounter.class)))
                .thenReturn(new HashMap<String, String>());
            tags.when(() -> NotificationMailer.createBasicTagMap(any(HttpServletRequest.class),
                any(MarkedIndividual.class), any(Encounter.class)))
                .thenReturn(new HashMap<String, String>());
            code.run();
        }
        verify(executor).shutdown();
        return emails;
    }

    @Test void aSubmissionIsSentToTheSiteAndToEveryoneOnTheEncounter() {
        Shepherd shepherd = mock(Shepherd.class);

        when(shepherd.getContext()).thenReturn("context0");
        assertEquals(Set.of("en submissions@example.org newSubmission-summary",
            "en submitter@example.org newSubmission", "en informed@example.org newSubmission"),
            emailsFrom(() -> enc.sendCreationEmails(shepherd, "en")));
    }

    @Test void anIdentificationIsSentToEveryoneOnTheEncounterAndTheIndividual() {
        MarkedIndividual indiv = mock(MarkedIndividual.class);

        when(indiv.getAllEmailsToUpdate()).thenReturn(List.of("submitter@example.org",
            "informed@example.org", "earlier@example.org"));
        assertEquals(Set.of("en webmaster@example.org individualAddEncounter",
            "en submitter@example.org individualAddEncounter",
            "en informed@example.org individualAddEncounter",
            "en earlier@example.org individualUpdate"),
            emailsFrom(() -> IndividualAddEncounter.sendEmails(mock(HttpServletRequest.class),
            indiv, false, enc, "context0", "en")));
    }
}
