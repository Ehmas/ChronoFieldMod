package com.chronofield;

import com.chronofield.block.ProjectileRedirectorBlock;
import com.chronofield.feature.RewindMarks;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RedirectorAndRewindArrowTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void holdPosExitsOutsideBlockOnAllSixFacesAndStaysInsideWhenBlocked() {
        BlockPos pos = new BlockPos(10, 64, 20);
        double w = 0.5;
        double h = 0.5;

        assertTrue(ProjectileRedirectorBlock.computeHoldPos(pos, Direction.EAST, w, h, false).x > pos.getX() + 1.0);
        assertTrue(ProjectileRedirectorBlock.computeHoldPos(pos, Direction.WEST, w, h, false).x < pos.getX());
        assertTrue(ProjectileRedirectorBlock.computeHoldPos(pos, Direction.SOUTH, w, h, false).z > pos.getZ() + 1.0);
        assertTrue(ProjectileRedirectorBlock.computeHoldPos(pos, Direction.NORTH, w, h, false).z < pos.getZ());
        assertTrue(ProjectileRedirectorBlock.computeHoldPos(pos, Direction.UP, w, h, false).y > pos.getY() + 1.0);
        assertTrue(ProjectileRedirectorBlock.computeHoldPos(pos, Direction.DOWN, w, h, false).y < pos.getY());

        // When front face is blocked by a solid wall, hold keeps the projectile hitbox flush inside pos
        Vec3 blockedEast = ProjectileRedirectorBlock.computeHoldPos(pos, Direction.EAST, w, h, true);
        assertTrue(blockedEast.x - w * 0.5 >= pos.getX() && blockedEast.x + w * 0.5 <= pos.getX() + 1.0);
        Vec3 blockedWest = ProjectileRedirectorBlock.computeHoldPos(pos, Direction.WEST, w, h, true);
        assertTrue(blockedWest.x - w * 0.5 >= pos.getX() && blockedWest.x + w * 0.5 <= pos.getX() + 1.0);
        Vec3 blockedUp = ProjectileRedirectorBlock.computeHoldPos(pos, Direction.UP, w, h, true);
        assertTrue(blockedUp.y >= pos.getY() && blockedUp.y + h <= pos.getY() + 1.0);
        Vec3 blockedDown = ProjectileRedirectorBlock.computeHoldPos(pos, Direction.DOWN, w, h, true);
        assertTrue(blockedDown.y >= pos.getY() && blockedDown.y + h <= pos.getY() + 1.0);
    }

    @Test
    void redirectorEnforcesSameBlockCooldownAndMaxChainCap() {
        BlockPos a = new BlockPos(0, 64, 0);
        BlockPos b = new BlockPos(3, 64, 0);

        // First hit allowed -> chain 1
        assertEquals(1, ProjectileRedirectorBlock.nextChainCount(null, a, 100L));

        // Same block within cooldown -> rejected (0)
        var recentA = new ProjectileRedirectorBlock.RecentRedirectState(a, 100L + ProjectileRedirectorBlock.SAME_BLOCK_COOLDOWN_TICKS, 1, 200L);
        assertEquals(0, ProjectileRedirectorBlock.nextChainCount(recentA, a, 105L));

        // Different block during chain window -> increments chain
        assertEquals(2, ProjectileRedirectorBlock.nextChainCount(recentA, b, 105L));

        // At max chain cap -> rejected (0)
        var capped = new ProjectileRedirectorBlock.RecentRedirectState(a, 110L, ProjectileRedirectorBlock.MAX_CHAIN_REDIRECTS, 200L);
        assertEquals(0, ProjectileRedirectorBlock.nextChainCount(capped, b, 115L));

        // After chain window expires -> resets to 1
        assertEquals(1, ProjectileRedirectorBlock.nextChainCount(capped, b, 205L));
    }

    @Test
    void rewindMarksPlaybackIndexAndHealthClampAreSafe() {
        assertEquals(98, RewindMarks.nextPlaybackIndex(100, RewindMarks.PLAYBACK_SPEED));
        assertEquals(0, RewindMarks.nextPlaybackIndex(1, RewindMarks.PLAYBACK_SPEED));
        assertEquals(0, RewindMarks.nextPlaybackIndex(0, RewindMarks.PLAYBACK_SPEED));

        assertEquals(1.0f, RewindMarks.clampRestoredHealth(0.2f, 20.0f));
        assertEquals(14.5f, RewindMarks.clampRestoredHealth(14.5f, 20.0f));
        assertEquals(20.0f, RewindMarks.clampRestoredHealth(40.0f, 20.0f));
    }
}
