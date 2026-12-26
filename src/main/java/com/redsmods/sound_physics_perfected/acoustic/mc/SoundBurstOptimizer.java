package com.redsmods.sound_physics_perfected.acoustic.mc;

import com.redsmods.sound_physics_perfected.config.Config;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Zero-allocation per-tick sound burst coalescer and startup pacer.
 * Prevents render-thread stalls and OpenAL channel starvation during extreme bursts
 * (chain explosions, dense mob farms, raids) without ever dropping UI, music, or looping ambience.
 */
public final class SoundBurstOptimizer {
    public enum Decision {
        PLAY_NOW,
        DROP_DUPLICATE,
        DEFER
    }

    private static final int TABLE_SIZE = 256;
    private static final int TABLE_MASK = TABLE_SIZE - 1;
    private static final int MAX_DEFERRED = 64;
    private static final long MAX_DEFER_AGE_TICKS = 2L;

    private static final SoundBurstOptimizer INSTANCE = new SoundBurstOptimizer();

    private final long[] cellKeys = new long[TABLE_SIZE];
    private final int[] cellCounts = new int[TABLE_SIZE];
    private final long[] cellStamp = new long[TABLE_SIZE];

    private final SoundInstance[] deferredSounds = new SoundInstance[MAX_DEFERRED];
    private final long[] deferredTick = new long[MAX_DEFERRED];
    private int deferHead = 0;
    private int deferTail = 0;
    private int deferSize = 0;

    private long activeTick = -1L;
    private int startedThisTick = 0;
    private boolean replayingDeferred = false;

    private final AtomicLong coalescedTotal = new AtomicLong(0L);
    private final AtomicLong deferredTotal = new AtomicLong(0L);

    private SoundBurstOptimizer() {}

    public static SoundBurstOptimizer getInstance() {
        return INSTANCE;
    }

    public Decision evaluate(SoundInstance sound, long currentTick) {
        if (sound == null || replayingDeferred) {
            return Decision.PLAY_NOW;
        }
        Config cfg = Config.getInstance();
        if (cfg == null || !cfg.enableBurstOptimization) {
            return Decision.PLAY_NOW;
        }

        // Never drop or defer UI, music, records, voice, relative, or looping sounds
        if (sound.isRelative() || sound.isLooping() || sound.getAttenuation() == SoundInstance.Attenuation.NONE) {
            return Decision.PLAY_NOW;
        }
        SoundSource src = sound.getSource();
        if (src == SoundSource.MASTER || src == SoundSource.MUSIC || src == SoundSource.RECORDS || src == SoundSource.VOICE) {
            return Decision.PLAY_NOW;
        }

        if (currentTick != activeTick) {
            activeTick = currentTick;
            startedThisTick = 0;
        }

        ResourceLocation loc = sound.getLocation();
        int idHash = loc != null ? loc.hashCode() : 0;
        int qx = ((int) Math.floor(sound.getX())) >> 1;
        int qy = ((int) Math.floor(sound.getY())) >> 1;
        int qz = ((int) Math.floor(sound.getZ())) >> 1;
        long key = ((long) idHash << 32)
                ^ (((long) (qx & 0x3FF)) << 20)
                ^ (((long) (qy & 0x3FF)) << 10)
                ^ ((long) (qz & 0x3FF));

        int maxSame = Math.max(1, cfg.maxIdenticalSoundsPerTick);
        int slot = (int) ((key ^ (key >>> 32)) * 0x9E3779B9L) & TABLE_MASK;
        for (int probe = 0; probe < 8; probe++) {
            int idx = (slot + probe) & TABLE_MASK;
            if (cellStamp[idx] != currentTick) {
                cellStamp[idx] = currentTick;
                cellKeys[idx] = key;
                cellCounts[idx] = 1;
                break;
            }
            if (cellKeys[idx] == key) {
                if (cellCounts[idx] >= maxSame) {
                    coalescedTotal.incrementAndGet();
                    return Decision.DROP_DUPLICATE;
                }
                cellCounts[idx]++;
                break;
            }
        }

        int maxStarts = Math.max(8, cfg.maxSoundStartsPerTick);
        if (startedThisTick >= maxStarts) {
            enqueueDeferred(sound, currentTick);
            deferredTotal.incrementAndGet();
            return Decision.DEFER;
        }

        startedThisTick++;
        return Decision.PLAY_NOW;
    }

    private void enqueueDeferred(SoundInstance sound, long tick) {
        if (deferSize == MAX_DEFERRED) {
            // Overwrite oldest entry to keep latency bounded
            deferredSounds[deferHead] = null;
            deferHead = (deferHead + 1) % MAX_DEFERRED;
            deferSize--;
        }
        deferredSounds[deferTail] = sound;
        deferredTick[deferTail] = tick;
        deferTail = (deferTail + 1) % MAX_DEFERRED;
        deferSize++;
    }

    public void drainDeferred(SoundEngine engine, long currentTick) {
        if (engine == null || deferSize == 0) {
            return;
        }
        Config cfg = Config.getInstance();
        int budget = Math.max(4, Math.min(24, (cfg != null ? cfg.maxSoundStartsPerTick : 32) / 2));
        int played = 0;
        replayingDeferred = true;
        try {
            while (deferSize > 0 && played < budget) {
                SoundInstance s = deferredSounds[deferHead];
                long queuedAt = deferredTick[deferHead];
                deferredSounds[deferHead] = null;
                deferHead = (deferHead + 1) % MAX_DEFERRED;
                deferSize--;
                if (s == null || currentTick - queuedAt > MAX_DEFER_AGE_TICKS) {
                    continue;
                }
                engine.play(s);
                played++;
            }
        } finally {
            replayingDeferred = false;
        }
    }

    public void clear() {
        for (int i = 0; i < MAX_DEFERRED; i++) {
            deferredSounds[i] = null;
        }
        deferHead = 0;
        deferTail = 0;
        deferSize = 0;
        startedThisTick = 0;
    }

    public long getCoalescedTotal() {
        return coalescedTotal.get();
    }

    public long getDeferredTotal() {
        return deferredTotal.get();
    }

    public String formatTelemetry() {
        return String.format(Locale.ROOT, "coalesced=%d, deferred=%d", coalescedTotal.get(), deferredTotal.get());
    }
}
