package fr.citizen.guilds;

import java.util.*;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.saveddata.SavedData;

/** Persistent server-side storage for Citizen Guilds. */
public final class GuildSavedData extends SavedData {
    private static final String DATA_NAME = "citizenguilds_data";
    private static final int BANK_SLOTS = 54;
    private final Map<String, Guild> guilds = new LinkedHashMap<>();
    private final Map<String, String> membership = new HashMap<>();
    private final Map<String, String> invitations = new HashMap<>();
    private String autoDepositItemId = "citizenguilds:raw_jade";
    /** Chefs des guildes : joueurs (UUID -> pseudo) qui valident ou refusent les demandes de création de guilde. */
    private final Map<String, String> approvers = new LinkedHashMap<>();
    /** Demandes de création en attente, dans l'ordre d'arrivée. */
    private final List<CreationRequest> requests = new ArrayList<>();
    /** Messages à remettre aux joueurs hors ligne à leur prochaine connexion. */
    private final Map<String, List<String>> pendingNotices = new HashMap<>();

    public record CreationRequest(String id, String player, String playerName, String guildName, int owl, long createdAt) {}
    public String getAutoDepositItemId() { return autoDepositItemId; }
    public void setAutoDepositItemId(String id) { autoDepositItemId = id; setDirty(); }

    public static GuildSavedData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
            new SavedData.Factory<>(GuildSavedData::new, GuildSavedData::load), DATA_NAME);
    }

    public static GuildSavedData load(CompoundTag tag, HolderLookup.Provider registries) {
        GuildSavedData data = new GuildSavedData();
        if (tag.contains("autoDepositItemId")) data.autoDepositItemId = tag.getString("autoDepositItemId");
        else if (tag.contains("jadeItemId")) data.autoDepositItemId = tag.getString("jadeItemId"); // Migration des anciennes sauvegardes.
        ListTag list = tag.getList("guilds", CompoundTag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            Guild guild = Guild.load(entry, registries);
            data.guilds.put(guild.id, guild);
            for (String uuid : guild.members.keySet()) data.membership.put(uuid, guild.id);
        }
        ListTag chefs = tag.getList("approvers", CompoundTag.TAG_COMPOUND);
        for (int i = 0; i < chefs.size(); i++) {
            CompoundTag chef = chefs.getCompound(i);
            data.approvers.put(chef.getString("uuid"), chef.getString("name"));
        }
        ListTag reqs = tag.getList("creationRequests", CompoundTag.TAG_COMPOUND);
        for (int i = 0; i < reqs.size(); i++) {
            CompoundTag r = reqs.getCompound(i);
            data.requests.add(new CreationRequest(r.getString("id"), r.getString("player"), r.getString("playerName"),
                r.getString("guildName"), r.getInt("owl"), r.getLong("createdAt")));
        }
        ListTag notices = tag.getList("pendingNotices", CompoundTag.TAG_COMPOUND);
        for (int i = 0; i < notices.size(); i++) {
            CompoundTag n = notices.getCompound(i);
            data.pendingNotices.computeIfAbsent(n.getString("player"), k -> new ArrayList<>()).add(n.getString("text"));
        }
        ListTag invites = tag.getList("invitations", CompoundTag.TAG_COMPOUND);
        for (int i = 0; i < invites.size(); i++) {
            CompoundTag invite = invites.getCompound(i);
            data.invitations.put(invite.getString("player"), invite.getString("guild"));
        }
        return data;
    }

    @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (Guild guild : guilds.values()) list.add(guild.save(registries));
        tag.put("guilds", list);
        tag.putString("autoDepositItemId", autoDepositItemId);
        ListTag invites = new ListTag();
        invitations.forEach((player, guild) -> {
            CompoundTag invite = new CompoundTag();
            invite.putString("player", player);
            invite.putString("guild", guild);
            invites.add(invite);
        });
        tag.put("invitations", invites);
        ListTag chefs = new ListTag();
        approvers.forEach((uuid, name) -> {
            CompoundTag chef = new CompoundTag();
            chef.putString("uuid", uuid);
            chef.putString("name", name);
            chefs.add(chef);
        });
        tag.put("approvers", chefs);
        ListTag reqs = new ListTag();
        for (CreationRequest r : requests) {
            CompoundTag e = new CompoundTag();
            e.putString("id", r.id()); e.putString("player", r.player()); e.putString("playerName", r.playerName());
            e.putString("guildName", r.guildName()); e.putInt("owl", r.owl()); e.putLong("createdAt", r.createdAt());
            reqs.add(e);
        }
        tag.put("creationRequests", reqs);
        ListTag notices = new ListTag();
        pendingNotices.forEach((player, lines) -> lines.forEach(line -> {
            CompoundTag n = new CompoundTag();
            n.putString("player", player); n.putString("text", line);
            notices.add(n);
        }));
        tag.put("pendingNotices", notices);
        return tag;
    }

    /** Returns the guild that has invited this player, if any. */
    public Guild pendingInvitationFor(ServerPlayer player) {
        String guildId = invitations.get(player.getUUID().toString());
        return guildId == null ? null : guilds.get(guildId);
    }

    public Guild guildOf(ServerPlayer player) {
        String id = membership.get(player.getUUID().toString());
        return id == null ? null : guilds.get(id);
    }
    public Guild guild(String id) { return guilds.get(id); }
    public Collection<Guild> allGuilds() { return Collections.unmodifiableCollection(guilds.values()); }

    /** Administrative deletion by exact guild name. */
    public boolean adminDisband(String name) {
        Guild target = guilds.values().stream().filter(g -> g.name.equalsIgnoreCase(name)).findFirst().orElse(null);
        if (target == null) return false;
        for (String uuid : target.members.keySet()) membership.remove(uuid);
        guilds.remove(target.id);
        invitations.values().removeIf(target.id::equals);
        setDirty();
        return true;
    }

    public Guild create(ServerPlayer leader, String name) {
        return createFor(leader.getUUID().toString(), leader.getGameProfile().getName(), name);
    }

    /** Creates the guild directly (used once a chef des guildes has accepted the request). */
    private Guild createFor(String uuid, String playerName, String name) {
        String clean = name == null ? "" : name.trim();
        if (membership.containsKey(uuid) || clean.length() < 3 || clean.length() > 24
            || guilds.values().stream().anyMatch(g -> g.name.equalsIgnoreCase(clean))) return null;
        String id = UUID.randomUUID().toString();
        Guild guild = new Guild(id, clean, uuid, playerName);
        guilds.put(id, guild);
        membership.put(uuid, id);
        invitations.remove(uuid);
        guild.log("La guilde " + clean + " a ete fondee par " + playerName);
        setDirty();
        return guild;
    }

    // ------------------------------------------------------------------ chefs des guildes & demandes de création

    public boolean isApprover(ServerPlayer player) { return approvers.containsKey(player.getUUID().toString()); }
    public Map<String, String> approvers() { return Collections.unmodifiableMap(approvers); }
    public List<CreationRequest> requests() { return Collections.unmodifiableList(requests); }

    public boolean addApprover(String uuid, String name) {
        if (approvers.containsKey(uuid)) return false;
        approvers.put(uuid, name); setDirty(); return true;
    }

    public boolean removeApprover(String uuid) {
        if (approvers.remove(uuid) == null) return false;
        setDirty(); return true;
    }

    public CreationRequest requestOf(ServerPlayer player) {
        String uuid = player.getUUID().toString();
        return requests.stream().filter(r -> r.player().equals(uuid)).findFirst().orElse(null);
    }

    public CreationRequest findRequest(String idOrGuildName) {
        if (idOrGuildName == null) return null;
        String key = idOrGuildName.trim();
        return requests.stream().filter(r -> r.id().equals(key) || r.guildName().equalsIgnoreCase(key)).findFirst().orElse(null);
    }

    /** Returns null when the request was registered, otherwise the reason of the refusal. */
    /**
     * Who owns this CitizenHibou number: the owner's UUID, Optional.empty() if the number is unknown,
     * or null if the Hibou Postal mod cannot be queried.
     */
    public static Optional<UUID> owlOwner(MinecraftServer server, int owlNumber) {
        try {
            Class<?> registryClass = Class.forName("fr.citizen.hiboupostal.data.OwlPostData");
            Object registry = registryClass.getMethod("get", MinecraftServer.class).invoke(null, server);
            Object result = registryClass.getMethod("findByNumber", int.class).invoke(registry, owlNumber);
            if (result instanceof Optional<?> optional && optional.isPresent() && optional.get() instanceof UUID id) return Optional.of(id);
            return Optional.empty();
        } catch (ReflectiveOperationException | LinkageError exception) {
            return null;
        }
    }

    public String submitRequest(ServerPlayer player, String name, int owl) {
        String uuid = player.getUUID().toString();
        String clean = name == null ? "" : name.trim();
        if (membership.containsKey(uuid)) return "Tu appartiens deja a une guilde.";
        if (requestOf(player) != null) return "Tu as deja une demande en attente (" + requestOf(player).guildName() + ").";
        if (clean.length() < 3 || clean.length() > 24) return "Le nom doit faire entre 3 et 24 caracteres.";
        if (owl < 1) return "Indique ton numero de hibou pour que le chef des guildes puisse te contacter.";
        Optional<UUID> owner = owlOwner(player.getServer(), owl);
        if (owner != null && owner.isEmpty()) return "Numero de hibou n°" + owl + " inconnu.";
        if (owner != null && !owner.get().equals(player.getUUID())) return "Le hibou n°" + owl + " n'est pas le tien : indique ton propre numero.";
        if (guilds.values().stream().anyMatch(g -> g.name.equalsIgnoreCase(clean))
            || requests.stream().anyMatch(r -> r.guildName().equalsIgnoreCase(clean))) return "Ce nom est deja pris ou deja demande.";
        requests.add(new CreationRequest(UUID.randomUUID().toString(), uuid, player.getGameProfile().getName(), clean, owl, System.currentTimeMillis()));
        setDirty();
        return null;
    }

    public boolean cancelRequest(ServerPlayer player) {
        CreationRequest request = requestOf(player);
        if (request == null) return false;
        requests.remove(request); setDirty(); return true;
    }

    /** Accepts a request: the guild is founded with the requester as its leader. Returns null on success. */
    public String acceptRequest(MinecraftServer server, String requestId, String deciderName) {
        CreationRequest request = findRequest(requestId);
        if (request == null) return "Demande introuvable (deja traitee ?).";
        requests.remove(request);
        Guild guild = createFor(request.player(), request.playerName(), request.guildName());
        if (guild == null) {
            setDirty();
            notify(server, request.player(), "§c[Guildes] Ta demande de guilde « " + request.guildName()
                + " » n'a pas pu aboutir (tu as rejoint une autre guilde ou le nom est deja pris).");
            return "Impossible de fonder la guilde : le joueur est deja dans une guilde ou le nom est pris. Demande retiree.";
        }
        guild.log("Demande de creation acceptee par " + deciderName);
        notify(server, request.player(), "§6[Guildes] §aTa demande a ete acceptee par " + deciderName
            + " ! §fLa guilde §e" + guild.name + " §fest fondee et tu en es le chef.");
        setDirty();
        return null;
    }

    public CreationRequest refuseRequest(MinecraftServer server, String requestId, String deciderName) {
        CreationRequest request = findRequest(requestId);
        if (request == null) return null;
        requests.remove(request);
        notify(server, request.player(), "§c[Guildes] Ta demande de creation de la guilde « " + request.guildName()
            + " » a ete refusee par " + deciderName + ".");
        setDirty();
        return request;
    }

    /** Sends a message now, or keeps it for the player's next login. */
    public void notify(MinecraftServer server, String uuid, String text) {
        ServerPlayer online = null;
        try { online = server.getPlayerList().getPlayer(UUID.fromString(uuid)); } catch (IllegalArgumentException ignored) { }
        if (online != null) online.sendSystemMessage(net.minecraft.network.chat.Component.literal(text));
        else { pendingNotices.computeIfAbsent(uuid, k -> new ArrayList<>()).add(text); setDirty(); }
    }

    public void deliverNotices(ServerPlayer player) {
        List<String> lines = pendingNotices.remove(player.getUUID().toString());
        if (lines == null) return;
        lines.forEach(line -> player.sendSystemMessage(net.minecraft.network.chat.Component.literal(line)));
        setDirty();
    }
    public boolean rename(ServerPlayer player, String newName) {
        Guild guild = guildOf(player);
        if (guild == null || !guild.leader.equals(player.getUUID().toString())) return false;
        String clean = newName == null ? "" : newName.trim();
        if (clean.length() < 3 || clean.length() > 24
            || guilds.values().stream().anyMatch(other -> !other.id.equals(guild.id) && other.name.equalsIgnoreCase(clean))) return false;
        String old = guild.name;
        guild.name = clean;
        guild.log("La guilde a ete renommee de " + old + " en " + clean);
        setDirty();
        return true;
    }

    /** Invite un joueur identifié exclusivement par son numéro CitizenHibou. */
    public boolean inviteByHibou(ServerPlayer inviter, int owlNumber) {
        Guild guild = guildOf(inviter);
        if (guild == null || !guild.canManage(inviter.getUUID().toString()) || owlNumber < 1) return false;
        try {
            Class<?> registryClass = Class.forName("fr.citizen.hiboupostal.data.OwlPostData");
            Object registry = registryClass.getMethod("get", MinecraftServer.class).invoke(null, inviter.getServer());
            Object result = registryClass.getMethod("findByNumber", int.class).invoke(registry, owlNumber);
            if (!(result instanceof Optional<?> optional) || optional.isEmpty() || !(optional.get() instanceof UUID targetId)) return false;
            String targetUuid = targetId.toString();
            if (membership.containsKey(targetUuid) || invitations.containsKey(targetUuid)) return false;
            String targetName = (String) registryClass.getMethod("getName", UUID.class).invoke(registry, targetId);
            if (targetName == null || targetName.isBlank() || targetName.equals("?")) return false;
            invitations.put(targetUuid, guild.id);
            ServerPlayer onlineTarget = inviter.getServer().getPlayerList().getPlayer(targetId);
            if (onlineTarget != null) {
                onlineTarget.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                    "§6[Guildes] §fTu as reçu une invitation pour rejoindre " + guild.name + ". Utilise /guild accept ou /guild refuse."));
            }
            guild.log(inviter.getGameProfile().getName() + " a envoyé une invitation au hibou n°" + owlNumber + " (" + targetName + ")");
            setDirty();
            inviter.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                "§6[Guildes] §fInvitation envoyée à " + targetName + " (hibou n°" + owlNumber + ")."));
            return true;
        } catch (ReflectiveOperationException | LinkageError exception) {
            inviter.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                "§c[Guildes] Impossible de consulter le registre CitizenHibou. Vérifie que Hibou Postal est installé."));
            return false;
        }
    }
    public boolean accept(ServerPlayer player) {
        String uuid = player.getUUID().toString();
        String id = invitations.remove(uuid);
        Guild guild = id == null ? null : guilds.get(id);
        if (guild == null || membership.containsKey(uuid)) { setDirty(); return false; }
        guild.members.put(uuid, player.getGameProfile().getName());
        guild.roles.put(uuid, "MEMBER");
        membership.put(uuid, id);
        guild.log(player.getGameProfile().getName() + " a rejoint la guilde");
        setDirty();
        return true;
    }
    public boolean refuse(ServerPlayer player) {
        boolean removed = invitations.remove(player.getUUID().toString()) != null;
        if (removed) setDirty();
        return removed;
    }
    public boolean leave(ServerPlayer player) {
        Guild guild = guildOf(player);
        if (guild == null || guild.leader.equals(player.getUUID().toString())) return false;
        String uuid = player.getUUID().toString();
        guild.members.remove(uuid); guild.roles.remove(uuid); membership.remove(uuid);
        guild.log(player.getGameProfile().getName() + " a quitte la guilde");
        setDirty(); return true;
    }
    public boolean kick(ServerPlayer actor, ServerPlayer target) {
        Guild guild = guildOf(actor);
        if (guild == null || !guild.leader.equals(actor.getUUID().toString()) || target == actor) return false;
        String uuid = target.getUUID().toString();
        if (!guild.id.equals(membership.get(uuid))) return false;
        guild.members.remove(uuid); guild.roles.remove(uuid); membership.remove(uuid);
        target.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c[Guildes] Tu as ete exclu de la guilde " + guild.name + "."));
        guild.log(target.getGameProfile().getName() + " a ete exclu par " + actor.getGameProfile().getName());
        setDirty(); return true;
    }
    public boolean promote(ServerPlayer actor, ServerPlayer target) {
        Guild guild = guildOf(actor);
        if (guild == null || !guild.leader.equals(actor.getUUID().toString())) return false;
        String uuid = target.getUUID().toString();
        if (!guild.id.equals(membership.get(uuid)) || uuid.equals(guild.leader)) return false;
        String role = guild.roles.getOrDefault(uuid, "MEMBER");
        guild.roles.put(uuid, role.equals("OFFICER") ? "MEMBER" : "OFFICER");
        target.sendSystemMessage(net.minecraft.network.chat.Component.literal("§6[Guildes] Ton grade est maintenant : " + guild.roles.get(uuid) + "."));
        guild.log(target.getGameProfile().getName() + " est maintenant " + guild.roles.get(uuid));
        setDirty(); return true;
    }
    /** Exclusion by UUID so that offline members can also be managed from the menu. */
    public boolean kickByUuid(ServerPlayer actor, String targetUuid) {
        Guild guild = guildOf(actor);
        if (guild == null || targetUuid == null || !guild.leader.equals(actor.getUUID().toString())) return false;
        if (targetUuid.equals(actor.getUUID().toString()) || !guild.id.equals(membership.get(targetUuid))) return false;
        String name = guild.members.getOrDefault(targetUuid, "?");
        guild.members.remove(targetUuid); guild.roles.remove(targetUuid); membership.remove(targetUuid);
        try {
            ServerPlayer online = actor.getServer().getPlayerList().getPlayer(UUID.fromString(targetUuid));
            if (online != null) online.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c[Guildes] Tu as ete exclu de la guilde " + guild.name + "."));
        } catch (IllegalArgumentException ignored) { }
        guild.log(name + " a ete exclu par " + actor.getGameProfile().getName());
        setDirty(); return true;
    }

    /** Toggles MEMBER / OFFICER by UUID (leader only). */
    public boolean promoteByUuid(ServerPlayer actor, String targetUuid) {
        Guild guild = guildOf(actor);
        if (guild == null || targetUuid == null || !guild.leader.equals(actor.getUUID().toString())) return false;
        if (!guild.id.equals(membership.get(targetUuid)) || targetUuid.equals(guild.leader)) return false;
        String role = guild.roles.getOrDefault(targetUuid, "MEMBER");
        guild.roles.put(targetUuid, role.equals("OFFICER") ? "MEMBER" : "OFFICER");
        String name = guild.members.getOrDefault(targetUuid, "?");
        try {
            ServerPlayer online = actor.getServer().getPlayerList().getPlayer(UUID.fromString(targetUuid));
            if (online != null) online.sendSystemMessage(net.minecraft.network.chat.Component.literal("§6[Guildes] Ton grade est maintenant : " + guild.roles.get(targetUuid) + "."));
        } catch (IllegalArgumentException ignored) { }
        guild.log(name + " est maintenant " + guild.roles.get(targetUuid));
        setDirty(); return true;
    }

    public void autoDepositResource(ServerPlayer player, int amount) {
        if (amount <= 0 || guildOf(player) == null) return;
        int remaining = amount;
        for (int slot = 0; slot < player.getInventory().getContainerSize() && remaining > 0; slot++) {
            ItemStack carried = player.getInventory().getItem(slot);
            if (carried.isEmpty() || !net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(carried.getItem()).toString().equals(autoDepositItemId)) continue;
            int moved = Math.min(remaining, carried.getCount());
            ItemStack part = carried.copyWithCount(moved);
            if (deposit(player, part)) {
                carried.shrink(moved);
                remaining -= moved;
            }
        }
    }

    public boolean deposit(ServerPlayer player, ItemStack stack) {
        Guild guild = guildOf(player);
        if (guild == null || stack.isEmpty()) return false;
        return depositInto(guild, stack, player.getGameProfile().getName());
    }

    /** Deposit into a guild's reserve by id (expedition rewards, items left in the dungeon). */
    public boolean depositToGuild(String guildId, ItemStack stack, String by) {
        Guild guild = guilds.get(guildId);
        return guild != null && !stack.isEmpty() && depositInto(guild, stack, by);
    }

    private boolean depositInto(Guild guild, ItemStack stack, String by) {
        int perSlot = stack.getMaxStackSize();
        long space = (long) (BANK_SLOTS - guild.bank.size()) * perSlot;
        for (ItemStack stored : guild.bank)
            if (ItemStack.isSameItemSameComponents(stored, stack)) space += Math.max(0, stored.getMaxStackSize() - stored.getCount());
        if (stack.getCount() > space) return false;

        int deposited = stack.getCount();
        int remaining = deposited;
        for (ItemStack stored : guild.bank) {
            if (remaining <= 0) break;
            if (!ItemStack.isSameItemSameComponents(stored, stack)) continue;
            int moved = Math.min(remaining, stored.getMaxStackSize() - stored.getCount());
            if (moved > 0) { stored.grow(moved); remaining -= moved; }
        }
        while (remaining > 0) {
            int moved = Math.min(remaining, perSlot);
            guild.bank.add(stack.copyWithCount(moved));
            remaining -= moved;
        }
        guild.totalDepositedItems += deposited;
        guild.log(by + " a depose " + deposited + "x " + stack.getHoverName().getString());
        stack.setCount(0);
        setDirty();
        return true;
    }

    public ItemStack withdraw(ServerPlayer player, int slot, int count) {
        Guild guild = guildOf(player);
        if (guild == null || !guild.canManageBank(player.getUUID().toString()) || slot < 0 || slot >= guild.bank.size()) return ItemStack.EMPTY;
        ItemStack stored = guild.bank.get(slot);
        int amount = Math.min(Math.max(1, count), stored.getCount());
        ItemStack result = stored.split(amount);
        if (stored.isEmpty()) guild.bank.remove(slot);
        guild.log(player.getGameProfile().getName() + " a retire " + amount + "x " + result.getHoverName().getString());
        setDirty(); return result;
    }
    public void recordDungeonStart(String guildId) {
        Guild guild = guilds.get(guildId);
        if (guild == null) return;
        guild.log("Une expedition de donjon a commence");
        setDirty();
    }

    public void recordDungeonFailure(String guildId) {
        Guild guild = guilds.get(guildId);
        if (guild == null) return;
        guild.log("L'expedition de donjon s'est terminee par un echec");
        setDirty();
    }

    public void recordDungeonDeath(String guildId, String playerName) {
        Guild guild = guilds.get(guildId);
        if (guild == null) return;
        guild.dungeonDeaths++;
        guild.log(playerName + " a ete elimine dans un donjon");
        setDirty();
    }

    public void recordDungeonWin(String guildId) {
        Guild guild = guilds.get(guildId);
        if (guild == null) return;
        guild.dungeonWins++;
        guild.log("La guilde a termine un donjon avec succes");
        setDirty();
    }

    public void disband(ServerPlayer player) {
        Guild guild = guildOf(player);
        if (guild == null || !guild.leader.equals(player.getUUID().toString())) return;
        for (String uuid : guild.members.keySet()) membership.remove(uuid);
        guilds.remove(guild.id);
        invitations.values().removeIf(guild.id::equals);
        setDirty();
    }

    public static final class Guild {
        public final String id, leader;
        public String name;
        public final Map<String, String> members = new LinkedHashMap<>();
        public final Map<String, String> roles = new HashMap<>();
        public final List<ItemStack> bank = new ArrayList<>();
        public final List<String> journal = new ArrayList<>();
        public long totalDepositedItems;
        public int dungeonWins;
        public int dungeonDeaths;
        /** Citihub de la guilde : « dimension;x;y;z », vide si aucun. Une seule base par guilde. */
        public String citihub = "";
        Guild(String id, String name, String leader, String leaderName) {
            this.id=id; this.name=name; this.leader=leader;
            members.put(leader, leaderName); roles.put(leader, "LEADER");
        }
        public boolean canManage(String uuid) {
            String role=roles.get(uuid); return "LEADER".equals(role) || "OFFICER".equals(role);
        }
        public boolean canManageBank(String uuid) { return canManage(uuid); }
        public void log(String message) {
            journal.add(0, message);
            while (journal.size() > 50) journal.remove(journal.size()-1);
        }
        CompoundTag save(HolderLookup.Provider registries) {
            CompoundTag tag=new CompoundTag();
            tag.putString("id",id); tag.putString("name",name); tag.putString("leader",leader);
            ListTag people=new ListTag();
            members.forEach((uuid, playerName)->{
                CompoundTag m=new CompoundTag(); m.putString("uuid",uuid); m.putString("name",playerName);
                m.putString("role",roles.getOrDefault(uuid,"MEMBER")); people.add(m);
            });
            tag.put("members",people);
            ListTag items=new ListTag();
            for(ItemStack stack:bank) if(!stack.isEmpty()) items.add(stack.save(registries));
            tag.put("bank",items);
            tag.putLong("totalDepositedItems", totalDepositedItems);
            tag.putInt("dungeonWins", dungeonWins);
            tag.putInt("dungeonDeaths", dungeonDeaths);
            tag.putString("citihub", citihub);
            ListTag logs=new ListTag(); for(String line:journal){CompoundTag e=new CompoundTag();e.putString("text",line);logs.add(e);}
            tag.put("journal",logs);
            return tag;
        }
        static Guild load(CompoundTag tag, HolderLookup.Provider registries) {
            String leader=tag.getString("leader");
            Guild g=new Guild(tag.getString("id"),tag.getString("name"),leader,"");
            g.members.clear(); g.roles.clear();
            ListTag people=tag.getList("members",CompoundTag.TAG_COMPOUND);
            for(int i=0;i<people.size();i++){CompoundTag m=people.getCompound(i);String uuid=m.getString("uuid");g.members.put(uuid,m.getString("name"));g.roles.put(uuid,m.getString("role"));}
            ListTag items=tag.getList("bank",CompoundTag.TAG_COMPOUND);
            for(int i=0;i<items.size();i++) ItemStack.parse(registries,items.getCompound(i)).ifPresent(g.bank::add);
            g.totalDepositedItems = tag.getLong("totalDepositedItems");
            g.dungeonWins = tag.getInt("dungeonWins");
            g.dungeonDeaths = tag.getInt("dungeonDeaths");
            g.citihub = tag.getString("citihub");
            ListTag logs=tag.getList("journal",CompoundTag.TAG_COMPOUND);
            for(int i=0;i<logs.size();i++)g.journal.add(logs.getCompound(i).getString("text"));
            return g;
        }
    }
}
