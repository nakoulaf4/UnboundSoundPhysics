package com.redsmods.sound_physics_perfected.soundscape;

import com.redsmods.sound_physics_perfected.compat.ModCompat;
import com.redsmods.sound_physics_perfected.config.Config;
import com.redsmods.sound_physics_perfected.config.SoundscapePreset;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;

import java.util.HashMap;
import java.util.Map;

/**
 * Built-in surface-aware footstep, landing, and foliage brush engine powered by
 * Presence Footsteps (MIT) audio assets. Every footstep plays at the player's foot
 * coordinates so it automatically enters Unbound Sound Physics' Rust 4-bus EFX raytracer.
 */
public final class PresenceFootstepEngine {
    private static final PresenceFootstepEngine INSTANCE = new PresenceFootstepEngine();

    private final Map<String, SoundEvent> eventCache = new HashMap<>();

    private double lastX = Double.NaN;
    private double lastY = Double.NaN;
    private double lastZ = Double.NaN;
    private double stepAccum = 0.0;
    private double brushAccum = 0.0;
    private boolean wasOnGround = true;
    private double fallPeakY = 0.0;
    private boolean alternateFoot = false;

    private PresenceFootstepEngine() {}

    public static PresenceFootstepEngine getInstance() {
        return INSTANCE;
    }

    public void reset() {
        lastX = Double.NaN;
        stepAccum = 0.0;
        brushAccum = 0.0;
        wasOnGround = true;
    }

    public boolean isEffectivelyEnabled() {
        Config cfg = Config.getInstance();
        if (cfg == null || !cfg.enablePresenceFootsteps || cfg.footstepsVolume <= 0.01f) {
            return false;
        }
        SoundscapePreset preset = cfg.soundscapePreset != null ? cfg.soundscapePreset : SoundscapePreset.UNBOUND_ALL_IN_ONE;
        if (!preset.enablesFootstepsLayer()) {
            return false;
        }
        if (ModCompat.hasExternalPresenceFootsteps()) {
            return false;
        }
        return !ResourcePackPresetManager.activePackOverrides(ResourcePackPresetManager.PackKind.FOOTSTEPS);
    }

    public boolean shouldSuppressVanillaStep(ResourceLocation soundId, double sx, double sy, double sz) {
        if (!isEffectivelyEnabled()) return false;
        Config cfg = Config.getInstance();
        if (cfg == null || !cfg.suppressVanillaFootsteps || soundId == null) return false;
        if (!soundId.getPath().endsWith(".step")) return false;
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc != null ? mc.player : null;
        if (player == null) return false;
        double dx = sx - player.getX();
        double dy = sy - player.getY();
        double dz = sz - player.getZ();
        return (dx * dx + dy * dy + dz * dz) <= 3.0;
    }

    public void tick(ClientLevel level, LocalPlayer player) {
        if (level == null || player == null || !isEffectivelyEnabled()) {
            reset();
            return;
        }
        if (player.isSpectator() || player.isPassenger()) {
            lastX = player.getX();
            lastY = player.getY();
            lastZ = player.getZ();
            return;
        }

        double x = player.getX();
        double y = player.getY();
        double z = player.getZ();
        if (Double.isNaN(lastX)) {
            lastX = x;
            lastY = y;
            lastZ = z;
            wasOnGround = player.onGround();
            fallPeakY = y;
            return;
        }

        double dx = x - lastX;
        double dz = z - lastZ;
        double horizDist = Math.sqrt(dx * dx + dz * dz);
        lastX = x;
        lastY = y;
        lastZ = z;

        // Ignore teleports
        if (horizDist > 4.0) {
            stepAccum = 0.0;
            return;
        }

        Config cfg = Config.getInstance();
        float volMult = Math.max(0.0f, Math.min(2.0f, cfg != null ? cfg.footstepsVolume : 0.8f));
        boolean onGround = player.onGround();
        boolean sneaking = player.isShiftKeyDown();
        boolean sprinting = player.isSprinting();
        boolean inWater = player.isInWater();

        BlockPos footPos = BlockPos.containing(x, y - 0.12, z);
        BlockState under = level.getBlockState(footPos);
        if (under.isAir()) {
            under = level.getBlockState(footPos.below());
        }
        BlockState inside = level.getBlockState(BlockPos.containing(x, y + 0.15, z));

        // 1. Landing impact
        if (!wasOnGround && onGround) {
            double fallDist = Math.max(0.0, fallPeakY - y);
            if (fallDist > 0.35) {
                String surface = classifySurface(under, inWater);
                float landVol = (float) Math.min(1.15, (0.45 + fallDist * 0.14) * volMult);
                playStep(level, x, y, z, "pf." + surface, landVol, 0.86f);
            }
        } else if (!onGround) {
            if (wasOnGround) {
                fallPeakY = y;
                // Subtle takeoff step
                String surface = classifySurface(under, inWater);
                playStep(level, x, y, z, "pf." + surface, 0.32f * volMult, 1.12f);
            } else if (y > fallPeakY) {
                fallPeakY = y;
            }
        }
        wasOnGround = onGround;

        // 2. Walking / sprinting / wading footsteps
        if (onGround && horizDist > 0.005) {
            double stride = sprinting ? 1.55 : (sneaking ? 1.85 : 1.75);
            stepAccum += horizDist;
            if (stepAccum >= stride) {
                stepAccum -= stride;
                alternateFoot = !alternateFoot;
                String surface = classifySurface(under, inWater);
                float stepVol = (sprinting ? 0.62f : (sneaking ? 0.24f : 0.44f)) * volMult;
                float basePitch = (sprinting ? 1.08f : (sneaking ? 0.90f : 1.0f)) + (alternateFoot ? 0.03f : -0.03f);
                playStep(level, x, y, z, "pf." + surface, stepVol, basePitch);
            }
        }

        // 3. Foliage / tall grass / bush rustle when walking through non-solid plants
        if (horizDist > 0.01 && isFoliageBrush(inside)) {
            brushAccum += horizDist;
            if (brushAccum >= 1.35) {
                brushAccum -= 1.35;
                playStep(level, x, y + 0.4, z, "pf.brush", 0.38f * volMult, 1.0f);
            }
        }
    }

    private boolean isFoliageBrush(BlockState state) {
        if (state == null || state.isAir()) return false;
        Block b = state.getBlock();
        return state.is(BlockTags.FLOWERS)
                || state.is(BlockTags.SAPLINGS)
                || state.is(BlockTags.CROPS)
                || b == Blocks.FERN
                || b == Blocks.LARGE_FERN
                || b == Blocks.DEAD_BUSH
                || b == Blocks.SWEET_BERRY_BUSH
                || b == Blocks.VINE
                || b == Blocks.SUGAR_CANE
                || b.getDescriptionId().contains("grass");
    }

    private String classifySurface(BlockState state, boolean inWater) {
        if (inWater) return "water";
        if (state == null || state.isAir()) return "stone";
        if (state.getFluidState().is(FluidTags.WATER)) return "water";

        Block b = state.getBlock();
        if (state.is(BlockTags.SNOW)) return "snow";
        if (state.is(BlockTags.ICE)) return "ice";
        if (state.is(BlockTags.WOOL) || state.is(BlockTags.WOOL_CARPETS)) return "rug";
        if (state.is(BlockTags.LEAVES)) return "leaves";
        if (state.is(BlockTags.SAND)) return "sand";
        if (b == Blocks.GRAVEL || b == Blocks.SUSPICIOUS_GRAVEL) return "gravel";
        if (b == Blocks.MUD || b == Blocks.MUDDY_MANGROVE_ROOTS || b == Blocks.SOUL_SAND || b == Blocks.SOUL_SOIL) return "mud";
        if (b == Blocks.GRASS_BLOCK || b == Blocks.MOSS_BLOCK || b == Blocks.MYCELIUM || b == Blocks.PODZOL) return "grass";
        if (state.is(BlockTags.DIRT)) return "dirt";
        if (state.is(BlockTags.PLANKS) || state.is(BlockTags.WOODEN_SLABS) || state.is(BlockTags.WOODEN_STAIRS)) return "squeakywood";
        if (state.is(BlockTags.LOGS) || state.is(BlockTags.WOODEN_FENCES)) return "wood";
        if (b == Blocks.IRON_BARS || b.getDescriptionId().contains("chain")) return "chain";

        SoundType st = state.getSoundType();
        if (st == SoundType.GLASS) return "glass";
        if (st == SoundType.METAL || st == SoundType.COPPER || st == SoundType.ANVIL || st == SoundType.NETHERITE_BLOCK) return "metalbox";
        if (st == SoundType.DEEPSLATE || st == SoundType.DEEPSLATE_BRICKS || st == SoundType.DEEPSLATE_TILES || st == SoundType.POLISHED_DEEPSLATE || st == SoundType.AMETHYST) return "marble";
        if (st == SoundType.WOOD || st == SoundType.BAMBOO_WOOD || st == SoundType.CHERRY_WOOD) return "wood";
        if (st == SoundType.GRASS) return "grass";
        if (st == SoundType.GRAVEL) return "gravel";
        if (st == SoundType.SAND) return "sand";
        if (st == SoundType.SNOW || st == SoundType.POWDER_SNOW) return "snow";
        if (st == SoundType.WOOL) return "rug";
        return "stone";
    }

    private void playStep(ClientLevel level, double x, double y, double z, String eventKey, float volume, float basePitch) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return;
        SoundManager sm = mc.getSoundManager();
        if (sm == null) return;
        RandomSource rng = level.getRandom();
        float pitch = Math.max(0.6f, Math.min(1.5f, basePitch + (rng.nextFloat() - 0.5f) * 0.14f));
        SoundEvent ev = eventCache.computeIfAbsent(eventKey, k -> SoundEvent.createVariableRangeEvent(makeRl(k)));
        SimpleSoundInstance inst = new SimpleSoundInstance(ev, SoundSource.PLAYERS, volume, pitch, rng, x, y + 0.05, z);
        sm.play(inst);
    }

    private static ResourceLocation makeRl(String path) {
        //? if >=1.21 {
        return ResourceLocation.fromNamespaceAndPath("unbound_sound_physics", path);
        //?} else {
        /*return new ResourceLocation("unbound_sound_physics", path);*/
        //?}
    }
}
