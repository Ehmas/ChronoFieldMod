package com.chronofield.worldgen;

import com.chronofield.registry.ModRegistry;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseColumn;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasLookup;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;

import java.util.Optional;

/**
 * Places ChronoField watchtower variants strictly on dry, reasonably flat land.
 * Rejects water, lava, submerged floors, and steep cliffs before delegating placement to JigsawPlacement.
 */
public final class WatchtowerStructure extends Structure {
    public static final MapCodec<WatchtowerStructure> CODEC = RecordCodecBuilder.mapCodec(instance ->
            instance.group(
                    settingsCodec(instance),
                    StructureTemplatePool.CODEC.fieldOf("start_pool").forGetter(s -> s.startPool),
                    JigsawStructure.MaxDistance.CODEC.optionalFieldOf("max_distance_from_center",
                            new JigsawStructure.MaxDistance(80)).forGetter(s -> s.maxDistanceFromCenter)
            ).apply(instance, WatchtowerStructure::new));

    private static final int SAMPLE_RADIUS = 10;
    private static final int MAX_SLOPE = 4;

    private final Holder<StructureTemplatePool> startPool;
    private final JigsawStructure.MaxDistance maxDistanceFromCenter;

    public WatchtowerStructure(
            StructureSettings settings,
            Holder<StructureTemplatePool> startPool,
            JigsawStructure.MaxDistance maxDistanceFromCenter
    ) {
        super(settings);
        this.startPool = startPool;
        this.maxDistanceFromCenter = maxDistanceFromCenter;
    }

    /** Returns true only if every sampled point is dry, non-submerged, and within {@code maxSlope} blocks vertically. */
    public static boolean isDryFlatFootprint(int[] surfaceYs, int[] oceanFloorYs, boolean[] hasFluid, int maxSlope) {
        if (surfaceYs.length == 0 || surfaceYs.length != oceanFloorYs.length || surfaceYs.length != hasFluid.length) {
            return false;
        }
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (int i = 0; i < surfaceYs.length; i++) {
            if (hasFluid[i] || surfaceYs[i] != oceanFloorYs[i]) {
                return false;
            }
            if (surfaceYs[i] < minY) minY = surfaceYs[i];
            if (surfaceYs[i] > maxY) maxY = surfaceYs[i];
        }
        return (maxY - minY) <= maxSlope;
    }

    @Override
    protected Optional<GenerationStub> findGenerationPoint(GenerationContext ctx) {
        ChunkPos chunkPos = ctx.chunkPos();
        int sx0 = chunkPos.getMinBlockX();
        int sz0 = chunkPos.getMinBlockZ();
        int[] offsets = {-SAMPLE_RADIUS, 0, SAMPLE_RADIUS};
        int count = offsets.length * offsets.length;
        int[] surfaceYs = new int[count];
        int[] oceanFloorYs = new int[count];
        boolean[] hasFluid = new boolean[count];

        ChunkGenerator generator = ctx.chunkGenerator();
        var heightAccessor = ctx.heightAccessor();
        var randomState = ctx.randomState();
        int i = 0;
        for (int dx : offsets) {
            for (int dz : offsets) {
                int px = sx0 + dx;
                int pz = sz0 + dz;
                int sy = generator.getFirstOccupiedHeight(px, pz, Heightmap.Types.WORLD_SURFACE_WG, heightAccessor, randomState);
                int fy = generator.getFirstOccupiedHeight(px, pz, Heightmap.Types.OCEAN_FLOOR_WG, heightAccessor, randomState);
                if (sy != fy || sy < heightAccessor.getMinY() || sy + 1 >= heightAccessor.getMaxY()) {
                    return Optional.empty();
                }
                NoiseColumn col = generator.getBaseColumn(px, pz, heightAccessor, randomState);
                var ground = col.getBlock(sy);
                boolean wet = ground.isAir()
                        || !ground.getFluidState().isEmpty()
                        || !col.getBlock(sy + 1).getFluidState().isEmpty();
                if (wet) {
                    return Optional.empty();
                }
                surfaceYs[i] = sy;
                oceanFloorYs[i] = fy;
                hasFluid[i] = false;
                i++;
            }
        }
        if (!isDryFlatFootprint(surfaceYs, oceanFloorYs, hasFluid, MAX_SLOPE)) {
            return Optional.empty();
        }

        BlockPos startPos = new BlockPos(sx0, -1, sz0);
        return JigsawPlacement.addPieces(
                ctx,
                startPool,
                Optional.empty(),
                1,
                startPos,
                false,
                Optional.of(Heightmap.Types.WORLD_SURFACE_WG),
                maxDistanceFromCenter,
                PoolAliasLookup.EMPTY,
                JigsawStructure.DEFAULT_DIMENSION_PADDING,
                LiquidSettings.IGNORE_WATERLOGGING
        );
    }

    @Override
    public StructureType<?> type() {
        return ModRegistry.WATCHTOWER_STRUCTURE_TYPE;
    }
}
