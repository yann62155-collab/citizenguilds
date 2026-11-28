package fr.citizen.guilds;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Custom audio cues used by CitizenGuilds. */
public final class CitizenSounds {
    public static final DeferredRegister<SoundEvent> SOUNDS =
        DeferredRegister.create(Registries.SOUND_EVENT, CitizenGuilds.MOD_ID);

    public static final DeferredHolder<SoundEvent, SoundEvent> RIFT_SPAWN =
        SOUNDS.register("rift_spawn", () -> SoundEvent.createVariableRangeEvent(
            ResourceLocation.fromNamespaceAndPath(CitizenGuilds.MOD_ID, "rift_spawn")));

    private CitizenSounds() {}
}
