package seamlessauth.server;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.ReferenceCountUtil;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Set;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundDisguisedChatPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerChatPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundChatAckPacket;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.network.protocol.game.ServerboundChatPacket;
import net.minecraft.network.protocol.game.ServerboundChatSessionUpdatePacket;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.network.protocol.game.ServerboundClientInformationPacket;
import net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPongPacket;
import net.minecraft.network.protocol.game.ServerboundResourcePackPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.login.ServerboundCustomQueryPacket;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.network.protocol.login.ServerboundKeyPacket;
import seamlessauth.SeamlessAuth;
import seamlessauth.net.LoginExchange;
import seamlessauth.net.Network;

/**
 * Sits in front of Minecraft's packet handler and lets only a short list of packets through until login.
 *
 * <p>Cancelling Forge events is not enough: inventory clicks and other mods' packets do not fire any. Here
 * everything that is not listed is dropped, including packets of mods this one knows nothing about.
 */
final class PacketGate extends ChannelDuplexHandler {
    private static final int MAX_HELD_PACKETS = 512;
    private static final int MAX_HELD_BYTES = 4 * 1024 * 1024;
    private static final double ALLOWED_DRIFT_SQUARED = 0.25;

    /** Packets needed to stay connected. None of them affects the world. */
    private static final Set<Class<?>> ALWAYS_ALLOWED = Set.of(
            ServerboundHelloPacket.class,
            ServerboundKeyPacket.class,
            ServerboundCustomQueryPacket.class,
            ServerboundKeepAlivePacket.class,
            ServerboundPongPacket.class,
            ServerboundAcceptTeleportationPacket.class,
            ServerboundClientInformationPacket.class,
            ServerboundResourcePackPacket.class,
            ServerboundChatAckPacket.class,
            ServerboundChatSessionUpdatePacket.class,
            // Respawn. A player who left while dead could not open the chat to log in without it.
            ServerboundClientCommandPacket.class);

    private final AuthSession session;
    // The fields below are used only on the channel's network thread.
    private final Deque<ServerboundCustomPayloadPacket> held = new ArrayDeque<>();
    private int heldBytes;
    private ServerboundSetCarriedItemPacket hotbarSlot;
    private boolean overflowLogged;
    private volatile ChannelHandlerContext context;

    PacketGate(AuthSession session) {
        this.session = session;
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        context = ctx;
    }

    /** Called from the server thread after a successful login. */
    void open() {
        ChannelHandlerContext ctx = context;
        ctx.executor().execute(() -> replayHeld(ctx));
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object message) throws Exception {
        if (message instanceof ServerboundCustomQueryPacket answer && isOurs(answer)) {
            receiveAnswer(answer);
        } else if (session.isAuthenticated()) {
            replayHeld(ctx);
            super.channelRead(ctx, message);
        } else if (isAllowed(message)) {
            super.channelRead(ctx, message);
        }
    }

    private boolean isOurs(ServerboundCustomQueryPacket answer) {
        return session.openQuestion != 0 && answer.getTransactionId() == session.openQuestion;
    }

    private void receiveAnswer(ServerboundCustomQueryPacket packet) {
        session.openQuestion = 0;
        try {
            ServerAuth.INSTANCE.onLoginAnswer(session, LoginExchange.read(packet));
        } catch (RuntimeException e) {
            SeamlessAuth.LOGGER.warn("Malformed login answer for {}", session.name);
            session.connection.disconnect(Messages.INTERNAL_ERROR.error());
        } finally {
            ReferenceCountUtil.safeRelease(packet.getData());
        }
    }

    /** Someone using a borrowed name should not see the inventory or read messages meant for its owner. */
    @Override
    public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) throws Exception {
        if (!session.isAuthenticated() && isPrivate(message)) {
            promise.trySuccess();
            return;
        }
        super.write(ctx, message, promise);
    }

    private static boolean isPrivate(Object message) {
        if (message instanceof ClientboundPlayerChatPacket chat) {
            // The server expects the client to acknowledge signed messages, so those cannot be dropped. They exist
            // only in online mode, where Mojang has already confirmed who the player is.
            return chat.signature() == null;
        }
        return message instanceof ClientboundDisguisedChatPacket
                || message instanceof ClientboundContainerSetContentPacket
                || message instanceof ClientboundContainerSetSlotPacket;
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        discardHeld();
        super.channelInactive(ctx);
    }

    private boolean isAllowed(Object message) {
        if (ALWAYS_ALLOWED.contains(message.getClass())) {
            return true;
        }
        if (message instanceof ServerboundCustomPayloadPacket payload) {
            if (payload.getName().equals(Network.CHANNEL_NAME) || isChannelRegistration(payload)) {
                return true;
            }
            hold(payload);
        } else if (message instanceof ServerboundChatCommandPacket command) {
            if (AuthCommands.isAuthCommand(command.command())) {
                return true;
            }
            session.triedToAct = true;
        } else if (message instanceof ServerboundChatPacket) {
            session.triedToAct = true;
        } else if (message instanceof ServerboundMovePlayerPacket move) {
            checkDrift(move);
        } else if (message instanceof ServerboundSetCarriedItemPacket slot) {
            // The client sends this only when the slot changes, so the last one has to be delivered after login.
            hotbarSlot = slot;
        }
        return false;
    }

    private static boolean isChannelRegistration(ServerboundCustomPayloadPacket payload) {
        String name = payload.getName().toString();
        return name.equals("minecraft:register") || name.equals("minecraft:unregister");
    }

    private void checkDrift(ServerboundMovePlayerPacket move) {
        AuthSession.Anchor anchor = session.anchor;
        if (anchor == null) {
            return;
        }
        double dx = move.getX(anchor.x()) - anchor.x();
        double dy = move.getY(anchor.y()) - anchor.y();
        double dz = move.getZ(anchor.z()) - anchor.z();
        if (!(dx * dx + dy * dy + dz * dz <= ALLOWED_DRIFT_SQUARED)) {
            session.strayed = true;
        }
    }

    /**
     * Other mods greet the server once, right after joining (Simple Voice Chat, for example). Dropping those
     * packets would break the mods until the next reconnect, so they wait here for the login.
     */
    private void hold(ServerboundCustomPayloadPacket payload) {
        FriendlyByteBuf data = payload.getInternalData();
        int size = data == null ? 0 : data.readableBytes();
        if (held.size() >= MAX_HELD_PACKETS || heldBytes + size > MAX_HELD_BYTES) {
            ReferenceCountUtil.safeRelease(data);
            if (!overflowLogged) {
                overflowLogged = true;
                SeamlessAuth.LOGGER.warn("{} sent too many mod packets before logging in; dropping the rest", session.name);
            }
            return;
        }
        held.addLast(payload);
        heldBytes += size;
    }

    private void replayHeld(ChannelHandlerContext ctx) {
        ServerboundCustomPayloadPacket payload;
        while ((payload = held.pollFirst()) != null) {
            ctx.fireChannelRead(payload);
        }
        heldBytes = 0;
        if (hotbarSlot != null) {
            ServerboundSetCarriedItemPacket slot = hotbarSlot;
            hotbarSlot = null;
            ctx.fireChannelRead(slot);
        }
    }

    private void discardHeld() {
        ServerboundCustomPayloadPacket payload;
        while ((payload = held.pollFirst()) != null) {
            ReferenceCountUtil.safeRelease(payload.getInternalData());
        }
        heldBytes = 0;
    }
}
