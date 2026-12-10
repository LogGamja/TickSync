package loggamja.sync.server;

import java.util.Arrays;

// 기준 Ping 송신 시각
// Ping / Pong은 TCP라서 순서대로 매칭해도 누락이 없음
public class PingSendTracker {

    // 넘으면 오래된 것부터 덮어씀
    private static final int CAPACITY = 100; 

    private final long[] sendTimes = new long[CAPACITY];
    private long sentCount;
    private long pongCount;

    public synchronized void add(long sendTime) {
        sendTimes[(int) (sentCount++ % CAPACITY)] = sendTime;
    }

    public synchronized long poll() {
        if (pongCount >= sentCount) return 0;

        final long index = pongCount++;
        if (sentCount - index > CAPACITY) return 0;
        return sendTimes[(int) (index % CAPACITY)];
    }
    public synchronized void clear() {
        Arrays.fill(sendTimes, 0);
    }
}
