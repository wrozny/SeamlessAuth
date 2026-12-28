package seamlessauth.server;

import com.mojang.serialization.Dynamic;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.game.ClientboundPlayerAbilitiesPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateMobEffectPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;
import org.jetbrains.annotations.Nullable;
import seamlessauth.SeamlessAuth;

/**
 * Where the owner of a name left the game. Until login the character waits at the world spawn instead, so that
 * someone using a borrowed name does not learn where the owner lives.
 *
 * <p>This exists only in memory. The player file keeps the real place, because held players are never saved.
 */
record SavedPlace(ResourceKey<Level> dimension, double x, double y, double z, float yRot, float xRot, boolean dead,
                  @Nullable CompoundTag vehicle) {
    private static final String VEHICLE = "RootVehicle";
    private static final String DIMENSION = "Dimension";

    /** Reads the place from a player whose data has just been loaded. */
    static SavedPlace of(ServerPlayer player, CompoundTag data) {
        ResourceKey<Level> dimension = DimensionType.parseLegacy(new Dynamic<>(NbtOps.INSTANCE, data.get(DIMENSION)))
                .result().orElse(Level.OVERWORLD);
        return new SavedPlace(dimension, player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot(),
                player.isDeadOrDying(), data.contains(VEHICLE, Tag.TAG_COMPOUND) ? data.getCompound(VEHICLE) : null);
    }

    /** Moves a player who is not in the world yet to the world spawn. Returns the data the game should continue with. */
    static CompoundTag moveToSpawn(ServerPlayer player, CompoundTag data) {
        ServerLevel level = player.server.overworld();
        BlockPos spawn = level.getSharedSpawnPos();
        player.moveTo(spawn, level.getSharedSpawnAngle(), 0);
        while (!level.noCollision(player) && player.getY() < level.getMaxBuildHeight()) {
            player.setPos(player.getX(), player.getY() + 1, player.getZ());
        }
        if (player.isDeadOrDying()) {
            // Respawning would show where the owner's bed is.
            player.setHealth(1);
        }
        CompoundTag changed = data.copy();
        changed.putString(DIMENSION, Level.OVERWORLD.location().toString());
        changed.remove(VEHICLE);
        return changed;
    }

    /** Brings the owner back after login. */
    void restore(ServerPlayer player) {
        ServerLevel level = player.server.getLevel(dimension);
        if (level == null) {
            // The game does the same when a dimension no longer exists.
            level = player.server.overworld();
        }
        boolean changesDimension = level != player.level();
        player.teleportTo(level, x, y, z, yRot, xRot);
        if (player.level() != level) {
            SeamlessAuth.LOGGER.error("Another mod did not let {} return to {}, so they stay at the world spawn",
                    player.getGameProfile().getName(), dimension.location());
            return;
        }
        if (changesDimension) {
            // The client starts with a new character there, and the game does not send it these two.
            player.connection.send(new ClientboundPlayerAbilitiesPacket(player.getAbilities()));
            player.getActiveEffects().forEach(effect ->
                    player.connection.send(new ClientboundUpdateMobEffectPacket(player.getId(), effect)));
        }
        if (vehicle != null) {
            mount(player, level, vehicle);
        }
        if (dead) {
            player.setHealth(0);
        }
    }

    /** The same as the game does on joining, for example for a player who left while riding a horse. */
    private static void mount(ServerPlayer player, ServerLevel level, CompoundTag vehicle) {
        Entity root = EntityType.loadEntityRecursive(vehicle.getCompound("Entity"), level,
                entity -> level.addWithUUID(entity) ? entity : null);
        if (root == null) {
            return;
        }
        UUID seat = vehicle.hasUUID("Attach") ? vehicle.getUUID("Attach") : null;
        root.getSelfAndPassengers().filter(entity -> entity.getUUID().equals(seat)).findFirst()
                .ifPresent(entity -> player.startRiding(entity, true));
        if (!player.isPassenger()) {
            root.getSelfAndPassengers().toList().forEach(Entity::discard);
        }
    }
}
