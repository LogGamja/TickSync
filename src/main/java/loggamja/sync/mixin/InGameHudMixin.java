package loggamja.sync.mixin;

import loggamja.sync.TickSyncHUDManager;
import loggamja.sync.engine.TickSyncEngine;
import loggamja.sync.TickSyncConfig;
import net.minecraft.client.Minecraft;
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor;
//?} else {
/*import net.minecraft.client.gui.GuiGraphics;
*///?}
//? if >=26.2 {
import net.minecraft.client.gui.Hud;
//?} else {
/*import net.minecraft.client.gui.Gui;
*///?}
import net.minecraft.client.DeltaTracker;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 26.2부터 HUD 그리기가 Gui에서 Hud로 분리됨
//? if >=26.2 {
@Mixin(Hud.class)
//?} else {
/*@Mixin(Gui.class)
*///?}
public abstract class InGameHudMixin {
    @Shadow @Final private Minecraft minecraft;

    // 26.4부터 DeltaTracker를 받지 않음
    //? if >=26.4 {
    /*@Inject(method = "extractRenderState", at = @At("HEAD"))
    private void ticksync$onRender(GuiGraphicsExtractor context, CallbackInfo ci) {
    *///?} else if >=26.1 {
    @Inject(method = "extractRenderState", at = @At("HEAD"))
    private void ticksync$onRender(GuiGraphicsExtractor context, DeltaTracker tickCounter, CallbackInfo ci) {
    //?} else {
    /*@Inject(method = "render", at = @At("HEAD"))
    private void ticksync$onRender(GuiGraphics context, DeltaTracker tickCounter, CallbackInfo ci) {
    *///?}
        if (minecraft.player == null) return;

        TickSyncConfig cfg = TickSyncConfig.INSTANCE;
        if (!cfg.useDebugScreen) return;

        final int space = 8;
        final int term = 10;

        // 안정성
        String text4 = "Stability: " + TickSyncHUDManager.INSTANCE.packetRange + "ms";
        int x4 = minecraft.getWindow().getGuiScaledWidth() - space;
        int y4 = space;
        x4 -= minecraft.font.width(text4);
        ticksync$drawText(context, text4, x4, y4, 0xFFFFFF00, true);

        // 딜레이
        String text = "Tick Delay: " + TickSyncHUDManager.INSTANCE.avgPacketDelay + "ms";
        int x = minecraft.getWindow().getGuiScaledWidth() - space;
        int y = space + term;
        x -= minecraft.font.width(text);
        ticksync$drawText(context, text, x, y, 0xFF00FFFF, true);

        // 싱크가 불가능하다고 알리는 텍스트
        if (!TickSyncHUDManager.INSTANCE.canSync) {
            String text3 = "\uD83D\uDEC7";
            int x3 = minecraft.getWindow().getGuiScaledWidth() - 90;
            int y3 = space + term;
            x3 -= minecraft.font.width(text3);
            ticksync$drawText(context, text3, x3, y3, 0xFFFF0000, true);
        }

        // 싱크 중임을 알리는 텍스트
        if (TickSyncHUDManager.INSTANCE.syncTextAlpha > 0 && TickSyncHUDManager.INSTANCE.canSync) {
            String text3 = "\uD83D\uDD04";
            int x3 = minecraft.getWindow().getGuiScaledWidth() - 90;
            int y3 = space + term;
            x3 -= minecraft.font.width(text3);
            ticksync$drawText(context, text3, x3, y3, 0xFF00FFFF, true);
        }

        // histogram by towercrain
        var histogramHeight = space + term * 2;
        var histogramSize = TickSyncEngine.SAMPLING_RANGE;
        int x2 = minecraft.getWindow().getGuiScaledWidth() - space;
        x2 -= histogramSize;

        for (int i = 0; i < histogramSize; i++) {
            float c3Intensity = TickSyncHUDManager.INSTANCE.packetDelayHistogram[i];
            float c3r = c3Intensity;
            float c3g = c3Intensity;
            float c3b = c3Intensity;
            if (i < 25) { c3r *= 0.01f; c3g *= 0.10f; c3b *= 1.00f; }
            else                   { c3r *= 1.00f; c3g *= 0.10f; c3b *= 0.01f; }
            if (i % 50 == 0)       { c3r += 0.01f; c3g += 0.10f; c3b += 0.01f; }
            int c3fr = Math.clamp(Math.round(255.0 * Math.pow(Math.max(c3r, 0.0), 1.0/2.2)), 0, 255);
            int c3fg = Math.clamp(Math.round(255.0 * Math.pow(Math.max(c3g, 0.0), 1.0/2.2)), 0, 255);
            int c3fb = Math.clamp(Math.round(255.0 * Math.pow(Math.max(c3b, 0.0), 1.0/2.2)), 0, 255);
            int c3color = 0xFF000000 | (c3fr << 16) | (c3fg << 8) | c3fb;
            ticksync$drawText(context, "|", x2 + histogramSize - (i + 1), histogramHeight, c3color, false);
        }
    }

    @Unique
    //? if >=26.1 {
    private void ticksync$drawText(GuiGraphicsExtractor context, String text, int x, int y, int color, boolean shadow) {
        context.text(minecraft.font, text, x, y, color, shadow);
    }
    //?} else {
    /*private void ticksync$drawText(GuiGraphics context, String text, int x, int y, int color, boolean shadow) {
        context.drawString(minecraft.font, text, x, y, color, shadow);
    }
    *///?}
}
