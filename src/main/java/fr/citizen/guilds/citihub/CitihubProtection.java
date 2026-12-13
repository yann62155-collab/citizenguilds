package fr.citizen.guilds.citihub;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import fr.citizen.guilds.CitizenGuilds;
import fr.citizen.guilds.GuildSavedData;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.BossEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Protection de la zone autour de chaque base de guilde et pillage avec le Citizen Pilleur.
 * Dans la zone, seuls les membres de la guilde (et les admins OP) peuvent casser, poser ou utiliser des blocs.
 * Un joueur d'une autre guilde pose un Citizen Pilleur a cote du Citihub : apres le compte a rebours,
 * la protection est corrompue pendant un temps reglable, puis se restaure d'elle-meme.
 */
@EventBusSubscriber(modid = CitizenGuilds.MOD_ID)
public final class CitihubProtection {
    private static final Map<String, ServerBossEvent> BARS = new HashMap<>();
    private static int tickCounter;

    private CitihubProtection() { }

    private static long now(MinecraftServer server) { return server.overworld().getGameTime(); }

    private static boolean bypass(MinecraftServer server, CitihubClaims.Claim c, ServerPlayer p) {
        return p.hasPermissions(2) || CitihubClaims.isMember(server, c, p);
    }

    /** Zone protegee qui bloque ce joueur a cette position, sinon null. */
    private static CitihubClaims.Claim blocking(Level level, BlockPos pos, Player player) {
        if (!(level instanceof ServerLevel sl) || !(player instanceof ServerPlayer p)) return null;
        MinecraftServer server = sl.getServer();
        CitihubClaims.Claim c = CitihubClaims.get(server).protectingAt(sl, pos, now(server));
        if (c == null || bypass(server, c, p)) return null;
        return c;
    }

    private static void deny(Player p, CitihubClaims.Claim c) {
        p.displayClientMessage(Component.literal("Zone protégée de la guilde " + c.guildName + ".").withStyle(ChatFormatting.RED), true);
    }

    // ================================================================== protection

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onBreak(BlockEvent.BreakEvent e) {
        if (e.getState().is(CitihubRegistry.PILLEUR.get())) return; // tout le monde peut casser un pilleur pour defendre
        if (!(e.getLevel() instanceof Level level)) return;
        CitihubClaims.Claim c = blocking(level, e.getPos(), e.getPlayer());
        if (c == null) return;
        e.setCanceled(true);
        deny(e.getPlayer(), c);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onPlace(BlockEvent.EntityPlaceEvent e) {
        if (!(e.getLevel() instanceof ServerLevel level) || !(e.getEntity() instanceof ServerPlayer p)) return;
        if (e.getPlacedBlock().is(CitihubRegistry.PILLEUR.get())) {
            String error = startRaid(level, e.getPos(), p);
            if (error != null) {
                e.setCanceled(true);
                p.displayClientMessage(Component.literal(error).withStyle(ChatFormatting.RED), false);
            }
            return;
        }
        CitihubClaims.Claim c = blocking(level, e.getPos(), p);
        if (c == null) return;
        e.setCanceled(true);
        deny(p, c);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock e) {
        if (e.getLevel().isClientSide()) return;
        if (e.getItemStack().is(CitihubRegistry.PILLEUR_ITEM.get())) return;
        var state = e.getLevel().getBlockState(e.getPos());
        if (state.is(CitihubRegistry.CITIHUB.get()) || state.is(CitihubRegistry.PILLEUR.get())) return;
        CitihubClaims.Claim c = blocking(e.getLevel(), e.getPos(), e.getEntity());
        if (c == null) return;
        e.setCanceled(true);
        deny(e.getEntity(), c);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onRightClickItem(PlayerInteractEvent.RightClickItem e) {
        if (e.getLevel().isClientSide() || !(e.getItemStack().getItem() instanceof BucketItem)) return;
        CitihubClaims.Claim c = blocking(e.getLevel(), e.getEntity().blockPosition(), e.getEntity());
        if (c == null) return;
        e.setCanceled(true);
        deny(e.getEntity(), c);
    }

    private static boolean protectedEntity(Entity target) {
        return !(target instanceof LivingEntity) || target instanceof ArmorStand;
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onAttackEntity(AttackEntityEvent e) {
        if (!protectedEntity(e.getTarget())) return;
        CitihubClaims.Claim c = blocking(e.getEntity().level(), e.getTarget().blockPosition(), e.getEntity());
        if (c == null) return;
        e.setCanceled(true);
        deny(e.getEntity(), c);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onInteractEntity(PlayerInteractEvent.EntityInteract e) {
        if (e.getLevel().isClientSide() || !protectedEntity(e.getTarget())) return;
        CitihubClaims.Claim c = blocking(e.getLevel(), e.getTarget().blockPosition(), e.getEntity());
        if (c == null) return;
        e.setCanceled(true);
        deny(e.getEntity(), c);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onInteractEntitySpecific(PlayerInteractEvent.EntityInteractSpecific e) {
        if (e.getLevel().isClientSide() || !protectedEntity(e.getTarget())) return;
        CitihubClaims.Claim c = blocking(e.getLevel(), e.getTarget().blockPosition(), e.getEntity());
        if (c == null) return;
        e.setCanceled(true);
        deny(e.getEntity(), c);
    }

    @SubscribeEvent
    public static void onExplosion(ExplosionEvent.Detonate e) {
        if (!(e.getLevel() instanceof ServerLevel level)) return;
        CitihubClaims claims = CitihubClaims.get(level.getServer());
        long now = now(level.getServer());
        e.getAffectedBlocks().removeIf(pos -> claims.protectingAt(level, pos, now) != null);
    }

    // ================================================================== pillage

    /** @return message d'erreur, ou null si le pillage commence. */
    static String startRaid(ServerLevel level, BlockPos pilleur, ServerPlayer raider) {
        MinecraftServer server = level.getServer();
        CitihubClaims claims = CitihubClaims.get(server);
        CitihubClaims.Claim target = null;
        for (BlockPos p : BlockPos.betweenClosed(pilleur.offset(-2, -2, -2), pilleur.offset(2, 2, 2))) {
            if (!level.getBlockState(p).is(CitihubRegistry.CITIHUB.get())) continue;
            target = claims.at(level, p);
            if (target != null) break;
        }
        if (target == null) return "Le Citizen Pilleur doit être posé juste à côté du Citihub d'une guilde.";
        if (CitihubClaims.isMember(server, target, raider)) return "Vous ne pouvez pas piller votre propre guilde.";
        long now = now(server);
        if (target.raid) return "Un pillage est déjà en cours sur cette base.";
        if (target.corrupted(now)) return "La protection de cette base est déjà corrompue : servez-vous !";
        if (target.cooldownUntil > now)
            return "Cette base a été pillée récemment. Sa protection résiste encore " + CitihubClaims.minutes(target.cooldownUntil - now) + " min.";
        target.raid = true;
        target.raidPos = pilleur.immutable();
        target.raidStart = now;
        target.raiderUuid = raider.getUUID().toString();
        target.raiderName = raider.getGameProfile().getName();
        claims.changed();
        GuildSavedData.Guild g = GuildSavedData.get(server).guild(target.guildId);
        if (g != null) { g.log(target.raiderName + " a posé un Citizen Pilleur contre la base !"); GuildSavedData.get(server).setDirty(); }
        int secs = claims.raidSeconds();
        String duration = secs >= 60 ? (secs / 60) + " min" + (secs % 60 > 0 ? " " + secs % 60 + " s" : "") : secs + " s";
        notifyMembers(server, target, Component.literal("⚠ [Guilde] Votre base est attaquée ! Un Citizen Pilleur corrompt la protection près du Citihub ("
            + target.hub.getX() + " " + target.hub.getY() + " " + target.hub.getZ() + "). Détruisez-le avant " + duration + " !").withStyle(ChatFormatting.RED));
        raider.displayClientMessage(Component.literal("Corruption lancée contre " + target.guildName + " : tenez " + duration
            + " sans que le pilleur soit détruit.").withStyle(ChatFormatting.GOLD), false);
        level.playSound(null, pilleur, SoundEvents.WITHER_SPAWN, SoundSource.BLOCKS, 0.6F, 1.4F);
        return null;
    }

    private static void notifyMembers(MinecraftServer server, CitihubClaims.Claim c, Component msg) {
        GuildSavedData.Guild g = GuildSavedData.get(server).guild(c.guildId);
        if (g == null) return;
        for (ServerPlayer p : server.getPlayerList().getPlayers())
            if (g.members.containsKey(p.getUUID().toString())) p.sendSystemMessage(msg);
    }

    private static ServerPlayer online(MinecraftServer server, String uuid) {
        try { return uuid.isBlank() ? null : server.getPlayerList().getPlayer(UUID.fromString(uuid)); }
        catch (IllegalArgumentException e) { return null; }
    }

    private static ServerLevel levelOf(MinecraftServer server, String dim) {
        ResourceLocation id = ResourceLocation.tryParse(dim);
        return id == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post e) {
        if (++tickCounter < 20) return;
        tickCounter = 0;
        MinecraftServer server = e.getServer();
        CitihubClaims claims = CitihubClaims.get(server);
        long now = now(server);
        Set<String> activeBars = new HashSet<>();
        GuildSavedData guilds = GuildSavedData.get(server);
        for (CitihubClaims.Claim c : claims.all()) {
            if (guilds.guild(c.guildId) == null) { claims.removeClaim(c); continue; } // guilde dissoute : zone libre
            if (c.raid) {
                if (tickRaid(server, claims, c, now)) activeBars.add(c.key());
            } else if (c.corruptedUntil > 0 && !c.corrupted(now)) {
                c.corruptedUntil = 0;
                c.cooldownUntil = now + claims.cooldownMinutes() * 1200L;
                claims.changed();
                notifyMembers(server, c, Component.literal("[Guilde] La protection de votre base est restaurée.").withStyle(ChatFormatting.GREEN));
            }
        }
        BARS.entrySet().removeIf(entry -> {
            if (activeBars.contains(entry.getKey())) return false;
            entry.getValue().removeAllPlayers();
            return true;
        });
    }

    /** @return true si le pillage continue (barre de progression a garder). */
    private static boolean tickRaid(MinecraftServer server, CitihubClaims claims, CitihubClaims.Claim c, long now) {
        ServerLevel level = levelOf(server, c.dim);
        if (level == null) { cancelRaid(server, claims, c, null); return false; }
        if (level.hasChunkAt(c.raidPos) && !level.getBlockState(c.raidPos).is(CitihubRegistry.PILLEUR.get())) {
            cancelRaid(server, claims, c, "Le Citizen Pilleur a été détruit : la base de " + c.guildName + " a résisté au pillage !");
            return false;
        }
        long total = claims.raidSeconds() * 20L;
        long elapsed = now - c.raidStart;
        if (elapsed >= total) {
            corrupt(server, level, claims, c, now);
            return false;
        }
        long left = (total - elapsed) / 20;
        ServerBossEvent bar = BARS.computeIfAbsent(c.key(), k -> new ServerBossEvent(Component.empty(),
            BossEvent.BossBarColor.PURPLE, BossEvent.BossBarOverlay.NOTCHED_10));
        bar.setName(Component.literal("Corruption de la protection — " + c.guildName + " — " + left / 60 + ":" + String.format("%02d", left % 60)));
        bar.setProgress(Math.min(1.0F, elapsed / (float) total));
        GuildSavedData.Guild g = GuildSavedData.get(server).guild(c.guildId);
        Set<ServerPlayer> viewers = new HashSet<>();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            boolean member = g != null && g.members.containsKey(p.getUUID().toString());
            boolean near = p.serverLevel() == level && p.distanceToSqr(c.hub.getCenter()) < 96 * 96;
            if (member || near) viewers.add(p);
        }
        for (ServerPlayer p : List.copyOf(bar.getPlayers())) if (!viewers.contains(p)) bar.removePlayer(p);
        for (ServerPlayer p : viewers) bar.addPlayer(p);
        if (level.hasChunkAt(c.raidPos)) {
            level.sendParticles(ParticleTypes.WITCH, c.raidPos.getX() + 0.5, c.raidPos.getY() + 1.1, c.raidPos.getZ() + 0.5, 12, 0.4, 0.3, 0.4, 0.02);
            level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, c.hub.getX() + 0.5, c.hub.getY() + 1.0, c.hub.getZ() + 0.5, 4, 0.3, 0.3, 0.3, 0.01);
            if (left % 10 == 0) level.playSound(null, c.raidPos, SoundEvents.BEACON_AMBIENT, SoundSource.BLOCKS, 1.5F, 0.6F);
        }
        return true;
    }

    private static void cancelRaid(MinecraftServer server, CitihubClaims claims, CitihubClaims.Claim c, String message) {
        ServerPlayer raider = online(server, c.raiderUuid);
        c.raid = false;
        c.raiderUuid = "";
        claims.changed();
        if (message == null) return;
        notifyMembers(server, c, Component.literal("[Guilde] " + message).withStyle(ChatFormatting.GREEN));
        if (raider != null) raider.sendSystemMessage(Component.literal(message).withStyle(ChatFormatting.RED));
    }

    private static void corrupt(MinecraftServer server, ServerLevel level, CitihubClaims claims, CitihubClaims.Claim c, long now) {
        c.raid = false;
        c.corruptedUntil = now + claims.corruptionMinutes() * 1200L;
        ServerPlayer raider = online(server, c.raiderUuid);
        c.raiderUuid = "";
        claims.changed();
        level.removeBlock(c.raidPos, false);
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, c.hub.getX() + 0.5, c.hub.getY() + 1, c.hub.getZ() + 0.5, 120, 2, 1.5, 2, 0.1);
        level.playSound(null, c.hub, SoundEvents.GLASS_BREAK, SoundSource.BLOCKS, 2.0F, 0.5F);
        level.playSound(null, c.hub, SoundEvents.ELDER_GUARDIAN_CURSE, SoundSource.BLOCKS, 1.0F, 0.8F);
        GuildSavedData.Guild g = GuildSavedData.get(server).guild(c.guildId);
        if (g != null) { g.log("La protection de la base a été corrompue par " + c.raiderName + "."); GuildSavedData.get(server).setDirty(); }
        notifyMembers(server, c, Component.literal("✖ [Guilde] La protection de votre base est corrompue pendant "
            + claims.corruptionMinutes() + " min : elle peut être pillée !").withStyle(ChatFormatting.DARK_RED));
        if (raider != null)
            raider.sendSystemMessage(Component.literal("La protection de " + c.guildName + " est corrompue pendant "
                + claims.corruptionMinutes() + " min. Pillez !").withStyle(ChatFormatting.GOLD));
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent e) {
        if (e.getEntity() instanceof ServerPlayer p) for (ServerBossEvent bar : BARS.values()) bar.removePlayer(p);
    }

    @SubscribeEvent
    public static void onStopped(ServerStoppedEvent e) {
        for (ServerBossEvent bar : BARS.values()) bar.removeAllPlayers();
        BARS.clear();
    }

    /** Remet la protection d'une guilde en etat (admin). */
    static boolean restore(MinecraftServer server, String guildName) {
        GuildSavedData.Guild g = GuildSavedData.get(server).allGuilds().stream()
            .filter(x -> x.name.equalsIgnoreCase(guildName)).findFirst().orElse(null);
        if (g == null) return false;
        CitihubClaims claims = CitihubClaims.get(server);
        CitihubClaims.Claim c = claims.ofGuild(g.id);
        if (c == null) return false;
        if (c.raid) {
            ServerLevel level = levelOf(server, c.dim);
            if (level != null && level.getBlockState(c.raidPos).is(CitihubRegistry.PILLEUR.get())) level.removeBlock(c.raidPos, false);
        }
        c.raid = false;
        c.raiderUuid = "";
        c.corruptedUntil = 0;
        c.cooldownUntil = 0;
        claims.changed();
        return true;
    }

    // ================================================================== commandes

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("guild").then(Commands.literal("pillage")
            .then(Commands.literal("info").executes(c -> {
                MinecraftServer server = c.getSource().getServer();
                CitihubClaims claims = CitihubClaims.get(server);
                send(c.getSource(), "Zone : " + claims.radius() + " blocs | Corruption : " + claims.raidSeconds() + " s | Protection coupée : "
                    + claims.corruptionMinutes() + " min | Délai entre deux pillages : " + claims.cooldownMinutes() + " min");
                if (c.getSource().getEntity() instanceof ServerPlayer p) {
                    GuildSavedData.Guild g = GuildSavedData.get(server).guildOf(p);
                    if (g != null) send(c.getSource(), "Ta base : " + claims.status(claims.ofGuild(g.id), now(server)));
                }
                return 1;
            }))
            .then(Commands.literal("zone").requires(s -> s.hasPermission(2))
                .then(Commands.argument("blocs", IntegerArgumentType.integer(0, 64)).executes(c -> {
                    CitihubClaims.get(c.getSource().getServer()).setRadius(IntegerArgumentType.getInteger(c, "blocs"));
                    send(c.getSource(), "Zone protégée : " + IntegerArgumentType.getInteger(c, "blocs") + " blocs autour des bases.");
                    return 1;
                })))
            .then(Commands.literal("timer").requires(s -> s.hasPermission(2))
                .then(Commands.argument("secondes", IntegerArgumentType.integer(30, 1800)).executes(c -> {
                    CitihubClaims.get(c.getSource().getServer()).setRaidSeconds(IntegerArgumentType.getInteger(c, "secondes"));
                    send(c.getSource(), "Temps de corruption : " + IntegerArgumentType.getInteger(c, "secondes") + " s.");
                    return 1;
                })))
            .then(Commands.literal("duree").requires(s -> s.hasPermission(2))
                .then(Commands.argument("minutes", IntegerArgumentType.integer(1, 1440)).executes(c -> {
                    CitihubClaims.get(c.getSource().getServer()).setCorruptionMinutes(IntegerArgumentType.getInteger(c, "minutes"));
                    send(c.getSource(), "Protection coupée pendant " + IntegerArgumentType.getInteger(c, "minutes") + " min après un pillage réussi.");
                    return 1;
                })))
            .then(Commands.literal("delai").requires(s -> s.hasPermission(2))
                .then(Commands.argument("minutes", IntegerArgumentType.integer(0, 10080)).executes(c -> {
                    CitihubClaims.get(c.getSource().getServer()).setCooldownMinutes(IntegerArgumentType.getInteger(c, "minutes"));
                    send(c.getSource(), "Délai avant un nouveau pillage de la même base : " + IntegerArgumentType.getInteger(c, "minutes") + " min.");
                    return 1;
                })))
            .then(Commands.literal("restaurer").requires(s -> s.hasPermission(2))
                .then(Commands.argument("guilde", StringArgumentType.greedyString()).executes(c -> {
                    String name = StringArgumentType.getString(c, "guilde");
                    boolean ok = restore(c.getSource().getServer(), name);
                    send(c.getSource(), ok ? "Protection de " + name + " restaurée." : "Guilde ou base introuvable.");
                    return ok ? 1 : 0;
                })))));
    }

    private static void send(CommandSourceStack s, String msg) {
        s.sendSuccess(() -> Component.literal("§6[Pillage] §f" + msg), false);
    }
}
