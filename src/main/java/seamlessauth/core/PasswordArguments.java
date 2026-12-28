package seamlessauth.core;

import java.util.Optional;

/** Arguments of /login and /register, shared by the server and client versions of the commands. */
public final class PasswordArguments {
    public static final String LOGIN = "password";
    /** One argument that the game displays as {@code <password> <password>}: it takes two words, checked by {@link #repeated}. */
    public static final String REGISTER = "password> <password";

    private PasswordArguments() {}

    /** The password, if the text is the same word twice. */
    public static Optional<String> repeated(String text) {
        String[] words = text.trim().split("\\s+");
        return words.length == 2 && words[0].equals(words[1]) ? Optional.of(words[0]) : Optional.empty();
    }
}
