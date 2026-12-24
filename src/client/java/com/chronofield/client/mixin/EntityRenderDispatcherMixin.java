package com.chronofield.client.mixin;

import com.chronofield.client.ClientFieldCache;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.registry.ModEnchantments;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Sub-tick interpolation for entities inside ChronoFields:
 * Injects local fieldPartialTick into EntityRenderDispatcher#extractEntity so slowed
 * projectiles, mobs, falling blocks, and TNT glide smoothly at 60+ FPS.
 * Exempts players, EchoPhantoms, and #chronofield:immune_entities so they never stutter.
 */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherMixin {
    @ModifyVariable(method = "extractEntity", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private float chronofield$modifyEntityPartialTick(float partialTick, Entity entity) {
        if (!ClientFieldCache.hasAnyActiveEffect()
                || entity == null || entity instanceof Player || entity instanceof EchoPhantomEntity) {
            return partialTick;
        }
        if (entity.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) {
            return partialTick;
        }
        if (!ModEnchantments.hasTemporalProtection(entity) && ClientFieldCache.isEntityInLocalStasis(entity.getId())) {
            return 1.0f;
        }
        if (ClientFieldCache.isEntityInsideAnomaly(entity)) {
            return ClientFieldCache.computeSubTickPartialTickForEntity(entity, partialTick);
        }
        if (ModEnchantments.hasTemporalProtection(entity)) {
            return partialTick;
        }
        return ClientFieldCache.computeSubTickPartialTickForEntity(entity, partialTick);
    }
}
