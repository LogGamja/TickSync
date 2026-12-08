package loggamja.sync;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

// 26.2부터 화면 관리가 Minecraft에서 Gui로 옮겨감
public final class ScreenCompat {
    private ScreenCompat() {}

    public static void setScreen(Screen screen) {
        //? if >=26.2 {
        Minecraft.getInstance().gui.setScreen(screen);
        //?} else {
        /*Minecraft.getInstance().setScreen(screen);
        *///?}
    }

    public static Screen currentScreen() {
        //? if >=26.2 {
        return Minecraft.getInstance().gui.screen();
        //?} else {
        /*return Minecraft.getInstance().screen;
        *///?}
    }
}
