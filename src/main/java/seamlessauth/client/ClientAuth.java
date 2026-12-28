package seamlessauth.client;

import com.mojang.brigadier.arguments.StringArgumentType;
import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLPaths;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import seamlessauth.SeamlessAuth;
import seamlessauth.core.AuthStatus;
import seamlessauth.core.CredentialStore;
import seamlessauth.core.Handshake;
import seamlessauth.core.PasswordArguments;
import seamlessauth.core.Passwords;
import seamlessauth.core.ServerIdentity;
import seamlessauth.net.Network;

/** The client half: answers the server's hello with a saved or newly generated password. Runs on the game thread. */
@Mod.EventBusSubscriber(modid = SeamlessAuth.MOD_ID, value = Dist.CLIENT)
public final class ClientAuth {
    private static final Logger LOGGER = SeamlessAuth.LOGGER;

    /** Login state of the current connection. */
    private static final class Session {
        final Handshake.Hello hello;
        final String address;
        final String playerName;
        boolean trusted;
        boolean loggedIn;
        /** The attempt waiting for a reply. */
        @Nullable Handshake.Client attempt;
        String attemptPassword;
        boolean attemptWasTyped;

        Session(Handshake.Hello hello, String address, String playerName) {
            this.hello = hello;
            this.address = address;
            this.playerName = playerName;
        }
    }

    @Nullable private static Session session;
    @Nullable private static CredentialStore credentials;

    private ClientAuth() {}

    // ---- Messages from the server ----

    public static void onHello(Handshake.Hello hello) {
        Minecraft minecraft = Minecraft.getInstance();
        session = new Session(hello, currentAddress(minecraft), minecraft.getUser().getName());
        try {
            if (credentials == null) {
                credentials = CredentialStore.load(credentialsFile());
            }
        } catch (IOException e) {
            // Do not overwrite the file: it may hold the only copy of other passwords.
            LOGGER.error("Cannot read saved passwords", e);
            show(text("store_unreadable", credentialsFile().toString()).withStyle(ChatFormatting.RED));
            return;
        }
        CredentialStore.Trust trust = credentials.check(session.address, hello.serverKey());
        LOGGER.info("Server {} has key {} ({})", session.address, ServerIdentity.fingerprint(hello.serverKey()), trust);
        switch (trust) {
            case TRUSTED, FIRST_USE -> {
                session.trusted = true;
                logInAutomatically(session);
            }
            case NEW_ADDRESS, KEY_CHANGED -> {
                String key = trust == CredentialStore.Trust.NEW_ADDRESS ? "new_address" : "key_changed";
                show(text(key, session.address, ServerIdentity.fingerprint(hello.serverKey())).withStyle(ChatFormatting.RED));
                show(text("how_to_trust").withStyle(ChatFormatting.YELLOW));
            }
        }
    }

    public static void onReply(byte[] sealedStatus) {
        Session current = session;
        if (current == null || current.attempt == null || credentials == null) {
            return;
        }
        AuthStatus status;
        try {
            status = current.attempt.openReply(sealedStatus);
        } catch (GeneralSecurityException e) {
            LOGGER.error("The server could not prove its identity", e);
            show(text("bad_reply").withStyle(ChatFormatting.RED));
            return;
        } finally {
            current.attempt = null;
        }

        if (!status.isSuccess()) {
            boolean savedPasswordFailed = status == AuthStatus.BAD_PASSWORD && !current.attemptWasTyped;
            String key = savedPasswordFailed ? "saved_password_rejected" : "status." + status.name().toLowerCase(Locale.ROOT);
            show(text(key).withStyle(ChatFormatting.RED));
            return;
        }
        current.loggedIn = true;
        try {
            credentials.confirm(current.hello.serverKey(), current.playerName, current.attemptPassword);
            credentials.trust(current.address, current.hello.serverKey());
        } catch (IOException e) {
            LOGGER.error("Cannot save the password", e);
            show(text("store_unwritable").withStyle(ChatFormatting.RED));
        }
        Component message = text("status." + status.name().toLowerCase(Locale.ROOT)).withStyle(ChatFormatting.GREEN);
        // A login nobody had to type needs no line in the chat, only a note above the hotbar.
        Minecraft.getInstance().player.displayClientMessage(message, !current.attemptWasTyped && status == AuthStatus.LOGGED_IN);
    }

    @SubscribeEvent
    public static void onDisconnect(ClientPlayerNetworkEvent.LoggingOut event) {
        session = null;
    }

    // ---- Sending ----

    private static void logInAutomatically(Session current) {
        Optional<String> saved = credentials.password(current.hello.serverKey(), current.playerName);
        if (current.hello.registered()) {
            if (saved.isPresent()) {
                send(current, false, saved.get(), false);
            } else {
                show(text("password_unknown").withStyle(ChatFormatting.YELLOW));
            }
            return;
        }
        String password = saved.orElseGet(Passwords::generate);
        try {
            if (saved.isEmpty()) {
                credentials.savePending(current.hello.serverKey(), current.playerName, password);
            }
        } catch (IOException e) {
            // Registering a password that cannot be saved would lock the player out next time.
            LOGGER.error("Cannot save the password", e);
            show(text("store_unwritable").withStyle(ChatFormatting.RED));
            return;
        }
        send(current, true, password, false);
    }

    private static void send(Session current, boolean register, String password, boolean typed) {
        try {
            current.attempt = new Handshake.Client(current.hello, current.playerName, new Handshake.Request(register, password));
        } catch (GeneralSecurityException e) {
            LOGGER.error("Cannot encrypt the login request", e);
            show(text("bad_reply").withStyle(ChatFormatting.RED));
            return;
        }
        current.attemptPassword = password;
        current.attemptWasTyped = typed;
        Network.CHANNEL.sendToServer(new Network.RequestPacket(current.attempt.sealed()));
    }

    // ---- Commands ----

    /**
     * On servers with the mod, the client handles /login and /register itself so that the password is sent
     * encrypted. On other servers "requires" hides them, and the server's own commands work as usual.
     */
    @SubscribeEvent
    public static void onRegisterCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("login").requires(source -> session != null)
                .then(Commands.argument(PasswordArguments.LOGIN, StringArgumentType.greedyString())
                        .executes(context -> sendTyped(false,
                                Optional.of(StringArgumentType.getString(context, PasswordArguments.LOGIN).trim())))));
        event.getDispatcher().register(Commands.literal("register").requires(source -> session != null)
                .then(Commands.argument(PasswordArguments.REGISTER, StringArgumentType.greedyString())
                        .executes(context -> sendTyped(true, PasswordArguments.repeated(
                                StringArgumentType.getString(context, PasswordArguments.REGISTER))))));
        event.getDispatcher().register(Commands.literal("authclient")
                .then(Commands.literal("trust").executes(context -> trustServer()))
                .then(Commands.literal("password").executes(context -> offerPassword())));
    }

    private static int sendTyped(boolean register, Optional<String> password) {
        Session current = session;
        if (current == null || current.loggedIn) {
            return fail("already_logged_in");
        }
        if (!current.trusted) {
            return fail("how_to_trust");
        }
        if (password.isEmpty()) {
            return fail("mismatch");
        }
        if (!Passwords.isWellFormed(password.get())) {
            return fail("status.unacceptable_password");
        }
        if (current.attempt != null) {
            return fail("busy");
        }
        send(current, register, password.get(), true);
        return 1;
    }

    private static int trustServer() {
        Session current = session;
        if (current == null || current.trusted || credentials == null) {
            return fail("nothing_to_trust");
        }
        try {
            credentials.trust(current.address, current.hello.serverKey());
        } catch (IOException e) {
            LOGGER.error("Cannot save the server key", e);
            return fail("store_unwritable");
        }
        current.trusted = true;
        show(text("now_trusted", current.address).withStyle(ChatFormatting.GREEN));
        logInAutomatically(current);
        return 1;
    }

    /** Lets the player log in from a computer without the mod. The password itself is not written to the chat or the log. */
    private static int offerPassword() {
        Session current = session;
        Optional<String> password = current == null || credentials == null
                ? Optional.empty() : credentials.password(current.hello.serverKey(), current.playerName);
        if (password.isEmpty()) {
            return fail("no_password");
        }
        show(text("copy_password").withStyle(style -> style.withColor(ChatFormatting.AQUA).withUnderlined(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, password.get()))));
        return 1;
    }

    private static int fail(String key) {
        show(text(key).withStyle(ChatFormatting.RED));
        return 0;
    }

    // ---- Helpers ----

    private static Path credentialsFile() {
        return FMLPaths.GAMEDIR.get().resolve("seamlessauth").resolve("client").resolve("credentials.json");
    }

    /** The address the player chose, not one the server claims: it is what tells a relay from the real server. */
    private static String currentAddress(Minecraft minecraft) {
        ServerData server = minecraft.getCurrentServer();
        if (server == null) {
            return String.valueOf(minecraft.getConnection().getConnection().getRemoteAddress());
        }
        ServerAddress address = ServerAddress.parseString(server.ip);
        return address.getHost().toLowerCase(Locale.ROOT) + ":" + address.getPort();
    }

    private static MutableComponent text(String key, Object... args) {
        return Component.translatable("seamlessauth." + key, args);
    }

    private static void show(Component message) {
        Minecraft.getInstance().player.displayClientMessage(message, false);
    }
}
