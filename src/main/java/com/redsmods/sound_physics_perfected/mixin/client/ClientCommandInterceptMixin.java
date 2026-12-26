package com.redsmods.sound_physics_perfected.mixin.client;

import com.redsmods.sound_physics_perfected.acoustic.mc.AcousticMaterialClassifier;
import com.redsmods.sound_physics_perfected.acoustic.mc.AcousticPipeline;
import com.redsmods.sound_physics_perfected.compat.ModCompat;
import com.redsmods.sound_physics_perfected.config.AcousticBackendMode;
import com.redsmods.sound_physics_perfected.config.Config;
import com.redsmods.sound_physics_perfected.config.SoundscapePreset;
import com.redsmods.sound_physics_perfected.soundscape.AmbientSoundscapeEngine;
import com.redsmods.sound_physics_perfected.soundscape.ResourcePackPresetManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.Locale;

/**
 * Loader-agnostic client diagnostic command handler:
 *   /spp             or /spp status        - prints backend, tick time, loaded sections, cache hit rate, sources
 *   /spp backend <auto|native|java>        - switches active backend at runtime
 *   /spp overlay                           - toggles F3 diagnostic overlay
 *   /spp reload                            - invalidates block acoustic cache and reloads backend
 */
@Mixin(ClientPacketListener.class)
public abstract class ClientCommandInterceptMixin {

    @Inject(method = "sendCommand(Ljava/lang/String;)V", at = @At("HEAD"), cancellable = true, require = 0)
    private void spp$interceptClientCommand(String command, CallbackInfo ci) {
        if (command == null) return;
        String trimmed = command.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (!lower.equals("usp") && !lower.startsWith("usp ") && !lower.equals("spp") && !lower.startsWith("spp ")) {
            return;
        }
        ci.cancel();

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        String[] parts = trimmed.split("\\s+");
        String sub = parts.length > 1 ? parts[1].toLowerCase(Locale.ROOT) : "status";
        Config cfg = Config.getInstance();
        AcousticPipeline pipeline = AcousticPipeline.getInstance();

        switch (sub) {
            case "status" -> mc.player.displayClientMessage(Component.literal(pipeline.formatDetailedStatus()), false);
            case "overlay" -> {
                cfg.showF3Overlay = !cfg.showF3Overlay;
                Config.save();
                mc.player.displayClientMessage(Component.literal("[USP] F3 overlay: " + (cfg.showF3Overlay ? "ON" : "OFF")), false);
            }
            case "reload" -> {
                AcousticMaterialClassifier.invalidateCache();
                ResourcePackPresetManager.forceRescan();
                pipeline.requestBackendReload();
                mc.player.displayClientMessage(Component.literal("[USP] Reloaded acoustic engine, block cache, and resource pack presets."), false);
            }
            case "presets" -> {
                ResourcePackPresetManager.forceRescan();
                StringBuilder sb = new StringBuilder("[USP] Active modules: [");
                sb.append("AmbientSounds=").append(cfg.enableAmbientSounds ? "ON" : "OFF")
                        .append(", Atmosfera=").append(cfg.enableAtmosfera ? "ON" : "OFF")
                        .append(", DynamicSurroundings=").append(cfg.enableDynamicSurroundings ? "ON" : "OFF")
                        .append(", ImmersiveWeather=").append(cfg.enableImmersiveWeather ? "ON" : "OFF")
                        .append(", PresenceFootsteps=").append(cfg.enablePresenceFootsteps ? "ON" : "OFF")
                        .append(", Armor=").append(cfg.enableArmorFootsteps ? "ON" : "OFF")
                        .append("] | Preset: ").append(cfg.soundscapePreset.key()).append(" | Built-in presets: ");
                for (SoundscapePreset p : SoundscapePreset.values()) {
                    if (p == cfg.soundscapePreset) sb.append('*');
                    sb.append(p.key()).append(" ");
                }
                List<ResourcePackPresetManager.DetectedPackPreset> packs = ResourcePackPresetManager.getDetectedPresets();
                if (packs.isEmpty()) {
                    sb.append("| Detected sound resource packs: none");
                } else {
                    sb.append("| Auto-detected resource pack presets (").append(packs.size()).append("): ");
                    for (ResourcePackPresetManager.DetectedPackPreset pack : packs) {
                        sb.append(pack.enabled ? "[ON] " : "[OFF] ")
                                .append(pack.presetKey).append(" (").append(pack.oggCount).append(" oggs, ").append(pack.kind).append("); ");
                    }
                }
                mc.player.displayClientMessage(Component.literal(sb.toString()), false);
            }
            case "toggle" -> {
                if (parts.length < 3) {
                    mc.player.displayClientMessage(Component.literal("[USP] Usage: /usp toggle <ambient|atmosfera|ds|weather|footsteps|armor>"), false);
                    return;
                }
                cfg.soundscapePreset = SoundscapePreset.CUSTOM_MIX;
                String mod = parts[2].toLowerCase(Locale.ROOT).replace('-', '_');
                String label;
                boolean newState;
                switch (mod) {
                    case "as", "ambient", "ambientsounds", "ambient_sounds" -> {
                        cfg.enableAmbientSounds = !cfg.enableAmbientSounds;
                        label = "AmbientSounds";
                        newState = cfg.enableAmbientSounds;
                    }
                    case "atmo", "atmosfera", "atmosphere" -> {
                        cfg.enableAtmosfera = !cfg.enableAtmosfera;
                        label = "Atmosfera";
                        newState = cfg.enableAtmosfera;
                    }
                    case "ds", "dsr", "dynamic", "dynamic_surroundings", "dynamicsurroundings" -> {
                        cfg.enableDynamicSurroundings = !cfg.enableDynamicSurroundings;
                        label = "Dynamic Surroundings";
                        newState = cfg.enableDynamicSurroundings;
                    }
                    case "iw", "weather", "immersive_weather", "immersiveweather" -> {
                        cfg.enableImmersiveWeather = !cfg.enableImmersiveWeather;
                        label = "Immersive Weather";
                        newState = cfg.enableImmersiveWeather;
                    }
                    case "pf", "footsteps", "presence", "presence_footsteps", "presencefootsteps" -> {
                        cfg.enablePresenceFootsteps = !cfg.enablePresenceFootsteps;
                        label = "Presence Footsteps";
                        newState = cfg.enablePresenceFootsteps;
                    }
                    case "armor" -> {
                        cfg.enableArmorFootsteps = !cfg.enableArmorFootsteps;
                        label = "Armor Footsteps";
                        newState = cfg.enableArmorFootsteps;
                    }
                    default -> {
                        mc.player.displayClientMessage(Component.literal("[USP] Unknown module '" + parts[2] + "'. Use: ambient, atmosfera, ds, weather, footsteps, armor."), false);
                        return;
                    }
                }
                Config.save();
                AmbientSoundscapeEngine.getInstance().stopAll();
                mc.player.displayClientMessage(Component.literal("[USP] " + label + " -> " + (newState ? "ON" : "OFF") + " (Custom Mix)"), false);
            }
            case "mix" -> {
                if (parts.length < 3) {
                    mc.player.displayClientMessage(Component.literal("[USP] Usage: /usp mix <modules...> (e.g. /usp mix ambient footsteps | /usp mix ds weather | /usp mix atmosfera)"), false);
                    return;
                }
                cfg.soundscapePreset = SoundscapePreset.CUSTOM_MIX;
                cfg.enableAmbientSounds = false;
                cfg.enableAtmosfera = false;
                cfg.enableDynamicSurroundings = false;
                cfg.enableImmersiveWeather = false;
                cfg.enablePresenceFootsteps = false;
                StringBuilder active = new StringBuilder();
                for (int i = 2; i < parts.length; i++) {
                    String m = parts[i].toLowerCase(Locale.ROOT).replace('-', '_');
                    switch (m) {
                        case "all" -> {
                            cfg.enableAmbientSounds = true;
                            cfg.enableAtmosfera = true;
                            cfg.enableDynamicSurroundings = true;
                            cfg.enableImmersiveWeather = true;
                            cfg.enablePresenceFootsteps = true;
                            active.append("ALL ");
                        }
                        case "as", "ambient", "ambientsounds", "ambient_sounds" -> { cfg.enableAmbientSounds = true; active.append("AmbientSounds "); }
                        case "atmo", "atmosfera", "atmosphere" -> { cfg.enableAtmosfera = true; active.append("Atmosfera "); }
                        case "ds", "dsr", "dynamic", "dynamic_surroundings", "dynamicsurroundings" -> { cfg.enableDynamicSurroundings = true; active.append("DynamicSurroundings "); }
                        case "iw", "weather", "immersive_weather", "immersiveweather" -> { cfg.enableImmersiveWeather = true; active.append("ImmersiveWeather "); }
                        case "pf", "footsteps", "presence", "presence_footsteps", "presencefootsteps" -> { cfg.enablePresenceFootsteps = true; active.append("PresenceFootsteps "); }
                        default -> {
                            ResourcePackPresetManager.DetectedPackPreset rp = ResourcePackPresetManager.activatePackPreset(parts[i]);
                            if (rp != null) active.append("Pack:").append(rp.displayName).append(" ");
                        }
                    }
                }
                Config.save();
                AmbientSoundscapeEngine.getInstance().stopAll();
                mc.player.displayClientMessage(Component.literal("[USP] Custom Mix active: " + (active.length() == 0 ? "Vanilla Acoustic Only" : active.toString().trim())), false);
            }
            case "preset" -> {
                if (parts.length < 3) {
                    mc.player.displayClientMessage(Component.literal("[USP] Active preset: " + cfg.soundscapePreset.key()
                            + " | Resource pack preset: " + cfg.activeResourcePackPreset
                            + ". Use /usp presets, /usp preset <name>, /usp toggle <module>, or /usp mix <m1> <m2>"), false);
                    return;
                }
                String arg = trimmed.substring(trimmed.indexOf(parts[2])).trim();
                SoundscapePreset builtIn = SoundscapePreset.fromName(arg);
                if (builtIn != null) {
                    builtIn.applyTogglesTo(cfg);
                    cfg.soundscapePreset = builtIn;
                    cfg.activeResourcePackPreset = "AUTO";
                    Config.save();
                    AmbientSoundscapeEngine.getInstance().stopAll();
                    mc.player.displayClientMessage(Component.literal("[USP] Switched soundscape preset to " + builtIn.key() + "."), false);
                    return;
                }
                ResourcePackPresetManager.DetectedPackPreset matched = ResourcePackPresetManager.activatePackPreset(arg);
                if (matched != null) {
                    mc.player.displayClientMessage(Component.literal("[USP] Activated resource pack preset: "
                            + matched.displayName + " (" + matched.oggCount + " sounds, " + matched.kind + ")."), false);
                    return;
                }
                mc.player.displayClientMessage(Component.literal("[USP] Unknown preset '" + arg + "'. Run /usp presets to list all options."), false);
            }
            case "compat" -> {
                ResourcePackPresetManager.forceRescan();
                mc.player.displayClientMessage(Component.literal("[USP] External mods: " + ModCompat.formatSummary()
                        + " | Detected sound packs: " + ResourcePackPresetManager.getDetectedPresets().size()), false);
            }
            case "backend" -> {
                if (parts.length < 3) {
                    mc.player.displayClientMessage(Component.literal("[USP] Current backend mode: " + cfg.acousticBackend + " (active: " + pipeline.getActiveBackendLabel() + "). Usage: /usp backend <auto|native|java>"), false);
                    return;
                }
                switch (parts[2].toLowerCase(Locale.ROOT)) {
                    case "auto" -> cfg.acousticBackend = AcousticBackendMode.AUTO;
                    case "native", "native_only", "rust" -> cfg.acousticBackend = AcousticBackendMode.NATIVE_ONLY;
                    case "java", "java_only", "fallback" -> cfg.acousticBackend = AcousticBackendMode.JAVA_ONLY;
                    default -> {
                        mc.player.displayClientMessage(Component.literal("[USP] Unknown backend: " + parts[2] + ". Use auto, native, or java."), false);
                        return;
                    }
                }
                Config.save();
                pipeline.requestBackendReload();
                mc.player.displayClientMessage(Component.literal("[USP] Switched backend mode to " + cfg.acousticBackend + "."), false);
            }
            default -> mc.player.displayClientMessage(Component.literal("[USP] Commands: /usp status | /usp presets | /usp preset <name> | /usp toggle <ambient|atmosfera|ds|weather|footsteps|armor> | /usp mix <m1> <m2> | /usp compat | /usp backend <auto|native|java> | /usp overlay | /usp reload"), false);
        }
    }
}
