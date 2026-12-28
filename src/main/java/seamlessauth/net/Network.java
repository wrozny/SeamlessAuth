package seamlessauth.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;
import seamlessauth.SeamlessAuth;
import seamlessauth.client.ClientAuth;
import seamlessauth.core.Handshake;
import seamlessauth.server.ServerAuth;

/** The mod's packet channel. It is optional on both sides, so either side works without the mod. */
public final class Network {
    private static final String PROTOCOL = "1";
    public static final ResourceLocation CHANNEL_NAME = new ResourceLocation(SeamlessAuth.MOD_ID, "main");
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(CHANNEL_NAME, () -> PROTOCOL,
            NetworkRegistry.acceptMissingOr(PROTOCOL), NetworkRegistry.acceptMissingOr(PROTOCOL));

    private Network() {}

    public record HelloPacket(Handshake.Hello hello) {
        void write(FriendlyByteBuf buffer) {
            buffer.writeBoolean(hello.registered());
            buffer.writeByteArray(hello.serverKey());
            buffer.writeByteArray(hello.serverEphemeral());
            buffer.writeByteArray(hello.nonce());
        }

        static HelloPacket read(FriendlyByteBuf buffer) {
            return new HelloPacket(new Handshake.Hello(buffer.readBoolean(),
                    buffer.readByteArray(32), buffer.readByteArray(32), buffer.readByteArray(Handshake.NONCE_BYTES)));
        }
    }

    public record RequestPacket(Handshake.Sealed sealed) {
        void write(FriendlyByteBuf buffer) {
            buffer.writeByteArray(sealed.clientEphemeral());
            buffer.writeByteArray(sealed.ciphertext());
        }

        static RequestPacket read(FriendlyByteBuf buffer) {
            return new RequestPacket(new Handshake.Sealed(
                    buffer.readByteArray(32), buffer.readByteArray(Handshake.SEALED_REQUEST_BYTES)));
        }
    }

    public record ReplyPacket(byte[] sealedStatus) {
        void write(FriendlyByteBuf buffer) {
            buffer.writeByteArray(sealedStatus);
        }

        static ReplyPacket read(FriendlyByteBuf buffer) {
            return new ReplyPacket(buffer.readByteArray(Handshake.SEALED_REPLY_BYTES));
        }
    }

    public static void register() {
        CHANNEL.messageBuilder(HelloPacket.class, 0, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(HelloPacket::write).decoder(HelloPacket::read)
                .consumerMainThread((packet, context) ->
                        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientAuth.onHello(packet.hello())))
                .add();
        CHANNEL.messageBuilder(RequestPacket.class, 1, NetworkDirection.PLAY_TO_SERVER)
                .encoder(RequestPacket::write).decoder(RequestPacket::read)
                .consumerMainThread((packet, context) -> {
                    ServerPlayer sender = context.get().getSender();
                    if (sender != null) {
                        ServerAuth.INSTANCE.onSealedRequest(sender, packet.sealed());
                    }
                })
                .add();
        CHANNEL.messageBuilder(ReplyPacket.class, 2, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(ReplyPacket::write).decoder(ReplyPacket::read)
                .consumerMainThread((packet, context) ->
                        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientAuth.onReply(packet.sealedStatus())))
                .add();
    }
}
