package loggamja.sync.server;

// 믹스인이 접속마다 TickSyncSession을 붙여 두고 꺼내는 통로
public interface TickSyncSessionHolder {
    TickSyncSession ticksync$getSession();
}
