package fr.citizen.guilds;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Searches a natural surface spot for the portal monument. It never modifies the terrain itself.
 *
 * Search order:
 *  from the minimum coordinates outwards, through the chunks that already exist on disk;
 *  only if none of them is usable, a few chunks are generated right at the minimum coordinates.
 */
public final class DungeonSiteFinder {
    private static final double PLAYER_DISTANCE = 40.0D;

    private DungeonSiteFinder() {}

    public record Search(BlockPos site, String note) {}

    private record Candidate(BlockPos pos, int score) {}

    private static final int MAX_CHUNKS_PER_PASS = 64;
    private static final int MAX_GENERATED_CHUNKS = 9;

    /**
     * Finds a portal site starting from the minimum coordinates (X/Z min) and moving outwards:
     * the nearest already-generated chunks are examined first, column by column, so the first
     * attempt succeeds whenever a usable spot exists.
     *
     * Pass 1: ideal natural spot. Pass 2: any solid, dry, roughly level ground (minimum Y respected).
     * Pass 3: same, ignoring the minimum Y. Last resort: generate a few chunks right at the minimum.
     */
    public static Search findAuto(ServerLevel level, DungeonData data) {
        RandomSource random = level.getRandom();
        List<ChunkPos> generated = listGeneratedChunks(level, data);
        final int ox = data.minX(), oz = data.minZ();
        generated.sort(Comparator.comparingLong(c -> distanceSq(c, ox, oz)));
        String[] notes = {"Site naturel choisi au plus pres des coordonnees minimum.",
            "Site choisi au plus pres des coordonnees minimum (terrain moins plat accepte).",
            "Site choisi au plus pres des coordonnees minimum, sous le Y minimum (aucun terrain plus haut libre)."};
        for (int pass = 0; pass < 3; pass++) {
            List<BlockPos> found = new ArrayList<>();
            int scanned = 0;
            for (ChunkPos chunk : generated) {
                if (scanned++ >= MAX_CHUNKS_PER_PASS) break;
                if (!ensureLoaded(level, chunk)) continue;
                BlockPos site = scanChunk(level, data, chunk, pass);
                if (site != null && (found.add(site) && found.size() >= 3)) break;
            }
            if (!found.isEmpty()) return new Search(found.get(random.nextInt(found.size())), notes[pass]);
        }
        // Nothing usable among existing chunks: generate a few chunks right at the minimum coordinates.
        int baseX = Math.floorDiv(data.minX(), 16) + (Math.floorMod(data.minX(), 16) > 2 ? 1 : 0);
        int baseZ = Math.floorDiv(data.minZ(), 16) + (Math.floorMod(data.minZ(), 16) > 2 ? 1 : 0);
        int created = 0;
        for (int ring = 0; ring <= 3 && created < MAX_GENERATED_CHUNKS; ring++) {
            for (int dx = 0; dx <= ring && created < MAX_GENERATED_CHUNKS; dx++) {
                for (int dz = 0; dz <= ring && created < MAX_GENERATED_CHUNKS; dz++) {
                    if (Math.max(dx, dz) != ring) continue;
                    ChunkPos chunk = new ChunkPos(baseX + dx * 2, baseZ + dz * 2);
                    if (!insideBorder(level, chunk)) continue;
                    level.getChunk(chunk.x, chunk.z);
                    created++;
                    for (int pass = 1; pass < 3; pass++) {
                        BlockPos site = scanChunk(level, data, chunk, pass);
                        if (site != null) return new Search(site, "Site cree directement aux coordonnees minimum (zone encore inexploree).");
                    }
                }
            }
        }
        return new Search(null, "Aucun sol sec et libre trouve pres de X=" + data.minX() + ", Z=" + data.minZ()
            + " (ocean, lave ou zone protegee ?). Change les coordonnees avec /guild dungeon min.");
    }

    private static long distanceSq(ChunkPos chunk, int x, int z) {
        long dx = chunk.getMiddleBlockX() - (long) x;
        long dz = chunk.getMiddleBlockZ() - (long) z;
        return dx * dx + dz * dz;
    }

    private static boolean insideBorder(ServerLevel level, ChunkPos chunk) {
        var border = level.getWorldBorder();
        return chunk.getMinBlockX() > border.getMinX() + 16 && chunk.getMaxBlockX() < border.getMaxX() - 16
            && chunk.getMinBlockZ() > border.getMinZ() + 16 && chunk.getMaxBlockZ() < border.getMaxZ() - 16;
    }

    /** Loads an existing chunk from disk (never generates one). */
    private static boolean ensureLoaded(ServerLevel level, ChunkPos chunk) {
        if (level.hasChunk(chunk.x, chunk.z)) return true;
        if (!chunkExistsOnDisk(level, chunk)) return false;
        level.getChunk(chunk.x, chunk.z);
        return level.hasChunk(chunk.x, chunk.z);
    }

    /**
     * Tests the columns of one chunk. Columns stay 2 blocks away from the chunk edges so the
     * 5x5 checks never need a neighbouring chunk.
     */
    private static BlockPos scanChunk(ServerLevel level, DungeonData data, ChunkPos chunk, int pass) {
        BlockPos best = null;
        int bestScore = -1;
        for (int lx = 2; lx <= 13; lx += 2) {
            for (int lz = 2; lz <= 13; lz += 2) {
                int x = chunk.getMinBlockX() + lx;
                int z = chunk.getMinBlockZ() + lz;
                int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                BlockPos feet = new BlockPos(x, y, z);
                boolean ok = pass == 0
                    ? isSafeSite(level, feet, data.minX(), data.minY(), data.minZ(), null)
                    : isUsableSite(level, feet, data.minX(), pass == 1 ? data.minY() : level.getMinBuildHeight() + 1, data.minZ());
                if (!ok || !DungeonPortalStructure.canBuild(level, feet, 0)) continue;
                if (pass > 0) return feet;
                int score = shelterScore(level, x, z, y);
                if (score >= 3) return feet;
                if (score > bestScore) { bestScore = score; best = feet; }
            }
        }
        return best;
    }

    /** Relaxed check: dry solid ground, the 3 blocks of the portal base within 1 block of each other. */
    private static boolean isUsableSite(ServerLevel level, BlockPos feet, int minX, int minY, int minZ) {
        int x = feet.getX(), y = feet.getY(), z = feet.getZ();
        if (x < minX || z < minZ || y < minY || y >= level.getMaxBuildHeight() - 8) return false;
        if (!level.getWorldBorder().isWithinBounds(feet)) return false;
        if (!isOpen(level.getBlockState(feet)) || !isOpen(level.getBlockState(feet.above()))
            || !isOpen(level.getBlockState(feet.above(2)))) return false;
        BlockPos below = feet.below();
        BlockState ground = level.getBlockState(below);
        if (!ground.getFluidState().isEmpty() || ground.is(BlockTags.LEAVES) || ground.is(BlockTags.LOGS)
            || ground.getCollisionShape(level, below).isEmpty()) return false;
        for (int dx = -1; dx <= 1; dx += 2) {
            int h = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x + dx, z);
            if (Math.abs(h - y) > 1) return false;
        }
        if (nearAnyPlayer(level, feet, PLAYER_DISTANCE, null)) return false;
        return !DungeonProtection.isProtectedArea(level, feet);
    }

    /**
     * Lists every generated chunk slot of the Overworld region files inside the dungeon zone
     * (region headers only: nothing is loaded or generated here).
     */
    private static List<ChunkPos> listGeneratedChunks(ServerLevel level, DungeonData data) {
        List<ChunkPos> result = new ArrayList<>();
        Path regionDir = level.getServer().getWorldPath(LevelResource.ROOT).resolve("region");
        if (!Files.isDirectory(regionDir)) return result;
        int minRegionX = Math.floorDiv(data.minX(), 512);
        int minRegionZ = Math.floorDiv(data.minZ(), 512);
        int maxRegionX = Math.floorDiv((int)Math.floor(level.getWorldBorder().getMaxX()), 512);
        int maxRegionZ = Math.floorDiv((int)Math.floor(level.getWorldBorder().getMaxZ()), 512);
        try (Stream<Path> files = Files.list(regionDir)) {
            files.filter(path -> path.getFileName().toString().matches("r\\.-?\\d+\\.-?\\d+\\.mca"))
                .forEach(path -> {
                    String[] parts = path.getFileName().toString().split("\\.");
                    if (parts.length != 4) return;
                    try {
                        int rx = Integer.parseInt(parts[1]);
                        int rz = Integer.parseInt(parts[2]);
                        if (rx < minRegionX || rz < minRegionZ || rx > maxRegionX || rz > maxRegionZ) return;
                        try (java.io.RandomAccessFile region = new java.io.RandomAccessFile(path.toFile(), "r")) {
                            if (region.length() < 4096L) return;
                            byte[] header = new byte[4096];
                            region.readFully(header);
                            for (int slot = 0; slot < 1024; slot++) {
                                int i = slot * 4;
                                if (header[i] == 0 && header[i + 1] == 0 && header[i + 2] == 0 && header[i + 3] == 0) continue;
                                ChunkPos pos = new ChunkPos(rx * 32 + (slot & 31), rz * 32 + (slot >>> 5));
                                // The whole usable chunk area must be inside the zone and the world border.
                                if (pos.getMinBlockX() + 2 < data.minX() || pos.getMinBlockZ() + 2 < data.minZ()) continue;
                                if (!insideBorder(level, pos)) continue;
                                result.add(pos);
                            }
                        }
                    } catch (NumberFormatException | java.io.IOException ignored) {
                        // Ignore malformed region file names or unreadable region headers.
                    }
                });
        } catch (Exception ignored) {
            return result;
        }
        return result;
    }

    /** Manual scan around an administrator. */
    public static Search findNear(ServerLevel level, ServerPlayer requester, DungeonData data) {
        Candidate best = searchAround(level, data, requester.getBlockX(), requester.getBlockZ(), 8, 128, 500, requester);
        if (best == null) return new Search(null, "Aucun site naturel adapte trouve autour de toi.");
        return new Search(best.pos, "Site trouve.");
    }

    private static Candidate searchAround(ServerLevel level, DungeonData data, int cx, int cz, int minRadius, int maxRadius,
                                          int attempts, ServerPlayer ignored) {
        RandomSource random = level.getRandom();
        Candidate best = null;
        for (int attempt = 0; attempt < attempts; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2.0D;
            double dist = minRadius + random.nextDouble() * Math.max(1, maxRadius - minRadius);
            int x = cx + (int) Math.round(Math.cos(angle) * dist);
            int z = cz + (int) Math.round(Math.sin(angle) * dist);
            if (!level.hasChunkAt(new BlockPos(x, level.getMinBuildHeight(), z))) continue;
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            BlockPos feet = new BlockPos(x, y, z);
            if (!isSafeSite(level, feet, data.minX(), data.minY(), data.minZ(), ignored)) continue;
            if (!DungeonPortalStructure.canBuild(level, feet, 0)) continue;
            Candidate candidate = new Candidate(feet, shelterScore(level, x, z, y));
            best = better(best, candidate);
            if (candidate.score >= 3) return candidate;
        }
        return best;
    }

    private static Candidate better(Candidate a, Candidate b) {
        if (a == null) return b;
        if (b == null) return a;
        return b.score > a.score ? b : a;
    }

    public static boolean isSafeSite(ServerLevel level, BlockPos feet, int minX, int minY, int minZ) {
        return isSafeSite(level, feet, minX, minY, minZ, null);
    }

    public static boolean isSafeSite(ServerLevel level, BlockPos feet, int minX, int minY, int minZ, ServerPlayer ignoredPlayer) {
        int x = feet.getX();
        int z = feet.getZ();
        int y = feet.getY();
        if (x < minX || z < minZ || y < minY || y >= level.getMaxBuildHeight() - 8) return false;
        if (!level.getWorldBorder().isWithinBounds(feet)) return false;
        if (!level.hasChunkAt(new BlockPos(x, level.getMinBuildHeight(), z))) return false;
        if (level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) != y) return false;
        if (!isOpen(level.getBlockState(feet)) || !isOpen(level.getBlockState(feet.above()))) return false;
        if (!isNaturalGround(level.getBlockState(feet.below()))) return false;
        if (!flatNaturalArea(level, x, y, z)) return false;
        if (nearAnyPlayer(level, feet, PLAYER_DISTANCE, ignoredPlayer)) return false;
        return !DungeonProtection.isProtectedArea(level, feet);
    }

    /** Air, short grass, flowers, snow layer... but never water or lava. */
    private static boolean isOpen(BlockState state) {
        return state.canBeReplaced() && state.getFluidState().isEmpty();
    }

    /**
     * The portal's central 3-wide footing must be level. Its surrounding 5x5
     * clearance may follow gentle terrain (up to 3 blocks of relief), avoiding
     * the old overly strict 7x7 perfectly-natural plateau requirement.
     */
    private static boolean flatNaturalArea(ServerLevel level, int x, int y, int z) {
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                BlockPos column = new BlockPos(x + dx, level.getMinBuildHeight(), z + dz);
                if (!level.hasChunkAt(column)) return false;
                int h = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x + dx, z + dz);
                boolean footing = dz == 0 && Math.abs(dx) <= 1;
                if (footing ? h != y : Math.abs(h - y) > 3) return false;
                BlockState ground = level.getBlockState(new BlockPos(x + dx, h - 1, z + dz));
                if (!isNaturalGround(ground)) return false;
            }
        }
        return true;
    }

    /** Number of directions where the terrain rises: a hollow between hills scores higher (hidden entrance). */
    private static int shelterScore(ServerLevel level, int x, int z, int centerY) {
        int higherSides = 0;
        int[][] directions = {{-1,0},{1,0},{0,-1},{0,1},{-1,-1},{-1,1},{1,-1},{1,1}};
        for (int[] d : directions) {
            int sx = x + d[0] * 12;
            int sz = z + d[1] * 12;
            if (!level.hasChunkAt(new BlockPos(sx, level.getMinBuildHeight(), sz))) continue;
            if (level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, sx, sz) >= centerY + 4) higherSides++;
        }
        return higherSides;
    }

    private static boolean nearAnyPlayer(ServerLevel level, BlockPos pos, double radius, ServerPlayer ignoredPlayer) {
        double limit = radius * radius;
        for (ServerPlayer player : level.players()) {
            if (player == ignoredPlayer || player.isSpectator()) continue;
            if (player.distanceToSqr(pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D) < limit) return true;
        }
        return false;
    }

    /** Reads the region file only: a chunk that was never generated is skipped instead of being created. */
    private static boolean chunkExistsOnDisk(ServerLevel level, ChunkPos pos) {
        if (level.hasChunk(pos.x, pos.z)) return true;
        try {
            Optional<CompoundTag> tag = level.getChunkSource().chunkMap.read(pos).join();
            if (tag.isEmpty()) return false;
            String status = tag.get().getString("Status");
            return status.isEmpty() || status.endsWith("full");
        } catch (Throwable error) {
            return false;
        }
    }

    private static boolean isNaturalGround(BlockState state) {
        return state.is(BlockTags.DIRT) || state.is(BlockTags.SAND) || state.is(BlockTags.BASE_STONE_OVERWORLD)
            || state.is(BlockTags.TERRACOTTA) || state.is(Blocks.GRAVEL) || state.is(Blocks.SNOW_BLOCK)
            || state.is(Blocks.CLAY) || state.is(Blocks.CALCITE) || state.is(Blocks.DIRT_PATH)
            || state.is(Blocks.PACKED_ICE) || state.is(Blocks.SANDSTONE) || state.is(Blocks.RED_SANDSTONE);
    }
}
