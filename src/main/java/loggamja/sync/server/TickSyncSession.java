package loggamja.sync.server;

import loggamja.sync.TickSyncConfig;
import loggamja.sync.engine.TickSyncEngine;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.game.ClientboundTickingStatePacket;
import net.minecraft.server.ServerTickRateManager;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.Mth;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

// 클라이언트 하나의 틱 싱크를 서버에서 컨트롤
public class TickSyncSession {
    private static final Logger LOGGER = LoggerFactory.getLogger("ticksync");
    private static final int PING_ID = 0x54535943; // T S Y C

    private static final int PSEUDO_TICK_PROCESS_TIME = 2;

    // 짧은 간격으로 Ping을 여러 개 보내서 FPS 측정용
    private static final int FPS_PROBE_COUNT = 16;
    private static final int FPS_PROBE_SPACING = 3;
    private static final int FPS_PROBE_INTERVAL = 4000;
    private static final float SAME_FRAME_GAP = 2f;

    private static final float SLOW_TICK_RATIO = 1.25f;
    private static final int DEBUG_LOG_INTERVAL = 5000;

    // 서버 틱보다 촘촘하게 되돌려야 해서 별도 타이머 사용
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "ticksync-timer");
        thread.setDaemon(true);
        return thread;
    });

    private final ServerGamePacketListenerImpl connection;
    private final TickSyncEngine engine = new TickSyncEngine(true);

    // 아래 값들은 이 접속의 네트워크 스레드에서만 사용
    private long ignoreUntilShiftFinish = System.nanoTime();
    private long lastDebugTime;
    private long lastPongTime;

    private final long[] fpsProbePongTimes = new long[FPS_PROBE_COUNT];
    private int fpsProbePongCount;
    private long lastFpsProbeTime;
    private float frameDuration;

    public TickSyncSession(ServerGamePacketListenerImpl connection) {
        this.connection = connection;
    }

    public void sendPing() {
        connection.send(new ClientboundPingPacket(PING_ID));

        final long currentTime = System.currentTimeMillis();

        if (TickSyncConfig.INSTANCE.isTickSyncOn && isTickRateSyncable() && currentTime - lastFpsProbeTime > FPS_PROBE_INTERVAL) {
            lastFpsProbeTime = currentTime;
            sendFpsProbePings();
        }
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
        if (index != fpsProbePongCount + 1) return; // 중간에서 핑퐁을 가로챌 수 있으니 안전빵

        fpsProbePongTimes[fpsProbePongCount++] = now;
        if (fpsProbePongCount == FPS_PROBE_COUNT) updateFrameDuration();
    }
    private void updateFrameDuration() {
        int clusters = 1;
        long lastClusterStart = fpsProbePongTimes[0];

        for (int i = 1; i < FPS_PROBE_COUNT; i++) {
            if ((fpsProbePongTimes[i] - fpsProbePongTimes[i - 1]) / 1_000_000f > SAME_FRAME_GAP) {
                clusters++;
                lastClusterStart = fpsProbePongTimes[i];
            }
        }
        if (clusters < 2) return;

        final float measured = (lastClusterStart - fpsProbePongTimes[0]) / 1_000_000f / (clusters - 1);
        frameDuration = (frameDuration == 0) ? measured : Mth.lerp(0.5f, frameDuration, measured); // 천천히 수렴
    }
    private void updateAutoMargin(long now) {
        if (lastPongTime != 0) {
            engine.autoMarginEngine.onPacketArrived((int) ((now - lastPongTime) / 1_000_000), engine.getTickDuration());
        }

        lastPongTime = now;
        engine.autoMarginEngine.updateMargin();
    }
    public void onClientTickEndPacket() {
        if (lastPongTime == 0) return;

        engine.updateState(frameDuration, getServerTickRate(), isTickRateSyncable());

        final long now = System.nanoTime();
        if (now - ignoreUntilShiftFinish < 0) return;

        // 마지막 Pong부터 측정 | 틱 처리 시간을 빼서 클라 모드와 같은 기준으로 맞춤
        final int delay = Math.max(0, Math.round((now - lastPongTime) / 1_000_000f) - PSEUDO_TICK_PROCESS_TIME);

        if (isDelaySampleValid(delay)) engine.addToTickDeltaBuffer(delay);
        if (TickSyncConfig.INSTANCE.useDebugScreen) logDebugState();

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

    private void logDebugState() {
        final long currentTime = System.currentTimeMillis();
        if (currentTime - lastDebugTime < DEBUG_LOG_INTERVAL) return;
        lastDebugTime = currentTime;

        LOGGER.info("[ServerSync] {}: mean={}ms, margin={}ms, threshold={}ms, range={}ms, instantRange={}ms, frame={}ms, delays={}",
            connection.player.getScoreboardName(), engine.getMeanDelay(), engine.getPacketMargin(), engine.getThreshold(),
            engine.autoMarginEngine.getRange(), engine.autoMarginEngine.getInstantRange(), frameDuration, engine.getDelays());
    }

    private void shiftTickDurationSlowly(int term) {
        final int tickDuration = engine.getTickDuration();

        final int push = Math.floorMod(term, tickDuration);
        final long duration = Math.round(push * SLOW_TICK_RATIO / (SLOW_TICK_RATIO - 1));

        connection.send(new ClientboundTickingStatePacket(1000f / (tickDuration * SLOW_TICK_RATIO), false));
        TIMER.schedule(() -> connection.send(ClientboundTickingStatePacket.from(TickSyncServer.server.tickRateManager())),
            duration, TimeUnit.MILLISECONDS);

        ignoreUntilShiftFinish = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(duration + connection.latency());

        // 디버그 로그
        if (TickSyncConfig.INSTANCE.useDebugScreen) {
            LOGGER.info("[ServerSync] {}: push {}ms, delays={}, margin={}ms, range={}ms",
                connection.player.getScoreboardName(), push, engine.getDelays(), engine.getPacketMargin(), engine.autoMarginEngine.getInstantRange());
        }

        engine.onAfterShift();
    }
}
