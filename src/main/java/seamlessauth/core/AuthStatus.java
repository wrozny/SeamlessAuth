package seamlessauth.core;

/** Outcome of an attempt. Sent by ordinal: add new values only at the end, and raise the protocol version. */
public enum AuthStatus {
    LOGGED_IN,
    REGISTERED,
    BAD_PASSWORD,
    NOT_REGISTERED,
    ALREADY_REGISTERED,
    UNACCEPTABLE_PASSWORD,
    THROTTLED,
    CHANGED;

    public boolean isSuccess() {
        return this == LOGGED_IN || this == REGISTERED || this == CHANGED;
    }
}
