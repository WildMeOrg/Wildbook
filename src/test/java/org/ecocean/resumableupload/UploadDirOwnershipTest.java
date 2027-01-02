package org.ecocean.resumableupload;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.io.File;
import java.util.HashMap;
import javax.servlet.http.HttpServletRequest;
import org.ecocean.CommonConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

/**
 * Without a submissionId the legacy /import flow uploads into a username folder; the request must
 * not be able to pick another user's folder.
 */
class UploadDirOwnershipTest {
    @TempDir File root;

    private String uploadDirFor(String subdir, String remoteUser, boolean admin) throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getParameter("subdir")).thenReturn(subdir);
        when(request.getRemoteUser()).thenReturn(remoteUser);
        when(request.getSession()).thenReturn(mock(javax.servlet.http.HttpSession.class));
        when(request.isUserInRole("admin")).thenReturn(admin);
        try (MockedStatic<CommonConfiguration> cc = mockStatic(CommonConfiguration.class)) {
            cc.when(() -> CommonConfiguration.getUploadTmpDir(anyString())).thenReturn(
                root.getPath());
            return UploadServlet.getUploadDir(request, new HashMap<String, String>());
        }
    }

    @Test void anotherUsersFolderIsRefused() {
        assertThrows(UploadServlet.UploadRefusedException.class,
            () -> uploadDirFor("alice", "mallory", false));
        assertThrows(UploadServlet.UploadRefusedException.class,
            () -> uploadDirFor("alice/sub", "mallory", false));
        assertThrows(UploadServlet.UploadRefusedException.class,
            () -> uploadDirFor("alice", null, false));
    }

    @Test void ownFolderAndAdminStillWork() {
        assertDoesNotThrow(() -> uploadDirFor("alice", "alice", false));
        assertDoesNotThrow(() -> uploadDirFor("alice", "admin-user", true));
        assertDoesNotThrow(() -> uploadDirFor(null, "alice", false));
    }

    @Test void ownSubdirRule() {
        assertTrue(UploadPaths.isOwnSubdir("", null));
        assertTrue(UploadPaths.isOwnSubdir("alice", "alice"));
        assertTrue(UploadPaths.isOwnSubdir("alice/x", "alice"));
        assertFalse(UploadPaths.isOwnSubdir("alicex", "alice"));
        assertFalse(UploadPaths.isOwnSubdir("bob", "alice"));
        assertFalse(UploadPaths.isOwnSubdir("_anonymous/submission/x", "alice"));
    }
}
