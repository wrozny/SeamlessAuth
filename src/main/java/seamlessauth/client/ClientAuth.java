package seamlessauth.client;

import com.mojang.brigadier.arguments.StringArgumentType;
import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.client.event.ScreenEvent;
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
import seamlessauth.mixin.ClientHandshakeAccessor;
import seamlessauth.net.LoginExchange;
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
        /** The server checks the password before the player joins, so nothing can be typed. */
        boolean beforeJoining;
        /** The attempt waiting for a reply. */
        @Nullable Handshake.Client attempt;
        Handshake.Request attemptRequest;
        boolean attemptWasTyped;
        /** The password the server accepted. A change has to repeat it. */
        String password;
        /** Told how a password change ended. */
        @Nullable BiConsumer<Boolean, Component> changeListener;

        Session(Handshake.Hello hello, String address, String playerName) {
            this.hello = hello;
            this.address = address;
            this.playerName = playerName;
        }
    }

    @Nullable private static Session session;
    @Nullable private static CredentialStore credentials;
    /** Shown instead of the game's screen when the login ends before joining. */
    @Nullable private static Screen afterDisconnect;
    /** Shown in the chat as soon as there is one. */
    @Nullable private static Component afterJoining;

    private ClientAuth() {}

    // ---- Messages from the server ----

    public static void onHello(Handshake.Hello hello) {
        Minecraft minecraft = Minecraft.getInstance();
        session = new Session(hello, currentAddress(minecraft.getCurrentServer(), minecraft.getConnection().getConnection()), minecraft.getUser().getName());
        try {
            credentials();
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

        if (current.attemptRequest.operation() == Handshake.Operation.CHANGE) {
            finishChange(current, status);
            return;
        }
        if (!status.isSuccess()) {
            // If the game closed during a password change, the server may already know only the new password.
            Optional<String> pending = credentials.pending(current.hello.serverKey(), current.playerName);
            if (status == AuthStatus.BAD_PASSWORD && !current.attemptWasTyped
                    && pending.isPresent() && !pending.get().equals(current.attemptRequest.password())) {
                send(current, Handshake.Request.login(pending.get()), false);
                return;
            }
            boolean savedPasswordFailed = status == AuthStatus.BAD_PASSWORD && !current.attemptWasTyped;
            String key = savedPasswordFailed ? "saved_password_rejected" : "status." + status.name().toLowerCase(Locale.ROOT);
            show(text(key).withStyle(ChatFormatting.RED));
            return;
        }
        current.loggedIn = true;
        current.password = current.attemptRequest.password();
        try {
            credentials.confirm(current.hello.serverKey(), current.playerName, current.password);
            credentials.trust(current.address, current.hello.serverKey());
        } catch (IOException e) {
            LOGGER.error("Cannot save the password", e);
            show(text("store_unwritable").withStyle(ChatFormatting.RED));
        }
        Component message = text("status." + status.name().toLowerCase(Locale.ROOT)).withStyle(ChatFormatting.GREEN);
        // A login nobody had to type needs no line in the chat, only a note above the hotbar.
        Minecraft.getInstance().player.displayClientMessage(message, !current.attemptWasTyped && status == AuthStatus.LOGGED_IN);
    }

    private static void finishChange(Session current, AuthStatus status) {
        MutableComponent message = text("status." + status.name().toLowerCase(Locale.ROOT))
                .withStyle(status.isSuccess() ? ChatFormatting.GREEN : ChatFormatting.RED);
        if (status.isSuccess()) {
            current.password = current.attemptRequest.newPassword();
        }
        try {
            // After a refusal this keeps the old password and drops the pending one.
            credentials.confirm(current.hello.serverKey(), current.playerName, current.password);
        } catch (IOException e) {
            LOGGER.error("Cannot save the password", e);
            show(text("store_unwritable").withStyle(ChatFormatting.RED));
        }
        show(message);
        if (current.changeListener != null) {
            current.changeListener.accept(status.isSuccess(), message);
        }
    }

    // ---- Servers that check the password before the player joins ----

    public static void onLoginHello(Connection connection, Handshake.Hello hello, Consumer<LoginExchange.Answer> answer) {
        Minecraft minecraft = Minecraft.getInstance();
        ServerData server = connection.getPacketListener() instanceof ClientHandshakeAccessor listener
                ? listener.seamlessauth$serverData() : null;
        Session current = new Session(hello, currentAddress(server, connection), minecraft.getUser().getName());
        current.beforeJoining = true;
        session = current;
        afterDisconnect = null;
        afterJoining = null;
        try {
            credentials();
        } catch (IOException e) {
            LOGGER.error("Cannot read saved passwords", e);
            decline(text("store_unreadable", credentialsFile().toString()), answer);
            return;
        }
        CredentialStore.Trust trust = credentials.check(current.address, hello.serverKey());
        LOGGER.info("Server {} has key {} ({})", current.address, ServerIdentity.fingerprint(hello.serverKey()), trust);
        if (trust == CredentialStore.Trust.NEW_ADDRESS || trust == CredentialStore.Trust.KEY_CHANGED) {
            afterDisconnect = askForTrust(current, trust);
            answer.accept(LoginExchange.Answer.of(LoginExchange.Kind.DECLINED));
            return;
        }
        current.trusted = true;
        Optional<String> saved = credentials.password(hello.serverKey(), current.playerName);
        if (hello.registered()) {
            if (saved.isPresent()) {
                answerWith(current, Handshake.Request.login(saved.get()), answer);
            } else {
                answer.accept(LoginExchange.Answer.of(LoginExchange.Kind.NO_PASSWORD));
            }
            return;
        }
        String password = saved.orElseGet(Passwords::generate);
        try {
            if (saved.isEmpty()) {
                credentials.savePending(hello.serverKey(), current.playerName, password);
            }
        } catch (IOException e) {
            LOGGER.error("Cannot save the password", e);
            decline(text("store_unwritable"), answer);
            return;
        }
        answerWith(current, Handshake.Request.register(password), answer);
    }

    public static void onLoginReply(byte[] sealedStatus, Consumer<LoginExchange.Answer> answer) {
        Session current = session;
        if (current == null || current.attempt == null) {
            answer.accept(LoginExchange.Answer.of(LoginExchange.Kind.DECLINED));
            return;
        }
        AuthStatus status;
        try {
            status = current.attempt.openReply(sealedStatus);
        } catch (GeneralSecurityException e) {
            LOGGER.error("The server could not prove its identity", e);
            decline(text("bad_reply"), answer);
            return;
        } finally {
            current.attempt = null;
        }
        if (!status.isSuccess()) {
            // If the game closed during a password change, the server may already know only the new password.
            Optional<String> pending = credentials.pending(current.hello.serverKey(), current.playerName);
            if (status == AuthStatus.BAD_PASSWORD && pending.isPresent()
                    && !pending.get().equals(current.attemptRequest.password())) {
                answerWith(current, Handshake.Request.login(pending.get()), answer);
            } else {
                String key = status == AuthStatus.BAD_PASSWORD ? "saved_password_refused"
                        : "status." + status.name().toLowerCase(Locale.ROOT);
                decline(text(key), answer);
            }
            return;
        }
        current.loggedIn = true;
        current.password = current.attemptRequest.password();
        try {
            credentials.confirm(current.hello.serverKey(), current.playerName, current.password);
            credentials.trust(current.address, current.hello.serverKey());
        } catch (IOException e) {
            LOGGER.error("Cannot save the password", e);
            decline(text("store_unwritable"), answer);
            return;
        }
        if (status == AuthStatus.REGISTERED) {
            afterJoining = text("status.registered").withStyle(ChatFormatting.GREEN);
        }
        answer.accept(LoginExchange.Answer.of(LoginExchange.Kind.DONE));
    }

    private static void answerWith(Session current, Handshake.Request request, Consumer<LoginExchange.Answer> answer) {
        try {
            current.attempt = new Handshake.Client(current.hello, current.playerName, request);
        } catch (GeneralSecurityException e) {
            LOGGER.error("Cannot encrypt the login request", e);
            decline(text("bad_reply"), answer);
            return;
        }
        current.attemptRequest = request;
        answer.accept(new LoginExchange.Answer(LoginExchange.Kind.REQUEST, current.attempt.sealed()));
    }

    /** The server cannot know the reason, so the client shows it. */
    private static void decline(Component reason, Consumer<LoginExchange.Answer> answer) {
        afterDisconnect = new DisconnectedScreen(serverList(), CommonComponents.CONNECT_FAILED, reason);
        answer.accept(LoginExchange.Answer.of(LoginExchange.Kind.DECLINED));
    }

    private static Screen askForTrust(Session current, CredentialStore.Trust trust) {
        String key = trust == CredentialStore.Trust.NEW_ADDRESS ? "new_address" : "key_changed";
        Component warning = text(key, current.address, ServerIdentity.fingerprint(current.hello.serverKey()));
        return new ConfirmScreen(trusted -> {
            if (trusted) {
                try {
                    credentials.trust(current.address, current.hello.serverKey());
                } catch (IOException e) {
                    LOGGER.error("Cannot save the server key", e);
                }
            }
            Minecraft.getInstance().setScreen(serverList());
        }, text("trust.title"), warning, text("trust.accept"), CommonComponents.GUI_CANCEL);
    }

    private static Screen serverList() {
        return new JoinMultiplayerScreen(new TitleScreen());
    }

    @SubscribeEvent
    public static void onScreenOpening(ScreenEvent.Opening event) {
        if (afterDisconnect != null && event.getNewScreen() instanceof DisconnectedScreen) {
            Screen replacement = afterDisconnect;
            afterDisconnect = null;
            event.setNewScreen(replacement);
        }
    }

    @SubscribeEvent
    public static void onJoined(ClientPlayerNetworkEvent.LoggingIn event) {
        if (afterJoining != null) {
            event.getPlayer().displayClientMessage(afterJoining, false);
            afterJoining = null;
        }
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
                send(current, Handshake.Request.login(saved.get()), false);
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
        send(current, Handshake.Request.register(password), false);
    }

    private static void send(Session current, Handshake.Request request, boolean typed) {
        try {
            current.attempt = new Handshake.Client(current.hello, current.playerName, request);
        } catch (GeneralSecurityException e) {
            LOGGER.error("Cannot encrypt the login request", e);
            show(text("bad_reply").withStyle(ChatFormatting.RED));
            return;
        }
        current.attemptRequest = request;
        current.attemptWasTyped = typed;
        Network.CHANNEL.sendToServer(new Network.RequestPacket(current.attempt.sealed()));
    }

    // ---- For the password screens ----

    static List<CredentialStore.Saved> savedPasswords() throws IOException {
        return credentials().all();
    }

    /** The server checks the old password, so a password can be changed only while logged in with it. */
    static boolean canChange(CredentialStore.Saved saved) {
        Session current = session;
        return current != null && current.loggedIn && saved.belongsTo(current.hello.serverKey(), current.playerName);
    }

    /** Returns an error, or empty if the request was sent. The listener then gets the server's answer. */
    static Optional<Component> changePassword(String newPassword, BiConsumer<Boolean, Component> listener) {
        Session current = session;
        if (current == null || !current.loggedIn) {
            return Optional.of(text("change.not_connected"));
        }
        if (!Passwords.isWellFormed(newPassword)) {
            return Optional.of(text("status.unacceptable_password"));
        }
        if (current.attempt != null) {
            return Optional.of(text("busy"));
        }
        try {
            credentials().savePending(current.hello.serverKey(), current.playerName, newPassword);
        } catch (IOException e) {
            LOGGER.error("Cannot save the password", e);
            return Optional.of(text("store_unwritable"));
        }
        current.changeListener = listener;
        send(current, Handshake.Request.change(current.password, newPassword), false);
        return Optional.empty();
    }

    // ---- Commands ----

    /**
     * On servers with the mod, the client handles /login and /register itself so that the password is sent
     * encrypted. On other servers "requires" hides them, and the server's own commands work as usual.
     */
    @SubscribeEvent
    public static void onRegisterCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("login").requires(source -> canType())
                .then(Commands.argument(PasswordArguments.LOGIN, StringArgumentType.greedyString())
                        .executes(context -> sendTyped(false,
                                Optional.of(StringArgumentType.getString(context, PasswordArguments.LOGIN).trim())))));
        event.getDispatcher().register(Commands.literal("register").requires(source -> canType())
                .then(Commands.argument(PasswordArguments.REGISTER, StringArgumentType.greedyString())
                        .executes(context -> sendTyped(true, PasswordArguments.repeated(
                                StringArgumentType.getString(context, PasswordArguments.REGISTER))))));
        event.getDispatcher().register(Commands.literal("authclient")
                .then(Commands.literal("trust").executes(context -> trustServer()))
                .then(Commands.literal("password").executes(context -> offerPassword())));
    }

    private static boolean canType() {
        return session != null && !session.beforeJoining;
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
        send(current, register ? Handshake.Request.register(password.get()) : Handshake.Request.login(password.get()), true);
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

    private static CredentialStore credentials() throws IOException {
        if (credentials == null) {
            credentials = CredentialStore.load(credentialsFile());
        }
        return credentials;
    }

    static Path credentialsFile() {
        return FMLPaths.GAMEDIR.get().resolve("seamlessauth").resolve("client").resolve("credentials.json");
    }

    /** The address the player chose, not one the server claims: it is what tells a relay from the real server. */
    private static String currentAddress(@Nullable ServerData server, Connection connection) {
        if (server == null) {
            return String.valueOf(connection.getRemoteAddress());
        }
        ServerAddress address = ServerAddress.parseString(server.ip);
        return address.getHost().toLowerCase(Locale.ROOT) + ":" + address.getPort();
    }

    static MutableComponent text(String key, Object... args) {
        return Component.translatable("seamlessauth." + key, args);
    }

    private static void show(Component message) {
        Minecraft.getInstance().player.displayClientMessage(message, false);
    }
}
