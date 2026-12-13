package fr.citizen.guilds.citihub;

import fr.citizen.guilds.GuildSavedData;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * Zones protegees des bases de guilde (une par Citihub) et etat des pillages.
 * La zone = emprise de la base + {@code radius} blocs autour, sur toute la hauteur du monde.
 */
public final class CitihubClaims extends SavedData {
    private static final String DATA_NAME = "citizenguilds_claims";

    public static final class Claim {
        public String dim = "";
        public BlockPos hub = BlockPos.ZERO;
        public String guildId = "";
        public String guildName = "";
        /** Emprise de la base (sans la marge). */
        public int minX, minZ, maxX, maxZ;
        public long corruptedUntil;
        public long cooldownUntil;
        public boolean raid;
        public BlockPos raidPos = BlockPos.ZERO;
        public long raidStart;
        public String raiderUuid = "";
        public String raiderName = "";

        String key() { return key(dim, hub); }

        static String key(String dim, BlockPos pos) { return dim + ";" + pos.getX() + ";" + pos.getY() + ";" + pos.getZ(); }

        public boolean contains(int radius, int x, int z) {
            return x >= minX - radius && x <= maxX + radius && z >= minZ - radius && z <= maxZ + radius;
        }

        public boolean corrupted(long now) { return corruptedUntil > now; }

        CompoundTag save() {
            CompoundTag t = new CompoundTag();
            t.putString("dim", dim);
            t.putLong("hub", hub.asLong());
            t.putString("guild", guildId);
            t.putString("guildName", guildName);
            t.putIntArray("box", new int[]{minX, minZ, maxX, maxZ});
            t.putLong("corruptedUntil", corruptedUntil);
            t.putLong("cooldownUntil", cooldownUntil);
            t.putBoolean("raid", raid);
            t.putLong("raidPos", raidPos.asLong());
            t.putLong("raidStart", raidStart);
            t.putString("raider", raiderUuid);
            t.putString("raiderName", raiderName);
            return t;
        }

        static Claim load(CompoundTag t) {
            Claim c = new Claim();
            c.dim = t.getString("dim");
            c.hub = BlockPos.of(t.getLong("hub"));
            c.guildId = t.getString("guild");
            c.guildName = t.getString("guildName");
            int[] b = t.getIntArray("box");
            if (b.length == 4) { c.minX = b[0]; c.minZ = b[1]; c.maxX = b[2]; c.maxZ = b[3]; }
            c.corruptedUntil = t.getLong("corruptedUntil");
            c.cooldownUntil = t.getLong("cooldownUntil");
            c.raid = t.getBoolean("raid");
            c.raidPos = BlockPos.of(t.getLong("raidPos"));
            c.raidStart = t.getLong("raidStart");
            c.raiderUuid = t.getString("raider");
            c.raiderName = t.getString("raiderName");
            return c;
        }
    }

    private final Map<String, Claim> claims = new LinkedHashMap<>();
    /** Marge autour de la base, en blocs. */
    private int radius = 10;
    /** Duree de la corruption apres pose du Citizen Pilleur, en secondes. */
    private int raidSeconds = 120;
    /** Duree pendant laquelle la protection reste corrompue, en minutes. */
    private int corruptionMinutes = 30;
    /** Delai avant de pouvoir piller de nouveau la meme base, en minutes. */
    private int cooldownMinutes = 120;

    public static CitihubClaims get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
            new SavedData.Factory<>(CitihubClaims::new, CitihubClaims::load), DATA_NAME);
    }

    public static CitihubClaims load(CompoundTag tag, HolderLookup.Provider registries) {
        CitihubClaims data = new CitihubClaims();
        if (tag.contains("radius")) data.radius = tag.getInt("radius");
        if (tag.contains("raidSeconds")) data.raidSeconds = tag.getInt("raidSeconds");
        if (tag.contains("corruptionMinutes")) data.corruptionMinutes = tag.getInt("corruptionMinutes");
        if (tag.contains("cooldownMinutes")) data.cooldownMinutes = tag.getInt("cooldownMinutes");
        ListTag list = tag.getList("claims", CompoundTag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            Claim c = Claim.load(list.getCompound(i));
            data.claims.put(c.key(), c);
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putInt("radius", radius);
        tag.putInt("raidSeconds", raidSeconds);
        tag.putInt("corruptionMinutes", corruptionMinutes);
        tag.putInt("cooldownMinutes", cooldownMinutes);
        ListTag list = new ListTag();
        for (Claim c : claims.values()) list.add(c.save());
        tag.put("claims", list);
        return tag;
    }

    // ------------------------------------------------------------------ reglages

    public int radius() { return radius; }
    public int raidSeconds() { return raidSeconds; }
    public int corruptionMinutes() { return corruptionMinutes; }
    public int cooldownMinutes() { return cooldownMinutes; }
    public void setRadius(int v) { radius = Math.max(0, Math.min(64, v)); setDirty(); }
    public void setRaidSeconds(int v) { raidSeconds = Math.max(30, Math.min(1800, v)); setDirty(); }
    public void setCorruptionMinutes(int v) { corruptionMinutes = Math.max(1, Math.min(1440, v)); setDirty(); }
    public void setCooldownMinutes(int v) { cooldownMinutes = Math.max(0, Math.min(10080, v)); setDirty(); }

    // ------------------------------------------------------------------ zones

    public static String dim(Level level) { return level.dimension().location().toString(); }

    public void upsert(Level level, BlockPos hub, String guildId, String guildName, int minX, int minZ, int maxX, int maxZ) {
        String key = Claim.key(dim(level), hub);
        Claim c = claims.get(key);
        if (c == null) {
            c = new Claim();
            c.dim = dim(level);
            c.hub = hub.immutable();
            claims.put(key, c);
        } else if (c.guildId.equals(guildId) && c.guildName.equals(guildName)
            && c.minX == minX && c.minZ == minZ && c.maxX == maxX && c.maxZ == maxZ) {
            return;
        }
        c.guildId = guildId;
        c.guildName = guildName;
        c.minX = minX; c.minZ = minZ; c.maxX = maxX; c.maxZ = maxZ;
        setDirty();
    }

    public Claim remove(Level level, BlockPos hub) {
        Claim c = claims.remove(Claim.key(dim(level), hub));
        if (c != null) setDirty();
        return c;
    }

    public void removeClaim(Claim c) { if (claims.remove(c.key()) != null) setDirty(); }

    public Claim at(Level level, BlockPos hub) { return claims.get(Claim.key(dim(level), hub)); }

    public List<Claim> all() { return new ArrayList<>(claims.values()); }

    /** Zone qui couvre cette position, protegee ou non. */
    public Claim claimAt(Level level, BlockPos pos) {
        String d = dim(level);
        for (Claim c : claims.values())
            if (c.dim.equals(d) && c.contains(radius, pos.getX(), pos.getZ())) return c;
        return null;
    }

    /** Zone dont la protection est active a cette position (null si libre ou corrompue). */
    public Claim protectingAt(Level level, BlockPos pos, long now) {
        String d = dim(level);
        for (Claim c : claims.values())
            if (c.dim.equals(d) && !c.corrupted(now) && c.contains(radius, pos.getX(), pos.getZ())) return c;
        return null;
    }

    public Claim ofGuild(String guildId) {
        for (Claim c : claims.values()) if (c.guildId.equals(guildId)) return c;
        return null;
    }

    public void changed() { setDirty(); }

    public static boolean isMember(MinecraftServer server, Claim c, ServerPlayer p) {
        GuildSavedData.Guild g = GuildSavedData.get(server).guild(c.guildId);
        return g != null && g.members.containsKey(p.getUUID().toString());
    }

    /** Texte d'etat lisible pour les menus. */
    public String status(Claim c, long now) {
        if (c == null) return "Aucune zone protégée (pas de Citihub posé).";
        if (c.raid) {
            long left = Math.max(0, raidSeconds - (now - c.raidStart) / 20);
            return "⚠ Pillage en cours par " + c.raiderName + " : corruption dans " + left / 60 + ":" + String.format("%02d", left % 60);
        }
        if (c.corrupted(now)) return "✖ Protection corrompue encore " + minutes(c.corruptedUntil - now) + " min : la base peut être pillée.";
        if (c.cooldownUntil > now) return "✔ Protégée (" + radius + " blocs autour). Pillage impossible encore " + minutes(c.cooldownUntil - now) + " min.";
        return "✔ Protégée : " + radius + " blocs autour de la base.";
    }

    static long minutes(long ticks) { return (ticks + 1199) / 1200; }
}
