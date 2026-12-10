package loggamja.sync;

import loggamja.sync.engine.TickSyncEngine;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.TickRateManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class TickSyncMain implements ClientModInitializer {
    public static final String MOD_ID = "ticksync";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    final TickSyncEngine engine = new TickSyncEngine();

    // 서버사이드가 있으면 엔티티 패킷 대신 매 틱 오는 Ping으로 측정
    volatile boolean isServerSideExist;

    // 서버사이드에 마지막으로 알린 설정 | 바뀌면 다시 보냄
    TickSyncConfig.TickSyncMode sentTickSyncMode;

    boolean isTickRateChangedLastTick;
    boolean isPacketReceivedThisTick;
    boolean isPacketRangeUpdatedThisTick;

    public int packetRange;
    public int avgPacketDelay;

    long lastServerPacketTime = System.currentTimeMillis();
    long lastPacketRangeUpdatedTime = System.currentTimeMillis();

    // 놓친 틱의 시작 시각 | 0이면 보류 중인 샘플 없음
    long pendingMissedTickTime;

    public float clientTPS = 20;
    public float serverTPS = 20;

    public static TickSyncMain INSTANCE;

    @Override
    public void onInitializeClient() {
        INSTANCE = this;

        ClientTickEvents.START_CLIENT_TICK.register(client -> this.onClientTickStart());
        ClientTickEvents.END_CLIENT_TICK.register(client -> this.onClientTickEnd());

        // 퇴장 시 틱 레이트 초기화
        ClientPlayConnectionEvents.DISCONNECT.register((client, handler) -> {
            setTickRate(20);
            serverTPS = 20;
            clientTPS = 20;
        });
        // 접속 완료 후 초기화
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            serverTPS = 20;
            clientTPS = 20;
            setTickRate(20);

            // 직전 세션 상태가 새 서버로 새어 들어오는 것 방지
            isTickRateChangedLastTick = false;
            lastServerPacketTime = System.currentTimeMillis();
            pendingMissedTickTime = 0;
            isServerSideExist = false;
            engine.reset();

            sentTickSyncMode = null; // 새 서버에 설정을 다시 보냄
        });

        TickSyncConfig.INSTANCE.load();
    }

    public void onPing(int id) {
        if (id != TickSyncProtocol.PING_ID) return;

        isServerSideExist = true;
        onReferencePacket();
    }
    public void onEntityPacket() {
        if (!isServerSideExist) onReferencePacket();
    }
    void onReferencePacket() {
        final long now = System.currentTimeMillis();

        if (Minecraft.getInstance().isSameThread()) {
            // 패킷 자체가 한 틱 비는 걸 weirdSync로 오진하지 않도록 함
            if (pendingMissedTickTime != 0 && now - pendingMissedTickTime < engine.getTickDuration() / 2) {
                final int missedTickDelay = (int)(pendingMissedTickTime - lastServerPacketTime);

                engine.addToTickDeltaBuffer(missedTickDelay);
                TickSyncHUDManager.INSTANCE.addToDebugHistogram(missedTickDelay);
            }
            pendingMissedTickTime = 0;

            // 틱에 반영되는 시점인 Render 스레드의 시간을 사용
            lastServerPacketTime = now;
            isPacketReceivedThisTick = true;
        }
        else {
            // Netty 에서 온 패킷을 기준으로 네트워크 안정성 판단
            if (!isPacketRangeUpdatedThisTick) {
                final int delta = (int)(now - lastPacketRangeUpdatedTime);

                engine.autoMarginEngine.onPacketArrived(delta, engine.getTickDuration());
                lastPacketRangeUpdatedTime = now;
                isPacketRangeUpdatedThisTick = true;
            }
        }
    }
    public void onTickRatePacket(float tickRate) {
        serverTPS = tickRate;
        clientTPS = Math.min(20, tickRate);
        pendingMissedTickTime = 0; // 엔진이 이전 속도의 샘플을 비우므로 보류 샘플도 버림
    }
    public void onClientTickStart() {
        sendHelloOnModeChanged();
        engine.updateState(getFrameDuration(), serverTPS, isTickRateSyncable());

        if (isPlayingInGame()) {
            final long now = System.currentTimeMillis();
            final int packetDelay = (int)(now - lastServerPacketTime);

            // 히스토그램에는 버퍼에 넣은 샘플만 출력
            if (isDelaySampleValid(packetDelay)) {
                engine.addToTickDeltaBuffer(packetDelay);
                TickSyncHUDManager.INSTANCE.addToDebugHistogram(packetDelay);
            }
            else if (mayTickBoundaryMissed(packetDelay)) {
                pendingMissedTickTime = now;
            }

            // 오토 마진 엔진
            var autoMarginEngine = engine.autoMarginEngine;
            autoMarginEngine.updateMargin();

            avgPacketDelay = Math.round(engine.getMedianDelay());
            packetRange = autoMarginEngine.getRange();

            TickSyncHUDManager.INSTANCE.updateHUD(packetRange, avgPacketDelay, engine.canSync());
        }
        isPacketRangeUpdatedThisTick = false;
        isPacketReceivedThisTick = false;
    }

    void sendHelloOnModeChanged() {
        final TickSyncConfig.TickSyncMode mode = TickSyncConfig.INSTANCE.tickSyncMode;
        if (mode == sentTickSyncMode || !ClientPlayNetworking.canSend(TickSyncProtocol.Hello.TYPE)) return;

        ClientPlayNetworking.send(new TickSyncProtocol.Hello(mode == TickSyncConfig.TickSyncMode.SERVER_SIDE));
        sentTickSyncMode = mode;
    }
    float getFrameDuration() { return 1000f / getCurrentFPS(); }
    int getCurrentFPS() {
        return Minecraft.getInstance().getFps();
    }
    boolean isTickRateSyncable() {
        return isPlayingInGame() && serverTPS <= 20 && !isTickFrozen();
    }
    boolean isPlayingInGame() {
        Minecraft client = Minecraft.getInstance();
        return client.level != null && client.player != null && !client.isPaused();
    }
    boolean isTickFrozen() {
        final ClientLevel level = Minecraft.getInstance().level;
        return level != null && level.tickRateManager().isFrozen();
    }
    boolean isDelaySampleValid(int packetDelay) {
        return isPacketReceivedThisTick && packetDelay >= 0 && packetDelay < engine.applyRatio(TickSyncEngine.SAMPLING_RANGE);
    }
    // 이번 틱만 비어서 틱 경계를 막 놓쳤을 수 있는 경우 | 빈 틱인지는 다음 패킷으로 판단
    boolean mayTickBoundaryMissed(int packetDelay) {
        return !isPacketReceivedThisTick && packetDelay >= engine.getTickDuration() && packetDelay < engine.applyRatio(TickSyncEngine.SAMPLING_RANGE);
    }

    void onClientTickEnd() {
        if (isTickRateChangedLastTick) {
            isTickRateChangedLastTick = false;
            setTickRate(Math.min(20, serverTPS));
        }
        if (TickSyncConfig.INSTANCE.tickSyncMode == TickSyncConfig.TickSyncMode.SERVER_SIDE) return;

        final Integer term = engine.getSyncTerm();
        if (term != null) shiftTickDuration(term);
    }

    void shiftTickDuration(int term) {
        final int MIN_TICK_DURATION = 5;
        final int nextTickDuration = Math.max(MIN_TICK_DURATION, term + engine.getTickDuration());

        setTickRate(1000f / nextTickDuration);
        isTickRateChangedLastTick = true;

        // 보정 디버그 로그
        if (TickSyncConfig.INSTANCE.useDebugScreen) {
            LOGGER.info("[Debug] Sync correction: term={}ms, delays={}, margin={}ms, fps={}, serverTPS={}",
                term, engine.getDelays(), engine.getPacketMargin(), getCurrentFPS(), serverTPS);
        }

        engine.onAfterShift();
        pendingMissedTickTime = 0; // 보정 전에 놓친 샘플이 보정 뒤 버퍼에 들어가지 않도록

        avgPacketDelay = engine.getPacketMargin();
        TickSyncHUDManager.INSTANCE.syncTextAlpha = 20;
    }
    void setTickRate(float tickRate) {
        clientTPS = tickRate;

        final Minecraft client = Minecraft.getInstance();
        final ClientLevel level = client.level;
        if (level != null) {
            TickRateManager tickRateManager = level.tickRateManager();
            tickRateManager.setTickRate(tickRate);
        }
    }
}
