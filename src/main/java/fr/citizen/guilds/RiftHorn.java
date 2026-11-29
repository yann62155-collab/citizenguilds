package fr.citizen.guilds;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;

/**
 * The Viking war horn played when a dungeon portal appears.
 *
 * Java players: the sound file ships inside the mod (assets/citizenguilds/sounds/rift_spawn.ogg).
 * Bedrock/Xbox players: at server start a small Bedrock resource pack with the same sound is written into
 * Citizen Bedrock's Geyser "packs" folder, so Geyser sends it to consoles automatically.
 * The sound is sent by name (not by registry number) so Geyser can translate it.
 */
@EventBusSubscriber(modid = CitizenGuilds.MOD_ID)
public final class RiftHorn {
    public static final ResourceLocation SOUND_ID = ResourceLocation.fromNamespaceAndPath(CitizenGuilds.MOD_ID, "rift_spawn");
    private static final Holder<SoundEvent> SOUND = Holder.direct(SoundEvent.createVariableRangeEvent(SOUND_ID));
    private static final double RADIUS = 1000.0D;
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(RiftHorn.class);

    private RiftHorn() {}

    /** Every Overworld player within 1,000 blocks hears the horn, coming from the portal's direction. */
    public static void play(MinecraftServer server, BlockPos origin) {
        double ox = origin.getX() + 0.5D, oy = origin.getY() + 2.0D, oz = origin.getZ() + 0.5D;
        long seed = server.overworld().random.nextLong();
        for (ServerPlayer player : server.overworld().players()) {
            double dx = ox - player.getX(), dy = oy - player.getEyeY(), dz = oz - player.getZ();
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (distance > RADIUS) continue;
            // Played a few blocks away towards the portal: directional, but always clearly audible.
            double k = distance < 0.001D ? 0.0D : Math.min(distance, 6.0D) / distance;
            float volume = (float) Math.max(0.35D, 1.0D - distance / RADIUS);
            player.connection.send(new ClientboundSoundPacket(SOUND, SoundSource.MASTER,
                player.getX() + dx * k, player.getEyeY() + dy * k, player.getZ() + dz * k, volume, 1.0F, seed));
        }
    }

    /** Writes the Bedrock sound pack before Citizen Bedrock starts Geyser. */
    @SubscribeEvent
    public static void writeBedrockPack(ServerAboutToStartEvent event) {
        Path bedrockRoot = FMLPaths.GAMEDIR.get().resolve("citizenbedrock");
        if (!Files.isDirectory(bedrockRoot)) return;
        Path packs = bedrockRoot.resolve("runtime").resolve("plugins").resolve("Geyser").resolve("packs");
        try {
            Files.createDirectories(packs);
            Path target = packs.resolve("CitizenGuildsSons.mcpack");
            Path temp = packs.resolve("CitizenGuildsSons.mcpack.tmp");
            try (OutputStream out = Files.newOutputStream(temp); ZipOutputStream zip = new ZipOutputStream(out)) {
                copy(zip, "/bedrock_pack/manifest.json", "manifest.json");
                copy(zip, "/bedrock_pack/sounds/sound_definitions.json", "sounds/sound_definitions.json");
                copy(zip, "/assets/citizenguilds/sounds/rift_spawn.ogg", "sounds/citizenguilds/rift_spawn.ogg");
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            LOGGER.info("[Citizen Guilds] Pack de sons Bedrock ecrit pour Geyser : {}", target);
        } catch (IOException e) {
            LOGGER.error("[Citizen Guilds] Impossible d'ecrire le pack de sons Bedrock", e);
        }
    }

    private static void copy(ZipOutputStream zip, String resource, String entry) throws IOException {
        try (InputStream in = RiftHorn.class.getResourceAsStream(resource)) {
            if (in == null) throw new IOException("Ressource absente du mod : " + resource);
            zip.putNextEntry(new ZipEntry(entry));
            in.transferTo(zip);
            zip.closeEntry();
        }
    }
}
