package com.chronofield;

import com.chronofield.core.ExemptionMode;
import com.chronofield.core.FieldShape;
import com.chronofield.core.FieldVisibility;
import com.chronofield.core.TargetFilterMode;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.ParadoxEchoes;
import com.chronofield.feature.SyncLinks;
import com.chronofield.network.EntityTimeOverridePayload;
import com.chronofield.network.UpdateAnchorPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import java.util.List;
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
}
