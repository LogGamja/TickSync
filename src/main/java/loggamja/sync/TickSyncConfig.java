package loggamja.sync;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.InstanceCreator;
import com.google.gson.JsonParseException;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;

public class TickSyncConfig {
    // 서버에서도 읽히므로 클라이언트 클래스가 있는 TickSyncMain.LOGGER 대신 별도 로거 사용
    private static final Logger LOGGER = LoggerFactory.getLogger(TickSyncMain.MOD_ID);
    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .registerTypeAdapter(TickSyncConfig.class, (InstanceCreator<TickSyncConfig>) type -> new TickSyncConfig())
            .create();
    private static final File CONFIG_FILE = new File(FabricLoader.getInstance().getConfigDir().toFile(), "ticksync-config.json");

    // 서버사이드: 클라는 보정하지 않고 서버 모드에 맡김 | 서버에서는 켜짐과 같음
    public enum TickSyncMode { OFF, ON, SERVER_SIDE }

    public TickSyncMode tickSyncMode = TickSyncMode.ON;
    public boolean useAutoMargin = true;
    public boolean useDebugScreen = false;

    public boolean useFastSync = false;

    // 싱글톤 (load()가 역직렬화된 인스턴스로 통째로 교체하므로 final이 아님)
    public static TickSyncConfig INSTANCE = new TickSyncConfig();

    public void load() {
        if (!CONFIG_FILE.exists()) {
            save();
            return;
        }

        try (FileReader reader = new FileReader(CONFIG_FILE)) {
            TickSyncConfig loaded = GSON.fromJson(reader, TickSyncConfig.class);
            if (loaded != null) {
                if (loaded.tickSyncMode == null) loaded.tickSyncMode = TickSyncMode.ON; // 없는 값이 적혀 있으면 null로 읽힘
                INSTANCE = loaded;
            }
        } catch (IOException e) {
            LOGGER.error("Failed to load config", e);
        } catch (JsonParseException e) {
            LOGGER.error("Config file is malformed, falling back to defaults", e);
            INSTANCE = new TickSyncConfig();
        }
    }
    public void save() {
        try (FileWriter writer = new FileWriter(CONFIG_FILE)) {
            GSON.toJson(this, writer);
        } catch (IOException e) {
            LOGGER.error("Failed to save config", e);
        }
    }
}
