package seamlessauth.net;

import io.netty.buffer.Unpooled;
import java.util.function.Consumer;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.login.ClientboundCustomQueryPacket;
import net.minecraft.network.protocol.login.ServerboundCustomQueryPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import org.jetbrains.annotations.Nullable;
import seamlessauth.SeamlessAuth;
import seamlessauth.client.ClientAuth;
import seamlessauth.core.Handshake;

/**
 * The same handshake as in {@link Network}, but in Minecraft's login phase, before the player exists. Used when the
 * server has forceSeamlessLogin on. The server asks, and the client must answer every question exactly once.
 *
 * <p>Forge delivers questions to the client by channel name. An answer carries only the number of its question, so on
 * the server the packet gate picks answers out by that number. A client without the mod answers with no data.
 */
public final class LoginExchange {
    private static final ResourceLocation CHANNEL_NAME = new ResourceLocation(SeamlessAuth.MOD_ID, "login");
    private static final String PROTOCOL = "1";
    /** Forge numbers its own questions from zero. */
    public static final int FIRST_QUESTION = 0x5EA10000;

    private static final byte HELLO = 0;
    private static final byte REPLY = 1;

    /** What the client answers with. Sent by ordinal. */
    public enum Kind {
        /** A sealed login or registration. */
        REQUEST,
        /** The client has nothing more to send. After a successful reply, this lets the player in. */
        DONE,
        /** The name has a password, but it is not saved in this installation. */
        NO_PASSWORD,
        /** The client will not log in for its own reasons, such as a changed server key, and shows them itself. */
        DECLINED
    }

    public record Answer(Kind kind, @Nullable Handshake.Sealed sealed) {
        public static Answer of(Kind kind) {
            return new Answer(kind, null);
        }
    }

    private LoginExchange() {}

    public static void register() {
        NetworkRegistry.newEventChannel(CHANNEL_NAME, () -> PROTOCOL,
                NetworkRegistry.acceptMissingOr(PROTOCOL), NetworkRegistry.acceptMissingOr(PROTOCOL))
                .addListener((NetworkEvent.ServerCustomPayloadLoginEvent event) -> onQuestion(event));
    }

    // ---- Server ----

    public static void ask(Connection connection, int question, Handshake.Hello hello) {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        buffer.writeByte(HELLO);
        new Network.HelloPacket(hello).write(buffer);
        connection.send(new ClientboundCustomQueryPacket(question, CHANNEL_NAME, buffer));
    }

    public static void ask(Connection connection, int question, byte[] sealedReply) {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        buffer.writeByte(REPLY);
        new Network.ReplyPacket(sealedReply).write(buffer);
        connection.send(new ClientboundCustomQueryPacket(question, CHANNEL_NAME, buffer));
    }

    /** Returns null if the client does not have the mod. Throws if the data makes no sense. */
    @Nullable
    public static Answer read(ServerboundCustomQueryPacket packet) {
        FriendlyByteBuf buffer = packet.getData();
        if (buffer == null) {
            return null;
        }
        Kind kind = buffer.readEnum(Kind.class);
        return new Answer(kind, kind == Kind.REQUEST ? Network.RequestPacket.read(buffer).sealed() : null);
    }

    // ---- Client ----

    private static void onQuestion(NetworkEvent.ServerCustomPayloadLoginEvent event) {
        NetworkEvent.Context context = event.getSource().get();
        if (context.getDirection() != NetworkDirection.LOGIN_TO_CLIENT) {
            return;
        }
        context.setPacketHandled(true);
        Connection connection = context.getNetworkManager();
        int question = event.getLoginIndex();
        Consumer<Answer> answer = given -> connection.send(new ServerboundCustomQueryPacket(question, write(given)));
        FriendlyByteBuf buffer = event.getPayload();
        if (buffer.readByte() == HELLO) {
            Handshake.Hello hello = Network.HelloPacket.read(buffer).hello();
            context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> ClientAuth.onLoginHello(connection, hello, answer)));
        } else {
            byte[] sealedStatus = Network.ReplyPacket.read(buffer).sealedStatus();
            context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> ClientAuth.onLoginReply(sealedStatus, answer)));
        }
    }

    private static FriendlyByteBuf write(Answer answer) {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        buffer.writeEnum(answer.kind());
        if (answer.sealed() != null) {
            new Network.RequestPacket(answer.sealed()).write(buffer);
        }
        return buffer;
    }
}
