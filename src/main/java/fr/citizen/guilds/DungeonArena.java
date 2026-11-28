package fr.citizen.guilds;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.block.AnvilBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.LightBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SkullBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BellAttachType;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.AABB;

/**
 * Builds the guild dungeon in its own dimension (the Overworld is never touched).
 *
 * Four themes share one large layout (hall -> gallery -> room 1 -> gallery -> room 2 -> gallery -> boss room):
 * Ancienne bibliotheque, Ancien chateau, Sanctuaire abandonne, Ancienne cathedrale.
 * The heavy block work is spread over several server ticks so the server never freezes;
 * the entrance hall is always built synchronously so players can arrive at once.
 */
public final class DungeonArena {
    public static final int FLOOR_Y = 20;
    public static final int THEME_LIBRARY = 0;
    public static final int THEME_CASTLE = 1;
    public static final int THEME_SANCTUARY = 2;
    public static final int THEME_CATHEDRAL = 3;
    public static final int THEME_COUNT = 4;
    public static final String[] THEME_NAMES = {
        "Bibliotheque des Mille Veilles", "Chateau de Valmorne", "Sanctuaire des Larmes", "Cathedrale de l'Aube Cendree"};
    public static final String[] THEME_KEYS = {"bibliotheque", "chateau", "sanctuaire", "cathedrale"};

    private static final int F = FLOOR_Y;
    private static final int MIN_X = -28, MAX_X = 28, MIN_Z = -219, MAX_Z = 13;
    private static final int MIN_Y = F - 1, MAX_Y = F + 26;
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
    private static final long TICK_BUDGET_NANOS = 12_000_000L;

    /** A box of the layout: walls on its edges, air inside, floor at FLOOR_Y, ceiling at FLOOR_Y + height. */
    record Section(int minX, int maxX, int minZ, int maxZ, int height, int room) {
        int cz() { return (minZ + maxZ) / 2; }
        boolean interior(int x, int z) { return x > minX && x < maxX && z > minZ && z < maxZ; }
        boolean footprint(int x, int z) { return x >= minX && x <= maxX && z >= minZ && z <= maxZ; }
        boolean isRoom() { return room > 0; }
        boolean isGallery() { return room < 0; }
        int top() { return F + height; }
    }

    static final Section HALL = new Section(-12, 12, -12, 12, 12, 0);
    static final Section GAL1 = new Section(-4, 4, -32, -12, 9, -1);
    static final Section ROOM1 = new Section(-20, 20, -72, -32, 16, 1);
    static final Section GAL2 = new Section(-4, 4, -92, -72, 9, -1);
    static final Section ROOM2 = new Section(-22, 22, -138, -92, 18, 2);
    static final Section GAL3 = new Section(-4, 4, -158, -138, 10, -1);
    static final Section ROOM3 = new Section(-27, 27, -218, -158, 24, 3);
    static final Section[] SECTIONS = {HALL, GAL1, ROOM1, GAL2, ROOM2, GAL3, ROOM3};
    static final Section[] ROOMS = {ROOM1, ROOM2, ROOM3};

    private static final int[] DOOR_PLANES = {-12, -32, -72, -92, -138, -158};
    /** Portcullis planes: opened when wave 1 / wave 2 is cleared. */
    private static final int[] SEALED_DOORS = {-72, -138};
    private static final int[][] TRAPS = {
        {-7, -104}, {7, -104}, {0, -109}, {-11, -115}, {11, -115}, {0, -121}, {-7, -126}, {7, -126}};

    private static final ArrayDeque<Runnable> QUEUE = new ArrayDeque<>();
    private static MinecraftServer queueServer;

    private DungeonArena() {}

    private static final class Ctx {
        final ServerLevel level;
        final int theme;
        final Random rng;
        final int openDoors;
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        boolean hallDone;
        Ctx(ServerLevel level, int theme, Random rng, int openDoors) {
            this.level = level; this.theme = theme; this.rng = rng; this.openDoors = openDoors;
        }
    }

    // ================================================================== public API

    /** Clears the instance and starts building a fresh dungeon with the theme stored in DungeonData. */
    public static ServerLevel prepare(MinecraftServer server) {
        ServerLevel level = server.getLevel(CitizenDimensions.DUNGEON);
        if (level == null) return null;
        AABB arenaBounds = bounds();
        for (ServerPlayer player : level.players()) {
            if (arenaBounds.intersects(player.getBoundingBox())) return null;
        }
        level.getEntitiesOfClass(Mob.class, arenaBounds).forEach(entity -> entity.discard());
        level.getEntitiesOfClass(ItemEntity.class, arenaBounds).forEach(entity -> entity.discard());
        level.getEntitiesOfClass(ExperienceOrb.class, arenaBounds).forEach(entity -> entity.discard());
        level.getEntitiesOfClass(Projectile.class, arenaBounds).forEach(entity -> entity.discard());
        startBuild(server, level, DungeonData.get(server).dungeonTheme(), 0, level.random.nextLong());
        return level;
    }

    /** Rebuilds an arena whose construction was interrupted by a restart (entities are kept). */
    public static void resume(MinecraftServer server, int openDoors) {
        ServerLevel level = server.getLevel(CitizenDimensions.DUNGEON);
        if (level == null) return;
        startBuild(server, level, DungeonData.get(server).dungeonTheme(), openDoors, level.random.nextLong());
    }

    /** Called every server tick: continues the construction within a small time budget. */
    public static void tickBuild(MinecraftServer server) {
        if (QUEUE.isEmpty()) return;
        if (queueServer != server) { QUEUE.clear(); return; }
        long deadline = System.nanoTime() + TICK_BUDGET_NANOS;
        while (!QUEUE.isEmpty() && System.nanoTime() < deadline) QUEUE.poll().run();
    }

    public static void cancelBuild() { QUEUE.clear(); queueServer = null; }

    public static boolean isReady() { return QUEUE.isEmpty(); }

    public static BlockPos entrance() { return new BlockPos(0, F + 1, 6); }

    public static BlockPos waveCenter(int wave) {
        Section room = wave <= 1 ? ROOM1 : wave == 2 ? ROOM2 : ROOM3;
        return new BlockPos(0, F + 1, room.cz());
    }

    public static AABB bounds() { return new AABB(MIN_X, MIN_Y - 2, MIN_Z, MAX_X + 1, MAX_Y + 2, MAX_Z + 1); }

    public static boolean isInsideBounds(BlockPos pos) {
        return pos.getX() > MIN_X && pos.getX() < MAX_X && pos.getZ() > MIN_Z && pos.getZ() < MAX_Z
            && pos.getY() >= F - 2 && pos.getY() <= F + 25;
    }

    /** 0 = entrance hall, 1..3 = big rooms (a few blocks past their door), -1 = galleries. */
    public static int roomAt(BlockPos pos) {
        for (Section room : ROOMS)
            if (room.interior(pos.getX(), pos.getZ()) && pos.getZ() <= room.maxZ() - 3) return room.room();
        if (HALL.interior(pos.getX(), pos.getZ())) return 0;
        return -1;
    }

    public static String roomName(int theme, int room) {
        String[][] names = {
            {"Le Vestibule des Scribes", "La Salle des Copistes", "Les Rayonnages Interdits", "Le Grand Scriptorium"},
            {"La Cour d'Honneur", "La Salle du Banquet", "La Salle des Gardes", "La Salle du Trone"},
            {"Le Parvis des Pelerins", "Le Bassin des Offrandes", "La Nef des Pelerins", "Le Coeur du Sanctuaire"},
            {"Le Narthex", "La Nef", "Le Transept", "Le Choeur"}};
        return names[Math.floorMod(theme, THEME_COUNT)][Math.max(0, Math.min(3, room))];
    }

    public static boolean isTrap(BlockPos pos) {
        for (int[] trap : TRAPS) {
            if (Math.abs(pos.getX() - trap[0]) <= 1 && Math.abs(pos.getZ() - trap[1]) <= 1
                && pos.getY() >= F && pos.getY() <= F + 1) return true;
        }
        return false;
    }

    /** Raises portcullis 1 (after wave 1) or 2 (after wave 2). Returns its centre, or null. */
    public static BlockPos openDoor(ServerLevel level, int which) {
        if (which < 1 || which > SEALED_DOORS.length) return null;
        int z = SEALED_DOORS[which - 1];
        for (int x = -3; x <= 3; x++) for (int y = F + 1; y <= F + 6; y++)
            if (doorShape(x, y)) level.setBlock(new BlockPos(x, y, z), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        return new BlockPos(0, F + 3, z);
    }

    /** Spread spawn points around the centre of the wave's room, on free floor. */
    public static List<BlockPos> spawnPoints(ServerLevel level, int wave, int count) {
        BlockPos center = waveCenter(wave);
        List<BlockPos> points = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            double angle = Math.PI * 2.0D * i / Math.max(1, count) + 0.35D;
            double radius = 3.0D + (i % 3) * 2.5D;
            BlockPos wanted = center.offset((int) Math.round(Math.cos(angle) * radius), 0, (int) Math.round(Math.sin(angle) * radius));
            BlockPos found = nearestFree(level, wanted, 3);
            if (found == null) found = nearestFree(level, center, 6);
            points.add(found == null ? center : found);
        }
        return points;
    }

    private static BlockPos nearestFree(ServerLevel level, BlockPos start, int range) {
        for (int r = 0; r <= range; r++)
            for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                BlockPos p = start.offset(dx, 0, dz);
                if (isFree(level, p) && isFree(level, p.above())
                    && !level.getBlockState(p.below()).getCollisionShape(level, p.below()).isEmpty()) return p;
            }
        return null;
    }

    private static boolean isFree(ServerLevel level, BlockPos pos) {
        if (!level.hasChunkAt(pos)) return false;
        BlockState state = level.getBlockState(pos);
        return state.getCollisionShape(level, pos).isEmpty() && state.getFluidState().isEmpty();
    }

    // ================================================================== build pipeline

    private static void startBuild(MinecraftServer server, ServerLevel level, int theme, int openDoors, long seed) {
        QUEUE.clear();
        queueServer = server;
        DungeonData.get(server).setArenaComplete(false);
        Ctx ctx = new Ctx(level, Math.floorMod(theme, THEME_COUNT), new Random(seed), openDoors);
        for (int z = MAX_Z; z >= MIN_Z; z--) {
            final int row = z;
            QUEUE.add(() -> baseRow(ctx, row));
            for (Section section : SECTIONS)
                if (Math.max(MIN_Z, section.minZ() - 1) == z) QUEUE.add(() -> decorate(ctx, section));
        }
        QUEUE.add(() -> DungeonData.get(server).setArenaComplete(true));
        // The entrance hall must exist before the first player is teleported in.
        while (!QUEUE.isEmpty() && !ctx.hallDone) QUEUE.poll().run();
    }

    private static void baseRow(Ctx ctx, int z) {
        BlockPos.MutableBlockPos pos = ctx.cursor;
        for (int x = MIN_X; x <= MAX_X; x++) for (int y = MIN_Y; y <= MAX_Y; y++) {
            pos.set(x, y, z);
            ctx.level.setBlock(pos, baseBlock(ctx, x, y, z), FLAGS);
        }
    }

    private static boolean doorShape(int x, int y) {
        return Math.abs(x) <= 3 && y >= F + 1 && y <= F + 6 && !(Math.abs(x) == 3 && y == F + 6);
    }

    private static BlockState baseBlock(Ctx ctx, int x, int y, int z) {
        for (Section s : SECTIONS)
            if (s.interior(x, z) && y > F && y < s.top()) return Blocks.AIR.defaultBlockState();
        for (int plane : DOOR_PLANES) {
            if (plane != z || !doorShape(x, y)) continue;
            if ((z == SEALED_DOORS[0] && ctx.openDoors < 1) || (z == SEALED_DOORS[1] && ctx.openDoors < 2)) return bars(true);
            return Blocks.AIR.defaultBlockState();
        }
        for (Section s : SECTIONS) {
            if (!s.footprint(x, z) || y < F || y > s.top()) continue;
            if (y == F) return floor(ctx.theme, s, x, z);
            if (y == s.top()) return ceiling(ctx.theme, x, z);
            return wall(ctx.theme, s, x, y, z);
        }
        return Blocks.DEEPSLATE.defaultBlockState();
    }

    // ================================================================== palettes

    private static int roll(int x, int y, int z, int salt) {
        long h = Mth.getSeed(x, y + salt * 1031, z);
        return (int) (((h >>> 24) & 0x7FFFFFFFL) % 100L);
    }

    private static BlockState floor(int theme, Section s, int x, int z) {
        int r = roll(x, F, z, 1);
        return switch (theme) {
            case THEME_LIBRARY -> (Math.abs(x) <= 2 ? Blocks.SPRUCE_PLANKS : Blocks.DARK_OAK_PLANKS).defaultBlockState();
            case THEME_CASTLE -> (r < 55 ? Blocks.STONE_BRICKS : r < 75 ? Blocks.CRACKED_STONE_BRICKS
                : r < 90 ? Blocks.COBBLESTONE : Blocks.MOSSY_STONE_BRICKS).defaultBlockState();
            case THEME_SANCTUARY -> (r < 35 ? Blocks.MOSSY_STONE_BRICKS : r < 60 ? Blocks.STONE_BRICKS
                : r < 75 ? Blocks.MOSS_BLOCK : r < 88 ? Blocks.CRACKED_STONE_BRICKS : Blocks.MOSSY_COBBLESTONE).defaultBlockState();
            default -> (((Math.floorDiv(x, 2) + Math.floorDiv(z, 2)) & 1) == 0
                ? Blocks.CALCITE : Blocks.POLISHED_DEEPSLATE).defaultBlockState();
        };
    }

    private static BlockState wall(int theme, Section s, int x, int y, int z) {
        int along = (x == s.minX() || x == s.maxX()) ? z : x;
        boolean top = y >= s.top() - 1;
        int r = roll(x, y, z, 2);
        return switch (theme) {
            case THEME_LIBRARY -> {
                if (y == F + 1 || top || (s.isRoom() && y == F + 8)) yield Blocks.DARK_OAK_PLANKS.defaultBlockState();
                if (Math.floorMod(along, 6) == 0) yield Blocks.DARK_OAK_LOG.defaultBlockState();
                yield Blocks.BOOKSHELF.defaultBlockState();
            }
            case THEME_CASTLE -> {
                if (y == F + 1) yield Blocks.POLISHED_ANDESITE.defaultBlockState();
                if (top) yield Blocks.CHISELED_STONE_BRICKS.defaultBlockState();
                yield (r < 68 ? Blocks.STONE_BRICKS : r < 84 ? Blocks.MOSSY_STONE_BRICKS : Blocks.CRACKED_STONE_BRICKS).defaultBlockState();
            }
            case THEME_SANCTUARY -> {
                if (y == F + 1) yield Blocks.MOSSY_COBBLESTONE.defaultBlockState();
                yield (r < 45 ? Blocks.MOSSY_STONE_BRICKS : r < 78 ? Blocks.STONE_BRICKS : Blocks.CRACKED_STONE_BRICKS).defaultBlockState();
            }
            default -> {
                if (y == F + 1 || top || Math.floorMod(along, 7) == 0) yield Blocks.POLISHED_TUFF.defaultBlockState();
                yield Blocks.TUFF_BRICKS.defaultBlockState();
            }
        };
    }

    private static BlockState ceiling(int theme, int x, int z) {
        return switch (theme) {
            case THEME_LIBRARY -> Blocks.DARK_OAK_PLANKS.defaultBlockState();
            case THEME_CASTLE -> Blocks.SPRUCE_PLANKS.defaultBlockState();
            case THEME_SANCTUARY -> (roll(x, 0, z, 3) < 60 ? Blocks.CRACKED_STONE_BRICKS : Blocks.STONE_BRICKS).defaultBlockState();
            default -> Blocks.DEEPSLATE_TILES.defaultBlockState();
        };
    }

    private static BlockState pillarBlock(int theme, int x, int y, int z, boolean cap) {
        int r = roll(x, y, z, 4);
        return switch (theme) {
            case THEME_LIBRARY -> (cap ? Blocks.DARK_OAK_PLANKS : Blocks.DARK_OAK_LOG).defaultBlockState();
            case THEME_CASTLE -> (cap ? Blocks.CHISELED_STONE_BRICKS : r < 75 ? Blocks.STONE_BRICKS : Blocks.MOSSY_STONE_BRICKS).defaultBlockState();
            case THEME_SANCTUARY -> (cap ? Blocks.CHISELED_STONE_BRICKS : r < 55 ? Blocks.MOSSY_STONE_BRICKS
                : r < 85 ? Blocks.STONE_BRICKS : Blocks.CRACKED_STONE_BRICKS).defaultBlockState();
            default -> (cap ? Blocks.CHISELED_TUFF : Blocks.POLISHED_TUFF).defaultBlockState();
        };
    }

    private static BlockState beamBlock(int theme) {
        return switch (theme) {
            case THEME_LIBRARY -> Blocks.DARK_OAK_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.X);
            case THEME_CASTLE -> Blocks.SPRUCE_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.X);
            case THEME_SANCTUARY -> Blocks.STONE_BRICKS.defaultBlockState();
            default -> Blocks.POLISHED_TUFF.defaultBlockState();
        };
    }

    private static BlockState lightSource(int theme) {
        return switch (theme) {
            case THEME_SANCTUARY -> Blocks.SOUL_LANTERN.defaultBlockState();
            case THEME_CASTLE -> Blocks.LANTERN.defaultBlockState();
            default -> candles(3);
        };
    }

    private static BlockState candles(int count) {
        return Blocks.CANDLE.defaultBlockState().setValue(CandleBlock.CANDLES, Math.max(1, Math.min(4, count))).setValue(CandleBlock.LIT, true);
    }

    private static BlockState bars(boolean eastWest) {
        return Blocks.IRON_BARS.defaultBlockState()
            .setValue(CrossCollisionBlock.EAST, eastWest).setValue(CrossCollisionBlock.WEST, eastWest)
            .setValue(CrossCollisionBlock.NORTH, !eastWest).setValue(CrossCollisionBlock.SOUTH, !eastWest);
    }

    private static BlockState stairs(Block block, Direction facing, boolean upsideDown) {
        return block.defaultBlockState().setValue(StairBlock.FACING, facing).setValue(StairBlock.HALF, upsideDown ? Half.TOP : Half.BOTTOM);
    }

    // ================================================================== block helpers

    private static void set(Ctx ctx, int x, int y, int z, BlockState state) {
        ctx.level.setBlock(new BlockPos(x, y, z), state, FLAGS);
    }

    private static boolean isAir(Ctx ctx, int x, int y, int z) {
        BlockState state = ctx.level.getBlockState(new BlockPos(x, y, z));
        return state.isAir() || state.is(Blocks.LIGHT);
    }

    private static void setIfAir(Ctx ctx, int x, int y, int z, BlockState state) {
        if (isAir(ctx, x, y, z)) set(ctx, x, y, z, state);
    }

    private static boolean nearTrap(int x, int z) {
        for (int[] trap : TRAPS) if (Math.abs(x - trap[0]) <= 1 && Math.abs(z - trap[1]) <= 1) return true;
        return false;
    }

    // ================================================================== decoration

    private static void decorate(Ctx ctx, Section s) {
        lights(ctx, s);
        if (s == HALL) decorateHall(ctx);
        else if (s.isGallery()) decorateGallery(ctx, s);
        else decorateRoom(ctx, s);
        debris(ctx, s);
        if (s == HALL) ctx.hallDone = true;
    }

    /** Invisible light blocks: keeps the mood dark while preventing natural monster spawns. */
    private static void lights(Ctx ctx, Section s) {
        BlockState light = Blocks.LIGHT.defaultBlockState().setValue(LightBlock.LEVEL, 7);
        int[] layers = s.height() >= 16 ? new int[]{F + 3, F + 10} : new int[]{F + 3};
        for (int x = s.minX() + 2; x < s.maxX(); x += 4)
            for (int z = s.maxZ() - 2; z > s.minZ(); z -= 4)
                for (int y : layers) if (s.interior(x, z) && isAir(ctx, x, y, z)) set(ctx, x, y, z, light);
    }

    private static List<Integer> pillarRows(Section s) {
        List<Integer> rows = new ArrayList<>();
        for (int z = s.maxZ() - 7; z >= s.minZ() + 5; z -= 8) rows.add(z);
        return rows;
    }

    private static void decorateRoom(Ctx ctx, Section s) {
        int theme = ctx.theme;
        List<Integer> rows = pillarRows(s);
        int xl = s.minX() + 5;
        int xr = s.maxX() - 6;
        if (theme == THEME_LIBRARY) libraryBalcony(ctx, s);
        for (int z0 : rows) {
            pillar(ctx, s, xl, z0);
            pillar(ctx, s, xr, z0);
            beam(ctx, s, z0);
        }
        switch (theme) {
            case THEME_LIBRARY -> decorateLibraryRoom(ctx, s, rows);
            case THEME_CASTLE -> decorateCastleRoom(ctx, s, rows);
            case THEME_SANCTUARY -> decorateSanctuaryRoom(ctx, s, rows);
            default -> decorateCathedralRoom(ctx, s, rows);
        }
        for (int i = 0; i < rows.size(); i++) {
            int zc = rows.get(i) - 4;
            if (zc <= s.minZ() + 3) continue;
            chandelier(ctx, s, 0, zc, s.height() >= 20 ? 7 : 5);
            if (s == ROOM3) { chandelier(ctx, s, -11, zc, 9); chandelier(ctx, s, 11, zc, 9); }
        }
        if (s == ROOM2) traps(ctx);
    }

    private static void pillar(Ctx ctx, Section s, int x0, int z0) {
        int height = s.height() - 1;
        boolean broken = ctx.theme == THEME_SANCTUARY && roll(x0, 0, z0, 7) < 35;
        if (broken) height = 3 + roll(x0, 1, z0, 8) % 5;
        for (int dx = 0; dx <= 1; dx++) for (int dz = 0; dz <= 1; dz++)
            for (int dy = 1; dy <= height; dy++) {
                int x = x0 + dx, z = z0 + dz, y = F + dy;
                boolean cap = dy == 1 || (!broken && dy == height) || (!broken && dy == height - 1 && ctx.theme == THEME_CATHEDRAL);
                set(ctx, x, y, z, pillarBlock(ctx.theme, x, y, z, cap));
            }
        if (broken) {
            for (int i = 0; i < 5; i++) {
                int x = x0 - 1 + ctx.rng.nextInt(4), z = z0 - 1 + ctx.rng.nextInt(4);
                setIfAir(ctx, x, F + 1, z, (ctx.rng.nextBoolean() ? Blocks.MOSSY_COBBLESTONE : Blocks.COBBLESTONE).defaultBlockState());
            }
        }
    }

    private static void beam(Ctx ctx, Section s, int z0) {
        BlockState beam = beamBlock(ctx.theme);
        int y = s.top() - 1;
        for (int x = s.minX() + 1; x < s.maxX(); x++) set(ctx, x, y, z0, beam);
        if (ctx.theme == THEME_LIBRARY) return;
        // Vault shoulders: the rib curves down towards the walls.
        for (int i = 1; i <= 3; i++) {
            set(ctx, s.minX() + i, y - 1, z0, beam);
            set(ctx, s.maxX() - i, y - 1, z0, beam);
        }
        set(ctx, s.minX() + 1, y - 2, z0, beam);
        set(ctx, s.maxX() - 1, y - 2, z0, beam);
    }

    private static void chandelier(Ctx ctx, Section s, int x, int z, int length) {
        int y = s.top() - 1;
        if (!isAir(ctx, x, y, z)) return;
        for (int i = 0; i < length; i++) set(ctx, x, y - i, z, Blocks.CHAIN.defaultBlockState());
        BlockState lantern = (ctx.theme == THEME_SANCTUARY ? Blocks.SOUL_LANTERN : Blocks.LANTERN).defaultBlockState()
            .setValue(LanternBlock.HANGING, true);
        set(ctx, x, y - length, z, lantern);
    }

    private static void carpetAisle(Ctx ctx, Section s, Block carpet) {
        for (int z = s.maxZ() - 1; z > s.minZ(); z--)
            for (int x = -1; x <= 1; x++) if (!nearTrap(x, z)) setIfAir(ctx, x, F + 1, z, carpet.defaultBlockState());
    }

    /** Cobwebs, skulls, bones and ash: the traces of what happened here. */
    private static void debris(Ctx ctx, Section s) {
        Random rng = ctx.rng;
        for (int x = s.minX() + 1; x < s.maxX(); x++) for (int z = s.minZ() + 1; z < s.maxZ(); z++) {
            boolean nearWall = x <= s.minX() + 2 || x >= s.maxX() - 2 || z <= s.minZ() + 2 || z >= s.maxZ() - 2;
            if (nearWall && rng.nextInt(100) < 18) setIfAir(ctx, x, s.top() - 1, z, Blocks.COBWEB.defaultBlockState());
            if (nearWall && rng.nextInt(100) < 6) setIfAir(ctx, x, s.top() - 2, z, Blocks.COBWEB.defaultBlockState());
            if (nearTrap(x, z) || Math.abs(x) <= 1) continue;
            int r = rng.nextInt(1000);
            if (r < 7) setIfAir(ctx, x, F + 1, z, Blocks.SKELETON_SKULL.defaultBlockState().setValue(SkullBlock.ROTATION, rng.nextInt(16)));
            else if (r < 10 && nearWall) setIfAir(ctx, x, F + 1, z, Blocks.BONE_BLOCK.defaultBlockState()
                .setValue(RotatedPillarBlock.AXIS, rng.nextBoolean() ? Direction.Axis.X : Direction.Axis.Z));
            else if (r < 14 && nearWall) setIfAir(ctx, x, F + 1, z, Blocks.COBWEB.defaultBlockState());
            else if (r < 30 && ctx.theme == THEME_LIBRARY) setIfAir(ctx, x, F + 1, z,
                (rng.nextBoolean() ? Blocks.BLACK_CARPET : Blocks.GRAY_CARPET).defaultBlockState());
            else if (r < 70 && ctx.theme == THEME_SANCTUARY) setIfAir(ctx, x, F + 1, z, Blocks.MOSS_CARPET.defaultBlockState());
            else if (r < 85 && ctx.theme == THEME_SANCTUARY) setIfAir(ctx, x, s.top() - 1, z, Blocks.HANGING_ROOTS.defaultBlockState());
        }
    }

    private static void traps(Ctx ctx) {
        for (int[] trap : TRAPS) {
            set(ctx, trap[0], F, trap[1], Blocks.REDSTONE_BLOCK.defaultBlockState());
            set(ctx, trap[0], F + 1, trap[1], Blocks.LIGHT_WEIGHTED_PRESSURE_PLATE.defaultBlockState());
        }
    }

    // ------------------------------------------------------------------ hall & galleries

    private static void decorateHall(Ctx ctx) {
        Section s = HALL;
        int theme = ctx.theme;
        for (int[] p : new int[][]{{-9, 5}, {8, 5}, {-9, -7}, {8, -7}}) pillar(ctx, s, p[0], p[1]);
        beam(ctx, s, 0);
        chandelier(ctx, s, 0, -4, 4);
        chandelier(ctx, s, 0, 4, 4);
        // Stone frame around the return gate.
        for (int y = F + 1; y <= F + 3; y++) {
            set(ctx, -1, y, 10, pillarBlock(theme, -1, y, 10, false));
            set(ctx, 1, y, 10, pillarBlock(theme, 1, y, 10, false));
        }
        for (int x = -1; x <= 1; x++) set(ctx, x, F + 4, 10, pillarBlock(theme, x, F + 4, 10, true));
        ctx.level.setBlock(new BlockPos(0, F + 1, 10), CitizenDungeonBlocks.DUNGEON_GATE.get().defaultBlockState(), Block.UPDATE_CLIENTS);
        set(ctx, -2, F + 1, 9, lightSource(theme));
        set(ctx, 2, F + 1, 9, lightSource(theme));
        switch (theme) {
            case THEME_LIBRARY -> {
                for (int z = 7; z >= -9; z -= 4) {
                    for (int x = -11; x <= -9; x++) for (int y = F + 1; y <= F + 4; y++) setIfAir(ctx, x, y, z, Blocks.BOOKSHELF.defaultBlockState());
                    for (int x = 9; x <= 11; x++) for (int y = F + 1; y <= F + 4; y++) setIfAir(ctx, x, y, z, Blocks.BOOKSHELF.defaultBlockState());
                }
                set(ctx, -4, F + 1, -2, Blocks.LECTERN.defaultBlockState().setValue(LecternBlock.FACING, Direction.EAST));
                set(ctx, 4, F + 1, -2, Blocks.LECTERN.defaultBlockState().setValue(LecternBlock.FACING, Direction.WEST));
            }
            case THEME_CASTLE -> {
                carpetAisle(ctx, s, Blocks.RED_CARPET);
                for (int z = 6; z >= -6; z -= 6) {
                    set(ctx, s.minX() + 1, F + 6, z, Blocks.RED_WALL_BANNER.defaultBlockState().setValue(WallBannerBlock.FACING, Direction.EAST));
                    set(ctx, s.maxX() - 1, F + 6, z, Blocks.RED_WALL_BANNER.defaultBlockState().setValue(WallBannerBlock.FACING, Direction.WEST));
                }
            }
            case THEME_SANCTUARY -> {
                for (int x = -3; x <= 3; x++) for (int z = -3; z <= 1; z++)
                    if (Math.abs(x) + Math.abs(z + 1) <= 4) set(ctx, x, F, z, Blocks.WATER.defaultBlockState());
                set(ctx, 0, F + 1, -1, Blocks.LILY_PAD.defaultBlockState());
                statue(ctx, -6, -1);
                statue(ctx, 6, -1);
            }
            default -> {
                carpetAisle(ctx, s, Blocks.RED_CARPET);
                for (int z = 6; z >= -6; z -= 6) { window(ctx, s, s.minX(), z, z / 6); window(ctx, s, s.maxX(), z, z / 6 + 2); }
                pews(ctx, s, 2, -7);
            }
        }
    }

    private static void decorateGallery(Ctx ctx, Section s) {
        int theme = ctx.theme;
        for (int z = s.maxZ() - 3; z > s.minZ() + 1; z -= 5) {
            int y = s.top() - 1;
            BlockState beam = beamBlock(theme);
            for (int x = s.minX() + 1; x < s.maxX(); x++) set(ctx, x, y, z, beam);
            setIfAir(ctx, s.minX() + 1, F + 1, z, lightSource(theme));
            setIfAir(ctx, s.maxX() - 1, F + 1, z, lightSource(theme));
            if (theme == THEME_CATHEDRAL) {
                for (int wy = F + 3; wy <= F + 6; wy++) {
                    set(ctx, s.minX(), wy, z + 2, Blocks.PURPLE_STAINED_GLASS.defaultBlockState());
                    set(ctx, s.minX() - 1, wy, z + 2, Blocks.GLOWSTONE.defaultBlockState());
                    set(ctx, s.maxX(), wy, z + 2, Blocks.RED_STAINED_GLASS.defaultBlockState());
                    set(ctx, s.maxX() + 1, wy, z + 2, Blocks.GLOWSTONE.defaultBlockState());
                }
            }
            if (theme == THEME_CASTLE) {
                for (int wy = F + 4; wy <= F + 6; wy++) { set(ctx, s.minX(), wy, z + 2, bars(false)); set(ctx, s.maxX(), wy, z + 2, bars(false)); }
            }
        }
        if (theme == THEME_CASTLE || theme == THEME_CATHEDRAL) carpetAisle(ctx, s, Blocks.RED_CARPET);
    }

    // ------------------------------------------------------------------ library

    private static void libraryBalcony(Ctx ctx, Section s) {
        if (s.height() < 16) return;
        int y = F + 8;
        BlockState slab = Blocks.DARK_OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
        for (int x = s.minX() + 1; x < s.maxX(); x++) for (int z = s.minZ() + 1; z < s.maxZ(); z++) {
            boolean ring = x <= s.minX() + 3 || x >= s.maxX() - 3 || z <= s.minZ() + 3 || z >= s.maxZ() - 3;
            if (ring) set(ctx, x, y, z, slab);
        }
        BlockState fence = Blocks.DARK_OAK_FENCE.defaultBlockState();
        int ix0 = s.minX() + 4, ix1 = s.maxX() - 4, iz0 = s.minZ() + 4, iz1 = s.maxZ() - 4;
        for (int z = iz0; z <= iz1; z++) {
            boolean corner = z == iz0 || z == iz1;
            BlockState f = fence.setValue(CrossCollisionBlock.NORTH, z != iz0).setValue(CrossCollisionBlock.SOUTH, z != iz1);
            set(ctx, ix0, y + 1, z, corner ? f.setValue(CrossCollisionBlock.EAST, true) : f);
            set(ctx, ix1, y + 1, z, corner ? f.setValue(CrossCollisionBlock.WEST, true) : f);
        }
        for (int x = ix0 + 1; x < ix1; x++) {
            BlockState f = fence.setValue(CrossCollisionBlock.EAST, true).setValue(CrossCollisionBlock.WEST, true);
            set(ctx, x, y + 1, iz0, f);
            set(ctx, x, y + 1, iz1, f);
        }
        // Gaps in the railing above the doors so nobody is boxed in visually.
        for (int x = -3; x <= 3; x++) { set(ctx, x, y + 1, iz0, Blocks.AIR.defaultBlockState()); set(ctx, x, y + 1, iz1, Blocks.AIR.defaultBlockState()); }
    }

    private static void decorateLibraryRoom(Ctx ctx, Section s, List<Integer> rows) {
        int cz = s.cz();
        // Shelves running from the walls towards the pillars make reading alcoves.
        for (int z0 : rows) {
            int z = z0 - 4;
            if (z <= s.minZ() + 1) continue;
            for (int y = F + 1; y <= F + 5; y++) {
                for (int x = s.minX() + 1; x <= s.minX() + 4; x++) set(ctx, x, y, z, Blocks.BOOKSHELF.defaultBlockState());
                for (int x = s.maxX() - 4; x <= s.maxX() - 1; x++) set(ctx, x, y, z, Blocks.BOOKSHELF.defaultBlockState());
            }
            set(ctx, s.minX() + 4, F + 6, z, candles(1 + ctx.rng.nextInt(3)));
            set(ctx, s.maxX() - 4, F + 6, z, candles(1 + ctx.rng.nextInt(3)));
        }
        // Free-standing shelves at both ends of the room, far from the fight in the middle.
        for (int side : new int[]{-8, 8}) {
            for (int z = s.maxZ() - 4; z >= cz + 11; z--) shelfColumn(ctx, side, z, 4);
            for (int z = cz - 11; z >= s.minZ() + 4 + (s == ROOM3 ? 9 : 0); z--) shelfColumn(ctx, side, z, 4);
        }
        BlockState top = Blocks.DARK_OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP);
        for (int dz : new int[]{13, -13}) {
            int z = cz + dz;
            if (s == ROOM3 && dz < 0) continue;
            for (int x = 3; x <= 5; x++) { setIfAir(ctx, x, F + 1, z, top); setIfAir(ctx, -x, F + 1, z, top); }
            if (ctx.rng.nextBoolean()) setIfAir(ctx, 4, F + 2, z, candles(2));
            if (ctx.rng.nextBoolean()) setIfAir(ctx, -4, F + 2, z, candles(1));
            setIfAir(ctx, 0, F + 1, z, Blocks.LECTERN.defaultBlockState().setValue(LecternBlock.FACING, Direction.SOUTH));
        }
        if (s == ROOM3) {
            // The Grand Scriptorium: a raised dais with the master's lectern.
            for (int x = -9; x <= 9; x++) for (int z = s.minZ() + 1; z <= s.minZ() + 7; z++) set(ctx, x, F + 1, z, Blocks.DARK_OAK_PLANKS.defaultBlockState());
            for (int x = -9; x <= 9; x++) set(ctx, x, F + 1, s.minZ() + 8, stairs(Blocks.DARK_OAK_STAIRS, Direction.NORTH, false));
            set(ctx, 0, F + 2, s.minZ() + 4, Blocks.LECTERN.defaultBlockState().setValue(LecternBlock.FACING, Direction.SOUTH));
            for (int x : new int[]{-6, -3, 3, 6}) set(ctx, x, F + 2, s.minZ() + 5, candles(4));
            for (int x = -9; x <= 9; x += 3) for (int y = F + 2; y <= F + 8; y++) set(ctx, x, y, s.minZ() + 1, Blocks.CHISELED_BOOKSHELF.defaultBlockState());
        }
    }

    private static void shelfColumn(Ctx ctx, int x, int z, int height) {
        for (int y = F + 1; y <= F + height; y++) set(ctx, x, y, z, Blocks.BOOKSHELF.defaultBlockState());
        set(ctx, x, F + height + 1, z, Blocks.DARK_OAK_SLAB.defaultBlockState());
    }

    // ------------------------------------------------------------------ castle

    private static void decorateCastleRoom(Ctx ctx, Section s, List<Integer> rows) {
        Random rng = ctx.rng;
        carpetAisle(ctx, s, Blocks.RED_CARPET);
        for (int z0 : rows) {
            int zc = z0 - 4;
            if (zc > s.minZ() + 1) {
                Block banner = rng.nextInt(4) == 0 ? Blocks.BLACK_WALL_BANNER : Blocks.RED_WALL_BANNER;
                set(ctx, s.minX() + 1, F + 7, zc, banner.defaultBlockState().setValue(WallBannerBlock.FACING, Direction.EAST));
                set(ctx, s.maxX() - 1, F + 7, zc, banner.defaultBlockState().setValue(WallBannerBlock.FACING, Direction.WEST));
            }
            int zs = z0 + 4;
            if (zs < s.maxZ() - 1) for (int y = F + 5; y <= F + 9; y++) { set(ctx, s.minX(), y, zs, bars(false)); set(ctx, s.maxX(), y, zs, bars(false)); }
        }
        if (s == ROOM1) {
            // The interrupted banquet: two long tables, chairs thrown to the ground.
            for (int side : new int[]{-11, 11}) {
                for (int z = s.maxZ() - 6; z >= s.minZ() + 6; z--) {
                    if (Math.floorMod(z, 4) == 0) set(ctx, side, F + 1, z, Blocks.SPRUCE_FENCE.defaultBlockState());
                    set(ctx, side, F + 2, z, Blocks.SPRUCE_SLAB.defaultBlockState());
                    int r = rng.nextInt(100);
                    if (r < 12) set(ctx, side, F + 3, z, candles(1 + rng.nextInt(3)));
                    else if (r < 20) set(ctx, side, F + 3, z, Blocks.DECORATED_POT.defaultBlockState());
                    else if (r < 24) set(ctx, side, F + 3, z, Blocks.SKELETON_SKULL.defaultBlockState().setValue(SkullBlock.ROTATION, rng.nextInt(16)));
                    for (int chair : new int[]{side - 1, side + 1}) {
                        Direction back = chair < side ? Direction.WEST : Direction.EAST;
                        int c = rng.nextInt(100);
                        if (c < 60) setIfAir(ctx, chair, F + 1, z, stairs(Blocks.SPRUCE_STAIRS, back, false));
                        else if (c < 80) setIfAir(ctx, chair + (chair < side ? -1 : 1), F + 1, z,
                            stairs(Blocks.SPRUCE_STAIRS, Direction.from2DDataValue(rng.nextInt(4)), true));
                    }
                }
            }
            for (int i = 0; i < 10; i++) setIfAir(ctx, -6 + rng.nextInt(13), F + 1, s.cz() - 14 + rng.nextInt(29), Blocks.DECORATED_POT.defaultBlockState());
        } else if (s == ROOM2) {
            // Guard room: barrels, battered anvils and chains.
            for (int z = s.maxZ() - 3; z > s.minZ() + 2; z -= 3) {
                if (rng.nextInt(3) == 0) setIfAir(ctx, s.minX() + 1, F + 1, z, Blocks.BARREL.defaultBlockState());
                if (rng.nextInt(3) == 0) setIfAir(ctx, s.maxX() - 1, F + 1, z, Blocks.BARREL.defaultBlockState());
                if (rng.nextInt(5) == 0) setIfAir(ctx, s.minX() + 2, F + 1, z, Blocks.DAMAGED_ANVIL.defaultBlockState()
                    .setValue(AnvilBlock.FACING, Direction.NORTH));
                if (rng.nextInt(5) == 0) setIfAir(ctx, s.maxX() - 2, F + 1, z, Blocks.CHIPPED_ANVIL.defaultBlockState()
                    .setValue(AnvilBlock.FACING, Direction.SOUTH));
            }
            for (int i = 0; i < 12; i++) {
                int x = -16 + rng.nextInt(33), z = s.minZ() + 4 + rng.nextInt(s.maxZ() - s.minZ() - 8);
                if (Math.abs(x) <= 2) continue;
                for (int y = s.top() - 1; y >= s.top() - 6; y--) setIfAir(ctx, x, y, z, Blocks.CHAIN.defaultBlockState());
            }
        } else {
            // Throne room.
            int back = s.minZ();
            for (int x = -10; x <= 10; x++) for (int z = back + 1; z <= back + 9; z++) set(ctx, x, F + 1, z, Blocks.POLISHED_ANDESITE.defaultBlockState());
            for (int x = -10; x <= 10; x++) set(ctx, x, F + 1, back + 10, stairs(Blocks.STONE_BRICK_STAIRS, Direction.NORTH, false));
            for (int x = -6; x <= 6; x++) for (int z = back + 1; z <= back + 6; z++) set(ctx, x, F + 2, z, Blocks.STONE_BRICKS.defaultBlockState());
            for (int x = -6; x <= 6; x++) set(ctx, x, F + 2, back + 7, stairs(Blocks.STONE_BRICK_STAIRS, Direction.NORTH, false));
            for (int z = back + 1; z <= back + 9; z++) set(ctx, 0, F + 2, z, Blocks.RED_CARPET.defaultBlockState());
            set(ctx, 0, F + 3, back + 3, stairs(Blocks.DARK_OAK_STAIRS, Direction.NORTH, false));
            for (int y = F + 3; y <= F + 6; y++) set(ctx, 0, y, back + 2, Blocks.GILDED_BLACKSTONE.defaultBlockState());
            set(ctx, -1, F + 3, back + 3, Blocks.DARK_OAK_SLAB.defaultBlockState());
            set(ctx, 1, F + 3, back + 3, Blocks.DARK_OAK_SLAB.defaultBlockState());
            set(ctx, 0, F + 7, back + 2, Blocks.GOLD_BLOCK.defaultBlockState());
            for (int x : new int[]{-8, 8}) set(ctx, x, F + 2, back + 5, Blocks.CAMPFIRE.defaultBlockState());
            for (int x : new int[]{-5, -3, 3, 5})
                set(ctx, x, F + 9, back + 1, Blocks.RED_WALL_BANNER.defaultBlockState().setValue(WallBannerBlock.FACING, Direction.SOUTH));
        }
    }

    // ------------------------------------------------------------------ sanctuary

    private static void statue(Ctx ctx, int x, int z) {
        set(ctx, x, F + 1, z, Blocks.CHISELED_STONE_BRICKS.defaultBlockState());
        set(ctx, x, F + 2, z, Blocks.STONE_BRICK_WALL.defaultBlockState());
        set(ctx, x, F + 3, z, Blocks.MOSSY_STONE_BRICK_WALL.defaultBlockState());
        set(ctx, x, F + 4, z, Blocks.POLISHED_ANDESITE.defaultBlockState());
        setIfAir(ctx, x + 1, F + 1, z, candles(1 + ctx.rng.nextInt(4)));
        setIfAir(ctx, x - 1, F + 1, z, candles(1 + ctx.rng.nextInt(2)));
    }

    private static void pool(Ctx ctx, int x0, int x1, int z0, int z1) {
        for (int x = Math.min(x0, x1); x <= Math.max(x0, x1); x++)
            for (int z = Math.min(z0, z1); z <= Math.max(z0, z1); z++) {
                if (nearTrap(x, z)) continue;
                set(ctx, x, F, z, Blocks.WATER.defaultBlockState());
                if (isAir(ctx, x, F + 1, z) && ctx.rng.nextInt(9) == 0) set(ctx, x, F + 1, z, Blocks.LILY_PAD.defaultBlockState());
            }
    }

    private static void decorateSanctuaryRoom(Ctx ctx, Section s, List<Integer> rows) {
        int cz = s.cz();
        for (int z0 : rows) {
            statue(ctx, s.minX() + 8, z0);
            statue(ctx, s.maxX() - 8, z0);
            setIfAir(ctx, s.minX() + 2, F + 1, z0 - 4, Blocks.SOUL_LANTERN.defaultBlockState());
            setIfAir(ctx, s.maxX() - 2, F + 1, z0 - 4, Blocks.SOUL_LANTERN.defaultBlockState());
        }
        if (s == ROOM1) {
            pool(ctx, -12, -9, cz + 6, cz + 12); pool(ctx, 9, 12, cz + 6, cz + 12);
            pool(ctx, -12, -9, cz - 12, cz - 6); pool(ctx, 9, 12, cz - 12, cz - 6);
        } else if (s == ROOM2) {
            pool(ctx, -14, -11, cz + 8, cz + 16); pool(ctx, 11, 14, cz + 8, cz + 16);
            pool(ctx, -14, -11, cz - 16, cz - 8); pool(ctx, 11, 14, cz - 16, cz - 8);
        } else {
            int back = s.minZ();
            for (int x = -9; x <= 9; x++) for (int z = back + 1; z <= back + 10; z++) set(ctx, x, F + 1, z, Blocks.STONE_BRICKS.defaultBlockState());
            for (int x = -9; x <= 9; x++) set(ctx, x, F + 1, back + 11, stairs(Blocks.MOSSY_STONE_BRICK_STAIRS, Direction.NORTH, false));
            for (int x = -1; x <= 1; x++) set(ctx, x, F + 2, back + 4, Blocks.CHISELED_STONE_BRICKS.defaultBlockState());
            for (int x = -1; x <= 1; x++) set(ctx, x, F + 3, back + 4, candles(2 + ctx.rng.nextInt(3)));
            for (int x : new int[]{-5, 5}) set(ctx, x, F + 2, back + 4, Blocks.SOUL_CAMPFIRE.defaultBlockState());
            pool(ctx, -16, -12, back + 2, back + 10);
            pool(ctx, 12, 16, back + 2, back + 10);
            statue(ctx, -7, back + 2);
            statue(ctx, 7, back + 2);
        }
    }

    // ------------------------------------------------------------------ cathedral

    private static final Block[] GLASS = {Blocks.RED_STAINED_GLASS, Blocks.PURPLE_STAINED_GLASS, Blocks.BLUE_STAINED_GLASS,
        Blocks.YELLOW_STAINED_GLASS, Blocks.ORANGE_STAINED_GLASS};

    /** Tall pointed stained-glass window on a side wall, lit from behind. */
    private static void window(Ctx ctx, Section s, int wallX, int zc, int colorIndex) {
        int yTop = s.top() - 4;
        Block glass = GLASS[Math.floorMod(colorIndex, GLASS.length)];
        int behind = wallX < 0 ? wallX - 1 : wallX + 1;
        for (int dz = -1; dz <= 1; dz++) {
            int top = dz == 0 ? yTop + 1 : yTop;
            for (int y = F + 4; y <= top; y++) {
                set(ctx, wallX, y, zc + dz, glass.defaultBlockState());
                set(ctx, behind, y, zc + dz, Blocks.GLOWSTONE.defaultBlockState());
            }
        }
    }

    private static void pews(Ctx ctx, Section s, int zFrom, int zTo) {
        Random rng = ctx.rng;
        for (int z = zFrom; z >= zTo && z > s.minZ() + 4; z -= 3) {
            for (int ax = 3; ax <= 9; ax++) for (int sign : new int[]{-1, 1}) {
                int x = ax * sign;
                if (nearTrap(x, z) || !s.interior(x, z)) continue;
                int r = rng.nextInt(100);
                if (r < 75) setIfAir(ctx, x, F + 1, z, stairs(Blocks.DARK_OAK_STAIRS, Direction.SOUTH, false));
                else if (r < 87) setIfAir(ctx, x, F + 1, z, stairs(Blocks.DARK_OAK_STAIRS, Direction.from2DDataValue(rng.nextInt(4)), true));
            }
        }
    }

    private static void decorateCathedralRoom(Ctx ctx, Section s, List<Integer> rows) {
        int cz = s.cz();
        carpetAisle(ctx, s, Blocks.RED_CARPET);
        int i = 0;
        for (int z0 : rows) {
            int zc = z0 - 4;
            if (zc > s.minZ() + 2) { window(ctx, s, s.minX(), zc, i); window(ctx, s, s.maxX(), zc, i + 2); }
            setIfAir(ctx, s.minX() + 7, F + 1, z0, candles(4));
            setIfAir(ctx, s.maxX() - 7, F + 1, z0 + 1, candles(4));
            i++;
        }
        if (s != ROOM3) {
            pews(ctx, s, s.maxZ() - 5, cz + 5);
            pews(ctx, s, cz - 5, s.minZ() + 5);
            return;
        }
        // The choir: altar, rose window and the bell that gave the signal.
        int back = s.minZ();
        pews(ctx, s, s.maxZ() - 5, cz + 8);
        for (int x = -10; x <= 10; x++) for (int z = back + 1; z <= back + 8; z++) set(ctx, x, F + 1, z, Blocks.POLISHED_BLACKSTONE.defaultBlockState());
        for (int x = -10; x <= 10; x++) set(ctx, x, F + 1, back + 9, stairs(Blocks.POLISHED_BLACKSTONE_STAIRS, Direction.NORTH, false));
        for (int x = -5; x <= 5; x++) for (int z = back + 1; z <= back + 5; z++) set(ctx, x, F + 2, z, Blocks.POLISHED_BLACKSTONE_BRICKS.defaultBlockState());
        for (int x = -5; x <= 5; x++) set(ctx, x, F + 2, back + 6, stairs(Blocks.POLISHED_BLACKSTONE_STAIRS, Direction.NORTH, false));
        for (int x = -1; x <= 1; x++) { set(ctx, x, F + 3, back + 3, Blocks.CALCITE.defaultBlockState()); set(ctx, x, F + 4, back + 3, candles(3 + ctx.rng.nextInt(2))); }
        for (int x : new int[]{-4, 4}) { set(ctx, x, F + 3, back + 2, Blocks.POLISHED_TUFF.defaultBlockState()); set(ctx, x, F + 4, back + 2, candles(4)); }
        int cy = F + 14;
        for (int dx = -6; dx <= 6; dx++) for (int dy = -6; dy <= 6; dy++) {
            int d2 = dx * dx + dy * dy;
            if (d2 > 36) continue;
            Block glass = d2 <= 2 ? Blocks.YELLOW_STAINED_GLASS : d2 <= 12 ? Blocks.RED_STAINED_GLASS
                : ((dx + dy) & 1) == 0 ? Blocks.PURPLE_STAINED_GLASS : Blocks.BLUE_STAINED_GLASS;
            set(ctx, dx, cy + dy, back, glass.defaultBlockState());
            set(ctx, dx, cy + dy, back - 1, Blocks.GLOWSTONE.defaultBlockState());
        }
        int bellTop = s.top() - 1;
        for (int y = bellTop; y >= bellTop - 6; y--) set(ctx, 0, y, cz, Blocks.CHAIN.defaultBlockState());
        set(ctx, 0, bellTop - 7, cz, Blocks.BELL.defaultBlockState().setValue(BellBlock.ATTACHMENT, BellAttachType.CEILING));
    }
}
