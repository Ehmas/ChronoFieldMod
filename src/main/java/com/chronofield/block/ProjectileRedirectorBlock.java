package com.chronofield.block;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.mixin.AbstractArrowAccessor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DirectionalBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.EntityCollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * Projectile Redirector: solid to creatures, open to projectiles. A projectile that flies in holds
 * just outside its front face for {@link #HOLD_TICKS} ticks, then leaves along {@link #FACING}
 * without sticking or re-triggering the same block.
 */
public class ProjectileRedirectorBlock extends DirectionalBlock {
    public static final int HOLD_TICKS = 6;
    public static final int SAME_BLOCK_COOLDOWN_TICKS = HOLD_TICKS + 6;
    public static final int MAX_CHAIN_REDIRECTS = 32;
    public static final int CHAIN_WINDOW_TICKS = 100;
    private static final double MIN_EXIT_SPEED = 0.55;
    private static final double EXIT_CLEARANCE = 0.14;

    public record RecentRedirectState(BlockPos lastBlock, long blockCooldownUntil, int chainCount, long chainResetTick) {}

    private static final Map<UUID, RecentRedirectState> RECENT = new HashMap<>();

    public ProjectileRedirectorBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    public static void clearTracking() {
        RECENT.clear();
    }

    /** Clears expired cooldown entries so long-running servers never leak UUIDs. */
    private static void pruneExpired(long now) {
        if (RECENT.size() < 64) return;
        Iterator<Map.Entry<UUID, RecentRedirectState>> it = RECENT.entrySet().iterator();
        while (it.hasNext()) {
            RecentRedirectState r = it.next().getValue();
            if (now >= r.blockCooldownUntil() && now >= r.chainResetTick()) {
                it.remove();
            }
        }
    }

    /** Computes the release hold position outside {@code facing}, staying inside if the exit face is blocked. */
    public static Vec3 computeHoldPos(BlockPos pos, Direction facing, double bbWidth, double bbHeight, boolean frontBlocked) {
        Vec3 center = Vec3.atCenterOf(pos);
        Vec3 out = Vec3.atLowerCornerOf(facing.getUnitVec3i());
        if (frontBlocked) {
            return switch (facing) {
                case UP -> new Vec3(center.x, pos.getY() + Math.max(0.0, 1.0 - bbHeight), center.z);
                case DOWN -> new Vec3(center.x, pos.getY(), center.z);
                default -> center.add(out.scale(Math.max(0.0, 0.5 - bbWidth * 0.5)));
            };
        }
        return switch (facing) {
            case UP -> new Vec3(center.x, pos.getY() + 1.0 + EXIT_CLEARANCE, center.z);
            case DOWN -> new Vec3(center.x, pos.getY() - bbHeight - EXIT_CLEARANCE, center.z);
            default -> center.add(out.scale(0.5 + bbWidth * 0.5 + EXIT_CLEARANCE));
        };
    }

    /** True if {@code projectileId} may be redirected by {@code pos} at {@code now}; returns next chain count or 0 to skip. */
    public static int nextChainCount(@org.jetbrains.annotations.Nullable RecentRedirectState recent,
                                     BlockPos pos, long now) {
        if (recent != null && recent.lastBlock().equals(pos) && now < recent.blockCooldownUntil()) {
            return 0;
        }
        int next = (recent != null && now < recent.chainResetTick()) ? recent.chainCount() + 1 : 1;
        return next > MAX_CHAIN_REDIRECTS ? 0 : next;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(FACING, context.getNearestLookingDirection());
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        return state.rotate(mirror.getRotation(state.getValue(FACING)));
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return context instanceof EntityCollisionContext entityContext && entityContext.getEntity() instanceof Projectile
                ? Shapes.empty()
                : Shapes.block();
    }

    @Override
    protected void entityInside(BlockState state, Level level, BlockPos pos, Entity entity,
                                InsideBlockEffectApplier effectApplier, boolean isPrecise) {
        if (!(level instanceof ServerLevel serverLevel) || !(entity instanceof Projectile projectile)) return;
        tryRedirect(serverLevel, pos, state, projectile);
    }

    /** Attempts to catch and redirect a projectile into this block's facing direction. */
    public static boolean tryRedirect(ServerLevel serverLevel, BlockPos pos, BlockState state, Projectile projectile) {
        if (projectile.isRemoved() || projectile.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) return false;

        if (projectile instanceof AbstractArrow arrow && ((AbstractArrowAccessor) arrow).chronofield$isInGround()
                && !arrow.blockPosition().equals(pos)) {
            return false;
        }

        UUID id = projectile.getUUID();
        ChronoFieldManager manager = ChronoFieldManager.get(serverLevel);
        if (manager.isEntityInLocalStasis(id) || manager.getPhaseShiftPhysics().isLockedInStasis(id)) return false;

        long now = serverLevel.getGameTime();
        int nextChain = nextChainCount(RECENT.get(id), pos, now);
        if (nextChain == 0) return false;

        Vec3 velocity = projectile.getDeltaMovement();
        double speed = velocity.length();
        if (speed < 1.0E-3) return false;
        speed = Math.max(MIN_EXIT_SPEED, speed);

        Direction facing = state.getValue(FACING);
        Vec3 out = Vec3.atLowerCornerOf(facing.getUnitVec3i());
        BlockPos front = pos.relative(facing);
        boolean frontBlocked = serverLevel.isLoaded(front) && !serverLevel.getBlockState(front)
                .getCollisionShape(serverLevel, front, CollisionContext.of(projectile)).isEmpty();
        Vec3 hold = computeHoldPos(pos, facing, projectile.getBbWidth(), projectile.getBbHeight(), frontBlocked);

        if (projectile instanceof AbstractArrow arrow) {
            ((AbstractArrowAccessor) arrow).chronofield$setInGround(false);
        }
        projectile.setPos(hold);
        projectile.setOldPosAndRot();
        // Capture true originalNoGravity and set target release velocity BEFORE locking local stasis
        manager.getPhaseShiftPhysics().aimFrozenEntity(projectile, out, speed);
        projectile.setNoGravity(true);
        projectile.setDeltaMovement(Vec3.ZERO);
        projectile.needsSync = true;
        manager.applyLocalEntityStasis(id, HOLD_TICKS);

        RECENT.put(id, new RecentRedirectState(pos.immutable(), now + SAME_BLOCK_COOLDOWN_TICKS,
                nextChain, now + CHAIN_WINDOW_TICKS));
        pruneExpired(now);

        serverLevel.sendParticles(ParticleTypes.ELECTRIC_SPARK, hold.x, hold.y, hold.z, 6, 0.2, 0.2, 0.2, 0.02);
        serverLevel.playSound(null, pos, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 0.7f, 1.6f);
        return true;
    }
}
