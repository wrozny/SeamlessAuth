package seamlessauth.mixin;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import seamlessauth.server.ServerAuth;

/** Forge has no event that keeps an entity from being sent to other players or from being noticed by mobs. */
@Mixin(ServerPlayer.class)
abstract class ServerPlayerMixin extends Player {
    private ServerPlayerMixin(Level level, BlockPos position, float yRot, GameProfile profile) {
        super(level, position, yRot, profile);
    }

    @Inject(method = "broadcastToPlayer", at = @At("HEAD"), cancellable = true)
    private void seamlessauth$hideUntilLogin(ServerPlayer viewer, CallbackInfoReturnable<Boolean> callback) {
        if (ServerAuth.isHeld((ServerPlayer) (Object) this)) {
            callback.setReturnValue(false);
        }
    }

    /**
     * Mobs ask this while looking for a target. Refusing the chosen target later is not enough: a mob would keep
     * choosing this character as the nearest one, and ignore the other players around.
     */
    @Override
    public boolean canBeSeenByAnyone() {
        return !ServerAuth.isHeld(this) && super.canBeSeenByAnyone();
    }

    /** An invisible character must not stand in anyone's way. The next two methods complete this. */
    @Override
    public boolean isPushable() {
        return !ServerAuth.isHeld(this) && super.isPushable();
    }

    @Override
    protected void pushEntities() {
        if (!ServerAuth.isHeld(this)) {
            super.pushEntities();
        }
    }

    /** Arrows and other projectiles fly through. */
    @Override
    public boolean isPickable() {
        return !ServerAuth.isHeld(this) && super.isPickable();
    }
}
