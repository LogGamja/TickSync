package loggamja.sync.server;

import java.util.ArrayDeque;

public class TickShiftBreaker {
    public static final int PUSH_COUNT = 5;
    public static final int PUSH_WINDOW = 10_000;

    private static final int BRAKE_DURATION = 20_000; // 쉬는 게 끝나고 이 안에 또 걸리면 2배
    private static final int MAX_BRAKE_DURATION = 60_000;

    private final ArrayDeque<Long> recentPushTimes = new ArrayDeque<>();
    private long brakeUntil;
    private int brakeDuration;

    public boolean isBraked(long now) {
        return now < brakeUntil;
    }

    // 쉬기를 시작하면 쉬는 시간, 아니면 0
    public int onPush(long now) {
        recentPushTimes.addLast(now);
        while (now - recentPushTimes.getFirst() > PUSH_WINDOW) recentPushTimes.removeFirst();
        if (recentPushTimes.size() < PUSH_COUNT) return 0;

        final boolean isRepeated = brakeUntil != 0 && now - brakeUntil <= BRAKE_DURATION;
        brakeDuration = isRepeated ? Math.min(brakeDuration * 2, MAX_BRAKE_DURATION) : BRAKE_DURATION;
        brakeUntil = now + brakeDuration;
        recentPushTimes.clear();
        return brakeDuration;
    }
}
