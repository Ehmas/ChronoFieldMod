package com.chronofield.gametest;

import com.chronofield.client.ClientFieldCache;
import com.chronofield.loop.EchoPhantomEntity;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * What one real client sees, the same in both processes. Everything but the packet counter runs on that client's
 * thread.
 */
final class TwoClientProbe {
    /** Position corrections the server has sent this client. */
    private static final AtomicInteger CORRECTIONS = new AtomicInteger();
    private static final ConcurrentLinkedQueue<String> MESSAGES = new ConcurrentLinkedQueue<>();
    private static final List<String> SAMPLES = new ArrayList<>();
    private static boolean registered;
    private static boolean recording;
    private static int tick;
    /** Walk back and forth between these x coordinates; NaN when not patrolling. */
    private static double patrolMin = Double.NaN;
    private static double patrolMax;
    private static int heading = 1;

    private TwoClientProbe() {}

    static void attach(Minecraft mc) {
        if (!registered) {
            registered = true;
            ClientTickEvents.START_CLIENT_TICK.register(TwoClientProbe::steer);
            ClientTickEvents.END_CLIENT_TICK.register(TwoClientProbe::sample);
        }
        try {
            Field field = Connection.class.getDeclaredField("channel");
            field.setAccessible(true);
            Channel channel = (Channel) field.get(mc.getConnection().getConnection());
            channel.pipeline().addBefore("packet_handler", "two_client_probe", new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(ChannelHandlerContext context, Object message) throws Exception {
                    see(message);
                    super.channelRead(context, message);
                }
            });
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void see(Object message) {
        if (message instanceof BundlePacket<?> bundle) {
            bundle.subPackets().forEach(TwoClientProbe::see);
        } else if (message instanceof ClientboundPlayerPositionPacket) {
            CORRECTIONS.incrementAndGet();
        } else if (message instanceof ClientboundSetActionBarTextPacket packet) {
            keep(packet.text());
        } else if (message instanceof ClientboundSystemChatPacket packet) {
            keep(packet.content());
        }
    }

    private static void keep(Component text) {
        MESSAGES.add(text.getContents() instanceof TranslatableContents translatable ? translatable.getKey() : text.getString());
    }

    static int corrections() {
        return CORRECTIONS.get();
    }

    /** The distinct messages since the last call. */
    static String messages() {
        List<String> distinct = new ArrayList<>();
        for (String message; (message = MESSAGES.poll()) != null; ) {
            if (!distinct.contains(message)) distinct.add(message);
        }
        return String.join(" ", distinct);
    }

    static void patrol(double min, double max) {
        patrolMin = min;
        patrolMax = max;
        heading = 1;
    }

    private static void steer(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (player == null || Double.isNaN(patrolMin)) return;
        if (player.getX() >= patrolMax) heading = -1;
        if (player.getX() <= patrolMin) heading = 1;
        player.setYRot(heading > 0 ? -90.0f : 90.0f);
        player.setXRot(0.0f);
    }

    static void startRecording() {
        SAMPLES.clear();
        tick = 0;
        recording = true;
    }

    /** Lines "S tick x y z inBlock heading corrections millis" for itself and "E tick key x y z" for the others. */
    static String stopRecording() {
        recording = false;
        return String.join("\n", SAMPLES);
    }

    private static void sample(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (!recording || player == null || mc.level == null) return;
        tick++;
        SAMPLES.add(String.format(Locale.ROOT, "S %d %.4f %.4f %.4f %d %d %d %d", tick, player.getX(), player.getY(),
                player.getZ(), inBlock(mc) ? 1 : 0, heading, CORRECTIONS.get(), System.nanoTime() / 1_000_000L));
        for (Entity entity : mc.level.entitiesForRendering()) {
            String key = key(entity, player);
            if (key == null) continue;
            SAMPLES.add(String.format(Locale.ROOT, "E %d %s %.4f %.4f %.4f", tick, key, entity.getX(), entity.getY(),
                    entity.getZ()));
        }
    }

    private static String key(Entity entity, LocalPlayer self) {
        if (entity instanceof EchoPhantomEntity) return "ghost:" + entity.getId();
        return entity instanceof Player other && other != self ? "player:" + other.getGameProfile().name() : null;
    }

    static boolean inBlock(Minecraft mc) {
        return mc.level.getBlockCollisions(mc.player, mc.player.getBoundingBox().deflate(1.0e-3)).iterator().hasNext();
    }

    static String position(Minecraft mc) {
        LocalPlayer p = mc.player;
        return String.format(Locale.ROOT, "%.4f %.4f %.4f %d %.3f", p.getX(), p.getY(), p.getZ(), inBlock(mc) ? 1 : 0,
                ClientFieldCache.localPlayerTimeScale(p));
    }

    static String blocks(Minecraft mc, BlockPos from, BlockPos to) {
        StringBuilder out = new StringBuilder();
        for (BlockPos pos : BlockPos.betweenClosed(from, to)) {
            out.append(pos.getX()).append(',').append(pos.getY()).append(',').append(pos.getZ()).append(' ')
                    .append(mc.level.getBlockState(pos)).append('\n');
        }
        return out.toString().strip();
    }

    static String fields() {
        return ClientFieldCache.getFields().stream()
                .map(f -> String.format(Locale.ROOT, "%s %.2f,%.2f,%.2f r=%.1f %s x%.2f %b", f.id, f.center.x, f.center.y,
                        f.center.z, f.radius, f.mode, f.configuredScale, f.active))
                .sorted().reduce((a, b) -> a + "\n" + b).orElse("");
    }

    static String entities(Minecraft mc) {
        StringBuilder out = new StringBuilder();
        for (Entity entity : mc.level.entitiesForRendering()) {
            String key = key(entity, mc.player);
            if (key == null) continue;
            out.append(String.format(Locale.ROOT, "%s %.4f %.4f %.4f%n", key, entity.getX(), entity.getY(), entity.getZ()));
        }
        return out.toString().strip();
    }
}
