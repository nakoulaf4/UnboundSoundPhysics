package com.redsmods.sound_physics_perfected.compat;

import com.redsmods.sound_physics_perfected.SoundPhysicsPerfected;
//? if fabric {
/*import net.fabricmc.loader.api.FabricLoader;*/
//?} else if neoforge {
import net.neoforged.fml.ModList;
//?} else {
/*import net.minecraftforge.fml.ModList;*/
//?}

/**
 * Cross-loader compatibility detector for audio and performance mods.
 * Automatically disables overlapping built-in layers or OpenAL mixins when a user
 * already has the standalone mod installed, while preserving Rust 3D acoustics.
 */
public final class ModCompat {
    private static volatile boolean initialized = false;
    private static volatile boolean externalAmbientSounds = false;
    private static volatile boolean externalAtmosfera = false;
    private static volatile boolean externalPresenceFootsteps = false;
    private static volatile boolean externalSoundUnbound = false;
    private static volatile boolean externalSoundPhysicsRemastered = false;
    private static volatile boolean simpleVoiceChat = false;

    private ModCompat() {}

    public static void init() {
        if (initialized) return;
        synchronized (ModCompat.class) {
            if (initialized) return;
            externalAmbientSounds = isModLoaded("ambientsounds");
            externalAtmosfera = isModLoaded("atmosfera");
            externalPresenceFootsteps = isModLoaded("presencefootsteps");
            externalSoundUnbound = isModLoaded("soundunbound");
            externalSoundPhysicsRemastered = isModLoaded("sound_physics_remastered");
            simpleVoiceChat = isModLoaded("voicechat");
            initialized = true;

            if (externalAmbientSounds || externalAtmosfera || externalPresenceFootsteps || externalSoundUnbound) {
                SoundPhysicsPerfected.DEBUG_LOGGER.info(
                        "[USP Compat] Detected external audio mods: AmbientSounds={}, Atmosfera={}, PresenceFootsteps={}, SoundUnbound={} (deferring overlapping built-in layers)",
                        externalAmbientSounds, externalAtmosfera, externalPresenceFootsteps, externalSoundUnbound
                );
            }
            if (externalSoundPhysicsRemastered) {
                SoundPhysicsPerfected.DEBUG_LOGGER.warn(
                        "[USP Compat] Sound Physics Remastered detected alongside Unbound Sound Physics; remove one to avoid OpenAL EFX conflicts."
                );
            }
        }
    }

    public static boolean isModLoaded(String modId) {
        try {
            //? if fabric {
            /*return FabricLoader.getInstance().isModLoaded(modId);*/
            //?} else {
            ModList list = ModList.get();
            return list != null && list.isLoaded(modId);
            //?}
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean hasExternalAmbientSounds() {
        init();
        return externalAmbientSounds;
    }

    public static boolean hasExternalAtmosfera() {
        init();
        return externalAtmosfera;
    }

    public static boolean hasExternalPresenceFootsteps() {
        init();
        return externalPresenceFootsteps;
    }

    public static boolean hasExternalSoundUnbound() {
        init();
        return externalSoundUnbound;
    }

    public static boolean hasExternalSoundPhysicsRemastered() {
        init();
        return externalSoundPhysicsRemastered;
    }

    public static boolean hasSimpleVoiceChat() {
        init();
        return simpleVoiceChat;
    }

    public static String formatSummary() {
        init();
        StringBuilder sb = new StringBuilder();
        if (externalAmbientSounds) sb.append("AmbientSounds ");
        if (externalAtmosfera) sb.append("Atmosfera ");
        if (externalPresenceFootsteps) sb.append("PresenceFootsteps ");
        if (externalSoundUnbound) sb.append("SoundUnbound ");
        if (simpleVoiceChat) sb.append("SimpleVoiceChat ");
        return sb.length() == 0 ? "none" : sb.toString().trim();
    }
}
