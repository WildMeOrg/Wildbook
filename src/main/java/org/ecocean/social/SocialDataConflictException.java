package org.ecocean.social;

/**
 * Two individuals can't be merged until a researcher settles a difference in their social data. The
 * message is safe to show to the user who asked for the merge.
 */
public class SocialDataConflictException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public SocialDataConflictException(String message) {
        super(message);
    }
}
