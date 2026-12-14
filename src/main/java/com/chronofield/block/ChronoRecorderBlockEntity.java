package com.chronofield.block;

import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

import java.util.Arrays;

public class ChronoRecorderBlockEntity extends BlockEntity {
    /** One minute of signal. */
    public static final int MAX_TICKS = 1200;

    private byte[] tape = new byte[0];
    private int length;
    private int cursor;

    public ChronoRecorderBlockEntity(BlockPos pos, BlockState state) {
        super(ModRegistry.CHRONO_RECORDER_BE, pos, state);
    }

    public int lengthTicks() {
        return length;
    }

    /** Right-click: moves to the next mode and returns the message to show. */
    String cycle(ServerLevel level, BlockState state, boolean replay) {
        int mode = state.getValue(ChronoRecorderBlock.MODE);
        String message;
        int next;
        if (mode == ChronoRecorderBlock.IDLE && replay) {
            if (length == 0) return "message.chronofield.recorder_empty";
            next = ChronoRecorderBlock.PLAYING;
            message = "message.chronofield.recorder_playing";
        } else if (mode == ChronoRecorderBlock.IDLE) {
            tape = new byte[MAX_TICKS];
            length = 0;
            next = ChronoRecorderBlock.RECORDING;
            message = "message.chronofield.recorder_recording";
        } else if (mode == ChronoRecorderBlock.RECORDING) {
            next = length > 0 ? ChronoRecorderBlock.PLAYING : ChronoRecorderBlock.IDLE;
            message = length > 0 ? "message.chronofield.recorder_playing" : "message.chronofield.recorder_empty";
        } else {
            next = ChronoRecorderBlock.IDLE;
            message = "message.chronofield.recorder_stopped";
        }
        cursor = 0;
        setState(level, state.setValue(ChronoRecorderBlock.MODE, next), 0);
        level.playSound(null, worldPosition, SoundEvents.NOTE_BLOCK_HAT.value(), SoundSource.BLOCKS, 0.6f,
                next == ChronoRecorderBlock.RECORDING ? 1.6f : next == ChronoRecorderBlock.PLAYING ? 1.2f : 0.7f);
        setChanged();
        return message;
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, ChronoRecorderBlockEntity be) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        int mode = state.getValue(ChronoRecorderBlock.MODE);
        if (mode == ChronoRecorderBlock.RECORDING) {
            if (be.tape.length < MAX_TICKS) be.tape = Arrays.copyOf(be.tape, MAX_TICKS);
            Direction facing = state.getValue(ChronoRecorderBlock.FACING);
            int input = serverLevel.getSignal(pos.relative(facing), facing);
            be.tape[be.length++] = (byte) input;
            if (be.length >= MAX_TICKS) {
                be.cursor = 0;
                be.setState(serverLevel, state.setValue(ChronoRecorderBlock.MODE, ChronoRecorderBlock.PLAYING), 0);
            }
            be.setChanged();
        } else if (mode == ChronoRecorderBlock.PLAYING) {
            if (be.length == 0) {
                be.setState(serverLevel, state.setValue(ChronoRecorderBlock.MODE, ChronoRecorderBlock.IDLE), 0);
                return;
            }
            if (be.cursor >= be.length) be.cursor = 0;
            int power = be.tape[be.cursor++];
            if (power != state.getValue(ChronoRecorderBlock.POWER)) {
                be.setState(serverLevel, state, power);
            }
        }
    }

    private void setState(ServerLevel level, BlockState state, int power) {
        BlockState next = state.setValue(ChronoRecorderBlock.POWER, Math.clamp(power, 0, 15));
        BlockState current = level.getBlockState(worldPosition);
        if (next == current) return;
        level.setBlock(worldPosition, next, Block.UPDATE_CLIENTS);
        ChronoRecorderBlock.updateFront(level, worldPosition, next);
    }

    @Override
    protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        output.putInt("Length", length);
        output.putInt("Cursor", cursor);
        output.putString("Tape", encode(tape, length));
    }

    @Override
    protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        length = Math.clamp(input.getIntOr("Length", 0), 0, MAX_TICKS);
        tape = decode(input.getStringOr("Tape", ""), length);
        length = Math.min(length, tape.length);
        cursor = Math.clamp(input.getIntOr("Cursor", 0), 0, Math.max(0, length - 1));
    }

    /** One hexadecimal digit per tick: compact and robust against hand-edited saves. */
    public static String encode(byte[] tape, int length) {
        StringBuilder out = new StringBuilder(length);
        for (int i = 0; i < length; i++) out.append(Character.forDigit(tape[i] & 15, 16));
        return out.toString();
    }

    public static byte[] decode(String text, int length) {
        int n = Math.min(Math.min(length, text.length()), MAX_TICKS);
        byte[] tape = new byte[n];
        for (int i = 0; i < n; i++) {
            int digit = Character.digit(text.charAt(i), 16);
            tape[i] = (byte) Math.max(0, digit);
        }
        return tape;
    }
}
