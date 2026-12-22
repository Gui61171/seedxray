package dev.seedxray;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.util.HashMap;
import java.util.Map;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

public class SeedXray implements ClientModInitializer {
    private static final int CHUNKS_PER_TICK = 2;
    private static final int MAX_BOXES = 4000;

    private final Map<Long, Map<BlockPos, Block>> cache = new HashMap<>();
    private Long seed;
    private boolean enabled = true;
    private int radius = 3;
    private String filter = "diamond";
    private OreSimulator simulator;
    private Object world;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> { seed = null; reset(); });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(
            literal("sx")
                .then(literal("seed").then(argument("valor", StringArgumentType.greedyString()).executes(c -> {
                    String text = StringArgumentType.getString(c, "valor").trim();
                    try { seed = Long.parseLong(text); }
                    catch (NumberFormatException e) { seed = (long) text.hashCode(); }
                    reset();
                    return say(c.getSource(), "Seed definida: " + seed);
                })))
                .then(literal("on").executes(c -> { enabled = true; return say(c.getSource(), "Ligado"); }))
                .then(literal("off").executes(c -> { enabled = false; return say(c.getSource(), "Desligado"); }))
                .then(literal("raio").then(argument("chunks", IntegerArgumentType.integer(1, 32)).executes(c -> {
                    radius = IntegerArgumentType.getInteger(c, "chunks");
                    return say(c.getSource(), "Raio: " + radius + " chunks");
                })))
                .then(literal("minerio").then(argument("nome", StringArgumentType.word()).executes(c -> {
                    filter = StringArgumentType.getString(c, "nome").toLowerCase();
                    return say(c.getSource(), "Mostrando: " + filter);
                })))
        ));
    }

    private static int say(FabricClientCommandSource source, String message) {
        source.sendFeedback(Component.literal("[SeedXray] " + message));
        return 1;
    }

    private void reset() {
        cache.clear();
        simulator = null;
    }

    private void tick(Minecraft mc) {
        if (!enabled || seed == null || mc.level == null || mc.player == null) return;
        if (world != mc.level) { world = mc.level; reset(); }
        if (simulator == null) simulator = new OreSimulator(mc.level.dimension(), seed);

        ChunkPos center = mc.player.chunkPosition();
        cache.keySet().removeIf(key -> {
            ChunkPos p = new ChunkPos(key);
            return Math.max(Math.abs(p.x - center.x), Math.abs(p.z - center.z)) > radius + 1;
        });

        int computed = 0;
        int drawn = 0;
        for (int r = 0; r <= radius; r++) {
            for (int x = center.x - r; x <= center.x + r; x++) {
                for (int z = center.z - r; z <= center.z + r; z++) {
                    if (Math.max(Math.abs(x - center.x), Math.abs(z - center.z)) != r) continue;
                    Map<BlockPos, Block> ores = cache.get(ChunkPos.asLong(x, z));
                    if (ores == null) {
                        if (computed >= CHUNKS_PER_TICK || !neighborsLoaded(mc, x, z)) continue;
                        ores = simulator.simulate(mc.level, x, z);
                        cache.put(ChunkPos.asLong(x, z), ores);
                        computed++;
                    }
                    for (var entry : ores.entrySet()) {
                        if (drawn >= MAX_BOXES) return;
                        String name = BuiltInRegistries.BLOCK.getKey(entry.getValue()).getPath();
                        if (!filter.equals("todos") && !name.contains(filter)) continue;
                        BlockState now = mc.level.getBlockState(entry.getKey());
                        if (now.isAir() || !now.getFluidState().isEmpty()) continue; // já minerado
                        Gizmos.cuboid(entry.getKey(), GizmoStyle.stroke(color(name))).setAlwaysOnTop();
                        drawn++;
                    }
                }
            }
        }
    }

    private static boolean neighborsLoaded(Minecraft mc, int x, int z) {
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++)
                if (!mc.level.getChunkSource().hasChunk(x + dx, z + dz)) return false;
        return true;
    }

    private static int color(String name) {
        if (name.contains("diamond")) return 0xFF33EBFF;
        if (name.contains("debris")) return 0xFFB0603A;
        if (name.contains("emerald")) return 0xFF17DD62;
        if (name.contains("gold")) return 0xFFFFD700;
        if (name.contains("iron")) return 0xFFD8AF93;
        if (name.contains("redstone")) return 0xFFFF2020;
        if (name.contains("lapis")) return 0xFF2050FF;
        if (name.contains("copper")) return 0xFFE77C56;
        if (name.contains("coal")) return 0xFF505050;
        return 0xFFFFFFFF;
    }
}
