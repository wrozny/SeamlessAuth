package seamlessauth.server;

import net.minecraftforge.common.ForgeConfigSpec;
import seamlessauth.core.PasswordHasher;

public final class ServerConfig {
    public enum Language { EN, PL }

    public static final ForgeConfigSpec SPEC;
    public static final ForgeConfigSpec.EnumValue<Language> LANGUAGE;
    public static final ForgeConfigSpec.IntValue LOGIN_TIMEOUT_SECONDS;
    public static final ForgeConfigSpec.IntValue ATTEMPTS_PER_CONNECTION;
    public static final ForgeConfigSpec.IntValue FAILURES_PER_IP;
    public static final ForgeConfigSpec.IntValue REGISTRATIONS_PER_IP;
    public static final ForgeConfigSpec.IntValue MIN_PASSWORD_LENGTH;
    public static final ForgeConfigSpec.IntValue PBKDF2_ITERATIONS;
    public static final ForgeConfigSpec.IntValue ADMIN_PERMISSION_LEVEL;
    public static final ForgeConfigSpec.BooleanValue REQUIRE_CLIENT_MOD;
    public static final ForgeConfigSpec.BooleanValue FORCE_SEAMLESS_LOGIN;
    public static final ForgeConfigSpec.BooleanValue SAME_IP_TAKEOVER;
    public static final ForgeConfigSpec.BooleanValue ENABLE_IN_ONLINE_MODE;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        LANGUAGE = b.comment("Language of server messages: EN or PL")
                .defineEnum("language", Language.EN);
        LOGIN_TIMEOUT_SECONDS = b.comment("Seconds a player has to log in before being disconnected")
                .defineInRange("loginTimeoutSeconds", 120, 15, 600);
        ATTEMPTS_PER_CONNECTION = b.comment("Wrong passwords allowed before the player is disconnected")
                .defineInRange("attemptsPerConnection", 5, 1, 100);
        FAILURES_PER_IP = b.comment("Wrong passwords allowed from one IP address in 10 minutes; 0 turns the limit off",
                        "Connections from this machine (a tunnel or proxy) are counted per player name instead")
                .defineInRange("failuresPerIp", 15, 0, 10_000);
        REGISTRATIONS_PER_IP = b.comment("New accounts allowed from one IP address in an hour; 0 turns the limit off")
                .defineInRange("registrationsPerIp", 5, 0, 10_000);
        MIN_PASSWORD_LENGTH = b.comment("Shortest password /register accepts")
                .defineInRange("minPasswordLength", 8, 4, 64);
        PBKDF2_ITERATIONS = b.comment("Cost of hashing. After an increase, each hash is upgraded at the player's next login")
                .defineInRange("pbkdf2Iterations", PasswordHasher.MIN_ITERATIONS, PasswordHasher.MIN_ITERATIONS, 5_000_000);
        ADMIN_PERMISSION_LEVEL = b.comment("Operator level needed for /seamlessauth")
                .defineInRange("adminPermissionLevel", 3, 1, 4);
        REQUIRE_CLIENT_MOD = b.comment("true: admit only players who have the mod, so that no password is ever sent unencrypted")
                .define("requireClientMod", false);
        FORCE_SEAMLESS_LOGIN = b.comment("true: check the saved password while connecting, before the player enters the world",
                        "Whoever does not have it saved is disconnected at once. There is no /login or /register, and the mod is required")
                .define("forceSeamlessLogin", false);
        SAME_IP_TAKEOVER = b.comment("true: after a lost connection, a player can return at once from the same IP address",
                        "Never applies to connections from this machine (a tunnel or proxy)")
                .define("sameIpTakeover", true);
        ENABLE_IN_ONLINE_MODE = b.comment("true: require passwords even with online-mode=true")
                .define("enableInOnlineMode", false);
        SPEC = b.build();
    }

    private ServerConfig() {}
}
