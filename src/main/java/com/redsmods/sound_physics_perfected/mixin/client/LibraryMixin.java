package com.redsmods.sound_physics_perfected.mixin.client;

import com.mojang.blaze3d.audio.Library;
import com.redsmods.sound_physics_perfected.compat.ModCompat;
import com.redsmods.sound_physics_perfected.config.Config;
import org.lwjgl.openal.ALC11;
import org.lwjgl.openal.EXTEfx;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;

/**
 * Configures the OpenAL Soft context and channel pools:
 * 1. Requests 4 EFX auxiliary sends so all 4 multi-decay reverb buses run simultaneously.
 * 2. Expands OpenAL mono/stereo source budgets and Minecraft's static/streaming channel limits
 *    (from vanilla's 255 static / 8 streaming up to 512 static / 32 streaming) so simultaneous
 *    ambient soundscapes, weather layers, footsteps, and combat bursts never starve or cut out.
 *    Automatically yields channel expansion if SoundUnbound is installed.
 */
@Mixin(value = Library.class)
public class LibraryMixin {

    @Unique
    private static IntBuffer usp$contextAttrsBuf = null;

    @ModifyArgs(
            method = "init",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/openal/ALC10;alcCreateContext(JLjava/nio/IntBuffer;)J",
                    remap = false
            )
    )
    private void usp$requestContextAttributes(Args args) {
        IntBuffer orig = args.get(1);
        Config cfg = Config.getInstance();
        boolean expand = (cfg == null || cfg.expandAudioChannels) && !ModCompat.hasExternalSoundUnbound();
        int staticTarget = cfg != null ? Math.max(255, Math.min(cfg.maxStaticChannels, 512)) : 512;
        int streamTarget = cfg != null ? Math.max(8, Math.min(cfg.maxStreamingChannels, 32)) : 24;

        int[] original = orig != null ? usp$toArray(orig.duplicate()) : new int[0];
        int copyLen = (original.length > 0 && original[original.length - 1] == 0) ? original.length - 1 : original.length;
        int extraInts = expand ? 7 : 3; // aux sends (2) + optional mono (2) + stereo (2) + null terminator (1)

        int needed = copyLen + extraInts;
        if (usp$contextAttrsBuf == null || usp$contextAttrsBuf.capacity() < needed) {
            usp$contextAttrsBuf = ByteBuffer.allocateDirect(needed * Integer.BYTES)
                    .order(ByteOrder.nativeOrder())
                    .asIntBuffer();
        }
        IntBuffer buf = usp$contextAttrsBuf;
        buf.clear();
        if (copyLen > 0) {
            buf.put(original, 0, copyLen);
        }
        buf.put(EXTEfx.ALC_MAX_AUXILIARY_SENDS).put(4);
        if (expand) {
            buf.put(ALC11.ALC_MONO_SOURCES).put(Math.min(1024, staticTarget + streamTarget));
            buf.put(ALC11.ALC_STEREO_SOURCES).put(Math.min(64, Math.max(16, streamTarget)));
        }
        buf.put(0).flip();
        args.set(1, buf);
    }

    @ModifyConstant(method = "init", constant = @Constant(intValue = 8, ordinal = 0), require = 0)
    private int usp$expandStreamingChannelCap(int original) {
        if (ModCompat.hasExternalSoundUnbound()) {
            return original;
        }
        Config cfg = Config.getInstance();
        if (cfg == null || !cfg.expandAudioChannels) {
            return original;
        }
        return Math.max(original, Math.min(cfg.maxStreamingChannels, 32));
    }

    @ModifyConstant(method = "init", constant = @Constant(intValue = 255), require = 0)
    private int usp$expandStaticChannelCap(int original) {
        if (ModCompat.hasExternalSoundUnbound()) {
            return original;
        }
        Config cfg = Config.getInstance();
        if (cfg == null || !cfg.expandAudioChannels) {
            return original;
        }
        return Math.max(original, Math.min(cfg.maxStaticChannels, 512));
    }

    @Unique
    private static int[] usp$toArray(IntBuffer buffer) {
        if (buffer.hasArray()) {
            if (buffer.arrayOffset() == 0 && buffer.position() == 0 && buffer.limit() == buffer.array().length) {
                return buffer.array();
            }
            return Arrays.copyOfRange(
                    buffer.array(),
                    buffer.arrayOffset() + buffer.position(),
                    buffer.arrayOffset() + buffer.limit()
            );
        }
        buffer.rewind();
        int[] arr = new int[buffer.remaining()];
        buffer.get(arr);
        return arr;
    }
}
