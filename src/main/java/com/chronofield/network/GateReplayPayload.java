package com.chronofield.network;

import com.chronofield.ChronoFieldMod;
import com.chronofield.core.GateRecording;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;

/**
 * How blocks look while the run of a Chronometer Gate is replayed. With {@code reset} the cells are all the blocks
 * the replay of {@code gate} shows (none ends it), otherwise only those that just changed.
 */
public record GateReplayPayload(BlockPos gate, boolean reset, List<Cell> cells) implements CustomPacketPayload {
    public record Cell(BlockPos pos, BlockState state) {
        private static final StreamCodec<RegistryFriendlyByteBuf, Cell> STREAM_CODEC = StreamCodec.composite(
                BlockPos.STREAM_CODEC, Cell::pos,
                ByteBufCodecs.idMapper(Block::stateById, Block::getId), Cell::state,
                Cell::new);
    }

    public static final Type<GateReplayPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "gate_replay"));

    public static final StreamCodec<RegistryFriendlyByteBuf, GateReplayPayload> STREAM_CODEC = StreamCodec.composite(
            BlockPos.STREAM_CODEC, GateReplayPayload::gate,
            ByteBufCodecs.BOOL, GateReplayPayload::reset,
            Cell.STREAM_CODEC.apply(ByteBufCodecs.list(GateRecording.MAX_CHANGES)), GateReplayPayload::cells,
            GateReplayPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
