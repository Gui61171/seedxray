package dev.seedxray;

import com.mojang.serialization.JsonOps;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.*;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider;
import net.minecraft.world.level.levelgen.placement.*;

import java.util.*;

/** Repete a etapa de decoração do gerador vanilla, só para os minérios. */
public class OreSimulator {
    private record Ore(PlacedFeature placed, int step, int index, OreConfiguration config, boolean scattered) {}

    private final long seed;
    private final List<Ore> ores = new ArrayList<>();
    private final HolderLookup.RegistryLookup<Biome> biomes;
    private final NoiseBasedChunkGenerator generator;

    private Level level;
    private Map<BlockPos, Block> found;

    public OreSimulator(ResourceKey<Level> dimension, long seed) {
        this.seed = seed;
        HolderLookup.Provider lookup = VanillaRegistries.createLookup();
        biomes = lookup.lookupOrThrow(Registries.BIOME);

        BiomeSource source;
        ResourceKey<NoiseGeneratorSettings> settings;
        var presets = lookup.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST);
        if (dimension == Level.NETHER) {
            source = MultiNoiseBiomeSource.createFromPreset(presets.getOrThrow(MultiNoiseBiomeSourceParameterLists.NETHER));
            settings = NoiseGeneratorSettings.NETHER;
        } else if (dimension == Level.END) {
            source = TheEndBiomeSource.create(biomes);
            settings = NoiseGeneratorSettings.END;
        } else {
            source = MultiNoiseBiomeSource.createFromPreset(presets.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD));
            settings = NoiseGeneratorSettings.OVERWORLD;
        }
        generator = new NoiseBasedChunkGenerator(source, lookup.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(settings));

        List<Holder<Biome>> possible = List.copyOf(source.possibleBiomes());
        var steps = FeatureSorter.buildFeaturesPerStep(possible, b -> b.value().getGenerationSettings().features(), true);
        for (int step = 0; step < steps.size(); step++) {
            var features = steps.get(step).features();
            for (int i = 0; i < features.size(); i++) {
                PlacedFeature placed = features.get(i);
                var configured = placed.feature().value();
                if (!(configured.config() instanceof OreConfiguration config)) continue;
                if (config.targetStates.stream().noneMatch(t -> isOre(t.state))) continue;
                ores.add(new Ore(placed, step, i, config, configured.feature() == Feature.SCATTERED_ORE));
            }
        }
    }

    private static boolean isOre(BlockState state) {
        String name = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
        return name.endsWith("_ore") || name.equals("ancient_debris");
    }

    public Map<BlockPos, Block> simulate(Level level, int chunkX, int chunkZ) {
        this.level = level;
        this.found = new HashMap<>();
        BlockPos origin = new BlockPos(chunkX << 4, level.getMinY(), chunkZ << 4);
        WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(0L));
        long decorationSeed = random.setDecorationSeed(seed, origin.getX(), origin.getZ());
        for (Ore ore : ores) {
            random.setFeatureSeed(decorationSeed, ore.index, ore.step);
            place(ore, 0, origin, random);
        }
        return found;
    }

    // Em profundidade, como o stream preguiçoso do vanilla: a ordem do RNG importa.
    private void place(Ore ore, int depth, BlockPos pos, RandomSource random) {
        List<PlacementModifier> modifiers = ore.placed.placement();
        if (depth == modifiers.size()) {
            if (ore.scattered) scattered(ore.config, pos, random);
            else vein(ore.config, pos, random);
            return;
        }
        PlacementModifier modifier = modifiers.get(depth);
        if (modifier instanceof BiomeFilter) {
            var key = level.getBiome(pos).unwrapKey();
            boolean ok = key.isPresent() && biomes.get(key.get())
                .map(b -> b.value().getGenerationSettings().hasFeature(ore.placed)).orElse(false);
            if (ok) place(ore, depth + 1, pos, random);
        } else if (modifier instanceof HeightRangePlacement) {
            var json = PlacementModifier.CODEC.encodeStart(JsonOps.INSTANCE, modifier).getOrThrow().getAsJsonObject();
            HeightProvider height = HeightProvider.CODEC.parse(JsonOps.INSTANCE, json.get("height")).getOrThrow();
            int y = height.sample(random, new WorldGenerationContext(generator, level));
            place(ore, depth + 1, pos.atY(y), random);
        } else {
            // count, rarity_filter e in_square não usam o contexto
            modifier.getPositions(null, random, pos).forEach(p -> place(ore, depth + 1, p, random));
        }
    }

    /** Bloco como era antes dos minérios (o mundo atual já os contém). */
    private BlockState terrain(BlockPos pos) {
        Block predicted = found.get(pos);
        if (predicted != null) return predicted.defaultBlockState();
        BlockState state = level.getBlockState(pos);
        if (!isOre(state)) return state;
        if (level.dimension() == Level.NETHER) return Blocks.NETHERRACK.defaultBlockState();
        return (pos.getY() < 0 ? Blocks.DEEPSLATE : Blocks.STONE).defaultBlockState();
    }

    private void tryPlace(OreConfiguration config, BlockPos pos, RandomSource random) {
        BlockState current = terrain(pos);
        for (OreConfiguration.TargetBlockState target : config.targetStates) {
            if (!target.target.test(current, random)) continue;
            float discard = config.discardChanceOnAirExposure;
            boolean skipCheck = discard <= 0 || (discard < 1 && random.nextFloat() >= discard);
            if (skipCheck || !touchesAir(pos)) {
                found.put(pos.immutable(), target.state.getBlock());
                return;
            }
        }
    }

    private boolean touchesAir(BlockPos pos) {
        for (var direction : net.minecraft.core.Direction.values())
            if (level.getBlockState(pos.relative(direction)).isAir()) return true;
        return false;
    }

    private void scattered(OreConfiguration config, BlockPos origin, RandomSource random) {
        int count = random.nextInt(config.size + 1);
        for (int i = 0; i < count; i++) {
            int spread = Math.min(i, 7);
            int dx = offset(random, spread);
            int dy = offset(random, spread);
            int dz = offset(random, spread);
            tryPlace(config, origin.offset(dx, dy, dz), random);
        }
    }

    private static int offset(RandomSource random, int spread) {
        return Math.round((random.nextFloat() - random.nextFloat()) * spread);
    }

    private void vein(OreConfiguration config, BlockPos origin, RandomSource random) {
        int size = config.size;
        float angle = random.nextFloat() * (float) Math.PI;
        float spread = size / 8.0F;
        int margin = Mth.ceil((size / 16.0F * 2.0F + 1.0F) / 2.0F);
        double x1 = origin.getX() + Math.sin(angle) * spread;
        double x2 = origin.getX() - Math.sin(angle) * spread;
        double z1 = origin.getZ() + Math.cos(angle) * spread;
        double z2 = origin.getZ() - Math.cos(angle) * spread;
        double y1 = origin.getY() + random.nextInt(3) - 2;
        double y2 = origin.getY() + random.nextInt(3) - 2;
        int minX = origin.getX() - Mth.ceil(spread) - margin;
        int minY = origin.getY() - 2 - margin;
        int minZ = origin.getZ() - Mth.ceil(spread) - margin;
        int width = 2 * (Mth.ceil(spread) + margin);

        boolean underground = false;
        for (int x = minX; x <= minX + width && !underground; x++)
            for (int z = minZ; z <= minZ + width && !underground; z++)
                underground = minY <= level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
        if (!underground) return;

        double[] s = new double[size * 4];
        for (int i = 0; i < size; i++) {
            float t = (float) i / size;
            double x = Mth.lerp(t, x1, x2);
            double y = Mth.lerp(t, y1, y2);
            double z = Mth.lerp(t, z1, z2);
            double scale = random.nextDouble() * size / 16.0;
            s[i * 4] = x;
            s[i * 4 + 1] = y;
            s[i * 4 + 2] = z;
            s[i * 4 + 3] = ((Mth.sin((float) Math.PI * t) + 1.0F) * scale + 1.0) / 2.0;
        }
        for (int i = 0; i < size - 1; i++) {
            if (s[i * 4 + 3] <= 0) continue;
            for (int j = i + 1; j < size; j++) {
                if (s[j * 4 + 3] <= 0) continue;
                double dx = s[i * 4] - s[j * 4];
                double dy = s[i * 4 + 1] - s[j * 4 + 1];
                double dz = s[i * 4 + 2] - s[j * 4 + 2];
                double dr = s[i * 4 + 3] - s[j * 4 + 3];
                if (dr * dr > dx * dx + dy * dy + dz * dz) {
                    if (dr > 0) s[j * 4 + 3] = -1;
                    else s[i * 4 + 3] = -1;
                }
            }
        }
        Set<BlockPos> visited = new HashSet<>();
        for (int i = 0; i < size; i++) {
            double r = s[i * 4 + 3];
            if (r < 0) continue;
            double cx = s[i * 4], cy = s[i * 4 + 1], cz = s[i * 4 + 2];
            int fromX = Math.max(Mth.floor(cx - r), minX);
            int fromY = Math.max(Mth.floor(cy - r), minY);
            int fromZ = Math.max(Mth.floor(cz - r), minZ);
            int toX = Math.max(Mth.floor(cx + r), fromX);
            int toY = Math.max(Mth.floor(cy + r), fromY);
            int toZ = Math.max(Mth.floor(cz + r), fromZ);
            for (int x = fromX; x <= toX; x++) {
                double nx = (x + 0.5 - cx) / r;
                if (nx * nx >= 1) continue;
                for (int y = fromY; y <= toY; y++) {
                    double ny = (y + 0.5 - cy) / r;
                    if (nx * nx + ny * ny >= 1) continue;
                    for (int z = fromZ; z <= toZ; z++) {
                        double nz = (z + 0.5 - cz) / r;
                        if (nx * nx + ny * ny + nz * nz >= 1 || level.isOutsideBuildHeight(y)) continue;
                        BlockPos pos = new BlockPos(x, y, z);
                        if (visited.add(pos)) tryPlace(config, pos, random);
                    }
                }
            }
        }
    }
}
