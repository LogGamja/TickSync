package loggamja.sync.engine;

import net.minecraft.util.Mth;

public class AutoMarginEngine {
    private static final int OUTLIER_LIMIT = 8;
    private static final int RANGE_BUFFER_SIZE = 40;
    public static final int FAST_RANGE_BUFFER_SIZE = 10;

    private static final int INITIAL_MARGIN = 12;
    private static final int MIN_MARGIN = 6;
    private static final int LAZY_MIN_MARGIN = 8;
    private static final int MAX_MARGIN = OUTLIER_LIMIT * 2;

    private static final int LAZY_COOLDOWN = 20;
    private static final float MARGIN_FALL_RATE = 0.006f;

    private final PacketRangeBuffer rangeBuffer = new PacketRangeBuffer(RANGE_BUFFER_SIZE);
    private final PacketRangeBuffer fastRangeBuffer = new PacketRangeBuffer(FAST_RANGE_BUFFER_SIZE);

    private int lazyCooldown;
    private float smoothMargin = INITIAL_MARGIN;

    public void onPacketArrived(int delta, int tickDuration) {
        onPacketArrived(delta, delta, tickDuration);
    }
    public void onPacketArrived(int delta, int arrivalGap, int tickDuration) {
        if (0 < delta) {
            final int deviation = toTickDeviation(delta, tickDuration);

            if (Math.abs(deviation) <= OUTLIER_LIMIT) rangeBuffer.add(deviation);
            fastRangeBuffer.add(deviation);
        }

        // 패킷이 드물게 올 경우
        if (arrivalGap >= tickDuration * 2) lazyCooldown = LAZY_COOLDOWN;
    }
    // 간격이 틱 길이의 배수에서 얼마나 벗어났는지
    public static int toTickDeviation(int delta, int tickDuration) {
        final int halfDuration = tickDuration / 2;
        return (delta % tickDuration + halfDuration) % tickDuration - halfDuration;
    }
    public void updateMargin() {
        if (lazyCooldown > 0) lazyCooldown--;

        final int target = Math.clamp(getRange(), lazyCooldown > 0 ? LAZY_MIN_MARGIN : MIN_MARGIN, MAX_MARGIN);
        smoothMargin = (target > smoothMargin) ? target : Mth.lerp(MARGIN_FALL_RATE, smoothMargin, target);
    }

    public int getMargin() {
        return Math.round(smoothMargin);
    }
    public int getRange() {
        return rangeBuffer.getRange();
    }
    public int getInstantRange() {
        return fastRangeBuffer.getRange();
    }

    public void reset() {
        rangeBuffer.clear();
        fastRangeBuffer.clear();
        smoothMargin = INITIAL_MARGIN;
        lazyCooldown = 0;
    }

    public static class PacketRangeBuffer {
        private final int[] values;
        private int size;
        private int next;

        public PacketRangeBuffer(int capacity) {
            values = new int[capacity];
        }
        public void add(int value) {
            values[next] = value;
            next = (next + 1) % values.length;
            if (size < values.length) size++;
        }
        void clear() {
            size = 0;
            next = 0;
        }
        public boolean isFull() {
            return size == values.length;
        }
        public int getRange() {
            if (size < values.length) return INITIAL_MARGIN;

            int min = Integer.MAX_VALUE;
            int max = Integer.MIN_VALUE;
            for (int value : values) {
                min = Math.min(min, value);
                max = Math.max(max, value);
            }
            return max - min;
        }
    }
}
