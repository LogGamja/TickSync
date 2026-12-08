package loggamja.sync;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.TickRateManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class TickSyncMain implements ClientModInitializer {
    public static final String MOD_ID = "ticksync";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    boolean isTickRateChangedLastTick;
    boolean isPacketReceivedThisTick;
    boolean isPacketRangeUpdatedThisTick;

    int afterLazyPacketCooldown;
    public int packetRange;
    public int instantPacketRange;
    public int avgPacketDelay;

    int receiveHistory;
    float smoothMargin = INITIAL_MARGIN;

    long lastSyncTime = System.currentTimeMillis();
    long lastServerPacketTime = System.currentTimeMillis();
    long lastPacketRangeUpdatedTime = System.currentTimeMillis();
    long lastSpikeTime;
    long lastPreviousSpikeTime;

    public float clientTPS = 20;
    public float serverTPS = 20;

    // 상수 정의
    static final int TICK_BUFFER_SIZE = 10;
    static final int RANGE_BUFFER_SIZE = 40;
    static final int FAST_RANGE_BUFFER_SIZE = 10;

    static final int OUTLIER_LIMIT = 8;
    static final int SYNC_THRESHOLD_OFFSET = 4;
    static final int SPIKE_THRESHOLD = 35;

    public static final int SAMPLING_RANGE = 55;

    static final float INITIAL_MARGIN = 12;

    List<Integer> packetDelayBuffer = new ArrayList<>();
    List<Long> packetDelayTimestampBuffer = new ArrayList<>();

    List<Integer> packetRangeBuffer = new ArrayList<>(Collections.nCopies(1, 0));
    List<Integer> fastPacketRangeBuffer = new ArrayList<>(Collections.nCopies(1, 0));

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
            afterLazyPacketCooldown = 0;
            lastServerPacketTime = System.currentTimeMillis();
            lastSyncTime = System.currentTimeMillis();
            clearTickDeltaBuffer();
            lastSpikeTime = 0;
            lastPreviousSpikeTime = 0;
            receiveHistory = 0;
            smoothMargin = INITIAL_MARGIN;
            packetRangeBuffer.clear();
            fastPacketRangeBuffer.clear();
        });

        TickSyncConfig.INSTANCE.load();
    }
    public void onEntityPacket() {
        final long now = System.currentTimeMillis();

        if (Minecraft.getInstance().isSameThread()) {
            // 기본값: Render 스레드의 시간 사용
            if (!TickSyncConfig.INSTANCE.useNettyCriteria) {
                lastServerPacketTime = now;
                isPacketReceivedThisTick = true;
            }
        }
        else {
            // 실험적 옵션 활성화: Netty의 시간 사용
            if (TickSyncConfig.INSTANCE.useNettyCriteria) {
                lastServerPacketTime = now;
                isPacketReceivedThisTick = true;
            }

            // Netty 에서 온 패킷을 기준으로 네트워크 안정성 판단
            if (!isPacketRangeUpdatedThisTick) {
                final int delta = (int)(now - lastPacketRangeUpdatedTime);

                if (0 < delta) {
                    final int halfDuration = (int)applyRatio(25);
                    final int normalDeviation = (delta % getTickDuration() + halfDuration) % getTickDuration() - halfDuration;
                    addToPacketRangeBuffer(normalDeviation);
                }
                // 패킷이 드물게 올 경우
                if (getTickDuration() * 2 <= delta) {
                    afterLazyPacketCooldown = 20;
                }
                lastPacketRangeUpdatedTime = now;
                isPacketRangeUpdatedThisTick = true;
            }
        }
    }
    int getTickDuration() { return (int)(1000 / serverTPS); }
    float applyRatio(float x) { return x * (20 / serverTPS); }

    boolean isPlayingInGame() {
        Minecraft client = Minecraft.getInstance();
        return client.level != null && client.player != null && !client.isPaused();
    }
    public boolean canSync() {
        if (TickSyncConfig.INSTANCE.useAutoMargin) return serverTPS <= 20 && getCurrentFPS() > 40 && instantPacketRange < applyRatio(25);
        else                   return serverTPS <= 20 && getCurrentFPS() > 40;
    }
    int getCurrentFPS() {
        return Minecraft.getInstance().getFps();
    }
    public void onClientTickStart() {
        if (isPlayingInGame()) {
            final long now = System.currentTimeMillis();
            final int packetDelay = (int)(now - lastServerPacketTime);

            // 10초 지난 샘플은 버림
            while (!packetDelayTimestampBuffer.isEmpty() && now - packetDelayTimestampBuffer.getFirst() > 10_000) {
                packetDelayBuffer.removeFirst();
                packetDelayTimestampBuffer.removeFirst();
            }
            if (isDelaySampleValid(packetDelay)) {
                addToTickDeltaBuffer(packetDelay);
            }
            receiveHistory = ((receiveHistory << 1) | (isPacketReceivedThisTick ? 1 : 0)) & 0b11111;

            if (afterLazyPacketCooldown > 0) afterLazyPacketCooldown--;

            avgPacketDelay    = calculateMean(packetDelayBuffer);
            packetRange       = calculateRange(packetRangeBuffer, RANGE_BUFFER_SIZE);
            instantPacketRange = calculateRange(fastPacketRangeBuffer, FAST_RANGE_BUFFER_SIZE);

            // 자동 마진은 올릴 때는 바로, 내릴 때는 천천히 따라감
            final int target = Math.clamp(packetRange, afterLazyPacketCooldown > 0 ? 8 : 6, OUTLIER_LIMIT * 2);
            smoothMargin = (target > smoothMargin) ? target : Mth.lerp(0.003f, smoothMargin, target);

            TickSyncHUDManager.INSTANCE.addToDebugHistogram(packetDelay);
            TickSyncHUDManager.INSTANCE.updateHUD(packetRange, avgPacketDelay, canSync());
        }
        isPacketRangeUpdatedThisTick = false;
        isPacketReceivedThisTick = false;
    }
    boolean isDelaySampleValid(int packetDelay) {
        if (packetDelay >= applyRatio(SAMPLING_RANGE)) return false;
        if (isPacketReceivedThisTick && packetDelay >= 0) return true;

        // 직전 5틱 중 4틱 이상 받던 중에 틱 경계를 막 놓친 경우 | 패킷이 드문 환경에서는 무시함
        return packetDelay >= getTickDuration() && Integer.bitCount(receiveHistory) >= 4;
    }
    void addToTickDeltaBuffer(int newDelta) {
        packetDelayBuffer.add(newDelta);
        packetDelayTimestampBuffer.add(System.currentTimeMillis());

        if (packetDelayBuffer.size() > TICK_BUFFER_SIZE) {
            packetDelayBuffer.removeFirst();
            packetDelayTimestampBuffer.removeFirst();
        }
        // 크게 튄 최근 두 번의 시각을 기억함
        if (newDelta > applyRatio(SPIKE_THRESHOLD)) {
            lastPreviousSpikeTime = lastSpikeTime;
            lastSpikeTime = System.currentTimeMillis();
        }
    }
    void clearTickDeltaBuffer() {
        packetDelayBuffer.clear();
        packetDelayTimestampBuffer.clear();
    }
    void addToPacketRangeBuffer(int newDelta) {
        if (Math.abs(newDelta) <= OUTLIER_LIMIT) packetRangeBuffer.add(newDelta);
        if (packetRangeBuffer.size() > RANGE_BUFFER_SIZE) {
            packetRangeBuffer.removeFirst();
        }

        fastPacketRangeBuffer.add(newDelta);
        if (fastPacketRangeBuffer.size() > FAST_RANGE_BUFFER_SIZE) {
            fastPacketRangeBuffer.removeFirst();
        }
    }
    int calculateMean(List<Integer> list) {
        final int size = list.size();
        if (size == 0) return 10;

        int sum = 0;
        for (int v : list) {
            sum += v;
        }
        return sum / size;
    }
    int calculateRange(List<Integer> list, int requireBufferSize) {
        if (list == null || list.isEmpty()) return 12;
        if (list.size() < requireBufferSize) return 12;

        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;

        List<Integer> snapshot = new ArrayList<>(list);

        for (Integer i : snapshot) {
            if (i == null) continue;
            if (i < min) min = i;
            if (i > max) max = i;
        }

        return max - min;
    }
    void onClientTickEnd() {
        if (isTickRateChangedLastTick) {
            isTickRateChangedLastTick = false;
            setTickRate(Math.min(20, serverTPS));
        }
        final long now = System.currentTimeMillis();

        if (TickSyncConfig.INSTANCE.isTickSyncOn && isPlayingInGame() && canSync() && (now - lastSyncTime) > 1000) {
            if (isWeirdSyncOccurred()) {
                if (!isRareSpike()) fixWeirdSync();
            }
            else if (isTickSyncRequired()) {
                matchTickSync();
            }
        }
    }
    boolean isWeirdSyncOccurred() {
        if (packetDelayBuffer.isEmpty()) return false;

        final int range = calculateRange(packetDelayBuffer, TICK_BUFFER_SIZE);
        return (packetDelayBuffer.size() >= TICK_BUFFER_SIZE) && range > (applyRatio(SPIKE_THRESHOLD));
    }
    // 직전에 튄 때와 2초 넘게 떨어져 있고 중앙값이 안전 구간이면 무시
    boolean isRareSpike() {
        final List<Integer> sorted = new ArrayList<>(packetDelayBuffer);
        Collections.sort(sorted);
        final int median = sorted.get(sorted.size() / 2);

        return lastSpikeTime - lastPreviousSpikeTime > 2000
                && median >= applyRatio(getPacketMargin()) / 2 && median <= applyRatio(SPIKE_THRESHOLD);
    }
    void fixWeirdSync() {
        if (packetDelayBuffer.isEmpty()) return;

        lastSyncTime = System.currentTimeMillis();

        final float min = Math.min(getPacketMargin() / 2, Collections.min(packetDelayBuffer));
        final int tickToPush = quantizeToFrame(applyRatio((getPacketMargin() - min)));
        shiftNextTickDuration(tickToPush);

        TickSyncHUDManager.INSTANCE.syncTextAlpha = 10;
    }
    int getPacketMargin() {
        return TickSyncConfig.INSTANCE.useAutoMargin ? Math.round(smoothMargin) : 10;
    }
    boolean isTickSyncRequired() {
        return packetDelayBuffer.size() >= 5 && getThreshold() < avgPacketDelay;
    }
    int getThreshold() {
        int threshold = (int)applyRatio(getPacketMargin()) + SYNC_THRESHOLD_OFFSET;

        if (threshold < getFrameDuration()) {
            threshold = (int)(getFrameDuration() * 1.5f);
        }
        // 보정이 실제로 맞추는 지점보다 여유 있게 잡음
        return Math.max(threshold, getSyncTarget() + SYNC_THRESHOLD_OFFSET);
    }
    void matchTickSync() {
        lastSyncTime = System.currentTimeMillis();
        int tickToPush = (getTickDuration() - avgPacketDelay) + getSyncTarget();

        // '기본' 모드는 가속(pull) 없이 항상 늦추기만 해서 싱크를 맞춘다
        if (TickSyncConfig.INSTANCE.useFastSync && tickToPush > getTickDuration() / 2)
            tickToPush -= getTickDuration(); // pull tick

        shiftNextTickDuration(tickToPush);
        TickSyncHUDManager.INSTANCE.syncTextAlpha = 20;
    }
    int getSyncTarget() {
        return quantizeToFrame(applyRatio(getPacketMargin() + getMatchSyncOffset()));
    }
    int quantizeToFrame(float margin) {
        if (margin < getFrameDuration()) return (int)getFrameDuration();
        if (TickSyncConfig.INSTANCE.useAutoMargin) return (int)(Math.floor(margin / getFrameDuration()) * getFrameDuration());
        else return (int)(Math.round(margin / getFrameDuration()) * getFrameDuration());
    }
    float getFrameDuration() { return 1000f / getCurrentFPS(); }

    int getMatchSyncOffset() {
        if (!TickSyncConfig.INSTANCE.useAutoMargin) return 0;

        if (getCurrentFPS() > 240) return 0;
        if (getCurrentFPS() > 120) return 1;
        return 2;
    }
    void shiftNextTickDuration(int term) {
        // 0/음수 나눗셈 방지: 다음 틱 길이(ms)에 최소값을 보장 (최대 200TPS)
        final int MIN_TICK_DURATION = 5;
        final int nextTickDuration = Math.max(MIN_TICK_DURATION, term + getTickDuration());
        final float tickRate = 1000f / nextTickDuration;

        setTickRate(tickRate);

        // 보정 디버그 로그
        if (TickSyncConfig.INSTANCE.useDebugScreen) {
            LOGGER.info("[Debug] Sync correction: term={}ms, delays={}, margin={}ms, fps={}, serverTPS={}",
                term, packetDelayBuffer, getPacketMargin(), getCurrentFPS(), serverTPS);
        }

        clearTickDeltaBuffer();
        addToTickDeltaBuffer(getPacketMargin());

        avgPacketDelay = getPacketMargin();
        isTickRateChangedLastTick = true;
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
