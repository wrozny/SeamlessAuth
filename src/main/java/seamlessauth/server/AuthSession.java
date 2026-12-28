package seamlessauth.server;

import io.netty.util.AttributeKey;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.login.ClientboundLoginDisconnectPacket;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;
import seamlessauth.core.AccountStore;
import seamlessauth.core.Handshake;
import seamlessauth.net.LoginExchange;

/** Login state of one connection. Fields are used from the server thread unless marked volatile. */
final class AuthSession {
    private static final AttributeKey<AuthSession> KEY = AttributeKey.valueOf("seamlessauth:session");

    /** Where the player is held until login. */
    record Anchor(double x, double y, double z) {}

    final String name;
    final Connection connection;
    final PacketGate gate;
    @Nullable private final InetAddress address;

    private volatile boolean authenticated;
    /** The question of the login phase that the client has not answered yet, or 0. Read on the network thread. */
    volatile int openQuestion;
    int questions;
    /** The password was right, but the player is not in yet. */
    boolean verified;
    /** Read by the packet gate on the network thread. */
    volatile Anchor anchor;
    volatile boolean strayed;
    volatile boolean triedToAct;

    /** Completed once nobody with this name is left in the world. Null if nobody was there. */
    @Nullable CompletableFuture<Void> admission;
    UUID playerId;
    long arrivedAt;

    ServerPlayer player;
    /** Null for players who have never been on this server, and after login. */
    @Nullable SavedPlace place;
    Handshake.Server handshake;
    boolean hasClientMod;
    boolean attemptRunning;
    int failures;
    long joinedAt;
    long lastPromptAt;
    long lastNoticeAt;

    private AuthSession(String name, Connection connection) {
        this.name = name;
        this.connection = connection;
        this.gate = new PacketGate(this);
        SocketAddress remote = connection.getRemoteAddress();
        this.address = remote instanceof InetSocketAddress inet ? inet.getAddress() : null;
    }

    /** Installs the packet gate. Runs in the login phase, before any gameplay packet can arrive. */
    static AuthSession open(String name, Connection connection) {
        AuthSession session = new AuthSession(name, connection);
        connection.channel().pipeline().addBefore("packet_handler", "seamlessauth_gate", session.gate);
        connection.channel().attr(KEY).set(session);
        return session;
    }

    /** Null for fake players that machines use, and for connections made while the mod is inactive. */
    @Nullable
    static AuthSession of(ServerPlayer player) {
        return player.connection == null ? null : of(player.connection.connection);
    }

    @Nullable
    static AuthSession of(@Nullable Connection connection) {
        return connection == null || connection.channel() == null ? null : connection.channel().attr(KEY).get();
    }

    boolean isAuthenticated() {
        return authenticated;
    }

    /** Works in the login phase too, when there is no player. */
    void disconnect(Component reason) {
        if (player == null) {
            connection.send(new ClientboundLoginDisconnectPacket(reason));
            connection.disconnect(reason);
        } else {
            player.connection.disconnect(reason);
        }
    }

    int nextQuestion() {
        openQuestion = LoginExchange.FIRST_QUESTION + questions++;
        return openQuestion;
    }

    void markAuthenticated() {
        authenticated = true;
        gate.open();
    }

    /** Tunnels and proxies on the same machine make every player look local, so per-IP rules do not apply to them. */
    private boolean isLocal() {
        return address == null || address.isLoopbackAddress();
    }

    boolean sharesAddressWith(AuthSession other) {
        return !isLocal() && address.equals(other.address);
    }

    String failureKey() {
        return isLocal() ? "name:" + AccountStore.key(name) : addressKey();
    }

    @Nullable
    String registrationKey() {
        return isLocal() ? null : addressKey();
    }

    /** One IPv6 customer usually controls a whole /64 block, so it counts as one address. */
    private String addressKey() {
        byte[] bytes = address.getAddress();
        return "ip:" + HexFormat.of().formatHex(bytes.length == 16 ? Arrays.copyOf(bytes, 8) : bytes);
    }
}
