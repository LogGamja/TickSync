package loggamja.sync.engine;

import loggamja.sync.TickSyncConfig;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

// 클라와 서버가 공유하는 판단·보정 로직
public class TickSyncEngine {
    public static final int SAMPLING_RANGE = 55;
    private static final int TICK_BUFFER_SIZE = 10;

    private static final int MIN_SYNC_SAMPLES = 5;
    private static final int SAMPLE_LIFETIME = 10_000;

    private static final int SPIKE_THRESHOLD = 35;
    private static final int RARE_SPIKE_INTERVAL = 2_000;
    private static final int WEIRD_SYNC_THRESHOLD_GAP = 2;

    private static final int UNSTABLE_RANGE = 25; // 이보다 불안정하면 보정하지 않음
    public static final int UNSTABLE_HISTORY_SIZE = 200;
    private static final int MAX_UNSTABLE_COUNT = 30; // 최근 기록 중 이보다 많이 불안정했으면 서버는 보정하지 않음

    private static final int MIN_SYNC_FPS = 40;
    private static final int MAX_SYNC_PING = 500;

    private static final int DEFAULT_MARGIN = 10;
    private static final int SYNC_COOLDOWN = 1000;

    private static final int SYNC_THRESHOLD_OFFSET = 4;

    public final AutoMarginEngine autoMarginEngine = new AutoMarginEngine();
    private final List<Integer> packetDelayBuffer = new ArrayList<>();
    private final List<Long> packetDelayTimestampBuffer = new ArrayList<>();
    private final boolean[] unstableHistory = new boolean[UNSTABLE_HISTORY_SIZE]; // 서버 전용 링 버퍼
    private int unstableHistoryIndex;
    private int unstableCount;

    // 틱 End 도착 간격의 흔들림
    private final AutoMarginEngine.PacketRangeBuffer tickEndRangeBuffer = new AutoMarginEngine.PacketRangeBuffer(AutoMarginEngine.FAST_RANGE_BUFFER_SIZE);

    private final boolean isServer;

    // updateState에 의해 변하는 상태
    private float frameDuration;
    private float serverTickRate = 20;
    private boolean isTickRateSyncable;
    private float latestFrameDuration; // 서버 전용 | 가장 최근 FPS 측정 하나
    private int ping; // 최근 왕복 시간의 중앙값

    private long lastSyncTime = System.currentTimeMillis() + 4000; // 접속 직후 5초 쿨타임
    private long lastSpikeTime;
    private long lastPreviousSpikeTime;
    private boolean isLastTermWeird;

    public TickSyncEngine() {
        this(false);
    }
    public TickSyncEngine(boolean isServer) {
        this.isServer = isServer;
    }

    public void updateState(float frameDuration, float serverTickRate, boolean isTickRateSyncable) {
        // 틱 속도가 바뀌거나 보정 불가 상태가 풀린 직후의 샘플은 믿을 수 없으므로 비우고 대기
        if (serverTickRate != this.serverTickRate || (isTickRateSyncable && !this.isTickRateSyncable)) {
            clearTickDeltaBuffer();
            lastSyncTime = Math.max(lastSyncTime, System.currentTimeMillis());
        }
        this.frameDuration = frameDuration;
        this.serverTickRate = serverTickRate;
        this.isTickRateSyncable = isTickRateSyncable;
    }
    public void updateLatestFrameDuration(float latestFrameDuration) {
        this.latestFrameDuration = latestFrameDuration;
    }
    public void updatePing(int ping) {
        this.ping = ping;
    }

    public Integer getSyncTerm() {
        removeExpiredSamples();

        if (TickSyncConfig.INSTANCE.tickSyncMode == TickSyncConfig.TickSyncMode.OFF || !canSync() || System.currentTimeMillis() - lastSyncTime <= SYNC_COOLDOWN) return null;

        isLastTermWeird = false;
        if (isWeirdSyncOccurred()) {
            if (isRareSpike()) return null;

            final int term = clampWeirdSyncTerm(getWeirdSyncTerm());
            if (term > 0) {
                isLastTermWeird = true;
                return term;
            }
            // 상한에 막히면 일반 보정이 맡음
        }
        if (isTickSyncRequired()) {
            final int term = getMatchSyncTerm();
            if (term != 0) return term;
        }
        return null;
    }
    private void removeExpiredSamples() {
        final long now = System.currentTimeMillis();

        while (!packetDelayTimestampBuffer.isEmpty() && now - packetDelayTimestampBuffer.getFirst() > SAMPLE_LIFETIME) {
            packetDelayBuffer.removeFirst();
            packetDelayTimestampBuffer.removeFirst();
        }
    }

    // 서버 전용 추가 안정성 조건
    public void recordUnstableHistory() {
        if (!isServer) return;

        final boolean isUnstable = isUnstableNow();
        if (unstableHistory[unstableHistoryIndex]) unstableCount--;
        if (isUnstable) unstableCount++;

        unstableHistory[unstableHistoryIndex] = isUnstable;
        unstableHistoryIndex = (unstableHistoryIndex + 1) % UNSTABLE_HISTORY_SIZE;
    }

    public boolean canSync() {
        if (!isTickRateSyncable) return false;
        if (isBelowMinSyncFps(frameDuration)) return false;

        if(isServer) {
            if (isLongUnstable()) return false;
            if (isBelowMinSyncFps(latestFrameDuration)) return false;
            if (ping >= MAX_SYNC_PING) return false;
        }

        return !isUnstableNow();
    }
    private boolean isBelowMinSyncFps(float duration) {
        return duration <= 0 || 1000f / duration <= MIN_SYNC_FPS;
    }

    public boolean isLongUnstable() { return unstableCount > MAX_UNSTABLE_COUNT; }
    public int getUnstableCount() { return unstableCount; }

    private boolean isUnstableNow() {
        return TickSyncConfig.INSTANCE.useAutoMargin && getEffectiveRange() >= getUnstableRange();
    }
    public int getEffectiveRange() {
        final int pongRange = autoMarginEngine.getInstantRange();

        if (isServer && tickEndRangeBuffer.isFull()) {
            // 클라이언트 기준의 다운링크를 최대한 추정하기 위함
            return Math.max(0, pongRange - tickEndRangeBuffer.getRange());
        }
        return pongRange;
    }

    public void addTickEndGap(int delta) {
        if (0 < delta) tickEndRangeBuffer.add(AutoMarginEngine.toTickDeviation(delta, getTickDuration()));
    }
    public int getTickEndRange() {
        return tickEndRangeBuffer.getRange();
    }

    private float getUnstableRange() {
        final int toleranceFrames = isServer ? 2 : 0; // Pong이 프레임에 양자화되는 것을 고려
        return Math.max(applyRatio(UNSTABLE_RANGE), frameDuration * toleranceFrames + SYNC_THRESHOLD_OFFSET);
    }

    private boolean isWeirdSyncOccurred() {
        if (packetDelayBuffer.size() < TICK_BUFFER_SIZE) return false;

        final int range = Collections.max(packetDelayBuffer) - Collections.min(packetDelayBuffer);
        return range > applyRatio(SPIKE_THRESHOLD);
    }
    private boolean isRareSpike() {
        final float median = getMedianDelay();

        return lastSpikeTime - lastPreviousSpikeTime > RARE_SPIKE_INTERVAL
                && median >= applyRatio(getPacketMargin()) / 2 && median <= applyRatio(SPIKE_THRESHOLD);
    }
    private int getWeirdSyncTerm() {
        final float min = Math.min(getPacketMargin() / 2, Collections.min(packetDelayBuffer));
        return quantizeToFrame(applyRatio(getPacketMargin() - min));
    }
    private int clampWeirdSyncTerm(int term) {
        if (isServer) {
            final float maxTerm = getThreshold() - WEIRD_SYNC_THRESHOLD_GAP - getMatchDelay();
            if (term > maxTerm) return (int)(Math.floor(maxTerm / frameDuration) * frameDuration); // 반올림하면 상한을 넘을 수 있음
        }
        return term;
    }
    public boolean isLastTermWeird() {
        return isLastTermWeird;
    }
    public int getPacketMargin() {
        return TickSyncConfig.INSTANCE.useAutoMargin ? autoMarginEngine.getMargin() : DEFAULT_MARGIN;
    }

    private boolean isTickSyncRequired() {
        return packetDelayBuffer.size() >= MIN_SYNC_SAMPLES && getThreshold() < getMatchDelay();
    }
    public int getThreshold() {
        int threshold = (int)applyRatio(getPacketMargin()) + SYNC_THRESHOLD_OFFSET;

        if (threshold < frameDuration) {
            threshold = (int)(frameDuration * 1.5f);
        }
        // 보정이 실제로 맞추는 지점보다 여유 있게 설정
        return Math.max(threshold, getSyncTarget() + SYNC_THRESHOLD_OFFSET);
    }
    private int getMatchSyncTerm() {
        final int term = Math.floorMod(getSyncTarget() - Math.round(getMatchDelay()), getTickDuration());

        if (TickSyncConfig.INSTANCE.useFastSync && term > getTickDuration() / 2) return term - getTickDuration();
        return term;
    }

    private int getSyncTarget() {
        return quantizeToFrame(applyRatio(getPacketMargin() + getMatchSyncOffset()));
    }
    private int quantizeToFrame(float margin) {
        if (margin < frameDuration) return (int)frameDuration;
        if (TickSyncConfig.INSTANCE.useAutoMargin) return (int)(Math.floor(margin / frameDuration) * frameDuration);
        else return (int)(Math.round(margin / frameDuration) * frameDuration);
    }
    private int getMatchSyncOffset() {
        if (!TickSyncConfig.INSTANCE.useAutoMargin) return 0;

        // 240fps 초과, 120fps 초과의 프레임 길이
        if (frameDuration < 1000f / 240) return 0;
        if (frameDuration < 1000f / 120) return 1;
        return 2;
    }

    public void onAfterShift() {
        lastSyncTime = System.currentTimeMillis();

        clearTickDeltaBuffer();
        addToTickDeltaBuffer(getPacketMargin());
    }

    public void addToTickDeltaBuffer(int newDelta) {
        packetDelayBuffer.add(newDelta);
        packetDelayTimestampBuffer.add(System.currentTimeMillis());

        if (packetDelayBuffer.size() > TICK_BUFFER_SIZE) {
            packetDelayBuffer.removeFirst();
            packetDelayTimestampBuffer.removeFirst();
        }
        // 크게 튄 최근 두 번의 시간 저장
        if (newDelta > applyRatio(SPIKE_THRESHOLD)) {
            lastPreviousSpikeTime = lastSpikeTime;
            lastSpikeTime = System.currentTimeMillis();
        }
    }
    private void clearTickDeltaBuffer() {
        packetDelayBuffer.clear();
        packetDelayTimestampBuffer.clear();
    }
    public List<Integer> getDelays() {
        return packetDelayBuffer;
    }

    public float getMatchDelay() {
        return isServer ? getMedianDelay() : getMeanDelay();
    }
    private float getMedianDelay() {
        final List<Integer> sorted = new ArrayList<>(packetDelayBuffer);
        Collections.sort(sorted);

        final int size = sorted.size();
        if (size == 0) return 10;
        if (size % 2 == 1) return sorted.get(size / 2);
        return (sorted.get(size / 2 - 1) + sorted.get(size / 2)) / 2f;
    }
    private int getMeanDelay() {
        final int size = packetDelayBuffer.size();
        if (size == 0) return 10;

        int sum = 0;
        for (int v : packetDelayBuffer) {
            sum += v;
        }
        return sum / size;
    }

    public void reset() {
        clearTickDeltaBuffer();
        lastSpikeTime = 0;
        lastPreviousSpikeTime = 0;
        autoMarginEngine.reset();
        tickEndRangeBuffer.clear();
        Arrays.fill(unstableHistory, false);
        unstableHistoryIndex = 0;
        unstableCount = 0;
        lastSyncTime = System.currentTimeMillis() + 4000;
    }

    public int getTickDuration() { return (int)(1000 / serverTickRate); }
    public float applyRatio(float x) { return x * 20 / serverTickRate; }
}
