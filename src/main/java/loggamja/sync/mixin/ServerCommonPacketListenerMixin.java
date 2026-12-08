package loggamja.sync.mixin;

import loggamja.sync.server.TickSyncSessionHolder;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerCommonPacketListenerImpl.class)
public class ServerCommonPacketListenerMixin {
    // handlePong은 빈 메서드라 네트워크 스레드에서만 불림
    @Inject(method = "handlePong", at = @At("HEAD"))
    private void ticksync$onPong(ServerboundPongPacket packet, CallbackInfo ci) {
        if ((Object) this instanceof TickSyncSessionHolder holder) {
            holder.ticksync$getSession().onPongArrived(packet.getId());
        }
    }
}
