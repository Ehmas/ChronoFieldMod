package com.chronofield.loop;

import com.chronofield.block.TemporalCapacitorBlock;
import com.chronofield.item.ChronoOrbItem;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WorkerRecordingCodecTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static void roundTrip(WorkerAction action) {
        assertEquals(action, WorkerRecordingCodec.decodeAction(WorkerRecordingCodec.encodeAction(7, action)));
    }

    @Test
    void actionsSurviveSaving() {
        BlockPos pos = new BlockPos(-3, 70, 12);
        // Default state and non-default state are written differently
        roundTrip(WorkerAction.placing(pos, Blocks.AIR.defaultBlockState(), Blocks.OAK_PLANKS.defaultBlockState(), Items.OAK_PLANKS));
        roundTrip(WorkerAction.breaking(pos, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7), Items.AIR));
        roundTrip(WorkerAction.attacking(pos, Blocks.AIR.defaultBlockState(), Items.IRON_SWORD,
                new Vec3(1.5, 64.0, -2.25), 6.0f, EntityTypes.HUSK));
        roundTrip(WorkerAction.shooting(pos, Items.BOW, Items.SPECTRAL_ARROW,
                new Vec3(2.0, 65.5, 3.0), new Vec3(0.0, 0.2, 2.4), 3.0f));
        roundTrip(WorkerAction.interacting(pos, Blocks.DIRT.defaultBlockState(),
                Blocks.FARMLAND.defaultBlockState(), Items.IRON_HOE));
    }

    @Test
    void heldItemsRoundTripWithRunLengthEncoding() {
        List<EchoFrame> frames = new ArrayList<>();
        frames.add(null);
        frames.add(new EchoFrame(1, 64, 1, 0, 0, false, false, false, null, Items.DIAMOND_PICKAXE));
        frames.add(new EchoFrame(2, 64, 1, 0, 0, false, false, true, null, Items.DIAMOND_PICKAXE));
        frames.add(new EchoFrame(3, 64, 1, 0, 0, false, false, false, null, Items.BOW));
        frames.add(new EchoFrame(4, 64, 1, 0, 0, false, false, false, null, Items.AIR));

        ListTag encoded = WorkerRecordingCodec.encodeHeldItems(frames);
        assertEquals(3, encoded.size(), "Run-length encoding should only emit transitions");

        List<EchoFrame> decoded = WorkerRecordingCodec.decodeFrames(WorkerRecordingCodec.encodeFrames(frames));
        WorkerRecordingCodec.applyHeldItems(decoded, encoded);
        assertEquals(frames, decoded);
    }

    @Test
    void forgedShootVelocityIsClamped() {
        CompoundTag forged = WorkerRecordingCodec.encodeAction(2, WorkerAction.shooting(
                new BlockPos(0, 64, 0), Items.BOW, Items.ARROW,
                new Vec3(0, 65, 0), new Vec3(0, 0, 2.0), 2.0f));
        forged.putDouble("VelZ", 500.0);
        WorkerAction decoded = WorkerRecordingCodec.decodeAction(forged);
        assertNotNull(decoded.velocity());
        assertTrue(decoded.velocity().length() <= 4.01, "Forged arrow speed must be clamped");
    }

    @Test
    void chronoOrbCyclesAllThreeModesAndCapacitorFuelTableWorks() {
        ChronoOrbItem.OrbMode m = ChronoOrbItem.OrbMode.STASIS;
        m = m.next();
        assertEquals(ChronoOrbItem.OrbMode.SLOW, m);
        m = m.next();
        assertEquals(ChronoOrbItem.OrbMode.ACCELERATE, m);
        m = m.next();
        assertEquals(ChronoOrbItem.OrbMode.STASIS, m);

        assertTrue(TemporalCapacitorBlock.getFuelFlux(Items.AMETHYST_SHARD) > 0);
        assertTrue(TemporalCapacitorBlock.getFuelFlux(Items.CLOCK) > 0);
        assertEquals(0.0, TemporalCapacitorBlock.getFuelFlux(Items.DIRT));
    }

    @Test
    void framesSurviveSaving() {
        List<EchoFrame> frames = new ArrayList<>();
        frames.add(null);
        frames.add(new EchoFrame(1.5, -63.0, -7.25, -90.5f, 33.0f, true, false, true, new BlockPos(1, -63, -8)));
        frames.add(new EchoFrame(0, 0, 0, 0, 0, false, true, false, null));
        assertEquals(frames, WorkerRecordingCodec.decodeFrames(WorkerRecordingCodec.encodeFrames(frames)));
    }

    @Test
    void forgedAttackValuesAreBoundedAndSanitized() {
        CompoundTag forged = WorkerRecordingCodec.encodeAction(1, WorkerAction.attacking(
                new BlockPos(0, 64, 0), Blocks.AIR.defaultBlockState(), Items.IRON_SWORD,
                new Vec3(0, 64, 0), 10.0f, EntityTypes.HUSK));
        forged.putFloat("Damage", 99999.0f);
        forged.putDouble("OriginX", Double.NaN);
        WorkerAction decoded = WorkerRecordingCodec.decodeAction(forged);
        assertTrue(decoded.damage() <= 100.0f, "Forged damage must be clamped");
        assertNull(decoded.origin(), "Non-finite origin must be rejected");
        assertNull(decoded.victim(), "Attack with non-finite origin must have null victim");
    }
}
