package fr.citizen.guilds;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Menu <-> server link. Every menu button is a direct server action, the answer is a fresh snapshot. */
@EventBusSubscriber(modid = CitizenGuilds.MOD_ID, bus = EventBusSubscriber.Bus.MOD)
public final class GuildNetwork {
    private GuildNetwork() {}

    public record Request(String action, String arg) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(CitizenGuilds.MOD_ID, "guild_action"));
        public static final StreamCodec<ByteBuf, Request> CODEC = StreamCodec.composite(
            ByteBufCodecs.stringUtf8(64), Request::action,
            ByteBufCodecs.stringUtf8(256), Request::arg,
            Request::new);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record Snapshot(String json) implements CustomPacketPayload {
        public static final Type<Snapshot> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(CitizenGuilds.MOD_ID, "guild_state"));
        public static final StreamCodec<ByteBuf, Snapshot> CODEC = StreamCodec.composite(
            ByteBufCodecs.stringUtf8(262144), Snapshot::json, Snapshot::new);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    @SubscribeEvent
    public static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("2");
        registrar.playToServer(Request.TYPE, Request.CODEC, GuildNetwork::handleRequest);
        registrar.playToClient(Snapshot.TYPE, Snapshot.CODEC, GuildNetwork::handleSnapshot);
        registrar.playToClient(RiftSkyStatePayload.TYPE, RiftSkyStatePayload.CODEC,
            (payload, context) -> context.enqueueWork(() -> {
                if (net.neoforged.fml.loading.FMLEnvironment.dist.isClient()) {
                    try {
                        Class<?> client = Class.forName("fr.citizen.guilds.RiftSkyClient");
                        client.getMethod("setActive", boolean.class).invoke(null, payload.active());
                    } catch (ReflectiveOperationException exception) {
                        throw new IllegalStateException("Unable to apply global rift state on client", exception);
                    }
                }
            }));
    }

    private static void handleRequest(Request request, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) return;
            DungeonService.Result result = perform(player, request.action(), request.arg() == null ? "" : request.arg().trim());
            PacketDistributor.sendToPlayer(player, new Snapshot(createSnapshot(player, result)));
        });
    }

    // ------------------------------------------------------------------ actions

    private static DungeonService.Result ok(String m) { return DungeonService.Result.ok(m); }
    private static DungeonService.Result fail(String m) { return DungeonService.Result.fail(m); }

    private static DungeonService.Result perform(ServerPlayer player, String action, String arg) {
        MinecraftServer server = player.getServer();
        GuildSavedData data = GuildSavedData.get(server);
        GuildSavedData.Guild guild = data.guildOf(player);
        boolean admin = player.hasPermissions(2);
        switch (action) {
            case "refresh": return null;
            case "create": {
                String[] parts = arg.split(":", 2);
                int owl;
                try { owl = Integer.parseInt(parts[0].trim()); } catch (NumberFormatException e) { return fail("Indique ton numero de hibou."); }
                return GuildRequests.submit(player, parts.length > 1 ? parts[1] : "", owl);
            }
            case "cancel_request":
                return data.cancelRequest(player) ? ok("Demande de creation annulee.") : fail("Aucune demande en attente.");
            case "request_accept": return GuildRequests.accept(player, arg);
            case "request_refuse": return GuildRequests.refuse(player, arg);
            case "rename":
                return data.rename(player, arg) ? ok("Guilde renommee en " + arg + ".") : fail("Seul le chef peut renommer (3 a 24 caracteres, nom libre).");
            case "invite": {
                int number;
                try { number = Integer.parseInt(arg); } catch (NumberFormatException e) { return fail("Indique un numero de hibou valide."); }
                return data.inviteByHibou(player, number) ? ok("Invitation envoyee au hibou n°" + number + ".")
                    : fail("Invitation impossible : numero inconnu, joueur deja en guilde/invite ou droits insuffisants.");
            }
            case "accept": return data.accept(player) ? ok("Bienvenue dans ta nouvelle guilde !") : fail("Aucune invitation valide.");
            case "refuse": return data.refuse(player) ? ok("Invitation refusee.") : fail("Aucune invitation a refuser.");
            case "leave": return data.leave(player) ? ok("Tu as quitte la guilde.") : fail("Le chef ne peut pas quitter : dissous la guilde.");
            case "disband":
                if (guild == null || !guild.leader.equals(player.getUUID().toString())) return fail("Seul le chef peut dissoudre la guilde.");
                data.disband(player);
                return ok("La guilde a ete dissoute.");
            case "kick": return data.kickByUuid(player, arg) ? ok("Membre exclu.") : fail("Exclusion refusee (reserve au chef).");
            case "promote": return data.promoteByUuid(player, arg) ? ok("Grade modifie.") : fail("Changement de grade refuse (reserve au chef).");
            case "deposit": {
                ItemStack hand = player.getMainHandItem();
                if (hand.isEmpty()) return fail("Prends en main l'objet a deposer.");
                int count = hand.getCount();
                String name = hand.getHoverName().getString();
                return data.deposit(player, hand) ? ok(count + "x " + name + " depose(s) dans la reserve.") : fail("Depot impossible (pas de guilde ou reserve pleine).");
            }
            case "withdraw": {
                String[] parts = arg.split(":");
                int slot, count;
                try { slot = Integer.parseInt(parts[0]); count = parts.length > 1 ? Integer.parseInt(parts[1]) : 64; }
                catch (NumberFormatException e) { return fail("Emplacement invalide."); }
                ItemStack stack = data.withdraw(player, slot, count);
                if (stack.isEmpty()) return fail("Retrait reserve au chef et aux officiers.");
                String label = stack.getCount() + "x " + stack.getHoverName().getString();
                if (!player.getInventory().add(stack)) player.drop(stack, false);
                return ok(label + " retire(s) de la reserve.");
            }
            default: break;
        }
        if (!action.startsWith("admin_")) return fail("Action inconnue.");
        if (!admin) return fail("Action reservee aux administrateurs (OP 2).");
        DungeonData dungeon = DungeonData.get(server);
        switch (action) {
            case "admin_autospawn": {
                boolean enabled = !dungeon.autoSpawnEnabled();
                dungeon.setAutoSpawnEnabled(enabled);
                if (enabled) dungeon.setNextSpawnGameTime(0L);
                return ok("Apparition automatique " + (enabled ? "activee : premiere porte dans ~2 min." : "desactivee."));
            }
            case "admin_spawnnow": return DungeonService.spawnNow(server);
            case "admin_removeportal":
                if (DungeonSessionData.get(server).active()) return fail("Une expedition est en cours.");
                if (!DungeonService.isPortalPresent(server)) return fail("Aucune porte ouverte.");
                DungeonService.removePortal(server);
                return ok("Porte retiree.");
            case "admin_end": return DungeonService.endSession(server, "§7[Donjon] L'expedition a ete fermee par un administrateur.");
            case "admin_interval": {
                int delta;
                try { delta = Integer.parseInt(arg); } catch (NumberFormatException e) { return fail("Valeur invalide."); }
                dungeon.setSpawnIntervalMinutes(dungeon.spawnIntervalMinutes() + delta);
                return ok("Intervalle : " + dungeon.spawnIntervalMinutes() + " min.");
            }
            case "admin_reward": {
                int delta;
                try { delta = Integer.parseInt(arg); } catch (NumberFormatException e) { return fail("Valeur invalide."); }
                dungeon.setRewardJade(dungeon.rewardJade() + delta);
                return ok("Recompense : " + dungeon.rewardJade() + " Jade par survivant.");
            }
            case "admin_chef_add": {
                if (arg.isBlank()) return fail("Indique le pseudo ou le numero de hibou du joueur.");
                java.util.UUID id = null;
                String name = null;
                if (arg.matches("\\d{1,8}")) {
                    java.util.Optional<java.util.UUID> owner = GuildSavedData.owlOwner(server, Integer.parseInt(arg));
                    if (owner == null || owner.isEmpty()) return fail("Numero de hibou inconnu.");
                    id = owner.get();
                    ServerPlayer online = server.getPlayerList().getPlayer(id);
                    if (online != null) name = online.getGameProfile().getName();
                    else name = server.getProfileCache() == null ? null
                        : server.getProfileCache().get(id).map(com.mojang.authlib.GameProfile::getName).orElse(null);
                    if (name == null) name = "Hibou n°" + arg;
                } else {
                    ServerPlayer online = server.getPlayerList().getPlayerByName(arg);
                    if (online != null) { id = online.getUUID(); name = online.getGameProfile().getName(); }
                    else if (server.getProfileCache() != null) {
                        var profile = server.getProfileCache().get(arg);
                        if (profile.isPresent()) { id = profile.get().getId(); name = profile.get().getName(); }
                    }
                    if (id == null) return fail("Joueur inconnu : il doit etre deja venu sur le serveur.");
                }
                if (!data.addApprover(id.toString(), name)) return fail(name + " est deja chef des guildes.");
                data.notify(server, id.toString(), "§6[Guildes] §fTu es maintenant §eChef des guildes§f : tu valides les demandes de creation (menu N > onglet Chef des guildes).");
                return ok(name + " est maintenant chef des guildes.");
            }
            case "admin_chef_remove": {
                String name = data.approvers().getOrDefault(arg, "?");
                return data.removeApprover(arg) ? ok("Droit de chef des guildes retire a " + name + ".") : fail("Ce joueur n'est pas chef des guildes.");
            }
            case "admin_theme": {
                int next = dungeon.forcedTheme() + 1;
                if (next >= DungeonArena.THEME_COUNT) next = -1;
                dungeon.setForcedTheme(next);
                return ok("Theme des prochaines expeditions : " + (next < 0 ? "aleatoire" : DungeonArena.THEME_NAMES[next]) + ".");
            }
            case "admin_horn": {
                int delta;
                try { delta = Integer.parseInt(arg); } catch (NumberFormatException e) { return fail("Valeur invalide."); }
                int r = Math.max(0, dungeon.hornRadius() + delta);
                dungeon.setHornRadius(r);
                return ok("Cor du Rift entendu " + (r == 0 ? "dans tout l'Overworld." : "jusqu'a " + r + " blocs."));
            }
            case "admin_horn_test":
                RiftHorn.playTo(player);
                return ok("Cor joue pour toi.");
            case "admin_pillage": {
                // arg = "reglage:delta", ex. "radius:1", "timer:-30"
                String[] kv = arg.split(":");
                int delta;
                try { delta = Integer.parseInt(kv[1]); } catch (Exception e) { return fail("Valeur invalide."); }
                fr.citizen.guilds.citihub.CitihubClaims claims = fr.citizen.guilds.citihub.CitihubClaims.get(server);
                switch (kv[0]) {
                    case "radius" -> claims.setRadius(claims.radius() + delta);
                    case "timer" -> claims.setRaidSeconds(claims.raidSeconds() + delta);
                    case "duree" -> claims.setCorruptionMinutes(claims.corruptionMinutes() + delta);
                    case "delai" -> claims.setCooldownMinutes(claims.cooldownMinutes() + delta);
                    default -> { return fail("Reglage inconnu."); }
                }
                return ok("Pillage : zone " + claims.radius() + " blocs, corruption " + claims.raidSeconds() + " s, protection coupee "
                    + claims.corruptionMinutes() + " min, delai " + claims.cooldownMinutes() + " min.");
            }
            case "admin_disband":
                return data.adminDisband(arg) ? ok("Guilde " + arg + " dissoute.") : fail("Guilde introuvable.");
            default: return fail("Action inconnue.");
        }
    }

    // ------------------------------------------------------------------ snapshot

    private static String createSnapshot(ServerPlayer player, DungeonService.Result result) {
        MinecraftServer server = player.getServer();
        GuildSavedData data = GuildSavedData.get(server);
        GuildSavedData.Guild guild = data.guildOf(player);
        JsonObject root = new JsonObject();
        if (result != null) {
            root.addProperty("notice", result.message());
            root.addProperty("noticeOk", result.ok());
        }
        root.addProperty("hasGuild", guild != null);
        root.addProperty("player", player.getGameProfile().getName());
        root.addProperty("isAdmin", player.hasPermissions(2));
        GuildSavedData.Guild invitation = data.pendingInvitationFor(player);
        root.addProperty("hasInvitation", invitation != null);
        if (invitation != null) {
            root.addProperty("invitationGuild", invitation.name);
            root.addProperty("invitationGuildMembers", invitation.members.size());
        }
        JsonArray guildList = new JsonArray();
        for (GuildSavedData.Guild item : data.allGuilds()) {
            JsonObject entry = new JsonObject();
            entry.addProperty("name", item.name);
            entry.addProperty("members", item.members.size());
            entry.addProperty("leader", item.members.getOrDefault(item.leader, "?"));
            entry.addProperty("wins", item.dungeonWins);
            guildList.add(entry);
        }
        root.add("guilds", guildList);
        GuildSavedData.CreationRequest mine = data.requestOf(player);
        root.addProperty("hasRequest", mine != null);
        if (mine != null) root.addProperty("requestGuild", mine.guildName());
        boolean decider = GuildRequests.canDecide(player);
        root.addProperty("isApprover", decider);
        if (decider) {
            JsonArray requests = new JsonArray();
            long now = System.currentTimeMillis();
            for (GuildSavedData.CreationRequest r : data.requests()) {
                JsonObject entry = new JsonObject();
                entry.addProperty("id", r.id());
                entry.addProperty("guild", r.guildName());
                entry.addProperty("player", r.playerName());
                entry.addProperty("owl", r.owl());
                entry.addProperty("online", DungeonService.online(server, r.player()) != null);
                entry.addProperty("minutes", Math.max(0L, (now - r.createdAt()) / 60000L));
                requests.add(entry);
            }
            root.add("requests", requests);
            JsonArray chefs = new JsonArray();
            data.approvers().forEach((uuid, name) -> {
                JsonObject chef = new JsonObject();
                chef.addProperty("uuid", uuid);
                chef.addProperty("name", name);
                chef.addProperty("online", DungeonService.online(server, uuid) != null);
                chefs.add(chef);
            });
            root.add("approvers", chefs);
        }
        root.add("dungeon", DungeonService.describe(server, guild));
        if (player.hasPermissions(2)) {
            DungeonData dd = DungeonData.get(server);
            root.addProperty("themeLabel", dd.forcedTheme() < 0 ? "Aléatoire" : DungeonArena.THEME_NAMES[dd.forcedTheme()]);
            root.addProperty("hornRadius", dd.hornRadius());
        }
        fr.citizen.guilds.citihub.CitihubClaims claims = fr.citizen.guilds.citihub.CitihubClaims.get(server);
        JsonObject pillage = new JsonObject();
        pillage.addProperty("radius", claims.radius());
        pillage.addProperty("timer", claims.raidSeconds());
        pillage.addProperty("duree", claims.corruptionMinutes());
        pillage.addProperty("delai", claims.cooldownMinutes());
        root.add("pillage", pillage);
        root.addProperty("autoDepositItem", data.getAutoDepositItemId());
        if (guild == null) return root.toString();
        root.addProperty("baseStatus", claims.status(claims.ofGuild(guild.id), server.overworld().getGameTime()));

        String self = player.getUUID().toString();
        root.addProperty("name", guild.name);
        root.addProperty("role", guild.roles.getOrDefault(self, "MEMBER"));
        root.addProperty("isLeader", guild.leader.equals(self));
        root.addProperty("canManage", guild.canManage(self));
        root.addProperty("memberCount", guild.members.size());
        root.addProperty("totalDepositedItems", guild.totalDepositedItems);
        root.addProperty("dungeonWins", guild.dungeonWins);
        root.addProperty("dungeonDeaths", guild.dungeonDeaths);
        JsonArray members = new JsonArray();
        guild.members.forEach((uuid, name) -> {
            JsonObject m = new JsonObject();
            m.addProperty("uuid", uuid);
            m.addProperty("name", name);
            m.addProperty("role", guild.roles.getOrDefault(uuid, "MEMBER"));
            m.addProperty("self", uuid.equals(self));
            m.addProperty("online", DungeonService.online(server, uuid) != null);
            members.add(m);
        });
        root.add("members", members);

        JsonArray bank = new JsonArray();
        for (int i = 0; i < guild.bank.size(); i++) {
            ItemStack stack = guild.bank.get(i);
            JsonObject item = new JsonObject();
            item.addProperty("slot", i);
            item.addProperty("id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            item.addProperty("name", stack.getHoverName().getString());
            item.addProperty("count", stack.getCount());
            bank.add(item);
        }
        root.add("bank", bank);

        JsonArray journal = new JsonArray();
        for (String line : guild.journal) journal.add(line);
        root.add("journal", journal);
        return root.toString();
    }

    private static void handleSnapshot(Snapshot snapshot, IPayloadContext context) {
        context.enqueueWork(() -> GuildManagementScreen.acceptSnapshot(snapshot.json()));
    }

    public static void send(String action, String arg) {
        PacketDistributor.sendToServer(new Request(action, arg == null ? "" : arg));
    }

    public static void requestSync() { send("refresh", ""); }
}
