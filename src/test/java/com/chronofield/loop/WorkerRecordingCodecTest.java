package com.chronofield.loop;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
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
