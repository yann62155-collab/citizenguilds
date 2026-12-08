package fr.citizen.guilds;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Guild creation goes through the "chefs des guildes": a player asks to found a guild, a chef des guildes
 * (role given with /guild chef add) or an administrator accepts or refuses the request.
 */
public final class GuildRequests {
    private GuildRequests() {}

    /** Chefs des guildes and administrators (OP 2) may decide on requests. */
    public static boolean canDecide(ServerPlayer player) {
        return player.hasPermissions(2) || GuildSavedData.get(player.getServer()).isApprover(player);
    }

    public static DungeonService.Result submit(ServerPlayer player, String name, int owl) {
        MinecraftServer server = player.getServer();
        GuildSavedData data = GuildSavedData.get(server);
        String error = data.submitRequest(player, name, owl);
        if (error != null) return DungeonService.Result.fail(error);
        String clean = name.trim();
        String message = "§6[Guildes] §f" + player.getGameProfile().getName() + " demande a fonder la guilde §e" + clean
            + "§f (hibou n°" + owl + "). Menu (touche N) > onglet §eChef des guildes §fpour accepter ou refuser.";
        for (ServerPlayer online : server.getPlayerList().getPlayers()) {
            if (online != player && canDecide(online)) online.sendSystemMessage(Component.literal(message));
        }
        boolean nobody = data.approvers().isEmpty();
        return DungeonService.Result.ok("Demande envoyee pour « " + clean + " ». "
            + (nobody ? "Un administrateur" : "Le chef des guildes") + " te contactera par hibou (n°" + owl + ").");
    }

    public static DungeonService.Result accept(ServerPlayer decider, String requestId) {
        if (!canDecide(decider)) return DungeonService.Result.fail("Reserve aux chefs des guildes.");
        GuildSavedData data = GuildSavedData.get(decider.getServer());
        GuildSavedData.CreationRequest request = data.findRequest(requestId);
        String error = data.acceptRequest(decider.getServer(), requestId, decider.getGameProfile().getName());
        if (error != null) return DungeonService.Result.fail(error);
        decider.getServer().getPlayerList().broadcastSystemMessage(Component.literal("§6[Guildes] §fUne nouvelle guilde est nee : §e"
            + request.guildName() + "§f, menee par " + request.playerName() + "."), false);
        return DungeonService.Result.ok("Demande acceptee : la guilde " + request.guildName() + " est fondee.");
    }

    public static DungeonService.Result refuse(ServerPlayer decider, String requestId) {
        if (!canDecide(decider)) return DungeonService.Result.fail("Reserve aux chefs des guildes.");
        GuildSavedData.CreationRequest request = GuildSavedData.get(decider.getServer())
            .refuseRequest(decider.getServer(), requestId, decider.getGameProfile().getName());
        return request == null ? DungeonService.Result.fail("Demande introuvable (deja traitee ?).")
            : DungeonService.Result.ok("Demande de " + request.playerName() + " pour « " + request.guildName() + " » refusee.");
    }
}
