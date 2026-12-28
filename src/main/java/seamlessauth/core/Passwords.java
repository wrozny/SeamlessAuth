package seamlessauth.core;

import java.security.SecureRandom;

public final class Passwords {
    public static final int MAX_LENGTH = 128;
    /** Letters and digits without I, l, 1, O, o and 0, which are easy to confuse when a password is copied by hand. */
    static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
    /** With 56 characters to choose from, this gives 139 random bits. */
    static final int GENERATED_LENGTH = 24;
    private static final SecureRandom RANDOM = new SecureRandom();

    private Passwords() {}

    /** A random password that is also practical to read out and type after /login. */
    public static String generate() {
        StringBuilder password = new StringBuilder(GENERATED_LENGTH);
        for (int i = 0; i < GENERATED_LENGTH; i++) {
            password.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return password.toString();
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
