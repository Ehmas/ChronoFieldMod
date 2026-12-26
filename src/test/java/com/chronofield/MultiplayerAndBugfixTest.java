package com.chronofield;

import com.chronofield.core.ChronoField;
import com.chronofield.core.ChunkFieldIndex;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.FieldShape;
import com.chronofield.core.FieldVisibility;
import com.chronofield.core.MaterialLedger;
import com.chronofield.core.StasisEdge;
import com.chronofield.core.TargetFilterMode;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.ParadoxEchoes;
import com.chronofield.feature.SyncLinks;
import com.chronofield.loop.EchoFrame;
import com.chronofield.loop.WorkerRecordingCodec;
import com.chronofield.network.EntityTimeOverridePayload;
import com.chronofield.network.UpdateAnchorPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MultiplayerAndBugfixTest {

    @Test
    void entityTimeOverridePayloadSanitizesNonFiniteAndOutOfRangeScale() {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), null);
        try {
            EntityTimeOverridePayload.STREAM_CODEC.encode(buf, new EntityTimeOverridePayload(10, Float.NaN, 20, false));
            EntityTimeOverridePayload decodedNan = EntityTimeOverridePayload.STREAM_CODEC.decode(buf);
            assertEquals(1.0f, decodedNan.scale(), 1e-6f);

            buf.clear();
            EntityTimeOverridePayload.STREAM_CODEC.encode(buf, new EntityTimeOverridePayload(11, Float.POSITIVE_INFINITY, 20, true));
            EntityTimeOverridePayload decodedInf = EntityTimeOverridePayload.STREAM_CODEC.decode(buf);
            assertEquals(1.0f, decodedInf.scale(), 1e-6f);
            assertTrue(decodedInf.linked());

            buf.clear();
            EntityTimeOverridePayload.STREAM_CODEC.encode(buf, new EntityTimeOverridePayload(12, 99.0f, 30, false));
            EntityTimeOverridePayload decodedHigh = EntityTimeOverridePayload.STREAM_CODEC.decode(buf);
            assertEquals(4.0f, decodedHigh.scale(), 1e-6f);

            buf.clear();
            EntityTimeOverridePayload.STREAM_CODEC.encode(buf, new EntityTimeOverridePayload(13, -5.0f, 30, false));
            EntityTimeOverridePayload decodedLow = EntityTimeOverridePayload.STREAM_CODEC.decode(buf);
            assertEquals(-1.0f, decodedLow.scale(), 1e-6f);
        } finally {
            buf.release();
        }
    }

    @Test
    void updateAnchorPayloadSkipsMalformedFilteredEntityIdentifiers() {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), null);
        try {
            buf.writeBlockPos(new BlockPos(1, 64, -2));
            buf.writeEnum(TimeMode.DILATION);
            buf.writeEnum(FieldShape.SPHERE);
            buf.writeDouble(6.0);
            buf.writeDouble(0.5);
            buf.writeEnum(ExemptionMode.NONE);
            buf.writeVarInt(0);
            buf.writeBoolean(true);
            buf.writeVarInt(100);
            buf.writeVarInt(200);
            buf.writeDouble(-1.0);
            buf.writeBoolean(false);
            buf.writeVarInt(0);
            buf.writeVarInt(1);
            buf.writeEnum(FieldVisibility.FULL);
            buf.writeEnum(TargetFilterMode.WHITELIST);
            buf.writeVarInt(2);
            buf.writeUtf("INVALID::ID!!", 256);
            buf.writeUtf("minecraft:zombie", 256);
            buf.writeDouble(0.0);
            buf.writeDouble(2.0);
            buf.writeVarInt(40);
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            buf.writeEnum(UpdateAnchorPayload.Action.APPLY_SETTINGS);

            UpdateAnchorPayload decoded = UpdateAnchorPayload.STREAM_CODEC.decode(buf);
            assertEquals(List.of(Identifier.fromNamespaceAndPath("minecraft", "zombie")), decoded.filteredEntities());
        } finally {
            buf.release();
        }
    }

    @Test
    void updateAnchorPayloadRejectsOversizedFilterUtf() {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), null);
        try {
            buf.writeBlockPos(BlockPos.ZERO);
            buf.writeEnum(TimeMode.DILATION);
            buf.writeEnum(FieldShape.SPHERE);
            buf.writeDouble(6.0);
            buf.writeDouble(0.5);
            buf.writeEnum(ExemptionMode.NONE);
            buf.writeVarInt(0);
            buf.writeBoolean(true);
            buf.writeVarInt(100);
            buf.writeVarInt(200);
            buf.writeDouble(-1.0);
            buf.writeBoolean(false);
            buf.writeVarInt(0);
            buf.writeVarInt(1);
            buf.writeEnum(FieldVisibility.FULL);
            buf.writeEnum(TargetFilterMode.WHITELIST);
            buf.writeVarInt(1);
            buf.writeUtf("a".repeat(300), 1024);
            buf.writeDouble(0.0);
            buf.writeDouble(2.0);
            buf.writeVarInt(40);
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            buf.writeEnum(UpdateAnchorPayload.Action.APPLY_SETTINGS);

            assertThrows(Exception.class, () -> UpdateAnchorPayload.STREAM_CODEC.decode(buf));
        } finally {
            buf.release();
        }
    }

    @Test
    void forgetHelpersAreSafeWhenEmpty() {
        UUID id = UUID.randomUUID();
        assertDoesNotThrow(() -> ParadoxEchoes.forget(id));
        assertDoesNotThrow(() -> SyncLinks.forget(id));
        assertEquals(new Vec3i(0, 0, 0), Vec3i.ZERO);
    }

    @Test
    void chunkFieldIndexSkipsRebuildWhenChunkBoundsUnchanged() {
        ChunkFieldIndex index = new ChunkFieldIndex();
        ChronoField field = new ChronoField("idx-test", 1L, FieldShape.SPHERE, new Vec3(8, 64, 8), 4.0, null,
                TimeMode.STASIS, 0.0);
        assertTrue(index.indexField(field), "first index must insert");
        field.setSphereBounds(new Vec3(8.5, 64, 8.5), 4.2);
        assertFalse(index.indexField(field), "same chunk rectangle must skip rebuild");
        field.setSphereBounds(new Vec3(15.5, 64, 8.5), 5.0);
        assertTrue(index.indexField(field), "crossing into adjacent chunk must reindex");
    }

    @Test
    void materialLedgerIgnoresZeroAndNegativeCosts() {
        MaterialLedger<String> ledger = new MaterialLedger<>();
        assertTrue(ledger.trade(Map.of(), Map.of("stone", 0, "diamond", -5)));
        assertTrue(ledger.isEmpty(), "zero/negative costs must not insert entries or grant credit");
        assertEquals(0, ledger.count("diamond"));
    }

    @Test
    void workerRecordingCodecSanitizesNanRotations() {
        long[] data = new long[6];
        data[0] = 1L;
        data[1] = Double.doubleToLongBits(1.0);
        data[2] = Double.doubleToLongBits(2.0);
        data[3] = Double.doubleToLongBits(3.0);
        data[4] = ((long) Float.floatToIntBits(Float.NaN) << 32)
                | (Float.floatToIntBits(Float.POSITIVE_INFINITY) & 0xFFFFFFFFL);
        List<EchoFrame> decoded = WorkerRecordingCodec.decodeFrames(data);
        assertEquals(1, decoded.size());
        assertNotNull(decoded.get(0));
        assertEquals(0.0f, decoded.get(0).yRot(), 1e-6f);
        assertEquals(0.0f, decoded.get(0).xRot(), 1e-6f);
    }

    @Test
    void workerRecordingCodecReturnsNullForUnknownVictimEntity() {
        CompoundTag tag = new CompoundTag();
        tag.putString("Kind", "ATTACK");
        tag.putDouble("OriginX", 0.0);
        tag.putDouble("OriginY", 64.0);
        tag.putDouble("OriginZ", 0.0);
        tag.putString("Victim", "nonexistentmod:removed_boss");
        var action = WorkerRecordingCodec.decodeAction(tag);
        assertNull(action.victim(), "unknown entity type must not default to minecraft:pig");
    }

    @Test
    void stasisEdgeBoxStopFractionMatchesScalarClip() {
        AABB box = new AABB(0, 0, 0, 10, 10, 10);
        double frac = StasisEdge.stopFraction(FieldShape.BOX, new Vec3(5, 5, 5), 5.0, box,
                new Vec3(-2, 5, 5), new Vec3(5, 0, 0));
        assertTrue(frac > 0.4 && frac < 0.5, "expected entry fraction near 0.42, got " + frac);
        assertEquals(1.0, StasisEdge.stopFraction(FieldShape.BOX, new Vec3(5, 5, 5), 5.0, box,
                new Vec3(-2, 5, 5), new Vec3(-3, 0, 0)));
    }
}
