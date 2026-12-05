package fr.citizen.guilds.citihub.client;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;

/** Point d'entree client (appele par reflexion depuis CitihubNetwork). */
public final class CitihubClient {
    private CitihubClient() { }

    public static void open(BlockPos pos, String json) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof CitihubScreen s && s.pos().equals(pos)) s.update(json);
        else mc.setScreen(new CitihubScreen(pos, json));
    }
}
