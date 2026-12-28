package seamlessauth.mixin;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import seamlessauth.server.ServerAuth;

@Mixin(PlayerList.class)
abstract class PlayerListMixin {
    /** Holds back "joined the game" until login, and drops "left the game" for players who never logged in. */
    @Inject(method = "broadcastSystemMessage(Lnet/minecraft/network/chat/Component;Z)V", at = @At("HEAD"), cancellable = true)
    private void seamlessauth$hideUntilLogin(Component message, boolean overlay, CallbackInfo callback) {
        if (ServerAuth.INSTANCE.announcesHeldPlayer(message)) {
            callback.cancel();
        }
    }

    /** The first moment when the saved place is known, and the last one before the client learns about it. */
    @ModifyVariable(method = "placeNewPlayer", at = @At("STORE"), ordinal = 0)
    private CompoundTag seamlessauth$waitAtSpawn(CompoundTag data, Connection connection, ServerPlayer player) {
        return ServerAuth.INSTANCE.onDataLoaded(connection, player, data);
    }

    /** The file has to keep the owner's real place, even if the server stops while someone is waiting at the spawn. */
    @Inject(method = "save", at = @At("HEAD"), cancellable = true)
    private void seamlessauth$keepOwnersFile(ServerPlayer player, CallbackInfo callback) {
        if (ServerAuth.isHeld(player)) {
            callback.cancel();
        }
    }
}
