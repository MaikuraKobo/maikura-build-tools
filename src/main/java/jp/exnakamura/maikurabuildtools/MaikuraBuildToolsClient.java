package jp.exnakamura.maikurabuildtools;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.RenderLayers;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.VertexRendering;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.shape.VoxelShapes;
import net.minecraft.world.World;
import net.minecraft.registry.RegistryKey;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public class MaikuraBuildToolsClient implements ClientModInitializer {
    private static final Map<RegistryKey<World>, Set<BlockPos>> CLIENT_MARKERS = new HashMap<>();
    // ARGB yellow. Keep this fixed for the first outline-render test.
    private static final int MARKER_COLOR = 0xFFFFFF00;
    private static final float LINE_WIDTH = 2.0F;
    private static final double MAX_DISTANCE_SQUARED = 96.0D * 96.0D;

    @Override
    public void onInitializeClient() {
        ClientPlayNetworking.registerGlobalReceiver(MaikuraBuildToolsMod.MARKER_SYNC_PAYLOAD_ID, (payload, context) -> context.client().execute(() -> {
            if (context.client().world == null) return;
            RegistryKey<World> worldKey = context.client().world.getRegistryKey();
            if (!worldKey.getValue().equals(payload.worldId())) return;

            Set<BlockPos> markers = CLIENT_MARKERS.computeIfAbsent(worldKey, key -> new HashSet<>());
            if (payload.clearAll()) {
                markers.clear();
                return;
            }
            if (payload.enabled()) {
                markers.add(payload.pos().toImmutable());
            } else {
                markers.remove(payload.pos());
            }
        }));

        WorldRenderEvents.AFTER_ENTITIES.register(MaikuraBuildToolsClient::renderMarkedBlockOutlines);
    }

    private static void renderMarkedBlockOutlines(WorldRenderContext context) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) return;

        MatrixStack matrices = context.matrices();
        VertexConsumerProvider consumers = context.consumers();
        if (matrices == null || consumers == null) return;

        RegistryKey<World> worldKey = client.world.getRegistryKey();
        Set<BlockPos> markers = CLIENT_MARKERS.get(worldKey);
        if (markers == null || markers.isEmpty()) return;

        Vec3d cam = MinecraftClient.getInstance().gameRenderer.getCamera().getCameraPos();
        VertexConsumer vertices = consumers.getBuffer(RenderLayers.lines());

        for (BlockPos pos : markers) {
            if (client.player.squaredDistanceTo(pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D) > MAX_DISTANCE_SQUARED) {
                continue;
            }
            if (!client.world.isChunkLoaded(pos)) continue;

            VertexRendering.drawOutline(
                    matrices,
                    vertices,
                    VoxelShapes.fullCube(),
                    pos.getX() - cam.x,
                    pos.getY() - cam.y,
                    pos.getZ() - cam.z,
                    MARKER_COLOR,
                    LINE_WIDTH
            );
        }
    }
}
