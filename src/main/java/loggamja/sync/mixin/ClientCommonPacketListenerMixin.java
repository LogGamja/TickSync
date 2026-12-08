package loggamja.sync.mixin;

import loggamja.sync.TickSyncMain;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientCommonPacketListenerImpl.class)
public class ClientCommonPacketListenerMixin {
    // 엔티티 패킷처럼 네트워크 스레드와 메인 스레드에서 한 번씩 불림
    @Inject(method = "handlePing", at = @At("HEAD"))
    private void ticksync$onPing(ClientboundPingPacket packet, CallbackInfo ci) {
        TickSyncMain.INSTANCE.onPing(packet.getId());
    }
}
