package seamlessauth.server;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** Server messages are plain text, because players without the mod do not have its language files. */
enum Messages {
    PROMPT_LOGIN("To konto ma hasło. Wpisz: /login <hasło>",
            "This account has a password. Type: /login <password>"),
    PROMPT_REGISTER("Ustaw hasło do tego nicku. Wpisz: /register <hasło> <hasło>",
            "Set a password for this name. Type: /register <password> <password>"),
    NOT_LOGGED_IN("Najpierw się zaloguj.", "Log in first."),
    LOGGED_IN("Zalogowano.", "Logged in."),
    REGISTERED("Konto utworzone. Przy następnym wejściu wpisz /login <hasło>.",
            "Account created. Next time, type /login <password>."),
    ALREADY_LOGGED_IN("Jesteś już zalogowany.", "You are already logged in."),
    PASSWORD_CHANGED("Hasło zmienione.", "Password changed."),
    BAD_PASSWORD("Złe hasło.", "Wrong password."),
    NOT_REGISTERED("Ten nick nie ma jeszcze hasła. Użyj /register.", "This name has no password yet. Use /register."),
    ALREADY_REGISTERED("Ten nick ma już hasło. Użyj /login.", "This name already has a password. Use /login."),
    UNACCEPTABLE_PASSWORD("Hasło musi mieć od %s do %s znaków, bez spacji, i nie może być Twoim nickiem.",
            "The password must have %s to %s characters, no spaces, and must not be your name."),
    MISMATCH("Podaj to samo hasło dwa razy: /register <hasło> <hasło>",
            "Type the same password twice: /register <password> <password>"),
    BUSY("Serwer jest zajęty. Spróbuj za chwilę.", "The server is busy. Try again shortly."),
    THROTTLED("Za dużo prób. Spróbuj ponownie później.", "Too many attempts. Try again later."),
    TIMEOUT("Nie zalogowano na czas.", "You did not log in in time."),
    NAME_IN_USE("Gracz o tym nicku jest już zalogowany. Jeśli to Ty, spróbuj ponownie za minutę.",
            "A player with this name is already logged in. If that is you, try again in a minute."),
    WRONG_CASE("Ten nick jest zarejestrowany jako %s. Popraw wielkość liter.",
            "This name is registered as %s. Correct the letter case."),
    BAD_NAME("Nick może zawierać tylko litery A-Z, cyfry oraz znaki _ . + - (maksymalnie 16).",
            "Names may contain only A-Z, digits and _ . + - (16 at most)."),
    CLIENT_MOD_REQUIRED("Ten serwer wymaga moda Seamless Auth.", "This server requires the Seamless Auth mod."),
    NO_SAVED_PASSWORD("Ten nick należy do innego gracza. Ta instalacja Minecrafta nie ma zapisanego hasła do niego.",
            "This name belongs to another player. This Minecraft installation does not have its password saved."),
    LOGIN_DECLINED("Mod Seamless Auth na Twoim komputerze przerwał logowanie.",
            "The Seamless Auth mod on your computer stopped the login."),
    INTERNAL_ERROR("Błąd logowania. Powiadom operatora serwera.", "Login error. Tell the server operator."),
    RESET_BY_OPERATOR("Operator usunął hasło do tego nicku. Wejdź ponownie, aby ustawić nowe.",
            "An operator removed this name's password. Join again to set a new one."),

    ADMIN_UNLOCKED("Odblokowano %s: hash usunięty. Nick przejmie pierwsza osoba, która teraz wejdzie i ustawi hasło.",
            "Unlocked %s: hash deleted. The first person to join now and set a password gets the name."),
    ADMIN_UNKNOWN("Nick %s nie jest zarejestrowany.", "%s is not registered."),
    ADMIN_INFO("%s: zarejestrowany %s", "%s: registered %s"),
    ADMIN_FINGERPRINT("Odcisk klucza serwera: %s", "Server key fingerprint: %s"),
    ADMIN_INACTIVE("Seamless Auth jest nieaktywny (serwer działa w online-mode).",
            "Seamless Auth is inactive (the server runs in online mode).");

    private final String pl;
    private final String en;

    Messages(String pl, String en) {
        this.pl = pl;
        this.en = en;
    }

    MutableComponent text(Object... args) {
        String template = ServerConfig.LANGUAGE.get() == ServerConfig.Language.EN ? en : pl;
        return Component.literal(args.length == 0 ? template : String.format(template, args));
    }

    MutableComponent error(Object... args) {
        return text(args).withStyle(ChatFormatting.RED);
    }

    MutableComponent success(Object... args) {
        return text(args).withStyle(ChatFormatting.GREEN);
    }

    MutableComponent prompt(Object... args) {
        return text(args).withStyle(ChatFormatting.YELLOW);
    }
}
