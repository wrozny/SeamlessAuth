package seamlessauth.core;

import java.security.SecureRandom;
import java.util.Base64;

public final class Passwords {
    public static final int MAX_LENGTH = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private Passwords() {}

    /** 256 random bits, using only characters that can also be typed after /login. */
    public static String generate() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Rules for a new password. */
    public static boolean isAcceptable(String password, String playerName, int minLength) {
        return isWellFormed(password)
                && password.length() >= minLength
                && !password.equalsIgnoreCase(playerName);
    }

    /** Rules for any submitted password. Bounds the work done for hostile input. */
    public static boolean isWellFormed(String password) {
        return !password.isEmpty()
                && password.length() <= MAX_LENGTH
                && password.chars().noneMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c));
    }
}
