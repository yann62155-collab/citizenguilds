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
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(RiftHorn.class);

    private RiftHorn() {}

    /**
     * The horn sounds from the hub Rift (the gyroscope), or from the portal if no Rift is configured.
     * Every Overworld player within the configured radius of the Rift hears it, coming from the Rift's direction.
     */
    public static int play(MinecraftServer server, BlockPos portal) {
        BlockPos rift = DungeonData.get(server).riftPosition();
        BlockPos origin = rift != null ? rift : portal.above(2);
        int configured = DungeonData.get(server).hornRadius();
        double radius = configured <= 0 ? Double.MAX_VALUE : configured;
        double ox = origin.getX() + 0.5D, oy = origin.getY() + 1.0D, oz = origin.getZ() + 0.5D;
        int heard = 0;
        double nearest = Double.MAX_VALUE;
        for (ServerPlayer player : server.overworld().players()) {
            double dx = ox - player.getX(), dy = oy - player.getEyeY(), dz = oz - player.getZ();
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            nearest = Math.min(nearest, distance);
            if (distance > radius) continue;
            // Played a few blocks away towards the portal: directional, but always clearly audible.
            double k = distance < 0.001D ? 0.0D : Math.min(distance, 6.0D) / distance;
            float volume = configured <= 0 ? 1.0F : (float) Math.max(0.35D, 1.0D - distance / radius);
            send(player, player.getX() + dx * k, player.getEyeY() + dy * k, player.getZ() + dz * k, volume);
            heard++;
        }
        LOGGER.warn("[Citizen Guilds] Cor du donjon joue depuis {} pour {} joueur(s) de l'Overworld (rayon {}, joueur le plus proche a {} blocs).",
            rift != null ? "le Rift" : "le portail (aucun Rift)", heard, configured <= 0 ? "tout l'Overworld" : configured + " blocs",
            nearest == Double.MAX_VALUE ? "-" : String.valueOf(Math.round(nearest)));
        return heard;
    }

    /** Test: plays the horn right next to one player. */
    public static void playTo(ServerPlayer player) {
        send(player, player.getX(), player.getEyeY(), player.getZ(), 1.0F);
    }

    private static void send(ServerPlayer player, double x, double y, double z, float volume) {
        player.connection.send(new ClientboundSoundPacket(SOUND, SoundSource.MASTER, x, y, z, volume, 1.0F,
            player.getRandom().nextLong()));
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
