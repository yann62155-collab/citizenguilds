package fr.citizen.guilds.citihub;

import fr.citizen.guilds.CitizenGuilds;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.BlockEvent;

/** Seuls le chef et les officiers de la guilde (ou un op) peuvent casser le Citihub. */
@EventBusSubscriber(modid = CitizenGuilds.MOD_ID)
public final class CitihubEvents {
    private CitihubEvents() { }

    @SubscribeEvent
    public static void onBreak(BlockEvent.BreakEvent e) {
        if (!(e.getPlayer() instanceof ServerPlayer p)) return;
        if (!(e.getLevel().getBlockEntity(e.getPos()) instanceof CitihubBlockEntity be)) return;
        if (be.guildId.isBlank() || be.canManage(p)) return;
        e.setCanceled(true);
        p.displayClientMessage(Component.literal("Seuls le chef et les officiers de la guilde " + be.guildName
                + " peuvent retirer ce Citihub.").withStyle(ChatFormatting.RED), true);
    }
}
