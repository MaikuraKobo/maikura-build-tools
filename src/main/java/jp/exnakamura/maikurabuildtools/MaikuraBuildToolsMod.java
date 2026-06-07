package jp.exnakamura.maikurabuildtools;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.FallingBlock;
import net.minecraft.block.LightBlock;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroups;
import net.minecraft.item.ItemStack;
import net.minecraft.component.type.TooltipDisplayComponent;
import net.minecraft.item.tooltip.TooltipType;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.util.Formatting;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.state.property.Property;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

public class MaikuraBuildToolsMod implements ModInitializer {
    public static final String MOD_ID = "maikurabuildtools";
    private static final int SILENT_UPDATE_FLAGS = 2 | 16 | 64;
    private static boolean CONFIG_BLOCK_INFO_DETAILED = true;
    private static int CONFIG_CLEAR_LIGHT_RADIUS = 32;

    public static final Identifier BUILDING_WAND_ID = Identifier.of(MOD_ID, "building_wand");
    public static final Identifier LUMINOUS_WAND_ID = Identifier.of(MOD_ID, "luminous_wand");
    public static final Identifier TIMESPACE_WAND_ID = Identifier.of(MOD_ID, "timespace_wand");

    public static final Identifier MARKER_SYNC_ID = Identifier.of(MOD_ID, "marker_sync");
    public static final CustomPayload.Id<MarkerSyncPayload> MARKER_SYNC_PAYLOAD_ID = new CustomPayload.Id<>(MARKER_SYNC_ID);

    public record MarkerSyncPayload(Identifier worldId, BlockPos pos, boolean enabled, boolean clearAll) implements CustomPayload {
        public static final PacketCodec<RegistryByteBuf, MarkerSyncPayload> CODEC = PacketCodec.tuple(
                Identifier.PACKET_CODEC, MarkerSyncPayload::worldId,
                BlockPos.PACKET_CODEC, MarkerSyncPayload::pos,
                PacketCodecs.BOOLEAN, MarkerSyncPayload::enabled,
                PacketCodecs.BOOLEAN, MarkerSyncPayload::clearAll,
                MarkerSyncPayload::new
        );

        @Override
        public Id<? extends CustomPayload> getId() {
            return MARKER_SYNC_PAYLOAD_ID;
        }
    }

    public static final RegistryKey<Item> BUILDING_WAND_KEY = RegistryKey.of(RegistryKeys.ITEM, BUILDING_WAND_ID);
    public static final RegistryKey<Item> LUMINOUS_WAND_KEY = RegistryKey.of(RegistryKeys.ITEM, LUMINOUS_WAND_ID);
    public static final RegistryKey<Item> TIMESPACE_WAND_KEY = RegistryKey.of(RegistryKeys.ITEM, TIMESPACE_WAND_ID);

    public static final Item BUILDING_WAND = new TooltipWandItem(new Item.Settings().registryKey(BUILDING_WAND_KEY).maxCount(1), "building_wand");
    public static final Item LUMINOUS_WAND = new TooltipWandItem(new Item.Settings().registryKey(LUMINOUS_WAND_KEY).maxCount(1), "luminous_wand");
    public static final Item TIMESPACE_WAND = new TooltipWandItem(new Item.Settings().registryKey(TIMESPACE_WAND_KEY).maxCount(1), "timespace_wand") {
        @Override
        public ActionResult use(World world, PlayerEntity user, Hand hand) {
            return onUseTimespaceWand(user, world);
        }
    };

    private static final Map<UUID, String> SELECTED_PROPERTY = new HashMap<>();
    private static final Map<UUID, Long> LAST_MESSAGE_TIME = new HashMap<>();
    private static final Map<UUID, Long> CLICK_COOLDOWNS = new HashMap<>();
    private static final Map<RegistryKey<World>, Map<BlockPos, BlockState>> FIXED_STATES = new HashMap<>();
    private static final Map<RegistryKey<World>, Map<BlockPos, BlockPos>> LIGHT_ANCHORS = new HashMap<>();
    private static final Map<UUID, Integer> LIGHT_LEVELS = new HashMap<>();
    private static final Set<UUID> NIGHT_VISION_PLAYERS = new HashSet<>();
    // Stable operation modes for the timespace wand.
    // v3.1.5: synchronize on first use, then keep the internal cycle for quick repeated clicks.
    // If the wand has not been used for a while, resync from the current world state.
    private static final long TIMESPACE_RESYNC_MS = 300_000L;
    // Weather: 0 = clear, 1 = rain, 2 = thunder.
    private static final Map<UUID, Integer> TIMESPACE_WEATHER_MODE = new HashMap<>();
    private static final Map<UUID, Long> TIMESPACE_WEATHER_LAST_USE = new HashMap<>();
    // Time: 0 = morning, 1 = noon, 2 = evening, 3 = night.
    private static final Map<UUID, Integer> TIMESPACE_TIME_MODE = new HashMap<>();
    private static final Map<UUID, Long> TIMESPACE_TIME_LAST_USE = new HashMap<>();
    private static final Map<RegistryKey<World>, Set<BlockPos>> GLOW_MARKERS = new HashMap<>();

    /**
     * Server-side marker store. On dedicated servers this is synchronized to clients with
     * Fabric networking so every player with the mod installed can render real outlines.
     */
    public static Set<BlockPos> getGlowMarkers(RegistryKey<World> worldKey) {
        Set<BlockPos> set = GLOW_MARKERS.get(worldKey);
        return set == null ? java.util.Collections.emptySet() : new HashSet<>(set);
    }

    @Override
    public void onInitialize() {
        loadConfig();
        Registry.register(Registries.ITEM, BUILDING_WAND_ID, BUILDING_WAND);
        Registry.register(Registries.ITEM, LUMINOUS_WAND_ID, LUMINOUS_WAND);
        Registry.register(Registries.ITEM, TIMESPACE_WAND_ID, TIMESPACE_WAND);

        PayloadTypeRegistry.playS2C().register(MARKER_SYNC_PAYLOAD_ID, MarkerSyncPayload.CODEC);

        ItemGroupEvents.modifyEntriesEvent(ItemGroups.TOOLS).register(entries -> {
            entries.add(BUILDING_WAND);
            entries.add(LUMINOUS_WAND);
            entries.add(TIMESPACE_WAND);
        });

        UseBlockCallback.EVENT.register(MaikuraBuildToolsMod::onUseBlock);
        AttackBlockCallback.EVENT.register(MaikuraBuildToolsMod::onAttackBlock);
        PlayerBlockBreakEvents.AFTER.register(MaikuraBuildToolsMod::onAfterBlockBreak);
        ServerTickEvents.END_WORLD_TICK.register(MaikuraBuildToolsMod::onWorldTick);
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> syncAllMarkersToPlayer(handler.getPlayer(), server));

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            var clearLights = CommandManager.literal("clear_lights")
                    .executes(context -> executeClearLightsCommand(context.getSource()));
            var clearMarkers = CommandManager.literal("clear_markers")
                    .executes(context -> executeClearMarkersCommand(context.getSource()));

            dispatcher.register(CommandManager.literal("maikurabuildtools")
                    .then(clearLights)
                    .then(clearMarkers));

            dispatcher.register(CommandManager.literal("mbt")
                    .then(CommandManager.literal("clear_lights")
                            .executes(context -> executeClearLightsCommand(context.getSource())))
                    .then(CommandManager.literal("clear_markers")
                            .executes(context -> executeClearMarkersCommand(context.getSource()))));
        });
    }


    private static void loadConfig() {
        Path path = FabricLoader.getInstance().getConfigDir().resolve("maikurabuildtools.properties");
        Properties properties = new Properties();

        if (Files.exists(path)) {
            try (var reader = Files.newBufferedReader(path)) {
                properties.load(reader);
            } catch (IOException ignored) {
            }
        }

        CONFIG_BLOCK_INFO_DETAILED = Boolean.parseBoolean(properties.getProperty("blockInfoDetailed", "true"));
        CONFIG_CLEAR_LIGHT_RADIUS = parseIntClamped(properties.getProperty("clearLightRadius", "32"), 1, 128, 32);

        properties.setProperty("blockInfoDetailed", Boolean.toString(CONFIG_BLOCK_INFO_DETAILED));
        properties.setProperty("clearLightRadius", Integer.toString(CONFIG_CLEAR_LIGHT_RADIUS));

        try {
            Files.createDirectories(path.getParent());
            try (var writer = Files.newBufferedWriter(path)) {
                properties.store(writer, "Maikura Build Tools configuration");
            }
        } catch (IOException ignored) {
        }
    }


    public static boolean isBlockInfoDetailed() {
        return CONFIG_BLOCK_INFO_DETAILED;
    }

    public static int getClearLightRadius() {
        return CONFIG_CLEAR_LIGHT_RADIUS;
    }

    public static void setBlockInfoDetailed(boolean detailed) {
        CONFIG_BLOCK_INFO_DETAILED = detailed;
        saveConfig();
    }

    public static void setClearLightRadius(int radius) {
        CONFIG_CLEAR_LIGHT_RADIUS = parseIntClamped(Integer.toString(radius), 1, 128, 32);
        saveConfig();
    }

    private static void saveConfig() {
        Path path = FabricLoader.getInstance().getConfigDir().resolve("maikurabuildtools.properties");
        Properties properties = new Properties();
        properties.setProperty("blockInfoDetailed", Boolean.toString(CONFIG_BLOCK_INFO_DETAILED));
        properties.setProperty("clearLightRadius", Integer.toString(CONFIG_CLEAR_LIGHT_RADIUS));
        try {
            Files.createDirectories(path.getParent());
            try (var writer = Files.newBufferedWriter(path)) {
                properties.store(writer, "Maikura Build Tools configuration");
            }
        } catch (IOException ignored) {
        }
    }

    private static int parseIntClamped(String value, int min, int max, int fallback) {
        try {
            int parsed = Integer.parseInt(value.trim());
            return Math.max(min, Math.min(max, parsed));
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static int executeClearLightsCommand(ServerCommandSource source) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayerEntity player = source.getPlayer();
        ServerWorld world = source.getWorld();
        int radius = CONFIG_CLEAR_LIGHT_RADIUS;
        int removed = clearNearbyLightBlocks(player, world, radius);
        source.sendFeedback(() -> Text.translatable("message.maikurabuildtools.lights_cleared_nearby", radius, removed), false);
        return removed;
    }

    private static int executeClearMarkersCommand(ServerCommandSource source) {
        ServerWorld world = source.getWorld();
        Set<BlockPos> markers = GLOW_MARKERS.get(world.getRegistryKey());
        int removed = markers == null ? 0 : markers.size();
        if (markers != null) {
            markers.clear();
        }
        syncClearMarkers(world);
        source.sendFeedback(() -> Text.translatable("message.maikurabuildtools.markers_cleared", removed), false);
        return removed;
    }


    private static class TooltipWandItem extends Item {
        private final String tooltipKey;

        TooltipWandItem(Settings settings, String tooltipKey) {
            super(settings);
            this.tooltipKey = tooltipKey;
        }

        @Override
        public void appendTooltip(ItemStack stack, Item.TooltipContext context, TooltipDisplayComponent displayComponent, Consumer<Text> textConsumer, TooltipType type) {
            textConsumer.accept(Text.translatable("tooltip.maikurabuildtools." + tooltipKey + ".1").formatted(Formatting.GRAY));
            textConsumer.accept(Text.translatable("tooltip.maikurabuildtools." + tooltipKey + ".2").formatted(Formatting.GRAY));
            textConsumer.accept(Text.translatable("tooltip.maikurabuildtools." + tooltipKey + ".3").formatted(Formatting.GRAY));
            textConsumer.accept(Text.translatable("tooltip.maikurabuildtools." + tooltipKey + ".4").formatted(Formatting.DARK_GRAY));

            if ("luminous_wand".equals(tooltipKey)) {
                textConsumer.accept(Text.literal(""));
                textConsumer.accept(Text.translatable("tooltip.maikurabuildtools.command_header").formatted(Formatting.GRAY));
                textConsumer.accept(Text.literal("/mbt clear_lights").formatted(Formatting.AQUA));
                textConsumer.accept(Text.translatable("tooltip.maikurabuildtools.luminous_wand.command_lights").formatted(Formatting.DARK_GRAY));
                textConsumer.accept(Text.literal("/mbt clear_markers").formatted(Formatting.AQUA));
                textConsumer.accept(Text.translatable("tooltip.maikurabuildtools.luminous_wand.command_markers").formatted(Formatting.DARK_GRAY));
            }
}
    }


    private static boolean isOnCooldown(PlayerEntity player, String action, long cooldownMs) {
        UUID uuid = player.getUuid();
        long now = System.currentTimeMillis();
        int keyHash = action.hashCode();
        UUID key = new UUID(uuid.getMostSignificantBits() ^ keyHash, uuid.getLeastSignificantBits());
        long last = CLICK_COOLDOWNS.getOrDefault(key, 0L);
        if (now - last < cooldownMs) {
            return true;
        }
        CLICK_COOLDOWNS.put(key, now);
        return false;
    }

    private static ActionResult onUseBlock(PlayerEntity player, World world, Hand hand, BlockHitResult hit) {
        ItemStack stack = player.getStackInHand(hand);

        if (stack.isOf(BUILDING_WAND)) {
            if (world.isClient()) return ActionResult.SUCCESS;
            BlockPos pos = hit.getBlockPos();
            BlockState state = world.getBlockState(pos);
            if (player.isSneaking()) return toggleFixedState(player, world, pos, state);
            return changeBlockState(player, world, pos, state);
        }

        if (stack.isOf(LUMINOUS_WAND)) {
            return onUseLuminousWand(player, world, hit);
        }

        if (stack.isOf(TIMESPACE_WAND)) {
            return onUseTimespaceWand(player, world);
        }

        return ActionResult.PASS;
    }

    private static ActionResult onAttackBlock(PlayerEntity player, World world, Hand hand, BlockPos pos, Direction direction) {
        ItemStack stack = player.getStackInHand(hand);

        if (!stack.isOf(BUILDING_WAND) && !stack.isOf(LUMINOUS_WAND) && !stack.isOf(TIMESPACE_WAND)) {
            return ActionResult.PASS;
        }

        if (world.isClient()) return ActionResult.SUCCESS;

        if (stack.isOf(BUILDING_WAND)) {
            if (isOnCooldown(player, "building_attack", 180L)) return ActionResult.SUCCESS;
            if (player.isSneaking()) {
                showBlockInfo(player, world, pos);
            } else {
                selectNextProperty(player, world.getBlockState(pos));
            }
            return ActionResult.SUCCESS;
        }

        if (stack.isOf(LUMINOUS_WAND)) {
            if (isOnCooldown(player, "luminous_attack", 180L)) return ActionResult.SUCCESS;
            if (player.isSneaking()) {
                toggleGlowMarker(player, world, pos);
            } else {
                int next = nextLightLevel(player);
                updateExistingLightLevel(player, world, pos, next);
                send(player, Text.translatable("message.maikurabuildtools.light_level", next));
            }
            return ActionResult.SUCCESS;
        }

        if (stack.isOf(TIMESPACE_WAND)) {
            // Left click: weather cycle. Shift state is intentionally ignored.
            return cycleWeather(player, world);
        }

        return ActionResult.PASS;
    }

    private static ActionResult changeBlockState(PlayerEntity player, World world, BlockPos pos, BlockState state) {
        Collection<Property<?>> props = state.getProperties();
        if (props.isEmpty()) {
            send(player, Text.translatable("message.maikurabuildtools.no_properties"));
            return ActionResult.SUCCESS;
        }

        UUID uuid = player.getUuid();
        Property<?> selected = findSelectedProperty(props, SELECTED_PROPERTY.get(uuid));
        BlockState changed = cyclePropertyUnchecked(state, selected, 1);
        if (changed != state) world.setBlockState(pos, changed, SILENT_UPDATE_FLAGS);

        SELECTED_PROPERTY.put(uuid, selected.getName());
        sendThrottled(player, Text.translatable("message.maikurabuildtools.changed", selected.getName(), valueNameUnchecked(changed, selected)));
        return ActionResult.SUCCESS;
    }

    private static void selectNextProperty(PlayerEntity player, BlockState state) {
        Collection<Property<?>> props = state.getProperties();
        if (props.isEmpty()) {
            send(player, Text.translatable("message.maikurabuildtools.no_properties"));
            return;
        }
        UUID uuid = player.getUuid();
        Property<?> selected = findSelectedProperty(props, SELECTED_PROPERTY.get(uuid));
        selected = nextProperty(props, selected, 1);
        SELECTED_PROPERTY.put(uuid, selected.getName());
        send(player, Text.translatable("message.maikurabuildtools.selected", selected.getName(), valueNameUnchecked(state, selected)));
    }

    private static ActionResult toggleFixedState(PlayerEntity player, World world, BlockPos pos, BlockState state) {
        Map<BlockPos, BlockState> map = FIXED_STATES.computeIfAbsent(world.getRegistryKey(), key -> new HashMap<>());
        BlockPos key = pos.toImmutable();
        if (map.containsKey(key)) {
            map.remove(key);
            send(player, Text.translatable("message.maikurabuildtools.fixed_state_unlocked"));
        } else {
            map.put(key, state);
            send(player, Text.translatable(state.getBlock() instanceof FallingBlock
                    ? "message.maikurabuildtools.falling_block_locked"
                    : "message.maikurabuildtools.fixed_state_locked"));
        }
        return ActionResult.SUCCESS;
    }

    private static void unlockFixedState(PlayerEntity player, World world, BlockPos pos) {
        Map<BlockPos, BlockState> map = FIXED_STATES.get(world.getRegistryKey());
        if (map != null && map.remove(pos) != null) {
            send(player, Text.translatable("message.maikurabuildtools.fixed_state_unlocked"));
        } else {
            send(player, Text.translatable("message.maikurabuildtools.no_fixed_state"));
        }
    }

    public static boolean isFixedFallingPosition(ServerWorld world, BlockPos pos) {
        Map<BlockPos, BlockState> map = FIXED_STATES.get(world.getRegistryKey());
        if (map == null) return false;
        BlockState fixed = map.get(pos);
        return fixed != null && fixed.getBlock() instanceof FallingBlock;
    }

    private static ActionResult onUseLuminousWand(PlayerEntity player, World world, BlockHitResult hit) {
        if (world.isClient()) return ActionResult.SUCCESS;

        if (player.isSneaking()) {
            toggleNightVision(player);
            return ActionResult.SUCCESS;
        }

        BlockPos anchor = hit.getBlockPos().toImmutable();
        Map<BlockPos, BlockPos> map = LIGHT_ANCHORS.computeIfAbsent(world.getRegistryKey(), key -> new HashMap<>());

        if (map.containsKey(anchor)) {
            clearLightBlock(world, map.remove(anchor));
            send(player, Text.translatable("message.maikurabuildtools.light_removed"));
            return ActionResult.SUCCESS;
        }

        BlockPos lightPos = findLightPosition(world, anchor, hit.getSide());
        if (lightPos == null) {
            send(player, Text.translatable("message.maikurabuildtools.no_light_space"));
            return ActionResult.SUCCESS;
        }

        BlockState lightState = Blocks.LIGHT.getDefaultState().with(LightBlock.LEVEL_15, getLightLevel(player));
        world.setBlockState(lightPos, lightState, SILENT_UPDATE_FLAGS);
        map.put(anchor, lightPos.toImmutable());
        send(player, Text.translatable("message.maikurabuildtools.light_added"));
        return ActionResult.SUCCESS;
    }

    private static int getLightLevel(PlayerEntity player) {
        return LIGHT_LEVELS.getOrDefault(player.getUuid(), 15);
    }

    private static int nextLightLevel(PlayerEntity player) {
        int current = getLightLevel(player);
        int next = current == 15 ? 12 : current == 12 ? 9 : current == 9 ? 6 : current == 6 ? 3 : current == 3 ? 1 : 15;
        LIGHT_LEVELS.put(player.getUuid(), next);
        return next;
    }

    private static void updateExistingLightLevel(PlayerEntity player, World world, BlockPos clickedPos, int level) {
        Map<BlockPos, BlockPos> map = LIGHT_ANCHORS.get(world.getRegistryKey());
        BlockPos lightPos = null;

        if (map != null) {
            lightPos = map.get(clickedPos);
            if (lightPos == null && world.getBlockState(clickedPos).isOf(Blocks.LIGHT)) {
                lightPos = clickedPos;
            }
            if (lightPos == null) {
                for (Map.Entry<BlockPos, BlockPos> entry : map.entrySet()) {
                    if (entry.getValue().equals(clickedPos)) {
                        lightPos = entry.getValue();
                        break;
                    }
                }
            }
        } else if (world.getBlockState(clickedPos).isOf(Blocks.LIGHT)) {
            lightPos = clickedPos;
        }

        if (lightPos != null && world.getBlockState(lightPos).isOf(Blocks.LIGHT)) {
            world.setBlockState(lightPos, Blocks.LIGHT.getDefaultState().with(LightBlock.LEVEL_15, level), SILENT_UPDATE_FLAGS);
        }
    }

    private static void toggleNightVision(PlayerEntity player) {
        UUID uuid = player.getUuid();
        if (NIGHT_VISION_PLAYERS.remove(uuid)) {
            player.removeStatusEffect(StatusEffects.NIGHT_VISION);
            send(player, Text.translatable("message.maikurabuildtools.night_vision_off"));
        } else {
            NIGHT_VISION_PLAYERS.add(uuid);
            player.addStatusEffect(new StatusEffectInstance(StatusEffects.NIGHT_VISION, 20 * 60 * 60, 0, false, false, true));
            send(player, Text.translatable("message.maikurabuildtools.night_vision_on"));
        }
    }

    private static void toggleGlowMarker(PlayerEntity player, World world, BlockPos pos) {
        Set<BlockPos> set = GLOW_MARKERS.computeIfAbsent(world.getRegistryKey(), key -> new HashSet<>());
        BlockPos key = pos.toImmutable();
        boolean enabled;
        if (set.remove(key)) {
            enabled = false;
            send(player, Text.translatable("message.maikurabuildtools.marker_off_count", set.size()));
        } else {
            set.add(key);
            enabled = true;
            send(player, Text.translatable("message.maikurabuildtools.marker_on_count", set.size()));
        }
        if (world instanceof ServerWorld serverWorld) {
            syncMarker(serverWorld, key, enabled);
        }
    }

    private static BlockPos findLightPosition(World world, BlockPos anchor, Direction preferred) {
        BlockPos preferredPos = anchor.offset(preferred);
        if (canPlaceLight(world, preferredPos)) return preferredPos;
        for (Direction direction : Direction.values()) {
            BlockPos candidate = anchor.offset(direction);
            if (canPlaceLight(world, candidate)) return candidate;
        }
        return null;
    }

    private static boolean canPlaceLight(World world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        return state.isAir() || state.isOf(Blocks.LIGHT);
    }

    private static void clearLightBlock(World world, BlockPos lightPos) {
        if (lightPos != null && world.getBlockState(lightPos).isOf(Blocks.LIGHT)) {
            world.setBlockState(lightPos, Blocks.AIR.getDefaultState(), SILENT_UPDATE_FLAGS);
        }
    }

    private static int clearNearbyLightBlocks(PlayerEntity player, World world, int radius) {
        if (world.isClient()) return 0;

        BlockPos center = player.getBlockPos();
        int radiusSquared = radius * radius;
        int removed = 0;
        BlockPos.Mutable mutable = new BlockPos.Mutable();

        for (int x = center.getX() - radius; x <= center.getX() + radius; x++) {
            for (int y = center.getY() - radius; y <= center.getY() + radius; y++) {
                for (int z = center.getZ() - radius; z <= center.getZ() + radius; z++) {
                    int dx = x - center.getX();
                    int dy = y - center.getY();
                    int dz = z - center.getZ();
                    if (dx * dx + dy * dy + dz * dz > radiusSquared) continue;

                    mutable.set(x, y, z);
                    if (!world.isChunkLoaded(mutable)) continue;
                    if (world.getBlockState(mutable).isOf(Blocks.LIGHT)) {
                        world.setBlockState(mutable, Blocks.AIR.getDefaultState(), 3);
                        removed++;
                    }
                }
            }
        }

        Map<BlockPos, BlockPos> map = LIGHT_ANCHORS.get(world.getRegistryKey());
        if (map != null) {
            map.entrySet().removeIf(entry -> {
                BlockPos anchor = entry.getKey();
                BlockPos light = entry.getValue();
                return center.getSquaredDistance(anchor) <= radiusSquared
                        || center.getSquaredDistance(light) <= radiusSquared
                        || !world.getBlockState(light).isOf(Blocks.LIGHT);
            });
        }

        return removed;
    }

    private static ActionResult onUseTimespaceWand(PlayerEntity player, World world) {
        // Right click: time cycle. Shift state is intentionally ignored.
        return cycleTime(player, world);
    }

    private static ActionResult cycleWeather(PlayerEntity player, World world) {
        if (world.isClient() || !(world instanceof ServerWorld serverWorld)) return ActionResult.SUCCESS;
        if (isOnCooldown(player, "timespace_weather", 250L)) return ActionResult.SUCCESS;

        UUID uuid = player.getUuid();
        long now = System.currentTimeMillis();
        long lastUse = TIMESPACE_WEATHER_LAST_USE.getOrDefault(uuid, 0L);
        Integer storedMode = TIMESPACE_WEATHER_MODE.get(uuid);
        int currentMode = (storedMode == null || now - lastUse >= TIMESPACE_RESYNC_MS)
                ? inferWeatherMode(serverWorld)
                : storedMode;
        int nextMode = (currentMode + 1) % 3;
        TIMESPACE_WEATHER_MODE.put(uuid, nextMode);
        TIMESPACE_WEATHER_LAST_USE.put(uuid, now);

        if (nextMode == 1) {
            serverWorld.setWeather(0, 6000, true, false);
            send(player, Text.translatable("message.maikurabuildtools.weather_rain"));
        } else if (nextMode == 2) {
            serverWorld.setWeather(0, 6000, true, true);
            send(player, Text.translatable("message.maikurabuildtools.weather_thunder"));
        } else {
            serverWorld.setWeather(6000, 0, false, false);
            send(player, Text.translatable("message.maikurabuildtools.weather_clear"));
        }
        return ActionResult.SUCCESS;
    }

    private static ActionResult cycleTime(PlayerEntity player, World world) {
        if (world.isClient() || !(world instanceof ServerWorld serverWorld)) return ActionResult.SUCCESS;
        if (isOnCooldown(player, "timespace_time", 250L)) return ActionResult.SUCCESS;

        UUID uuid = player.getUuid();
        long now = System.currentTimeMillis();
        long lastUse = TIMESPACE_TIME_LAST_USE.getOrDefault(uuid, 0L);
        Integer storedMode = TIMESPACE_TIME_MODE.get(uuid);
        int currentMode = (storedMode == null || now - lastUse >= TIMESPACE_RESYNC_MS)
                ? inferTimeMode(serverWorld)
                : storedMode;
        int nextMode = (currentMode + 1) % 4;
        TIMESPACE_TIME_MODE.put(uuid, nextMode);
        TIMESPACE_TIME_LAST_USE.put(uuid, now);

        long day = serverWorld.getTimeOfDay() / 24000L;
        long next;
        String key;

        if (nextMode == 1) {
            next = 6000L;
            key = "message.maikurabuildtools.time_noon";
        } else if (nextMode == 2) {
            next = 12000L;
            key = "message.maikurabuildtools.time_evening";
        } else if (nextMode == 3) {
            next = 18000L;
            key = "message.maikurabuildtools.time_night";
        } else {
            next = 1000L;
            day += 1L;
            key = "message.maikurabuildtools.time_morning";
        }

        serverWorld.setTimeOfDay(day * 24000L + next);
        send(player, Text.translatable(key));
        return ActionResult.SUCCESS;
    }

    private static int inferWeatherMode(ServerWorld world) {
        if (world.isThundering()) return 2;
        if (world.isRaining()) return 1;
        return 0;
    }

    private static int inferTimeMode(ServerWorld world) {
        long time = Math.floorMod(world.getTimeOfDay(), 24000L);
        if (time < 3500L) return 0;      // morning
        if (time < 9000L) return 1;      // noon/day
        if (time < 15000L) return 2;     // evening
        return 3;                        // night
    }

    private static void onAfterBlockBreak(World world, PlayerEntity player, BlockPos pos, BlockState state, net.minecraft.block.entity.BlockEntity blockEntity) {
        if (world.isClient()) return;

        Map<BlockPos, BlockState> fixedMap = FIXED_STATES.get(world.getRegistryKey());
        if (fixedMap != null) fixedMap.remove(pos);

        Set<BlockPos> markers = GLOW_MARKERS.get(world.getRegistryKey());
        if (markers != null && markers.remove(pos) && world instanceof ServerWorld serverWorld) {
            syncMarker(serverWorld, pos.toImmutable(), false);
        }

        Map<BlockPos, BlockPos> map = LIGHT_ANCHORS.get(world.getRegistryKey());
        if (map == null) return;
        BlockPos lightPos = map.remove(pos);
        if (lightPos != null) clearLightBlock(world, lightPos);
    }

    private static void onWorldTick(ServerWorld world) {
        enforceFixedStates(world);
    }

    private static void enforceFixedStates(ServerWorld world) {
        Map<BlockPos, BlockState> map = FIXED_STATES.get(world.getRegistryKey());
        if (map == null || map.isEmpty()) return;

        for (Map.Entry<BlockPos, BlockState> entry : new ArrayList<>(map.entrySet())) {
            BlockPos pos = entry.getKey();
            if (!world.isChunkLoaded(pos)) continue;
            BlockState fixed = entry.getValue();
            if (world.getBlockState(pos) != fixed) {
                world.setBlockState(pos, fixed, SILENT_UPDATE_FLAGS);
            }
        }
    }

    private static void syncMarker(ServerWorld world, BlockPos pos, boolean enabled) {
        MarkerSyncPayload payload = new MarkerSyncPayload(world.getRegistryKey().getValue(), pos.toImmutable(), enabled, false);
        for (ServerPlayerEntity player : world.getPlayers()) {
            ServerPlayNetworking.send(player, payload);
        }
    }

    private static void syncClearMarkers(ServerWorld world) {
        MarkerSyncPayload payload = new MarkerSyncPayload(world.getRegistryKey().getValue(), BlockPos.ORIGIN, false, true);
        for (ServerPlayerEntity player : world.getPlayers()) {
            ServerPlayNetworking.send(player, payload);
        }
    }

    private static void syncAllMarkersToPlayer(ServerPlayerEntity player, MinecraftServer server) {
        for (ServerWorld world : server.getWorlds()) {
            ServerPlayNetworking.send(player, new MarkerSyncPayload(world.getRegistryKey().getValue(), BlockPos.ORIGIN, false, true));
            Set<BlockPos> markers = GLOW_MARKERS.get(world.getRegistryKey());
            if (markers == null || markers.isEmpty()) continue;
            for (BlockPos pos : new HashSet<>(markers)) {
                ServerPlayNetworking.send(player, new MarkerSyncPayload(world.getRegistryKey().getValue(), pos.toImmutable(), true, false));
            }
        }
    }

    private static Property<?> findSelectedProperty(Collection<Property<?>> properties, String name) {
        Property<?> first = null;
        for (Property<?> property : properties) {
            if (first == null) first = property;
            if (name != null && property.getName().equals(name)) return property;
        }
        return first != null ? first : properties.iterator().next();
    }

    private static Property<?> nextProperty(Collection<Property<?>> properties, Property<?> current, int step) {
        List<Property<?>> list = new ArrayList<>(properties);
        int index = list.indexOf(current);
        if (index < 0) index = 0;
        return list.get(Math.floorMod(index + step, list.size()));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BlockState cyclePropertyUnchecked(BlockState state, Property property, int step) {
        List<Comparable> values = new ArrayList<>(property.getValues());
        if (values.isEmpty()) return state;
        Comparable current = (Comparable) state.get(property);
        return state.with(property, values.get(Math.floorMod(values.indexOf(current) + step, values.size())));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static String valueNameUnchecked(BlockState state, Property property) {
        return property.name((Comparable) state.get(property));
    }


    private static void showBlockInfo(PlayerEntity player, World world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        Identifier id = Registries.BLOCK.getId(state.getBlock());

        if (!CONFIG_BLOCK_INFO_DETAILED) {
            send(player, Text.literal("ブロックID: " + id));
            return;
        }

        sendChat(player, Text.literal("ブロックID: " + id));
        sendChat(player, Text.literal("座標: " + pos.getX() + " " + pos.getY() + " " + pos.getZ()));

        Collection<Property<?>> properties = state.getProperties();
        if (properties.isEmpty()) {
            sendChat(player, Text.literal("状態: なし"));
            return;
        }

        sendChat(player, Text.literal("状態:"));
        for (Property<?> property : properties) {
            sendChat(player, Text.literal(property.getName() + "=" + valueNameUnchecked(state, property)));
        }
    }

    private static void sendChat(PlayerEntity player, Text text) {
        if (player instanceof ServerPlayerEntity serverPlayer) {
            serverPlayer.sendMessage(text, false);
        }
    }

    private static void send(PlayerEntity player, Text text) {
        if (player instanceof ServerPlayerEntity serverPlayer) {
            serverPlayer.sendMessage(text, true);
        }
    }

    private static void sendThrottled(PlayerEntity player, Text text) {
        long now = System.currentTimeMillis();
        UUID uuid = player.getUuid();
        long last = LAST_MESSAGE_TIME.getOrDefault(uuid, 0L);
        if (now - last >= 120L) {
            LAST_MESSAGE_TIME.put(uuid, now);
            send(player, text);
        }
    }
}
