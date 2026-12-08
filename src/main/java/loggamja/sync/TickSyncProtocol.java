package loggamja.sync;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
//? if >=26.1 {
import net.minecraft.resources.Identifier;
//?} else {
/*import net.minecraft.resources.ResourceLocation;
*///?}

public final class TickSyncProtocol {
    // 서버 모드가 매 틱 끝에 보내는 Ping | 클라 모드는 엔티티 패킷 대신 이걸로 측정
    public static final int PING_ID = 0x54535943; // T S Y C

    // 클라 모드의 틱 동기화 설정 | 서버사이드가 아니면 서버는 그 클라를 보정하지 않음
    public record Hello(boolean isServerSide) implements CustomPacketPayload {
        //? if >=26.1 {
        public static final Type<Hello> TYPE = new Type<>(Identifier.fromNamespaceAndPath("ticksync", "hello"));
        //?} else {
        /*public static final Type<Hello> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("ticksync", "hello"));
        *///?}
        public static final StreamCodec<RegistryFriendlyByteBuf, Hello> CODEC = StreamCodec.composite(ByteBufCodecs.BOOL, Hello::isServerSide, Hello::new);

        @Override
        public Type<Hello> type() { return TYPE; }
    }

    // 보내는 쪽과 받는 쪽 모두 등록해야 함
    public static void register() {
        //? if >=26.1 {
        PayloadTypeRegistry.serverboundPlay().register(Hello.TYPE, Hello.CODEC);
        //?} else {
        /*PayloadTypeRegistry.playC2S().register(Hello.TYPE, Hello.CODEC);
        *///?}
    }
}
