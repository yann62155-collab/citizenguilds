package fr.citizen.guilds;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundStopSoundPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Soundtrack and narration of the dungeons: the story of the massacre that happened in each place.
 * Everything uses vanilla sounds, so it works for PC players and console players (Geyser) without a resource pack:
 * echoes of screams and crying, people running, doors being battered, bells, a slow lament on note blocks,
 * and the eerie disc "11" in the boss room.
 */
@EventBusSubscriber(modid = CitizenGuilds.MOD_ID)
public final class DungeonAmbience {
    private record Task(long at, Consumer<ServerLevel> action) {}

    private static final List<Task> TASKS = new ArrayList<>();
    private static final Set<Integer> ANNOUNCED = new HashSet<>();
    private static long nextDrone;
    private static long nextEcho;
    private static long nextMelody;
    private static long nextBossMusic;
    private static boolean bossMusic;

    private DungeonAmbience() {}

    // ------------------------------------------------------------------ the story of each place

    /** title, subtitle, intro x3, room 1, room 2, room 3, epilogue */
    private static final String[][] STORY = {
        {"La Bibliothèque des Mille Veilles", "Ici, le savoir a brûlé avec ceux qui le gardaient.",
            "Des scribes y veillaient mille nuits sans dormir, copiant les chroniques du royaume.",
            "Une nuit, des hommes sans bannière ont barré les portes et mis le feu aux rayonnages.",
            "On dit que les pages tournent encore seules... et que les scribes appellent toujours à l'aide.",
            "Les tables sont restées telles quelles. L'encre n'a jamais séché.",
            "Ils ont fui entre les étagères. Les dalles rouges marquent l'endroit où ils sont tombés.",
            "Le Maître des Archives a refusé d'ouvrir. Sa colère garde encore la salle.",
            "Le silence retombe sur les rayonnages. Une page se tourne... puis plus rien."},
        {"Le Château de Valmorne", "Le dernier banquet n'a jamais pris fin.",
            "Le seigneur de Valmorne avait convié toute sa maison à un grand banquet.",
            "Au troisième toast, ses propres gardes ont tiré l'épée.",
            "Personne n'a été épargné. Leurs voix résonnent encore dans les murs.",
            "Les coupes sont renversées, les chaises jetées à terre. Personne n'a fini son repas.",
            "C'est ici que les traîtres attendaient le signal. Le sol se souvient de leurs pas.",
            "Le trône n'a jamais été vide. Quelque chose y siège encore.",
            "Les lames se taisent. Pour la première fois depuis des siècles, Valmorne dort."},
        {"Le Sanctuaire des Larmes", "Ils étaient venus prier. Ils ne sont jamais repartis.",
            "Pendant la guerre, des centaines de pèlerins s'étaient réfugiés dans ce sanctuaire.",
            "Les gardiens ont fermé les grilles... de l'intérieur.",
            "L'eau qui suinte des murs serait faite de leurs larmes.",
            "Les offrandes reposent toujours au fond de l'eau. Personne n'est revenu les chercher.",
            "Ils se sont serrés les uns contre les autres ici. On les entend encore sangloter.",
            "Le gardien du sanctuaire veille toujours sur ses prisonniers.",
            "Les sanglots s'éteignent un à un. L'eau cesse enfin de couler."},
        {"La Cathédrale de l'Aube Cendrée", "Les cloches ont sonné pendant que les portes se fermaient.",
            "À l'aube, toute la ville s'était rassemblée pour la grande messe.",
            "Les cloches ont sonné une fois de trop : c'était le signal du massacre.",
            "Les vitraux ont gardé la couleur de cette aube-là.",
            "Les bancs sont renversés. Certains fidèles n'ont jamais quitté leur place.",
            "La foule a voulu fuir par ici. Les dalles rouges brûlent encore de cette aube-là.",
            "Devant l'autel, celui qui a fait sonner les cloches attend son dernier office.",
            "La cloche sonne une dernière fois, doucement. La cathédrale peut enfin se taire."}};

    /** Slow laments, {note 0-24, duration in ticks}. Note 0 = F#3 like a note block. */
    private static final int[][][] MELODIES = {
        {{15, 8}, {11, 8}, {10, 8}, {8, 16}, {10, 8}, {11, 8}, {13, 8}, {10, 16}, {8, 8}, {7, 8}, {8, 28}},
        {{8, 10}, {8, 10}, {11, 10}, {10, 20}, {8, 10}, {6, 10}, {3, 30}, {5, 10}, {6, 10}, {8, 34}},
        {{20, 12}, {15, 12}, {18, 12}, {13, 24}, {15, 12}, {11, 12}, {8, 40}},
        {{8, 16}, {11, 16}, {15, 16}, {13, 32}, {11, 16}, {10, 16}, {8, 48}}};

    public static String themeTitle(int theme) { return STORY[Math.floorMod(theme, STORY.length)][0]; }

    // ------------------------------------------------------------------ sound helpers

    private static SoundEvent s(SoundEvent event) { return event; }
    private static SoundEvent s(Holder<SoundEvent> holder) { return holder.value(); }

    private static float pitch(ServerLevel level, float base, float spread) { return base + level.random.nextFloat() * spread; }

    private static float note(int n) { return (float) Math.pow(2.0D, (n - 12) / 12.0D); }

    private static ServerPlayer anchor(ServerLevel level) {
        List<ServerPlayer> players = level.players().stream().filter(p -> !p.isSpectator()).toList();
        return players.isEmpty() ? null : players.get(level.random.nextInt(players.size()));
    }

    /** Plays a sound somewhere around a random player, between minR and maxR blocks away. */
    private static void around(ServerLevel level, SoundEvent sound, float volume, float pitch, double minR, double maxR) {
        ServerPlayer p = anchor(level);
        if (p == null) return;
        double a = level.random.nextDouble() * Math.PI * 2.0D;
        double r = minR + level.random.nextDouble() * (maxR - minR);
        level.playSound(null, p.getX() + Math.cos(a) * r, p.getY() + 1.0D + level.random.nextDouble() * 3.0D,
            p.getZ() + Math.sin(a) * r, sound, SoundSource.AMBIENT, volume, pitch);
    }

    private static void near(ServerLevel level, SoundEvent sound, float volume, float pitch) {
        for (ServerPlayer p : level.players())
            level.playSound(null, p.getX(), p.getY() + 1.0D, p.getZ(), sound, SoundSource.AMBIENT, volume, pitch);
    }

    private static void later(MinecraftServer server, int delay, Consumer<ServerLevel> action) {
        TASKS.add(new Task(server.getTickCount() + Math.max(0, delay), action));
    }

    // ------------------------------------------------------------------ ticking

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        DungeonArena.tickBuild(server);
        if (TASKS.isEmpty()) return;
        ServerLevel level = server.getLevel(CitizenDimensions.DUNGEON);
        if (level == null) { TASKS.clear(); return; }
        long now = server.getTickCount();
        List<Task> due = new ArrayList<>();
        TASKS.removeIf(task -> { if (task.at() <= now) { due.add(task); return true; } return false; });
        for (Task task : due) {
            try { task.action().accept(level); } catch (RuntimeException ignored) { /* never let a sound break the tick */ }
        }
    }

    @SubscribeEvent
    public static void onStopping(ServerStoppingEvent event) {
        reset();
        DungeonArena.cancelBuild();
    }

    public static void reset() {
        TASKS.clear();
        ANNOUNCED.clear();
        nextDrone = 0L;
        nextEcho = 0L;
        nextMelody = 0L;
        nextBossMusic = 0L;
        bossMusic = false;
    }

    /** Called once per second while an expedition is running. */
    public static void tickSecond(MinecraftServer server, DungeonSessionData session, ServerLevel level) {
        if (session.finished()) return;
        List<ServerPlayer> inside = new ArrayList<>();
        for (String uuid : session.livingParticipantIds()) {
            ServerPlayer player = DungeonService.online(server, uuid);
            if (player != null && player.serverLevel() == level) inside.add(player);
        }
        if (inside.isEmpty()) return;
        int theme = DungeonData.get(server).dungeonTheme();
        long now = server.getTickCount();
        for (ServerPlayer player : inside) {
            int room = DungeonArena.roomAt(player.blockPosition());
            if (room >= 0 && ANNOUNCED.add(room)) announce(server, level, theme, room);
        }
        if (nextDrone == 0L) {
            nextDrone = now + 100L;
            nextEcho = now + 20L * 50L;
            nextMelody = now + 20L * 30L;
        }
        if (now >= nextDrone) { drone(server, level, theme); nextDrone = now + 20L * (8 + level.random.nextInt(8)); }
        if (now >= nextEcho) { echo(server, level, theme); nextEcho = now + 20L * (35 + level.random.nextInt(40)); }
        if (now >= nextMelody && !bossMusic) { melody(server, theme); nextMelody = now + 20L * (80 + level.random.nextInt(50)); }
        if (bossMusic && now >= nextBossMusic) { playBossMusic(level); nextBossMusic = now + 20L * 75L; }
    }

    // ------------------------------------------------------------------ narration

    private static void title(ServerLevel level, String title, String subtitle, int stay) {
        for (ServerPlayer p : level.players()) {
            p.connection.send(new ClientboundSetTitlesAnimationPacket(15, stay, 25));
            p.connection.send(new ClientboundSetSubtitleTextPacket(Component.literal(subtitle)));
            p.connection.send(new ClientboundSetTitleTextPacket(Component.literal(title)));
        }
    }

    private static void say(ServerLevel level, String text) {
        for (ServerPlayer p : level.players()) p.sendSystemMessage(Component.literal(text));
    }

    private static void announce(MinecraftServer server, ServerLevel level, int theme, int room) {
        String[] story = STORY[Math.floorMod(theme, STORY.length)];
        if (room == 0) {
            title(level, "§6" + story[0], "§7§o" + story[1], 90);
            say(level, "§8§m          §r §6" + story[0] + " §8§m          ");
            later(server, 60, l -> say(l, "§7§o" + story[2]));
            later(server, 150, l -> say(l, "§7§o" + story[3]));
            later(server, 240, l -> say(l, "§7§o" + story[4]));
            massacre(server, theme, 70);
            return;
        }
        title(level, "§e" + DungeonArena.roomName(theme, room), "§7§o" + story[4 + room], 70);
        say(level, "§6✦ " + DungeonArena.roomName(theme, room) + " §7— §o" + story[4 + room]);
        if (room < 3) {
            later(server, 10, l -> { scream(l); scream(l); });
            later(server, 40, l -> sob(l));
        } else {
            for (int i = 0; i < 4; i++) later(server, i * 18, l -> near(l, s(SoundEvents.WARDEN_HEARTBEAT), 1.0F, 0.85F));
            later(server, 80, l -> near(l, s(SoundEvents.SCULK_SHRIEKER_SHRIEK), 0.6F, 0.6F));
            later(server, 100, l -> { bossMusic = true; nextBossMusic = server.getTickCount() + 20L * 75L; playBossMusic(l); });
        }
    }

    // ------------------------------------------------------------------ the echo of the massacre

    private static void scream(ServerLevel level) {
        switch (level.random.nextInt(7)) {
            case 0 -> around(level, s(SoundEvents.VILLAGER_HURT), 1.0F, pitch(level, 0.65F, 0.3F), 6, 14);
            case 1 -> around(level, s(SoundEvents.VILLAGER_DEATH), 1.0F, pitch(level, 0.7F, 0.2F), 8, 15);
            case 2 -> around(level, s(SoundEvents.FOX_SCREECH), 0.7F, pitch(level, 0.6F, 0.2F), 10, 16);
            case 3 -> around(level, s(SoundEvents.GOAT_SCREAMING_AMBIENT), 0.6F, pitch(level, 0.7F, 0.15F), 8, 15);
            case 4 -> around(level, s(SoundEvents.GHAST_SCREAM), 0.3F, pitch(level, 0.5F, 0.15F), 12, 16);
            case 5 -> around(level, s(SoundEvents.ZOMBIE_VILLAGER_HURT), 0.8F, pitch(level, 0.7F, 0.2F), 6, 14);
            default -> around(level, s(SoundEvents.PILLAGER_CELEBRATE), 0.5F, pitch(level, 0.55F, 0.1F), 10, 16);
        }
    }

    private static void sob(ServerLevel level) {
        around(level, s(SoundEvents.GHAST_AMBIENT), 0.4F, pitch(level, 0.9F, 0.25F), 5, 12);
        around(level, s(SoundEvents.VILLAGER_NO), 0.6F, pitch(level, 0.5F, 0.1F), 5, 12);
    }

    /** Someone runs past in the dark. */
    private static void footsteps(MinecraftServer server, int delay, int theme) {
        later(server, delay, level -> {
            ServerPlayer p = anchor(level);
            if (p == null) return;
            SoundEvent step = s(theme == DungeonArena.THEME_LIBRARY ? SoundEvents.WOOD_STEP : SoundEvents.STONE_STEP);
            double a = level.random.nextDouble() * Math.PI * 2.0D;
            double sx = p.getX() + Math.cos(a) * 9.0D, sz = p.getZ() + Math.sin(a) * 9.0D;
            double dx = -Math.sin(a) * 1.3D, dz = Math.cos(a) * 1.3D;
            for (int i = 0; i < 12; i++) {
                final int n = i;
                later(server, i * 4, l -> l.playSound(null, sx + dx * n, p.getY(), sz + dz * n, step, SoundSource.AMBIENT, 1.0F, 0.8F));
            }
            if (level.random.nextBoolean()) later(server, 50, l -> scream(l));
        });
    }

    /** The full scene: alarm, doors battered, screams, people fleeing, then the crying and silence. */
    private static void massacre(MinecraftServer server, int theme, int start) {
        switch (theme) {
            case DungeonArena.THEME_LIBRARY -> {
                for (int i = 0; i < 6; i++) later(server, start + i * 5, l -> around(l, s(SoundEvents.BOOK_PAGE_TURN), 1.0F, pitch(l, 0.7F, 0.5F), 2, 7));
                for (int i = 0; i < 3; i++) later(server, start + 20 + i * 25, l -> around(l, s(SoundEvents.FIRE_AMBIENT), 2.0F, pitch(l, 0.7F, 0.3F), 3, 8));
            }
            case DungeonArena.THEME_CASTLE -> {
                later(server, start, l -> around(l, s(SoundEvents.RAID_HORN), 0.5F, 0.75F, 12, 16));
                for (int i = 0; i < 8; i++) later(server, start + 30 + i * 5, l -> around(l,
                    s(l.random.nextBoolean() ? SoundEvents.PLAYER_ATTACK_SWEEP : SoundEvents.PLAYER_ATTACK_STRONG), 1.0F, pitch(l, 0.6F, 0.3F), 6, 12));
            }
            case DungeonArena.THEME_SANCTUARY -> {
                later(server, start, l -> around(l, s(SoundEvents.IRON_DOOR_CLOSE), 1.5F, 0.5F, 10, 14));
                later(server, start + 12, l -> around(l, s(SoundEvents.IRON_DOOR_CLOSE), 1.5F, 0.45F, 10, 14));
                later(server, start + 22, l -> around(l, s(SoundEvents.CHAIN_PLACE), 1.2F, 0.5F, 8, 12));
            }
            default -> {
                for (int i = 0; i < 4; i++) later(server, start + i * 28, l -> near(l, s(SoundEvents.BELL_BLOCK), 1.4F, 0.5F));
                later(server, start + 120, l -> near(l, s(SoundEvents.BELL_RESONATE), 1.0F, 0.6F));
            }
        }
        for (int i = 0; i < 3; i++) later(server, start + 50 + i * 12, l -> around(l, s(SoundEvents.ZOMBIE_ATTACK_WOODEN_DOOR), 1.0F, 0.7F, 8, 13));
        later(server, start + 88, l -> around(l, s(SoundEvents.ZOMBIE_BREAK_WOODEN_DOOR), 1.0F, 0.8F, 8, 13));
        for (int i = 0; i < 8; i++) later(server, start + 95 + i * 9, DungeonAmbience::scream);
        footsteps(server, start + 105, theme);
        footsteps(server, start + 140, theme);
        later(server, start + 190, DungeonAmbience::sob);
        later(server, start + 215, DungeonAmbience::sob);
        later(server, start + 245, DungeonAmbience::sob);
        for (int i = 0; i < 3; i++) later(server, start + 290 + i * 18, l -> near(l, s(SoundEvents.WARDEN_HEARTBEAT), 0.9F, 0.9F));
    }

    private static void drone(MinecraftServer server, ServerLevel level, int theme) {
        int pick = level.random.nextInt(4);
        if (pick == 0) { around(level, s(SoundEvents.AMBIENT_CAVE), 0.9F, pitch(level, 0.7F, 0.3F), 4, 10); return; }
        if (pick == 1) { around(level, s(SoundEvents.AMBIENT_SOUL_SAND_VALLEY_MOOD), 0.8F, pitch(level, 0.6F, 0.3F), 4, 10); return; }
        switch (theme) {
            case DungeonArena.THEME_LIBRARY -> {
                around(level, s(SoundEvents.FIRE_AMBIENT), 1.5F, pitch(level, 0.7F, 0.3F), 3, 9);
                later(server, 15, l -> around(l, s(SoundEvents.BOOK_PAGE_TURN), 0.9F, pitch(l, 0.6F, 0.4F), 3, 9));
            }
            case DungeonArena.THEME_CASTLE -> around(level,
                s(level.random.nextBoolean() ? SoundEvents.CHAIN_PLACE : SoundEvents.WOODEN_DOOR_CLOSE), 1.0F, pitch(level, 0.45F, 0.2F), 6, 12);
            case DungeonArena.THEME_SANCTUARY -> {
                for (int i = 0; i < 3; i++) later(server, i * 9, l -> around(l, s(SoundEvents.POINTED_DRIPSTONE_DRIP_WATER), 1.0F, pitch(l, 0.8F, 0.4F), 2, 8));
                around(level, s(SoundEvents.WATER_AMBIENT), 0.6F, 0.6F, 4, 10);
            }
            default -> {
                if (level.random.nextBoolean()) around(level, s(SoundEvents.BELL_RESONATE), 0.6F, 0.6F, 6, 12);
                else around(level, s(SoundEvents.CANDLE_EXTINGUISH), 1.0F, pitch(level, 0.6F, 0.3F), 2, 6);
            }
        }
    }

    private static void echo(MinecraftServer server, ServerLevel level, int theme) {
        switch (level.random.nextInt(6)) {
            case 0, 1 -> { scream(level); later(server, 6 + level.random.nextInt(10), DungeonAmbience::scream); }
            case 2 -> { sob(level); later(server, 30, DungeonAmbience::sob); }
            case 3 -> footsteps(server, 0, theme);
            case 4 -> {
                around(level, s(SoundEvents.AMBIENT_SOUL_SAND_VALLEY_ADDITIONS), 1.0F, pitch(level, 0.6F, 0.2F), 3, 8);
                later(server, 25, l -> around(l, s(SoundEvents.AMBIENT_SOUL_SAND_VALLEY_ADDITIONS), 1.0F, pitch(l, 0.6F, 0.2F), 3, 8));
            }
            default -> {
                for (int i = 0; i < 3; i++) later(server, i * 10, l -> around(l, s(SoundEvents.ZOMBIE_ATTACK_WOODEN_DOOR), 0.6F, 0.6F, 10, 15));
                later(server, 45, DungeonAmbience::sob);
            }
        }
    }

    private static void melody(MinecraftServer server, int theme) {
        int t = Math.floorMod(theme, MELODIES.length);
        SoundEvent instrument = switch (t) {
            case DungeonArena.THEME_LIBRARY -> s(SoundEvents.NOTE_BLOCK_HARP);
            case DungeonArena.THEME_CASTLE -> s(SoundEvents.NOTE_BLOCK_FLUTE);
            case DungeonArena.THEME_SANCTUARY -> s(SoundEvents.NOTE_BLOCK_CHIME);
            default -> s(SoundEvents.NOTE_BLOCK_BELL);
        };
        SoundEvent bass = s(SoundEvents.NOTE_BLOCK_BASS);
        int delay = 0;
        int index = 0;
        for (int[] step : MELODIES[t]) {
            final float pitch = note(step[0]);
            final boolean beat = index % 4 == 0;
            later(server, delay, l -> {
                near(l, instrument, 0.55F, pitch);
                if (beat) near(l, bass, 0.5F, note(8));
            });
            delay += step[1];
            index++;
        }
    }

    private static void playBossMusic(ServerLevel level) {
        BlockPos c = DungeonArena.waveCenter(3);
        level.playSound(null, c.getX() + 0.5D, c.getY() + 6.0D, c.getZ() + 0.5D, s(SoundEvents.MUSIC_DISC_11), SoundSource.RECORDS, 4.0F, 1.0F);
    }

    private static void stopMusic(ServerLevel level) {
        bossMusic = false;
        ClientboundStopSoundPacket stop = new ClientboundStopSoundPacket(s(SoundEvents.MUSIC_DISC_11).getLocation(), SoundSource.RECORDS);
        for (ServerPlayer p : level.players()) p.connection.send(stop);
    }

    // ------------------------------------------------------------------ hooks used by the dungeon logic

    public static void onWaveStart(MinecraftServer server, ServerLevel level, int wave) {
        near(level, s(SoundEvents.EVOKER_PREPARE_SUMMON), 1.0F, 0.7F);
        later(server, 8, DungeonAmbience::scream);
        if (wave == 3) later(server, 20, l -> near(l, s(SoundEvents.WITHER_AMBIENT), 0.6F, 0.5F));
    }

    public static void onDoorOpened(MinecraftServer server, ServerLevel level, BlockPos door) {
        if (door == null) return;
        level.playSound(null, door, s(SoundEvents.PISTON_EXTEND), SoundSource.BLOCKS, 1.5F, 0.5F);
        for (int i = 0; i < 4; i++) later(server, 4 + i * 6, l -> l.playSound(null, door, s(SoundEvents.CHAIN_PLACE), SoundSource.BLOCKS, 1.2F, 0.5F));
        say(level, "§7§oLa herse grince et se soulève lentement... le chemin est ouvert.");
    }

    public static void onVictory(MinecraftServer server, ServerLevel level) {
        int theme = DungeonData.get(server).dungeonTheme();
        stopMusic(level);
        TASKS.clear();
        String epilogue = STORY[Math.floorMod(theme, STORY.length)][8];
        title(level, "§6Le silence revient", "§7§o" + epilogue, 100);
        say(level, "§7§o" + epilogue);
        int[] notes = {8, 12, 15, 20};
        for (int i = 0; i < notes.length; i++) {
            final float p = note(notes[i]);
            later(server, i * 6, l -> near(l, s(SoundEvents.NOTE_BLOCK_CHIME), 0.8F, p));
        }
        later(server, 30, l -> near(l, s(SoundEvents.BELL_BLOCK), 0.8F, 0.8F));
    }

    public static void onDefeat(MinecraftServer server, ServerLevel level) {
        stopMusic(level);
        TASKS.clear();
        title(level, "§4Le massacre continue...", "§7§oVos noms rejoignent ceux des disparus.", 80);
        around(level, s(SoundEvents.GHAST_SCREAM), 0.5F, 0.5F, 8, 12);
        later(server, 20, DungeonAmbience::sob);
    }

    /** Called right before the players are brought back to the surface. */
    public static void onSessionEnd(ServerLevel level) {
        if (level != null) stopMusic(level);
        reset();
    }
}
