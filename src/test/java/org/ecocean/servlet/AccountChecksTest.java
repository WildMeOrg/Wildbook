package org.ecocean.servlet;

import javax.servlet.http.HttpServletRequest;
import org.ecocean.User;
import org.ecocean.security.Collaboration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AccountChecksTest {
    @Test void onlyTheInvitedUserApprovesAPendingInvite() {
        Collaboration collab = new Collaboration("alice", "bob");
        collab.setEditInitiator("alice");
        assertFalse(Collaborate.canApprove(collab, "alice"));
        assertTrue(Collaborate.canApprove(collab, "bob"));
        assertFalse(Collaborate.canApprove(collab, "mallory"));
    }

    @Test void aRejectedInviteCannotBeApprovedByEitherSide() {
        Collaboration collab = new Collaboration("alice", "bob");
        collab.setState(Collaboration.STATE_REJECTED);
        collab.setEditInitiator(null);
        assertFalse(Collaborate.canApprove(collab, "alice"));
        assertFalse(Collaborate.canApprove(collab, "bob"));
    }

    @Test void eitherSideStepsDownFromEditAccess() {
        Collaboration collab = new Collaboration("alice", "bob");
        collab.setState(Collaboration.STATE_EDIT_PRIV);
        collab.setEditInitiator("alice");
        assertTrue(Collaborate.canApprove(collab, "alice"));
        assertTrue(Collaborate.canApprove(collab, "bob"));
        assertFalse(Collaborate.canApprove(collab, "mallory"));
    }

    @Test void editInvitesNeedAnApprovedCollaboration() {
        Collaboration collab = new Collaboration("alice", "bob");
        for (String state : new String[] { Collaboration.STATE_INITIALIZED,
            Collaboration.STATE_REJECTED, Collaboration.STATE_EDIT_PENDING_PRIV,
            Collaboration.STATE_EDIT_PRIV }) {
            collab.setState(state);
            assertFalse(Collaborate.canInviteToEdit(collab), state);
        }
        collab.setState(Collaboration.STATE_APPROVED);
        assertTrue(Collaborate.canInviteToEdit(collab));
    }

    @Test void onlyParticipantsChangeAnExistingCollaboration() {
        Collaboration collab = new Collaboration("alice", "bob");
        assertTrue(Collaborate.isParticipant(collab, "alice"));
        assertTrue(Collaborate.isParticipant(collab, "bob"));
        assertFalse(Collaborate.isParticipant(collab, "mallory"));
        assertFalse(Collaborate.isParticipant(collab, null));
    }

    @Test void selfUpdateChecksTheCurrentPassword() {
        String salt = ServletUtilities.getSalt().toHex();
        User user = new User("u", ServletUtilities.hashAndSaltPassword("old-pass", salt), salt);
        user.setEmailAddress("u@example.org");
        assertTrue(UserSelfUpdate.currentPasswordMatches(user, "old-pass"));
        assertFalse(UserSelfUpdate.currentPasswordMatches(user, "wrong"));
        assertFalse(UserSelfUpdate.currentPasswordMatches(user, null));

        assertTrue(UserSelfUpdate.needsCurrentPassword(user, "new-pass", "u@example.org"));
        assertTrue(UserSelfUpdate.needsCurrentPassword(user, "", "other@example.org"));
        assertTrue(UserSelfUpdate.needsCurrentPassword(user, "", ""));
        assertFalse(UserSelfUpdate.needsCurrentPassword(user, "", "u@example.org"));
        assertFalse(UserSelfUpdate.needsCurrentPassword(user, "", null));
    }

    @Test void resetLinkExpiresAfterADay() {
        long now = 1_800_000_000_000L;
        assertTrue(UserResetPassword.linkStillValid(String.valueOf(now - 60_000), now));
        assertFalse(UserResetPassword.linkStillValid(
            String.valueOf(now - UserResetPassword.LINK_LIFETIME_MILLIS - 1), now));
        assertFalse(UserResetPassword.linkStillValid(String.valueOf(now + 60_000), now));
        assertFalse(UserResetPassword.linkStillValid("abc", now));
        assertFalse(UserResetPassword.linkStillValid(null, now));
    }

    @Test void resetCodeNeedsMoreThanTheStoredValues() {
        User user = new User("someone", "storedpassword", "00ff");
        String code = UserResetPassword.resetCode(user, "123");
        assertEquals(code, UserResetPassword.resetCode(user, "123"));
        assertNotEquals(code, UserResetPassword.resetCode(user, "124"));
        assertNotEquals(code,
            ServletUtilities.hashAndSaltPassword("storedpassword12300ff", "00ff"));
        assertNotEquals(code, ServletUtilities.hashAndSaltPassword(
            user.getUUID() + "storedpassword123", "00ff"));
        assertNotEquals(code, UserResetPassword.resetCode(
            new User("other", "storedpassword", "00ff"), "123"), "belongs to one account");
        user.setSalt("11ee");
        assertNotEquals(code, UserResetPassword.resetCode(user, "123"), "a new salt changes the code");
    }

    @Test void resetLinkUsesTheConfiguredServerUrl() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getScheme()).thenReturn("http");
        when(req.getServerName()).thenReturn("other.example");
        when(req.getServerPort()).thenReturn(80);
        when(req.getContextPath()).thenReturn("");
        assertEquals("https://wildbook.example",
            UserResetPasswordSendEmail.siteURL(null, "https://wildbook.example/", req));
        assertEquals("https://wildbook.example",
            UserResetPasswordSendEmail.siteURL("https://wildbook.example/", "https://old.example", req));
        assertEquals("http://other.example", UserResetPasswordSendEmail.siteURL("", null, req));
    }
}
