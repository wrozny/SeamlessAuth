package seamlessauth.mixin;

import net.minecraft.client.multiplayer.ClientHandshakePacketListenerImpl;
import net.minecraft.client.multiplayer.ServerData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** During the login phase, only this object knows which address the player chose. */
@Mixin(ClientHandshakePacketListenerImpl.class)
public interface ClientHandshakeAccessor {
    @Accessor("serverData")
    ServerData seamlessauth$serverData();
}
