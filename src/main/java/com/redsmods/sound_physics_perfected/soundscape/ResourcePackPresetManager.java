package com.redsmods.sound_physics_perfected.soundscape;

import com.redsmods.sound_physics_perfected.SoundPhysicsPerfected;
import com.redsmods.sound_physics_perfected.config.Config;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackRepository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Automatically scans the player's available and enabled Minecraft resource packs for
 * custom or overridden sound assets (sounds.json and ogg files under sounds/) and registers
 * each sound-modifying resource pack as a first-class preset in Unbound Sound Physics.
 */
public final class ResourcePackPresetManager {

    public enum PackKind {
        WEATHER,
        AMBIENT,
        FOOTSTEPS,
        OVERHAUL,
        CUSTOM
    }

    public static final class DetectedPackPreset {
        public final String packId;
        public final String displayName;
        public final String presetKey;
        public final int oggCount;
        public final boolean hasSoundsJson;
        public final boolean enabled;
        public final PackKind kind;

        public DetectedPackPreset(String packId, String displayName, String presetKey,
                                  int oggCount, boolean hasSoundsJson, boolean enabled, PackKind kind) {
            this.packId = packId;
            this.displayName = displayName;
            this.presetKey = presetKey;
            this.oggCount = oggCount;
            this.hasSoundsJson = hasSoundsJson;
            this.enabled = enabled;
            this.kind = kind;
        }
    }

    private static volatile List<DetectedPackPreset> detectedPresets = Collections.emptyList();
    private static volatile String lastSignature = "";

    private ResourcePackPresetManager() {}

    public static List<DetectedPackPreset> getDetectedPresets() {
        return detectedPresets;
    }

    /**
     * Refreshes the list of sound-modifying resource packs whenever the PackRepository changes.
     */
    public static void refreshIfChanged() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return;
        PackRepository repo = mc.getResourcePackRepository();
        if (repo == null) return;

        Collection<Pack> available = repo.getAvailablePacks();
        Collection<String> selectedIds = repo.getSelectedIds();

        StringBuilder sig = new StringBuilder(128);
        for (Pack p : available) {
            sig.append(p.getId()).append('|');
        }
        sig.append("::");
        for (String s : selectedIds) {
            sig.append(s).append('|');
        }
        String currentSig = sig.toString();
        if (currentSig.equals(lastSignature)) {
            return;
        }
        lastSignature = currentSig;
        scanRepository(repo);
    }

    public static void forceRescan() {
        lastSignature = "";
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getResourcePackRepository() != null) {
            scanRepository(mc.getResourcePackRepository());
        }
    }

    private static void scanRepository(PackRepository repo) {
        Set<String> selected = new LinkedHashSet<>(repo.getSelectedIds());
        List<DetectedPackPreset> found = new ArrayList<>();

        for (Pack pack : repo.getAvailablePacks()) {
            String id = pack.getId();
            if (isBuiltInVanillaOrModPack(id)) {
                continue;
            }
            boolean hasSoundsJson = false;
            AtomicInteger oggCounter = new AtomicInteger(0);
            try (PackResources res = pack.open()) {
                for (String ns : res.getNamespaces(PackType.CLIENT_RESOURCES)) {
                    ResourceLocation soundsJson = makeRl(ns, "sounds.json");
                    if (res.getResource(PackType.CLIENT_RESOURCES, soundsJson) != null) {
                        hasSoundsJson = true;
                    }
                    res.listResources(PackType.CLIENT_RESOURCES, ns, "sounds", (loc, supplier) -> {
                        if (loc.getPath().endsWith(".ogg")) {
                            oggCounter.incrementAndGet();
                        }
                    });
                }
            } catch (Throwable ignored) {
                continue;
            }

            int oggs = oggCounter.get();
            if (hasSoundsJson || oggs > 0) {
                String title = pack.getTitle() != null ? pack.getTitle().getString() : id;
                String key = sanitizeKey(id);
                PackKind kind = classifyPack(id + " " + title);
                found.add(new DetectedPackPreset(id, title, key, oggs, hasSoundsJson, selected.contains(id), kind));
            }
        }

        detectedPresets = Collections.unmodifiableList(found);
        if (!found.isEmpty()) {
            SoundPhysicsPerfected.DEBUG_LOGGER.info(
                    "[USP ResourcePacks] Auto-detected {} sound resource pack preset(s): {}",
                    found.size(),
                    found.stream().map(p -> p.displayName + " (" + p.oggCount + " oggs, " + p.kind + ")").toList()
            );
        }
    }

    /**
     * Activates a detected sound resource pack as the active preset, enabling it in Minecraft's
     * PackRepository if it is not yet selected.
     */
    public static DetectedPackPreset activatePackPreset(String query) {
        forceRescan();
        if (query == null || query.isBlank()) return null;
        String q = query.trim().toLowerCase(Locale.ROOT);
        DetectedPackPreset match = null;
        for (DetectedPackPreset p : detectedPresets) {
            if (p.packId.equalsIgnoreCase(q)
                    || p.presetKey.equalsIgnoreCase(q)
                    || p.displayName.equalsIgnoreCase(q)
                    || p.displayName.toLowerCase(Locale.ROOT).contains(q)
                    || p.presetKey.contains(q)) {
                match = p;
                break;
            }
        }
        if (match == null) return null;

        Config cfg = Config.getInstance();
        if (cfg != null) {
            cfg.activeResourcePackPreset = match.packId;
            Config.save();
        }

        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getResourcePackRepository() != null) {
            PackRepository repo = mc.getResourcePackRepository();
            List<String> selected = new ArrayList<>(repo.getSelectedIds());
            if (!selected.contains(match.packId)) {
                selected.add(match.packId);
                repo.setSelected(selected);
                mc.options.updateResourcePacks(repo);
                mc.reloadResourcePacks();
            }
        }
        return match;
    }

    /**
     * Checks whether any currently active user sound pack handles a given category so built-in
     * layers avoid double-playing overlapping weather/ambient/footstep tracks.
     */
    public static boolean activePackOverrides(PackKind category) {
        Config cfg = Config.getInstance();
        if (cfg == null || !cfg.autoDetectSoundResourcePacks) {
            return false;
        }
        String activeId = cfg.activeResourcePackPreset;
        boolean autoMode = activeId == null || activeId.isBlank() || activeId.equalsIgnoreCase("AUTO");

        for (DetectedPackPreset p : detectedPresets) {
            if (!p.enabled) continue;
            if (!autoMode && !p.packId.equals(activeId)) continue;
            if (p.kind == category || p.kind == PackKind.OVERHAUL) {
                return true;
            }
        }
        return false;
    }

    public static DetectedPackPreset getActivePackPreset() {
        Config cfg = Config.getInstance();
        if (cfg == null || !cfg.autoDetectSoundResourcePacks) return null;
        String activeId = cfg.activeResourcePackPreset;
        boolean autoMode = activeId == null || activeId.isBlank() || activeId.equalsIgnoreCase("AUTO");
        for (DetectedPackPreset p : detectedPresets) {
            if (autoMode && p.enabled) {
                return p;
            }
            if (!autoMode && p.packId.equals(activeId)) {
                return p;
            }
        }
        return null;
    }

    private static boolean isBuiltInVanillaOrModPack(String id) {
        if (id == null) return true;
        String lower = id.toLowerCase(Locale.ROOT);
        return lower.equals("vanilla")
                || lower.equals("mod_resources")
                || lower.equals("fabric")
                || lower.equals("high_contrast")
                || lower.equals("programmer_art")
                || lower.startsWith("mod/")
                || lower.startsWith("builtin/");
    }

    private static PackKind classifyPack(String text) {
        String s = text.toLowerCase(Locale.ROOT);
        if (s.contains("dynamic") && s.contains("surrounding")) {
            return PackKind.OVERHAUL;
        }
        if (s.contains("weather") || s.contains("rain") || s.contains("storm") || s.contains("thunder")) {
            return PackKind.WEATHER;
        }
        if (s.contains("footstep") || s.contains("step")) {
            return PackKind.FOOTSTEPS;
        }
        if (s.contains("ambient") || s.contains("atmosfera") || s.contains("atmosphere") || s.contains("nature")) {
            return PackKind.AMBIENT;
        }
        return PackKind.CUSTOM;
    }

    private static String sanitizeKey(String raw) {
        String clean = raw.replace("file/", "").replace(".zip", "").trim().toLowerCase(Locale.ROOT);
        return clean.replaceAll("[^a-z0-9_]+", "_").replaceAll("^_+|_+$", "");
    }

    private static ResourceLocation makeRl(String ns, String path) {
        //? if >=1.21 {
        return ResourceLocation.fromNamespaceAndPath(ns, path);
        //?} else {
        /*return new ResourceLocation(ns, path);*/
        //?}
    }
}
