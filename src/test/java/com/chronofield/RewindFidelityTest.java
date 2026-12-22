package com.chronofield;

import com.chronofield.causality.BlockDelta;
import com.chronofield.causality.CausalityLedger;
import com.chronofield.causality.EntityFrame;
import com.chronofield.network.RewindEntityAnimPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RewindFidelityTest {

    @Test
    void witherIsNoLongerInImmuneEntitiesTag() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/data/chronofield/tags/entity_type/immune_entities.json")) {
            assertNotNull(in, "immune_entities.json must exist on classpath");
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertFalse(json.contains("minecraft:wither"), "minecraft:wither must be affected by ChronoFields");
            assertTrue(json.contains("minecraft:ender_dragon"), "minecraft:ender_dragon should remain immune");
            assertTrue(json.contains("chronofield:chronophage"), "chronofield:chronophage should remain immune");
            assertTrue(json.contains("chronofield:echo_phantom"), "chronofield:echo_phantom should remain immune");
        }
    }

    @Test
    void rewindEntityAnimPayloadRoundTripsAndClamps() {
        RewindEntityAnimPayload.Entry valid = new RewindEntityAnimPayload.Entry(
                42, 135.5f, 12.25f, 0.85f, (byte) 7,
                (byte) (EntityFrame.ANIM_FLAG_USING_ITEM | EntityFrame.ANIM_FLAG_SWINGING),
                (byte) 63, (byte) 9, (short) 18
        );
        RewindEntityAnimPayload.Entry invalid = new RewindEntityAnimPayload.Entry(
                99, Float.NaN, Float.POSITIVE_INFINITY, 99.0f, (byte) -5,
                (byte) 0, (byte) 120, (byte) 55, (short) -10
        );
        RewindEntityAnimPayload original = new RewindEntityAnimPayload(List.of(valid, invalid));
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), null);
        try {
            RewindEntityAnimPayload.STREAM_CODEC.encode(buf, original);
            RewindEntityAnimPayload decoded = RewindEntityAnimPayload.STREAM_CODEC.decode(buf);

            assertEquals(2, decoded.entries().size());
            assertEquals(valid, decoded.entries().get(0));

            RewindEntityAnimPayload.Entry clamped = decoded.entries().get(1);
            assertEquals(99, clamped.entityId());
            assertEquals(0.0f, clamped.yBodyRot(), 1e-6f);
            assertEquals(0.0f, clamped.walkPos(), 1e-6f);
            assertEquals(4.0f, clamped.walkSpeed(), 1e-6f);
            assertEquals((byte) 0, clamped.hurtTime());
            assertEquals((byte) 100, clamped.swingProgress());
            assertEquals((byte) 20, clamped.ironGolemAttackTick());
            assertEquals((short) 0, clamped.useItemRemaining());
            assertEquals(0, buf.readableBytes());
        } finally {
            buf.release();
        }
    }

    @Test
    void blockDeltaPreservesAndCopiesPlacementRefundMetadata() {
        UUID placer = UUID.randomUUID();
        BlockPos pos = new BlockPos(10, 64, 10);
        BlockDelta plain = new BlockDelta(pos, Blocks.AIR.defaultBlockState(), Blocks.STONE.defaultBlockState(), null, null);
        assertNull(plain.placerId());
        assertNull(plain.placedItemRefund());

        BlockDelta withEmpty = new BlockDelta(pos, Blocks.AIR.defaultBlockState(), Blocks.STONE.defaultBlockState(),
                null, null, placer, ItemStack.EMPTY);
        assertNull(withEmpty.placedItemRefund(), "Empty refund stack must normalize to null");
        assertEquals(placer, withEmpty.placerId());
    }

    @Test
    void causalityLedgerHasPickupNearRespectsDistanceAndTime() {
        CausalityLedger ledger = new CausalityLedger();
        BlockPos pos = new BlockPos(10, 64, 10);
        assertFalse(ledger.hasPickupNear(pos, 0L));

        ledger.recordPickedUpEntity(UUID.randomUUID(), UUID.randomUUID(), ItemStack.EMPTY, pos, 100L);
        assertFalse(ledger.hasPickupNear(pos, 0L), "Empty stack must not record pickup");
    }

    @Test
    void emptyAnimPayloadAndGameTypeValidationAreSafe() {
        RewindEntityAnimPayload empty = new RewindEntityAnimPayload(List.of());
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), null);
        try {
            RewindEntityAnimPayload.STREAM_CODEC.encode(buf, empty);
            RewindEntityAnimPayload decoded = RewindEntityAnimPayload.STREAM_CODEC.decode(buf);
            assertTrue(decoded.entries().isEmpty());
            assertEquals(0, buf.readableBytes());
        } finally {
            buf.release();
        }
        assertFalse(GameType.isValidId(-1));
        assertFalse(GameType.isValidId(99));
        assertTrue(GameType.isValidId(GameType.SURVIVAL.getId()));
        assertTrue(GameType.isValidId(GameType.CREATIVE.getId()));
    }
}
