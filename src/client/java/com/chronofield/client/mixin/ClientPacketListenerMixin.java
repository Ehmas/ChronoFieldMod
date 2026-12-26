package com.chronofield.client.mixin;

import com.chronofield.client.ClientFieldCache;
import com.chronofield.client.GateIllusions;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Ensures entities without an InterpolationHandler (Arrows, Items, PrimedTnt, FallingBlocks)
 * preserve xo/yo/zo = previous position right before a Rewind position-sync packet updates x/y/z,
 * enabling buttery-smooth 60/144+ FPS sub-tick interpolation while flying backwards!
 */
@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
    @Shadow
    private ClientLevel level;

    @Inject(
            method = "handleEntityPositionSync",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/Entity;moveOrInterpolateTo(Lnet/minecraft/world/entity/PositionPath;FF)V"
            )
    )
    private void chronofield$beforeRewindPositionSync(ClientboundEntityPositionSyncPacket packet, CallbackInfo ci) {
        if (this.level == null) return;
        Entity entity = this.level.getEntity(packet.id());
        if (entity == null) return;

        if (ClientFieldCache.isEntityInRewindField(entity) && !entity.getInterpolation().hasActiveInterpolation()) {
            entity.setOldPosAndRot();
            ClientFieldCache.markEntityRewindSyncedThisTick(entity.getId());
        }
    }

    @Inject(method = "handleLevelChunkWithLight", at = @At("RETURN"))
    private void chronofield$onChunkData(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
        GateIllusions.onChunkData(this.level, packet.x(), packet.z());
    }

    @Inject(method = "handleLogin", at = @At("RETURN"))
    private void chronofield$onHandleLogin(ClientboundLoginPacket packet, CallbackInfo ci) {
        ClientFieldCache.clearForDimension(this.level != null ? this.level.dimension() : null);
    }

    @Inject(method = "handleRespawn", at = @At("RETURN"))
    private void chronofield$onHandleRespawn(ClientboundRespawnPacket packet, CallbackInfo ci) {
        ClientFieldCache.clearForDimension(this.level != null ? this.level.dimension() : null);
    }
}
