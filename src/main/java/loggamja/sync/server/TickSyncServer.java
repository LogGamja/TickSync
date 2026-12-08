package loggamja.sync.server;

import loggamja.sync.TickSyncConfig;
import loggamja.sync.TickSyncProtocol;
import net.fabricmc.api.ModInitializer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
//? if >=1.21.2 {
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
//?}

public class TickSyncServer implements ModInitializer {
    public static volatile MinecraftServer server;

    @Override
    public void onInitialize() {
        TickSyncProtocol.register();

        // 틱 End 패킷은 1.21.2부터 있음

        //? if >=1.21.2 {
        // 싱글플레이·랜의 내장 서버에서도 동작함 | 세계를 나가면 비워서 다음 세계에 남지 않게 함
        TickSyncConfig.INSTANCE.load();
        ServerLifecycleEvents.SERVER_STARTING.register(startingServer -> server = startingServer);
        ServerLifecycleEvents.SERVER_STOPPED.register(stoppedServer -> server = null);

        // 클라이언트 사이드로부터 hello를 받은 경우
        ServerPlayNetworking.registerGlobalReceiver(TickSyncProtocol.Hello.TYPE, (payload, context) ->
            ((TickSyncSessionHolder) context.player().connection).ticksync$getSession().onClientHello(payload.isServerSide()));

        ServerTickEvents.END_SERVER_TICK.register(this::sendPingToClient);
        //?}
    }
    void sendPingToClient(MinecraftServer server) {
        if (TickSyncConfig.INSTANCE.tickSyncMode == TickSyncConfig.TickSyncMode.OFF || server.tickRateManager().isSprinting()) return;

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            ((TickSyncSessionHolder) player.connection).ticksync$getSession().sendPing();
        }
    }
}
