package com.chronofield.gametest;

import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.impl.networking.ChannelInfoHolder;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.NameAndId;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.storage.TagValueInput;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A second player on the server, set up as {@code GameTestHelper.makeMockServerPlayerInLevel} does it, but
 * ticked like a real connection, and with a minimal client behind it: it has the mod's channels, answers
 * keep-alives and teleports, and keeps what the server sent. Server thread only.
 */
final class MockPlayer {
    private static final List<MockPlayer> ONLINE = new ArrayList<>();
    private static boolean listening;

    final GameProfile profile;
    ServerPlayer player;
    final List<CustomPacketPayload> payloads = new ArrayList<>();
    final List<Component> chat = new ArrayList<>();
    private final Connection connection = new Connection(PacketFlow.SERVERBOUND);
    private final EmbeddedChannel channel = new EmbeddedChannel(connection);

    private MockPlayer(MinecraftServer server, GameProfile profile) {
        this.profile = profile;
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
        player = new ServerPlayer(server, server.overworld(), profile, cookie.clientInformation());
        // What the configuration phase does for a returning player
        server.getPlayerList().loadPlayerData(new NameAndId(profile)).ifPresent(tag -> player.load(
                TagValueInput.create(ProblemReporter.DISCARDING, server.registryAccess(), tag)));
        // A client with the mod announces its receivers there too; without them nothing of the mod is sent
        ((ChannelInfoHolder) (Object) connection).fabric_getPendingChannelsNames(ConnectionProtocol.PLAY)
                .addAll(List.of("field_sync", "field_remove", "entity_stasis_sync", "entity_time_override",
                        "open_anchor_screen", "open_gate_screen", "open_era_screen", "gate_replay").stream()
                        .map(path -> Identifier.fromNamespaceAndPath("chronofield", path)).toList());
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        server.getConnection().getConnections().add(connection);
        player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
    }

    static MockPlayer join(MinecraftServer server, UUID id) {
        if (!listening) {
            listening = true;
            ServerTickEvents.END_SERVER_TICK.register(s -> ONLINE.forEach(MockPlayer::receive));
        }
        MockPlayer mock = new MockPlayer(server, new GameProfile(id, "mp-second"));
        ONLINE.add(mock);
        return mock;
    }

    /** As a client that closes its connection: the server notices and removes the player the usual way. */
    void leave() {
        ONLINE.remove(this);
        connection.disconnect(Component.literal("left"));
        connection.handleDisconnection();
    }

    /** The respawn button: the server answers with a new player entity. */
    void respawn() {
        player.connection.handleClientCommand(
                new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
        player = player.connection.player;
        player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
        receive();
    }

    void send(CustomPacketPayload payload) {
        player.connection.handleCustomPayload(new ServerboundCustomPayloadPacket(payload));
    }

    <T extends CustomPacketPayload> List<T> received(Class<T> type) {
        receive();
        return payloads.stream().filter(type::isInstance).map(type::cast).toList();
    }

    void forget() {
        receive();
        payloads.clear();
        chat.clear();
    }

    private void receive() {
        channel.runPendingTasks();
        for (Object message; (message = channel.readOutbound()) != null; ) {
            if (message instanceof Packet<?> packet) receive(packet);
        }
    }

    private void receive(Packet<?> packet) {
        switch (packet) {
            case ClientboundBundlePacket bundle -> bundle.subPackets().forEach(this::receive);
            case ClientboundCustomPayloadPacket custom -> payloads.add(custom.payload());
            case ClientboundSystemChatPacket message -> chat.add(message.content());
            case ClientboundKeepAlivePacket alive ->
                    player.connection.handleKeepAlive(new ServerboundKeepAlivePacket(alive.getId()));
            case ClientboundPlayerPositionPacket position ->
                    // The server has already moved the player there
                    player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(position.id(),
                            player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot()));
            default -> {}
        }
    }
}
