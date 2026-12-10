package loggamja.sync.server;

import loggamja.sync.TickSyncConfig;
import loggamja.sync.TickSyncProtocol;
import loggamja.sync.engine.AutoMarginEngine;
import loggamja.sync.engine.TickSyncEngine;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.game.ClientboundTickingStatePacket;
import net.minecraft.server.ServerTickRateManager;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

// 클라이언트 하나의 틱 싱크를 서버에서 컨트롤
public class TickSyncSession {
    private static final Logger LOGGER = LoggerFactory.getLogger("ticksync");
    private static final int PING_ID = TickSyncProtocol.PING_ID;

    private static final int PSEUDO_TICK_PROCESS_TIME = 2;

    // 짧은 간격으로 Ping을 여러 개 보내서 FPS 측정용
    private static final int FPS_PROBE_COUNT = 16;
    private static final int FPS_PROBE_SPACING = 3;
    private static final int FPS_PROBE_INTERVAL = 2500;
    private static final float SAME_FRAME_GAP = 2f;

    private static final int FRAME_SAMPLE_COUNT = 5;
    private static final int PING_SAMPLE_COUNT = 20;

    private static final float SLOW_TICK_RATIO = 1.25f;
    private static final int PAUSE_DETECT_TICKS = 3;
    private static final int DEBUG_LOG_INTERVAL = 5000;

    // 서버 틱보다 촘촘하게 되돌려야 해서 별도 타이머 사용
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "ticksync-timer");
        thread.setDaemon(true);
        return thread;
    });

    private final ServerGamePacketListenerImpl connection;
    private final TickSyncEngine engine = new TickSyncEngine(true);

    // 클라 모드가 있으면 서버가 기준 Ping을 보내서 엔티티 없이도 동작하게 함
    private volatile boolean isClientSideActive;

    // 아래 값들은 이 접속의 네트워크 스레드에서만 사용
    private long ignoreUntilShiftFinish = System.nanoTime();
    private long lastDebugTime;
    private long lastPongTime;
    private long lastPongSendTime;
    private long lastTickEndTime;

    private final long[] fpsProbePongTimes = new long[FPS_PROBE_COUNT];
    private int fpsProbePongCount;
    private long lastFpsProbeTime;
    private final float[] frameSamples = new float[FRAME_SAMPLE_COUNT];
    private int frameSampleCount;
    private int frameSampleIndex;
    private float frameDuration;
    private float latestFrameSample;
    private final int[] pingSamples = new int[PING_SAMPLE_COUNT];
    private int pingSampleCount;
    private int pingSampleIndex;
    private int ping;

    private final LateTickEndFilter lateTickEndFilter = new LateTickEndFilter();
    private final TickShiftBreaker tickShiftBreaker = new TickShiftBreaker();

    // 디버그 모드용 원인 구분 측정
    private int pongRangeMax;
    private int tickEndRangeMax;
    private int diffMax;

    private final PingSendTracker pingSendTracker = new PingSendTracker();

    // 서버 스레드에서 기록
    private final AutoMarginEngine.PacketRangeBuffer pingSendRangeBuffer = new AutoMarginEngine.PacketRangeBuffer(AutoMarginEngine.FAST_RANGE_BUFFER_SIZE);
    private long lastPingSendTime;
    private volatile int pingSendRange;
    private final AtomicInteger pingSendRangeMax = new AtomicInteger();

    public TickSyncSession(ServerGamePacketListenerImpl connection) {
        this.connection = connection;
    }

    public void onClientHello(boolean isServerSide) {
        final boolean isActive = !isServerSide;
        if (isClientSideActive != isActive) pingSendTracker.clear();
        isClientSideActive = isActive;
    }

    public void sendPing() {
        final long now = System.nanoTime();
        pingSendTracker.add(now);

        connection.send(new ClientboundPingPacket(PING_ID));
        if (TickSyncConfig.INSTANCE.useDebugScreen) recordPingSendTime(now);

        final long currentTime = System.currentTimeMillis();

        if (!isClientSideActive && isTickRateSyncable() && currentTime - lastFpsProbeTime > FPS_PROBE_INTERVAL) {
            lastFpsProbeTime = currentTime;
            sendFpsProbePings();
        }
    }
    private void recordPingSendTime(long now) {
        final int delta = (int) ((now - lastPingSendTime) / 1_000_000);

        if (lastPingSendTime != 0 && 0 < delta) {
            pingSendRangeBuffer.add(AutoMarginEngine.toTickDeviation(delta, engine.getTickDuration()));
            pingSendRange = pingSendRangeBuffer.getRange();
            pingSendRangeMax.accumulateAndGet(pingSendRange, Math::max);
        }
        lastPingSendTime = now;
    }
    private void sendFpsProbePings() {
        for (int i = 1; i <= FPS_PROBE_COUNT; i++) {
            final int id = PING_ID + i;
            TIMER.schedule(() -> connection.send(new ClientboundPingPacket(id)), (long) i * FPS_PROBE_SPACING, TimeUnit.MILLISECONDS);
        }
    }
    public void onPongArrived(int id) {
        final long now = System.nanoTime();

        if (id == PING_ID) updateAutoMargin(now);
        else if (id > PING_ID && id <= PING_ID + FPS_PROBE_COUNT) onFpsProbePongArrived(id - PING_ID, now);
    }
    private void onFpsProbePongArrived(int index, long now) {
        if (index == 1) fpsProbePongCount = 0;
        if (index != fpsProbePongCount + 1) return; // 중간에서 핑퐁을 가로챌 수 있으니 안전망

        fpsProbePongTimes[fpsProbePongCount++] = now;
        if (fpsProbePongCount == FPS_PROBE_COUNT) updateFrameDuration();
    }
    // 뭉침과 지터에 덜 흔들리도록 덩어리 간격의 중앙값을 프레임 길이로 사용 | 짝수면 뭉침에 안전한 작은 쪽
    private void updateFrameDuration() {
        final long[] clusterGaps = new long[FPS_PROBE_COUNT - 1];
        int gapCount = 0;
        long lastClusterStart = fpsProbePongTimes[0];

        for (int i = 1; i < FPS_PROBE_COUNT; i++) {
            if ((fpsProbePongTimes[i] - fpsProbePongTimes[i - 1]) / 1_000_000f > SAME_FRAME_GAP) {
                clusterGaps[gapCount++] = fpsProbePongTimes[i] - lastClusterStart;
                lastClusterStart = fpsProbePongTimes[i];
            }
        }
        if (gapCount == 0) return;

        Arrays.sort(clusterGaps, 0, gapCount);
        addFrameSample(clusterGaps[(gapCount - 1) / 2] / 1_000_000f);
    }
    private void addFrameSample(float measured) {
        latestFrameSample = measured;
        frameSamples[frameSampleIndex] = measured;
        frameSampleIndex = (frameSampleIndex + 1) % FRAME_SAMPLE_COUNT;
        if (frameSampleCount < FRAME_SAMPLE_COUNT) frameSampleCount++;

        final float[] sorted = Arrays.copyOf(frameSamples, frameSampleCount);
        Arrays.sort(sorted);
        frameDuration = sorted[(frameSampleCount - 1) / 2];
    }
    private void updateAutoMargin(long now) {
        final long sendTime = pingSendTracker.poll();
        if (sendTime != 0) addPingSample((int) ((now - sendTime) / 1_000_000));

        if (lastPongTime != 0) {
            final long arrivalGap = now - lastPongTime;
            final long gap = arrivalGap - getLatePingSendTime(sendTime); // 서버 렉으로 늦게 보낸 핑 보정
            engine.autoMarginEngine.onPacketArrived((int) (gap / 1_000_000), (int) (arrivalGap / 1_000_000), engine.getTickDuration());
        }

        lastPongTime = now;
        lastPongSendTime = sendTime;
        engine.autoMarginEngine.updateMargin();
    }
    private long getLatePingSendTime(long sendTime) {
        if (sendTime == 0 || lastPongSendTime == 0) return 0;
        return (sendTime - lastPongSendTime) - TimeUnit.MILLISECONDS.toNanos(engine.getTickDuration());
    }
    private void addPingSample(int rtt) {
        pingSamples[pingSampleIndex] = rtt;
        pingSampleIndex = (pingSampleIndex + 1) % PING_SAMPLE_COUNT;
        if (pingSampleCount < PING_SAMPLE_COUNT) pingSampleCount++;

        final int[] sorted = Arrays.copyOf(pingSamples, pingSampleCount);
        Arrays.sort(sorted);
        ping = sorted[(pingSampleCount - 1) / 2];
    }
    public void onClientTickEndPacket() {
        if (isClientSideActive || lastPongTime == 0) return;

        // 클라이언트 일시정지 등으로 틱 End가 끊겼다 오면 이번 틱은 보정 불가
        final long now = System.nanoTime();
        final long tickEndGap = now - lastTickEndTime;
        final boolean wasPaused = tickEndGap >= TimeUnit.MILLISECONDS.toNanos((long) engine.getTickDuration() * PAUSE_DETECT_TICKS);
        lastTickEndTime = now;

        engine.updateState(frameDuration, getServerTickRate(), isTickRateSyncable() && !wasPaused);
        engine.updateLatestFrameDuration(latestFrameSample);
        engine.updatePing(ping);

        if (now - ignoreUntilShiftFinish < 0) return;

        if (wasPaused) lateTickEndFilter.clear();
        final boolean isLateTickEnd = lateTickEndFilter.isLate(now, engine.getTickDuration(), frameDuration);

        // 마지막 Pong부터 측정하고 틱 처리 시간을 빼서 클라 모드와 같은 기준으로
        final int delay = Math.max(0, Math.round((now - lastPongTime) / 1_000_000f) - PSEUDO_TICK_PROCESS_TIME);

        if (!isLateTickEnd && isDelaySampleValid(delay)) engine.addToTickDeltaBuffer(delay);
        if (!wasPaused) engine.addTickEndGap((int) (tickEndGap / 1_000_000));

        engine.recordUnstableHistory();
        if (TickSyncConfig.INSTANCE.useDebugScreen) {
            updateDebugRangeMax();
            logDebugState();
        }
        if (isLateTickEnd || tickShiftBreaker.isBraked(System.currentTimeMillis())) return;

        final Integer term = engine.getSyncTerm();
        if (term != null) shiftTickDurationSlowly(term);
    }

    private float getServerTickRate() { return TickSyncServer.server.tickRateManager().tickrate(); }
    private boolean isTickRateSyncable() {
        final ServerTickRateManager tickRate = TickSyncServer.server.tickRateManager();
        return tickRate.tickrate() <= 20 && !tickRate.isFrozen() && !tickRate.isSprinting();
    }
    private boolean isDelaySampleValid(int delay) {
        return delay < engine.applyRatio(TickSyncEngine.SAMPLING_RANGE);
    }

    // 5초에 한 번 찍는 로그가 순간적인 흔들림을 놓치지 않도록 틱마다 최댓값 저장
    private void updateDebugRangeMax() {
        final int pongRange = engine.autoMarginEngine.getInstantRange();
        final int tickEndRange = engine.getTickEndRange();

        pongRangeMax = Math.max(pongRangeMax, pongRange);
        tickEndRangeMax = Math.max(tickEndRangeMax, tickEndRange);
        diffMax = Math.max(diffMax, Math.max(0, pongRange - tickEndRange));
    }

    private void logDebugState() {
        final long currentTime = System.currentTimeMillis();
        if (currentTime - lastDebugTime < DEBUG_LOG_INTERVAL) return;
        lastDebugTime = currentTime;

        final int pongRange = engine.autoMarginEngine.getInstantRange();
        final int tickEndRange = engine.getTickEndRange();

        LOGGER.info("[ServerSync] {}: median={}ms, margin={}ms, threshold={}ms, range={}ms, instantRange={}ms, frame={}ms, ping={}ms, unstable={}/{}{}, "
                + "pongRange={}ms (max {}), tickEndRange={}ms (max {}), pingSendRange={}ms (max {}), diff={}ms (max {}), effectiveRange={}ms, droppedLateTickEnd={}, delays={}",
            connection.player.getScoreboardName(), engine.getMedianDelay(), engine.getPacketMargin(), engine.getThreshold(),
            engine.autoMarginEngine.getRange(), pongRange, frameDuration, ping,
            engine.getUnstableCount(), TickSyncEngine.UNSTABLE_HISTORY_SIZE, engine.isLongUnstable() ? " (resting)" : "",
            pongRange, pongRangeMax, tickEndRange, tickEndRangeMax, pingSendRange, pingSendRangeMax.getAndSet(0),
            Math.max(0, pongRange - tickEndRange), diffMax, engine.getEffectiveRange(), lateTickEndFilter.getDroppedCount(), engine.getDelays());

        // 다음 5초 구간을 새로 측정
        lateTickEndFilter.resetDroppedCount();
        pongRangeMax = 0;
        tickEndRangeMax = 0;
        diffMax = 0;
    }

    private void shiftTickDurationSlowly(int term) {
        final int tickDuration = engine.getTickDuration();

        final int push = Math.floorMod(term, tickDuration);
        final long duration = Math.round(push * SLOW_TICK_RATIO / (SLOW_TICK_RATIO - 1));

        connection.send(new ClientboundTickingStatePacket(1000f / (tickDuration * SLOW_TICK_RATIO), false));
        TIMER.schedule(() -> connection.send(ClientboundTickingStatePacket.from(TickSyncServer.server.tickRateManager())),
            duration, TimeUnit.MILLISECONDS);

        // 바닐라 핑은 15초마다 갱신돼 느리므로 새로 잰 핑 사용 | 첫 측정 전엔 바닐라 핑
        final int rtt = ping > 0 ? ping : connection.latency();
        ignoreUntilShiftFinish = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(duration + rtt);

        // 디버그 로그
        if (TickSyncConfig.INSTANCE.useDebugScreen) {
            LOGGER.info("[ServerSync] {}: push {}ms{}, delays={}, margin={}ms, range={}ms, droppedLateTickEnd total={}",
                connection.player.getScoreboardName(), push, engine.isLastTermWeird() ? " (weird)" : "", engine.getDelays(),
                engine.getPacketMargin(), engine.autoMarginEngine.getInstantRange(), lateTickEndFilter.getTotalDroppedCount());
        }

        engine.onAfterShift();
        lateTickEndFilter.clear();
        updateTickShiftBreaker();
    }
    private void updateTickShiftBreaker() {
        final int brakeDuration = tickShiftBreaker.onPush(System.currentTimeMillis());

        if (brakeDuration > 0 && TickSyncConfig.INSTANCE.useDebugScreen) {
            LOGGER.info("[ServerSync] {}: {} pushes within {}s, braking for {}s",
                connection.player.getScoreboardName(), TickShiftBreaker.PUSH_COUNT, TickShiftBreaker.PUSH_WINDOW / 1000, brakeDuration / 1000);
        }
    }
}
