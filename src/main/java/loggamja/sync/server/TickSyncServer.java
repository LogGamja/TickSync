package loggamja.sync.server;

import loggamja.sync.TickSyncConfig;
import net.fabricmc.api.ModInitializer;
import net.minecraft.server.MinecraftServer;
//? if >=1.21.2 {
import net.fabricmc.api.EnvType;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.level.ServerPlayer;
//?}

public class TickSyncServer implements ModInitializer {
    public static volatile MinecraftServer server;

    @Override
    public void onInitialize() {
        // 틱 End 패킷은 1.21.2부터 있음

        //? if >=1.21.2 {
        if (FabricLoader.getInstance().getEnvironmentType() != EnvType.SERVER) return;

        TickSyncConfig.INSTANCE.load();
        ServerLifecycleEvents.SERVER_STARTING.register(startingServer -> server = startingServer);

        // 틱이 끝날 때 엔티티 패킷 바로 뒤에 패킷을 전송
        ServerTickEvents.END_SERVER_TICK.register(tickingServer -> {
            if (tickingServer.tickRateManager().isSprinting()) return;

            for (ServerPlayer player : tickingServer.getPlayerList().getPlayers()) {
                ((TickSyncSessionHolder) player.connection).ticksync$getSession().sendPing();
            }
        });
        //?}
    }
}
