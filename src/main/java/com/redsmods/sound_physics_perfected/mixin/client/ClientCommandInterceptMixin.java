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
                StringBuilder sb = new StringBuilder("[USP] Built-in presets: ");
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
            case "preset" -> {
                if (parts.length < 3) {
                    mc.player.displayClientMessage(Component.literal("[USP] Active preset: " + cfg.soundscapePreset.key()
                            + " | Resource pack preset: " + cfg.activeResourcePackPreset
                            + ". Use /usp presets or /usp preset <name>"), false);
                    return;
                }
                String arg = trimmed.substring(trimmed.indexOf(parts[2])).trim();
                SoundscapePreset builtIn = SoundscapePreset.fromName(arg);
                if (builtIn != null) {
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
            default -> mc.player.displayClientMessage(Component.literal("[USP] Commands: /usp status | /usp presets | /usp preset <name> | /usp compat | /usp backend <auto|native|java> | /usp overlay | /usp reload"), false);
        }
    }
}
