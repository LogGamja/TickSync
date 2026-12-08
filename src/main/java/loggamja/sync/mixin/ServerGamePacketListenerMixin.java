package loggamja.sync.mixin;

import loggamja.sync.server.TickSyncSession;
import loggamja.sync.server.TickSyncSessionHolder;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
//? if >=1.21.2 {
import loggamja.sync.server.TickSyncServer;
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//?}

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerMixin implements TickSyncSessionHolder {
    @Unique
    private final TickSyncSession ticksync$session = new TickSyncSession((ServerGamePacketListenerImpl) (Object) this);

    @Override
    public TickSyncSession ticksync$getSession() {
        return ticksync$session;
    }

    //? if >=1.21.2 {
    // 서버 스레드에서 한 번 더 불리므로, 도착 시각을 알 수 있는 네트워크 스레드 쪽만 사용
    @Inject(method = "handleClientTickEnd", at = @At("HEAD"))
    private void ticksync$onClientTickEnd(ServerboundClientTickEndPacket packet, CallbackInfo ci) {
        if (TickSyncServer.server != null && !TickSyncServer.server.isSameThread()) {
            ticksync$session.onClientTickEndPacket();
        }
    }
    //?}
}
