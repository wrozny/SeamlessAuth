package seamlessauth.server;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.context.ParsedCommandNode;
import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.login.ClientboundLoginDisconnectPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.event.CommandEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingChangeTargetEvent;
import net.minecraftforge.event.entity.player.EntityItemPickupEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerNegotiationEvent;
import net.minecraftforge.event.entity.player.PlayerXpEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.network.NetworkDirection;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import seamlessauth.SeamlessAuth;
import seamlessauth.core.AccountStore;
import seamlessauth.core.AttemptLimiter;
import seamlessauth.core.AuthStatus;
import seamlessauth.core.Handshake;
import seamlessauth.core.NameClaims;
import seamlessauth.core.PasswordHasher;
import seamlessauth.core.Passwords;
import seamlessauth.core.ServerIdentity;
import seamlessauth.net.LoginExchange;
import seamlessauth.net.Network;

/** The server half: decides who may use which name. Does nothing in single-player and LAN worlds. */
public final class ServerAuth {
    public static final ServerAuth INSTANCE = new ServerAuth();
    private static final Logger LOGGER = SeamlessAuth.LOGGER;

    /** Same characters as a brigadier word, so an operator can always type the name after /seamlessauth unlock. */
    private static final Pattern VALID_NAME = Pattern.compile("[A-Za-z0-9_.+-]{1,16}");
    private static final long PROMPT_INTERVAL = TimeUnit.SECONDS.toNanos(10);
    private static final long GOODBYE_TIME = TimeUnit.SECONDS.toNanos(1);
    private static final long NOTICE_INTERVAL = TimeUnit.SECONDS.toNanos(2);
    private static final int CORRECTION_INTERVAL_TICKS = 5;
    /** The game's own message. It is translated by the client, with or without the mod. */
    private static final Component DUPLICATE_LOGIN = Component.translatable("multiplayer.disconnect.duplicate_login");

    /** Everything that exists only while a dedicated server runs. */
    private record Running(MinecraftServer server, ServerIdentity identity, AccountStore accounts, PasswordHasher hasher,
                           ExecutorService workers, AttemptLimiter failures, AttemptLimiter registrations,
                           NameClaims<AuthSession> claims, Set<AuthSession> arriving, Set<AuthSession> waiting) {}

    @Nullable private volatile Running running;
    private int ticks;
    /** Whoever the game is placing in the world right now. */
    @Nullable private AuthSession joining;

    private ServerAuth() {}

    // ---- Server lifecycle ----

    @SubscribeEvent
    public void onServerAboutToStart(ServerAboutToStartEvent event) {
        MinecraftServer server = event.getServer();
        if (!server.isDedicatedServer()) {
            return;
        }
        Path directory = FMLPaths.GAMEDIR.get().resolve("seamlessauth").resolve("server");
        try {
            ServerIdentity identity = ServerIdentity.loadOrCreate(directory.resolve("identity.json"));
            AccountStore accounts = AccountStore.load(directory.resolve("accounts.json"));
            running = new Running(server, identity, accounts, new PasswordHasher(ServerConfig.PBKDF2_ITERATIONS.get()),
                    newWorkers(),
                    new AttemptLimiter(ServerConfig.FAILURES_PER_IP.get(), TimeUnit.MINUTES.toNanos(10), System::nanoTime),
                    new AttemptLimiter(ServerConfig.REGISTRATIONS_PER_IP.get(), TimeUnit.HOURS.toNanos(1), System::nanoTime),
                    new NameClaims<>(), ConcurrentHashMap.newKeySet(), ConcurrentHashMap.newKeySet());
            LOGGER.info("Seamless Auth: {} accounts, server key fingerprint {}", accounts.names().size(), identity.fingerprint());
        } catch (IOException e) {
            // Starting without the account table would let anyone take any name.
            throw new IllegalStateException("Seamless Auth cannot read its files. The server will not start.", e);
        }
    }

    @SubscribeEvent
    public void onServerStopped(ServerStoppedEvent event) {
        Running current = running;
        running = null;
        if (current != null) {
            current.workers.shutdown();
        }
    }

    /** Hashing is slow on purpose, so it runs here instead of on the server thread. The queue bounds memory and CPU use. */
    private static ExecutorService newWorkers() {
        return new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(64), task -> {
            Thread thread = new Thread(task, "Seamless Auth worker");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** The state if passwords are being enforced, otherwise null. */
    @Nullable
    private Running enforcing() {
        Running current = running;
        boolean active = current != null
                && (!current.server.usesAuthentication() || ServerConfig.ENABLE_IN_ONLINE_MODE.get());
        return active ? current : null;
    }

    // ---- Joining ----

    /** Runs in the login phase, before the player enters the world and before the game kicks an earlier player with this name. */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onNegotiation(PlayerNegotiationEvent event) {
        Running current = enforcing();
        if (current == null) {
            return;
        }
        Connection connection = event.getConnection();
        String name = event.getProfile().getName();
        if (name == null || !VALID_NAME.matcher(name).matches()) {
            refuse(connection, Messages.BAD_NAME.error());
            return;
        }
        Optional<AccountStore.Account> account = current.accounts.find(name);
        if (account.isPresent() && !account.get().name().equals(name)) {
            refuse(connection, Messages.WRONG_CASE.error(account.get().name()));
            return;
        }

        AuthSession session;
        try {
            session = AuthSession.open(name, connection);
        } catch (RuntimeException e) {
            LOGGER.error("Cannot guard the connection of {}", name, e);
            refuse(connection, Messages.INTERNAL_ERROR.error());
            return;
        }
        if (ServerConfig.FORCE_SEAMLESS_LOGIN.get()) {
            startLoginExchange(current, event, session);
            return;
        }
        Optional<AuthSession> owner = current.claims.owner(name);
        if (owner.isPresent() && !(ServerConfig.SAME_IP_TAKEOVER.get() && session.sharesAddressWith(owner.get()))) {
            LOGGER.warn("Refused a second connection as {} from {}", name, connection.getRemoteAddress());
            refuse(connection, Messages.NAME_IN_USE.error());
            return;
        }
        List<AuthSession> earlier = current.claims.enter(name, session);
        connection.channel().closeFuture().addListener(future -> {
            current.claims.leave(name, session);
            current.arriving.remove(session);
            current.waiting.remove(session);
        });
        replaceEarlier(current, event, session, earlier);
    }

    /**
     * Closes earlier connections with this name and holds the new one until their player has left the world.
     *
     * <p>The game would do this itself, but it creates the new player while the old one is still ticking. The two
     * share one advancement tracker, and an advancement earned at that moment crashes the server. In offline mode
     * anyone could cause that on purpose, without a password.
     */
    private static void replaceEarlier(Running current, PlayerNegotiationEvent event, AuthSession session, List<AuthSession> earlier) {
        closeEarlier(session, earlier);
        session.playerId = UUIDUtil.getOrCreatePlayerUUID(event.getProfile());
        if (current.server.getPlayerList().getPlayer(session.playerId) != null) {
            session.admission = new CompletableFuture<>();
            event.enqueueWork(session.admission);
            holdUntilAlone(current, session);
        }
    }

    private static void closeEarlier(AuthSession session, List<AuthSession> earlier) {
        for (AuthSession other : earlier) {
            // To the game, a name in another letter case is another player. The first of them to log in gets the name.
            if (other.name.equals(session.name)) {
                if (other.player == null) {
                    refuse(other.connection, DUPLICATE_LOGIN);
                } else {
                    other.player.connection.disconnect(DUPLICATE_LOGIN);
                }
            }
        }
    }

    private static void holdUntilAlone(Running current, AuthSession session) {
        session.arrivedAt = System.nanoTime();
        current.arriving.add(session);
    }

    private static void admitArriving(Running current, long now) {
        for (AuthSession session : current.arriving) {
            ServerPlayer previous = current.server.getPlayerList().getPlayer(session.playerId);
            if (previous == null) {
                current.arriving.remove(session);
                session.admission.complete(null);
            } else if (now - session.arrivedAt > GOODBYE_TIME) {
                // The reason for the disconnect cannot be delivered over a dead connection, so stop waiting for that.
                previous.connection.connection.disconnect(DUPLICATE_LOGIN);
            }
        }
    }

    // ---- forceSeamlessLogin: the password is checked before the player exists ----

    /** Until the password is confirmed, the connection does not claim the name, so it cannot affect its owner. */
    private static void startLoginExchange(Running current, PlayerNegotiationEvent event, AuthSession session) {
        session.playerId = UUIDUtil.getOrCreatePlayerUUID(event.getProfile());
        // The game checks this only after the negotiation, when a banned player would already have an account.
        Component ban = current.server.getPlayerList().canPlayerLogin(session.connection.getRemoteAddress(),
                new GameProfile(session.playerId, session.name));
        if (ban != null) {
            session.disconnect(ban);
            return;
        }
        session.connection.channel().closeFuture().addListener(future -> {
            current.claims.leave(session.name, session);
            current.arriving.remove(session);
        });
        session.admission = new CompletableFuture<>();
        event.enqueueWork(session.admission);
        session.hasClientMod = true;
        session.handshake = new Handshake.Server(current.identity, session.name, current.accounts.find(session.name).isPresent());
        LoginExchange.ask(session.connection, session.nextQuestion(), session.handshake.hello());
    }

    /** Called on the network thread. A null answer comes from a client without the mod. */
    void onLoginAnswer(AuthSession session, @Nullable LoginExchange.Answer answer) {
        Running current = running;
        if (current != null) {
            current.server.execute(() -> {
                if (session.connection.isConnected()) {
                    handleLoginAnswer(current, session, answer);
                }
            });
        }
    }

    private void handleLoginAnswer(Running current, AuthSession session, @Nullable LoginExchange.Answer answer) {
        if (answer == null) {
            session.disconnect(Messages.CLIENT_MOD_REQUIRED.error());
            return;
        }
        switch (answer.kind()) {
            case REQUEST -> {
                if (session.verified) {
                    session.disconnect(Messages.INTERNAL_ERROR.error());
                } else {
                    checkBeforeJoining(current, session, answer.sealed());
                }
            }
            case DONE -> {
                if (session.verified) {
                    admit(current, session);
                } else {
                    session.disconnect(Messages.NO_SAVED_PASSWORD.error());
                }
            }
            case NO_PASSWORD -> {
                LOGGER.info("Refused {} from {}: no saved password", session.name, session.connection.getRemoteAddress());
                session.disconnect(Messages.NO_SAVED_PASSWORD.error());
            }
            case DECLINED -> session.disconnect(Messages.LOGIN_DECLINED.error());
        }
    }

    private void checkBeforeJoining(Running current, AuthSession session, Handshake.Sealed sealed) {
        runAttempt(current, session, () -> {
            Handshake.Opened opened = session.handshake.open(sealed);
            Handshake.Request request = opened.request();
            if (request.operation() == Handshake.Operation.CHANGE) {
                throw new GeneralSecurityException("Unexpected operation");
            }
            AuthStatus status = check(current, session, request.operation() == Handshake.Operation.REGISTER, request.password());
            return new Attempt(status, opened.sealReply(status));
        }, attempt -> {
            if (attempt.status.isSuccess()) {
                session.verified = true;
                if (attempt.status == AuthStatus.REGISTERED) {
                    LOGGER.info("{} registered", session.name);
                }
            } else {
                LOGGER.warn("Refused a password for {} from {}: {}", session.name, session.connection.getRemoteAddress(), attempt.status);
                if (attempt.status == AuthStatus.THROTTLED || ++session.failures >= ServerConfig.ATTEMPTS_PER_CONNECTION.get()) {
                    session.disconnect(Messages.THROTTLED.error());
                    return;
                }
            }
            LoginExchange.ask(session.connection, session.nextQuestion(), attempt.sealedReply);
        });
    }

    private static void admit(Running current, AuthSession session) {
        // An operator may have unlocked the name in the meantime.
        if (current.accounts.find(session.name).isEmpty()) {
            session.disconnect(Messages.RESET_BY_OPERATOR.text());
            return;
        }
        List<AuthSession> earlier = current.claims.takeOver(session.name, session);
        if (!session.connection.isConnected()) {
            // It closed just now, and the listener that gives up the name may have run already.
            current.claims.leave(session.name, session);
            return;
        }
        session.markAuthenticated();
        closeEarlier(session, earlier);
        holdUntilAlone(current, session);
    }

    private static void refuse(Connection connection, Component reason) {
        connection.send(new ClientboundLoginDisconnectPacket(reason));
        connection.disconnect(reason);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onJoin(PlayerEvent.PlayerLoggedInEvent event) {
        Running current = enforcing();
        if (current == null || !(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        AuthSession session = AuthSession.of(player);
        if (session == null) {
            LOGGER.error("{} joined without passing the login check", player.getGameProfile().getName());
            player.connection.disconnect(Messages.INTERNAL_ERROR.error());
            return;
        }
        session.player = player;
        if (session.isAuthenticated()) {
            LOGGER.info("{} logged in", session.name);
            return;
        }
        long now = System.nanoTime();
        session.anchor = anchorOf(player);
        session.joinedAt = now;
        session.lastPromptAt = now;
        session.hasClientMod = Network.CHANNEL.isRemotePresent(session.connection);
        current.waiting.add(session);
        hide(current, player);

        if (session.hasClientMod) {
            boolean registered = current.accounts.find(session.name).isPresent();
            session.handshake = new Handshake.Server(current.identity, session.name, registered);
            Network.CHANNEL.sendTo(new Network.HelloPacket(session.handshake.hello()), session.connection,
                    NetworkDirection.PLAY_TO_CLIENT);
        } else if (ServerConfig.REQUIRE_CLIENT_MOD.get()) {
            player.connection.disconnect(Messages.CLIENT_MOD_REQUIRED.error());
        } else {
            sendPrompt(current, session);
        }
    }

    /** Respawning replaces the player object while the connection stays the same. */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            AuthSession session = AuthSession.of(player);
            if (session != null) {
                session.player = player;
                session.anchor = anchorOf(player);
                player.blocksBuilding = session.isAuthenticated();
            }
        }
    }

    // ---- Attempts ----

    /** A request from the client mod. */
    public void onSealedRequest(ServerPlayer player, Handshake.Sealed sealed) {
        Running current = enforcing();
        AuthSession session = AuthSession.of(player);
        if (current == null || session == null || session.handshake == null
                || session.attemptRunning) {
            return;
        }
        boolean loggedIn = session.isAuthenticated();
        runAttempt(current, session, () -> {
            Handshake.Opened opened = session.handshake.open(sealed);
            Handshake.Request request = opened.request();
            boolean change = request.operation() == Handshake.Operation.CHANGE;
            if (change != loggedIn) {
                throw new GeneralSecurityException("Unexpected operation");
            }
            AuthStatus status = change
                    ? changePassword(current, session, request.password(), request.newPassword())
                    : check(current, session, request.operation() == Handshake.Operation.REGISTER, request.password());
            return new Attempt(status, opened.sealReply(status));
        }, attempt -> {
            Network.CHANNEL.sendTo(new Network.ReplyPacket(attempt.sealedReply), session.connection,
                    NetworkDirection.PLAY_TO_CLIENT);
            if (loggedIn) {
                finishChange(session, attempt.status);
            } else {
                finish(current, session, attempt.status);
            }
        });
    }

    /** /login or /register typed by a player without the client mod. */
    void onChatAttempt(ServerPlayer player, boolean register, String password) {
        Running current = enforcing();
        AuthSession session = AuthSession.of(player);
        if (current == null || session == null || session.isAuthenticated()) {
            player.sendSystemMessage(Messages.ALREADY_LOGGED_IN.text());
            return;
        }
        if (session.attemptRunning) {
            return;
        }
        runAttempt(current, session, () -> new Attempt(check(current, session, register, password), null), attempt -> {
            // A successful login speaks for itself: the player can move.
            if (!attempt.status.isSuccess()) {
                player.sendSystemMessage(describeFailure(attempt.status));
            }
            finish(current, session, attempt.status);
        });
    }

    private record Attempt(AuthStatus status, @Nullable byte[] sealedReply) {}

    private interface AttemptTask {
        Attempt run() throws GeneralSecurityException, IOException;
    }

    /** Runs the slow part on a worker, then returns to the server thread. */
    private void runAttempt(Running current, AuthSession session, AttemptTask task, Consumer<Attempt> onDone) {
        session.attemptRunning = true;
        try {
            current.workers.execute(() -> {
                Attempt attempt;
                try {
                    attempt = task.run();
                } catch (GeneralSecurityException e) {
                    LOGGER.warn("Undecryptable login request for {} from {}", session.name, session.connection.getRemoteAddress());
                    current.server.execute(() -> session.disconnect(Messages.INTERNAL_ERROR.error()));
                    return;
                } catch (IOException | RuntimeException e) {
                    LOGGER.error("Login attempt of {} failed", session.name, e);
                    current.server.execute(() -> session.disconnect(Messages.INTERNAL_ERROR.error()));
                    return;
                }
                current.server.execute(() -> {
                    session.attemptRunning = false;
                    if (session.connection.isConnected()) {
                        onDone.accept(attempt);
                    }
                });
            });
        } catch (RejectedExecutionException e) {
            session.attemptRunning = false;
            if (session.hasClientMod) {
                // The client is waiting for an encrypted reply that cannot be produced, so let it start over.
                session.disconnect(Messages.BUSY.error());
            } else {
                session.player.sendSystemMessage(Messages.BUSY.error());
            }
        }
    }

    /** Runs on a worker thread. */
    private static AuthStatus check(Running current, AuthSession session, boolean register, String password) throws IOException {
        if (current.failures.isBlocked(session.failureKey())) {
            return AuthStatus.THROTTLED;
        }
        Optional<AccountStore.Account> account = current.accounts.find(session.name);
        if (register) {
            if (account.isPresent()) {
                return AuthStatus.ALREADY_REGISTERED;
            }
            if (!Passwords.isAcceptable(password, session.name, ServerConfig.MIN_PASSWORD_LENGTH.get())) {
                return AuthStatus.UNACCEPTABLE_PASSWORD;
            }
            String registrationKey = session.registrationKey();
            if (registrationKey != null && current.registrations.isBlocked(registrationKey)) {
                return AuthStatus.THROTTLED;
            }
            if (!current.accounts.register(session.name, current.hasher.hash(password))) {
                return AuthStatus.ALREADY_REGISTERED;
            }
            if (registrationKey != null) {
                current.registrations.record(registrationKey);
            }
            return AuthStatus.REGISTERED;
        }

        if (account.isEmpty()) {
            return AuthStatus.NOT_REGISTERED;
        }
        if (!Passwords.isWellFormed(password) || !current.hasher.verify(password, account.get().hash())) {
            current.failures.record(session.failureKey());
            return AuthStatus.BAD_PASSWORD;
        }
        if (current.hasher.needsRehash(account.get().hash())) {
            current.accounts.replaceHash(account.get(), current.hasher.hash(password));
        }
        return AuthStatus.LOGGED_IN;
    }

    /**
     * Runs on a worker thread. The current password is needed even though the player is logged in: the connection
     * is not encrypted after login, so whoever took it over must not be able to take the account as well.
     */
    private static AuthStatus changePassword(Running current, AuthSession session, String password, String newPassword)
            throws IOException {
        if (current.failures.isBlocked(session.failureKey())) {
            return AuthStatus.THROTTLED;
        }
        Optional<AccountStore.Account> account = current.accounts.find(session.name);
        if (account.isEmpty()) {
            return AuthStatus.NOT_REGISTERED;
        }
        if (!Passwords.isWellFormed(password) || !current.hasher.verify(password, account.get().hash())) {
            current.failures.record(session.failureKey());
            return AuthStatus.BAD_PASSWORD;
        }
        if (!Passwords.isAcceptable(newPassword, session.name, ServerConfig.MIN_PASSWORD_LENGTH.get())) {
            return AuthStatus.UNACCEPTABLE_PASSWORD;
        }
        return current.accounts.replaceHash(account.get(), current.hasher.hash(newPassword))
                ? AuthStatus.CHANGED : AuthStatus.NOT_REGISTERED;
    }

    private static void finishChange(AuthSession session, AuthStatus status) {
        if (status == AuthStatus.CHANGED) {
            LOGGER.info("{} changed their password", session.name);
        } else if (status == AuthStatus.BAD_PASSWORD) {
            LOGGER.warn("Wrong current password in a change for {} from {}", session.name, session.connection.getRemoteAddress());
            if (++session.failures >= ServerConfig.ATTEMPTS_PER_CONNECTION.get()) {
                session.player.connection.disconnect(Messages.THROTTLED.error());
            }
        }
    }

    private void finish(Running current, AuthSession session, AuthStatus status) {
        ServerPlayer player = session.player;
        if (!status.isSuccess()) {
            if (status == AuthStatus.BAD_PASSWORD) {
                LOGGER.warn("Wrong password for {} from {}", session.name, session.connection.getRemoteAddress());
                if (++session.failures >= ServerConfig.ATTEMPTS_PER_CONNECTION.get()) {
                    player.connection.disconnect(Messages.THROTTLED.error());
                }
            } else if (status == AuthStatus.THROTTLED) {
                player.connection.disconnect(Messages.THROTTLED.error());
            }
            return;
        }
        // An operator may have unlocked the name while the password was being checked.
        boolean accountExists = current.accounts.find(session.name).isPresent();
        Optional<List<AuthSession>> displaced = accountExists
                ? current.claims.authenticate(session.name, session) : Optional.empty();
        if (displaced.isEmpty()) {
            player.connection.disconnect(Messages.NAME_IN_USE.error());
            return;
        }
        for (AuthSession other : displaced.get()) {
            other.connection.disconnect(Messages.NAME_IN_USE.error());
        }
        current.waiting.remove(session);
        if (session.place != null) {
            // Before anyone can see the character, so that it does not flash at the spawn.
            session.place.restore(player);
            session.place = null;
        }
        session.markAuthenticated();
        reveal(current, player);
        // The gate withheld these until now.
        player.inventoryMenu.sendAllDataToRemote();
        if (player.containerMenu != player.inventoryMenu) {
            player.containerMenu.sendAllDataToRemote();
        }
        LOGGER.info("{} {}", session.name, status == AuthStatus.REGISTERED ? "registered and logged in" : "logged in");
    }

    private static Component describeFailure(AuthStatus status) {
        return switch (status) {
            case LOGGED_IN, REGISTERED, CHANGED -> throw new IllegalArgumentException(status.name());
            case BAD_PASSWORD -> Messages.BAD_PASSWORD.error();
            case NOT_REGISTERED -> Messages.NOT_REGISTERED.error();
            case ALREADY_REGISTERED -> Messages.ALREADY_REGISTERED.error();
            case UNACCEPTABLE_PASSWORD -> Messages.UNACCEPTABLE_PASSWORD.error(
                    ServerConfig.MIN_PASSWORD_LENGTH.get(), Passwords.MAX_LENGTH);
            case THROTTLED -> Messages.THROTTLED.error();
        };
    }

    // ---- Hiding players who have not logged in ----

    /** Called while a player joins, after loading the data and before anything is sent to the client. */
    @Nullable
    public CompoundTag onDataLoaded(Connection connection, ServerPlayer player, @Nullable CompoundTag data) {
        AuthSession session = AuthSession.of(connection);
        joining = session;
        if (data == null || session == null || session.isAuthenticated()) {
            return data;
        }
        session.place = SavedPlace.of(player, data);
        return SavedPlace.moveToSpawn(player, data);
    }

    /** The character itself is never sent to others, because of ServerPlayerMixin. This removes the rest. */
    private static void hide(Running current, ServerPlayer player) {
        // Nobody could tell why a block cannot be placed there.
        player.blocksBuilding = false;
        var removal = new ClientboundPlayerInfoRemovePacket(List.of(player.getUUID()));
        for (ServerPlayer other : current.server.getPlayerList().getPlayers()) {
            if (other != player) {
                other.connection.send(removal);
            }
        }
        List<UUID> alsoHidden = current.waiting.stream().map(session -> session.player.getUUID())
                .filter(id -> !id.equals(player.getUUID())).toList();
        if (!alsoHidden.isEmpty()) {
            player.connection.send(new ClientboundPlayerInfoRemovePacket(alsoHidden));
        }
    }

    private static void reveal(Running current, ServerPlayer player) {
        player.blocksBuilding = true;
        // The client ignores a character whose player is not in the list yet, so the list goes first.
        current.server.getPlayerList().broadcastAll(ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(player)));
        player.serverLevel().getChunkSource().move(player);
        current.server.getPlayerList().broadcastSystemMessage(
                Component.translatable("multiplayer.player.joined", player.getDisplayName()).withStyle(ChatFormatting.YELLOW), false);
    }

    /** Whether this is the game's message about a player joining or leaving who has not logged in. */
    public boolean announcesHeldPlayer(Component message) {
        Running current = enforcing();
        if (current == null || !(message.getContents() instanceof TranslatableContents contents)
                || contents.getArgs().length == 0 || !(contents.getArgs()[0] instanceof Component displayName)) {
            return false;
        }
        boolean arrives = contents.getKey().startsWith("multiplayer.player.joined");
        if (!arrives && !contents.getKey().equals("multiplayer.player.left")) {
            return false;
        }
        // The game puts the plain name here, whatever teams and other mods do to the visible one.
        String name = displayName.getStyle().getInsertion();
        ServerPlayer player = name == null ? null : current.server.getPlayerList().getPlayerByName(name);
        if (player == null) {
            // The game announces a player before adding them to the list.
            return arrives && (joining == null || !joining.isAuthenticated());
        }
        return isHeld(player);
    }

    /** Second line of defense behind ServerPlayerMixin, for mobs that choose targets in their own way. */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onChangeTarget(LivingChangeTargetEvent event) {
        if (isHeld(event.getNewTarget())) {
            event.setCanceled(true);
        }
    }

    // ---- Holding players who have not logged in ----

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        Running current = running;
        if (event.phase != TickEvent.Phase.END || current == null) {
            return;
        }
        ticks++;
        long now = System.nanoTime();
        admitArriving(current, now);
        for (AuthSession session : current.waiting) {
            ServerPlayer player = session.player;
            if (!session.connection.isConnected()) {
                continue;
            }
            if (now - session.joinedAt > TimeUnit.SECONDS.toNanos(ServerConfig.LOGIN_TIMEOUT_SECONDS.get())) {
                current.waiting.remove(session);
                player.connection.disconnect(Messages.TIMEOUT.error());
                continue;
            }
            session.anchor = anchorOf(player);
            if (session.strayed && ticks % CORRECTION_INTERVAL_TICKS == 0) {
                session.strayed = false;
                if (!player.isPassenger() && !player.isDeadOrDying()) {
                    player.connection.teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
                }
            }
            if (session.triedToAct && now - session.lastNoticeAt > NOTICE_INTERVAL) {
                session.triedToAct = false;
                session.lastNoticeAt = now;
                player.sendSystemMessage(Messages.NOT_LOGGED_IN.error());
            }
            if (!session.attemptRunning && now - session.lastPromptAt > PROMPT_INTERVAL) {
                session.lastPromptAt = now;
                sendPrompt(current, session);
            }
        }
    }

    private static void sendPrompt(Running current, AuthSession session) {
        boolean registered = current.accounts.find(session.name).isPresent();
        session.player.sendSystemMessage((registered ? Messages.PROMPT_LOGIN : Messages.PROMPT_REGISTER).prompt());
    }

    private static AuthSession.Anchor anchorOf(ServerPlayer player) {
        return new AuthSession.Anchor(player.getX(), player.getY(), player.getZ());
    }

    public static boolean isHeld(@Nullable Entity entity) {
        if (!(entity instanceof ServerPlayer player)) {
            return false;
        }
        AuthSession session = AuthSession.of(player);
        return session != null && !session.isAuthenticated();
    }

    /** The owner of the name should not lose items because someone else, or a slow client, is standing there. */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onAttack(LivingAttackEvent event) {
        if (isHeld(event.getEntity()) || isHeld(event.getSource().getEntity())) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onItemPickup(EntityItemPickupEvent event) {
        if (isHeld(event.getEntity())) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onXpPickup(PlayerXpEvent.PickupXp event) {
        if (isHeld(event.getEntity())) {
            event.setCanceled(true);
        }
    }

    /** Second line of defense behind the packet gate, for commands that other mods run on a player's behalf. */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onCommand(CommandEvent event) {
        var parsed = event.getParseResults().getContext();
        List<ParsedCommandNode<CommandSourceStack>> nodes = parsed.getNodes();
        if (isHeld(parsed.getSource().getEntity())
                && (nodes.isEmpty() || !AuthCommands.isAuthCommand(nodes.get(0).getNode().getName()))) {
            event.setCanceled(true);
        }
    }

    // ---- Commands ----

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        AuthCommands.register(event.getDispatcher());
    }

    /** Empty while no dedicated server is enforcing passwords. */
    Optional<AccountStore> accounts() {
        return Optional.ofNullable(enforcing()).map(Running::accounts);
    }

    Optional<String> fingerprint() {
        return Optional.ofNullable(enforcing()).map(current -> current.identity.fingerprint());
    }

    /** Deletes the hash and disconnects whoever is using the name. Returns the removed account, if there was one. */
    Optional<AccountStore.Account> unlock(String name) throws IOException {
        Running current = enforcing();
        if (current == null) {
            return Optional.empty();
        }
        Optional<AccountStore.Account> removed = current.accounts.remove(name);
        if (removed.isPresent()) {
            current.failures.clear("name:" + AccountStore.key(name));
            ServerPlayer online = current.server.getPlayerList().getPlayerByName(name);
            if (online != null) {
                online.connection.disconnect(Messages.RESET_BY_OPERATOR.text());
            }
        }
        return removed;
    }
}
