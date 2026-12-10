package loggamja.sync.server;

import java.util.concurrent.TimeUnit;

// 업링크 스파이크로 인해 늦게 도착한 TickEnd를 필터링하는 클래스
// 첫 TickEnd 도착 시각부터 틱 길이 간격 격자가 기준임

public class LateTickEndFilter {
    private static final int OFFSET_COUNT = 10;
    private static final int LATE_MIN = 15;
    private static final int LATE_FRAME_MARGIN = 8;

    private final long[] offsets = new long[OFFSET_COUNT];

    private int size;
    private int next;
    private long gridStart;
    private long sequence;
    private int gridDuration;

    private int droppedCount;
    private long totalDroppedCount;

    public boolean isLate(long now, int tickDuration, float frameDuration) {
        if (sequence == 0 || tickDuration != gridDuration) {
            clear();
            gridStart = now;
            gridDuration = tickDuration;
        }
        final long offset = now - (gridStart + sequence++ * TimeUnit.MILLISECONDS.toNanos(tickDuration));

        boolean isLateNow = false;
        if (size == OFFSET_COUNT) {
            long earliest = Long.MAX_VALUE;
            for (long value : offsets) earliest = Math.min(earliest, value);

            final float lateLimit = Math.max(LATE_MIN, frameDuration + LATE_FRAME_MARGIN);
            isLateNow = (offset - earliest) / 1_000_000f >= lateLimit;
        }

        offsets[next] = offset;
        next = (next + 1) % OFFSET_COUNT;
        if (size < OFFSET_COUNT) size++;

        if (isLateNow) {
            droppedCount++;
            totalDroppedCount++;
        }
        return isLateNow;
    }
    public void clear() {
        size = 0;
        next = 0;
        sequence = 0;
    }

    // 로그 구간마다 새로 셈
    public int getDroppedCount() {
        return droppedCount;
    }
    public void resetDroppedCount() {
        droppedCount = 0;
    }
    public long getTotalDroppedCount() {
        return totalDroppedCount;
    }
}
