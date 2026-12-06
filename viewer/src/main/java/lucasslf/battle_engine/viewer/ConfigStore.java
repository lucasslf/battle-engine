package lucasslf.battle_engine.viewer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Local persistence under {@code ~/.config/battle-viewer/} (or
 * {@code $BATTLE_VIEWER_HOME}): battle history, saved presets, and
 * scan directories, as one small JSON file. Corrupt or missing
 * config degrades to empty rather than blocking launch.
 */
final class ConfigStore {

    private static final int MAX_HISTORY = 50;

    final Path dir;
    private final Path file;
    private Map<String, Object> data;

    ConfigStore() {
        this(defaultDir());
    }

    ConfigStore(Path dir) {
        this.dir = dir;
        this.file = dir.resolve("config.json");
        this.data = load();
    }

    static Path defaultDir() {
        String override = System.getenv("BATTLE_VIEWER_HOME");
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        String xdg = System.getenv("XDG_CONFIG_HOME");
        Path base = xdg != null && !xdg.isBlank()
                ? Path.of(xdg)
                : Path.of(System.getProperty("user.home"), ".config");
        return base.resolve("battle-viewer");
    }

    private Map<String, Object> load() {
        try {
            if (Files.isRegularFile(file)) {
                return Json.parseObject(
                        Files.readString(file, StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            System.err.println("battle-viewer: ignoring unreadable config "
                    + file + ": " + e.getMessage());
        }
        return new LinkedHashMap<>();
    }

    private synchronized void save() {
        try {
            Files.createDirectories(dir);
            Path tmp = dir.resolve("config.json.tmp");
            Files.writeString(tmp, Json.stringify(data), StandardCharsets.UTF_8);
            Files.move(tmp, file,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            System.err.println("battle-viewer: cannot save config: "
                    + e.getMessage());
        }
    }

    synchronized List<Object> history() {
        return new ArrayList<>(Json.list(data, "history"));
    }

    synchronized void addHistory(Map<String, Object> entry) {
        List<Object> history = new ArrayList<>(Json.list(data, "history"));
        history.add(0, entry);
        while (history.size() > MAX_HISTORY) {
            history.remove(history.size() - 1);
        }
        data.put("history", history);
        save();
    }

    synchronized Map<String, Object> presets() {
        Object v = data.get("presets");
        if (v instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((k, val) -> out.put(String.valueOf(k), val));
            return out;
        }
        return new LinkedHashMap<>();
    }

    synchronized void savePreset(String name, Map<String, Object> setup) {
        Map<String, Object> presets = presets();
        presets.put(name, setup);
        data.put("presets", presets);
        save();
    }

    synchronized void deletePreset(String name) {
        Map<String, Object> presets = presets();
        presets.remove(name);
        data.put("presets", presets);
        save();
    }

    synchronized List<String> scanDirs() {
        return Json.stringList(data, "scanDirs");
    }

    synchronized void setScanDirs(List<String> dirs) {
        data.put("scanDirs", new ArrayList<>(dirs));
        save();
    }
}
