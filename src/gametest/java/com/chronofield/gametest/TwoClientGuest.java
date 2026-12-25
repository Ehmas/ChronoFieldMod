package com.chronofield.gametest;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;

/** Process B: a second real client that does what the host asks, through files in the shared directory. */
@SuppressWarnings("UnstableApiUsage")
final class TwoClientGuest {
    private static final long IDLE_LIMIT_MILLIS = 240_000L;

    private final ClientGameTestContext context;
    private final Path dir;
    private LagProxy proxy;

    TwoClientGuest(ClientGameTestContext context, Path dir) {
        this.context = context;
        this.dir = dir;
    }

    void serve() throws IOException {
        Path port = dir.resolve("port");
        long deadline = System.currentTimeMillis() + IDLE_LIMIT_MILLIS;
        for (int next = 1; !Files.exists(dir.resolve("done")); ) {
            Path command = dir.resolve("cmd-" + next);
            if (Files.exists(command)) {
                if (proxy == null) proxy = new LagProxy(Integer.parseInt(Files.readString(port).strip()));
                String reply;
                try {
                    reply = "ok\n" + run(Files.readString(command).strip().split(" "));
                } catch (Throwable t) {
                    reply = "err " + t;
                    com.chronofield.ChronoFieldMod.LOGGER.error("[2C] guest command failed", t);
                }
                publish(dir.resolve("rsp-" + next), reply);
                next++;
                deadline = System.currentTimeMillis() + IDLE_LIMIT_MILLIS;
            } else {
                if (System.currentTimeMillis() > deadline) throw new AssertionError("the host has gone silent");
                context.waitTick();
            }
        }
        if (context.computeOnClient(mc -> mc.level != null)) leave();
    }

    static void publish(Path file, String content) throws IOException {
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, content);
        Files.move(temp, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    private static KeyMapping key(Options options, String name) {
        return switch (name) {
            case "forward" -> options.keyUp;
            case "sneak" -> options.keyShift;
            case "use" -> options.keyUse;
            case "jump" -> options.keyJump;
            default -> throw new IllegalArgumentException(name);
        };
    }

    private String run(String[] a) throws IOException {
        switch (a[0]) {
            case "join" -> join();
            case "delay" -> proxy.delay(Integer.parseInt(a[1]), Integer.parseInt(a[2]));
            case "leave" -> leave();
            case "kill" -> {
                release();
                proxy.cut();
                context.waitFor(mc -> mc.level == null || mc.gui.screen() instanceof DisconnectedScreen, 400);
                context.setScreen(TitleScreen::new);
            }
            case "down" -> context.getInput().holdKey((Function<Options, KeyMapping>) options -> key(options, a[1]));
            case "up" -> context.getInput().releaseKey((Function<Options, KeyMapping>) options -> key(options, a[1]));
            case "tap" -> context.getInput().holdKeyFor((Function<Options, KeyMapping>) options -> key(options, a[1]), 2);
            case "release" -> release();
            case "look" -> context.runOnClient(mc -> {
                mc.player.setYRot(Float.parseFloat(a[1]));
                mc.player.setXRot(Float.parseFloat(a[2]));
            });
            case "patrol" -> context.runOnClient(mc -> TwoClientProbe.patrol(Double.parseDouble(a[1]), Double.parseDouble(a[2])));
            case "record" -> context.runOnClient(mc -> TwoClientProbe.startRecording());
            case "samples" -> {
                return context.computeOnClient(mc -> TwoClientProbe.stopRecording());
            }
            case "pos" -> {
                return context.computeOnClient(TwoClientProbe::position);
            }
            case "corrections" -> {
                return Integer.toString(TwoClientProbe.corrections());
            }
            case "messages" -> {
                return TwoClientProbe.messages();
            }
            case "blocks" -> {
                BlockPos from = new BlockPos(Integer.parseInt(a[1]), Integer.parseInt(a[2]), Integer.parseInt(a[3]));
                BlockPos to = new BlockPos(Integer.parseInt(a[4]), Integer.parseInt(a[5]), Integer.parseInt(a[6]));
                return context.computeOnClient(mc -> TwoClientProbe.blocks(mc, from, to));
            }
            case "fields" -> {
                return context.computeOnClient(mc -> TwoClientProbe.fields());
            }
            case "entities" -> {
                return context.computeOnClient(TwoClientProbe::entities);
            }
            default -> throw new IllegalArgumentException(a[0]);
        }
        return "";
    }

    private void release() {
        for (String name : new String[] {"forward", "sneak", "use", "jump"}) {
            context.getInput().releaseKey((Function<Options, KeyMapping>) options -> key(options, name));
        }
        context.runOnClient(mc -> TwoClientProbe.patrol(Double.NaN, Double.NaN));
    }

    private void join() {
        String address = "127.0.0.1:" + proxy.port();
        context.runOnClient(mc -> ConnectScreen.startConnecting(mc.gui.screen(), mc, ServerAddress.parseString(address),
                new ServerData("two-clients", address, ServerData.Type.OTHER), false, null));
        context.waitFor(mc -> mc.level != null && mc.player != null && mc.gui.screen() == null, 1200);
        context.runOnClient(TwoClientProbe::attach);
        context.waitTicks(30);
    }

    private void leave() {
        release();
        context.runOnClient(mc -> {
            mc.level.disconnect(Component.literal("Disconnecting"));
            mc.disconnectWithSavingScreen();
        });
        context.waitFor(mc -> mc.level == null, 400);
        context.setScreen(TitleScreen::new);
    }
}
