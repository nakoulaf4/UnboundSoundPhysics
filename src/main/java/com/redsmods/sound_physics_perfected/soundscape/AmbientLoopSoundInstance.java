package com.redsmods.sound_physics_perfected.soundscape;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;

/**
 * Smooth crossfading looping ambient/weather sound channel that follows the listener
 * and fades out cleanly without clicks when leaving a biome or entering indoors.
 */
public final class AmbientLoopSoundInstance extends AbstractTickableSoundInstance {
    private static final float FADE_IN_STEP = 0.025f;
    private static final float FADE_OUT_STEP = 0.035f;

    private final String eventKey;
    private volatile float targetVolume;
    private volatile float targetPitch;
    private volatile boolean fadingOut = false;

    public AmbientLoopSoundInstance(String eventKey, SoundEvent event, SoundSource source, float initialTarget, float pitch) {
        super(event, source, SoundInstance.createUnseededRandom());
        this.eventKey = eventKey;
        this.looping = true;
        this.delay = 0;
        this.attenuation = Attenuation.NONE;
        this.relative = true;
        this.volume = 0.01f;
        this.pitch = pitch;
        this.targetVolume = initialTarget;
        this.targetPitch = pitch;
    }

    public String eventKey() {
        return eventKey;
    }

    public void setTarget(float targetVol, float pitch) {
        this.targetVolume = Math.max(0.0f, Math.min(2.0f, targetVol));
        this.targetPitch = Math.max(0.5f, Math.min(2.0f, pitch));
        this.fadingOut = (this.targetVolume <= 0.005f);
    }

    public void fadeOutAndStop() {
        this.targetVolume = 0.0f;
        this.fadingOut = true;
    }

    public boolean isFadingOut() {
        return fadingOut;
    }

    @Override
    public boolean canStartSilent() {
        return true;
    }

    @Override
    public void tick() {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc != null ? mc.player : null;
        if (player == null || !player.isAlive()) {
            this.stop();
            return;
        }
        this.x = player.getX();
        this.y = player.getEyeY();
        this.z = player.getZ();

        if (this.volume < this.targetVolume) {
            this.volume = Math.min(this.targetVolume, this.volume + FADE_IN_STEP);
        } else if (this.volume > this.targetVolume) {
            this.volume = Math.max(this.targetVolume, this.volume - FADE_OUT_STEP);
        }

        this.pitch += (this.targetPitch - this.pitch) * 0.1f;

        if (this.fadingOut && this.volume <= 0.004f) {
            this.volume = 0.0f;
            this.stop();
        }
    }
}
