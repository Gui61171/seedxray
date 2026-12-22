package dev.seedxray;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;

import java.util.HashMap;
import java.util.Map;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

public class SeedXray implements ClientModInitializer {
    private static final int MAX_BOXES = 4000;

    private final Map<Long, Map<BlockPos, Block>> cache = new HashMap<>();
    private boolean enabled = true;
    private int radius = 3;
    private String filter = "diamond";
    private Object world;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(
            literal("sx")
                .then(literal("on").executes(c -> { enabled = true; cache.clear(); return say(c.getSource(), "Ligado"); }))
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

    private void tick(Minecraft mc) {
        // so funciona no seu proprio mundo
        if (!enabled || !mc.hasSingleplayerServer() || mc.level == null || mc.player == null) return;
        if (world != mc.level) { world = mc.level; cache.clear(); }

        ChunkPos center = mc.player.chunkPosition();
        cache.keySet().removeIf(key -> {
            ChunkPos p = new ChunkPos(key);
            return Math.max(Math.abs(p.x - center.x), Math.abs(p.z - center.z)) > radius + 1;
        });

        boolean scanned = false;
        int drawn = 0;
        for (int r = 0; r <= radius; r++) {
            for (int x = center.x - r; x <= center.x + r; x++) {
                for (int z = center.z - r; z <= center.z + r; z++) {
                    if (Math.max(Math.abs(x - center.x), Math.abs(z - center.z)) != r) continue;
                    Map<BlockPos, Block> ores = cache.get(ChunkPos.asLong(x, z));
                    if (ores == null) {
                        if (scanned || !mc.level.getChunkSource().hasChunk(x, z)) continue;
                        ores = scan(mc, x, z);
                        cache.put(ChunkPos.asLong(x, z), ores);
                        scanned = true;
                    }
                    for (var entry : ores.entrySet()) {
                        if (drawn >= MAX_BOXES) return;
                        String name = BuiltInRegistries.BLOCK.getKey(entry.getValue()).getPath();
                        boolean match = filter.equals("todos")
                            || (filter.equals("diamond_ore") ? name.equals(filter) : name.contains(filter));
                        if (!match || !mc.level.getBlockState(entry.getKey()).is(entry.getValue())) continue;
                        Gizmos.cuboid(entry.getKey(), GizmoStyle.stroke(color(name))).setAlwaysOnTop();
                        drawn++;
                    }
                }
            }
        }
    }

    private static Map<BlockPos, Block> scan(Minecraft mc, int chunkX, int chunkZ) {
        Map<BlockPos, Block> result = new HashMap<>();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = chunkX << 4; x < (chunkX << 4) + 16; x++)
            for (int z = chunkZ << 4; z < (chunkZ << 4) + 16; z++)
                for (int y = mc.level.getMinY(); y <= mc.level.getMaxY(); y++) {
                    Block block = mc.level.getBlockState(pos.set(x, y, z)).getBlock();
                    String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
                    if (name.endsWith("_ore") || name.equals("ancient_debris")) result.put(pos.immutable(), block);
                }
        return result;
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
