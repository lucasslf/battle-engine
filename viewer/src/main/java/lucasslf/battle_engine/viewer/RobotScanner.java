package lucasslf.battle_engine.viewer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * Finds robot jars on disk and reads their {@code .properties}
 * identity (classname, version, author) without loading any robot
 * code. A jar with no robot properties is reported with an error
 * rather than silently skipped, so a bad jar surfaces in the UI.
 */
final class RobotScanner {

    private RobotScanner() {
    }

    /** One scanned robot (or one bad jar, when {@code error} is set). */
    record RobotInfo(String path, String className, String version,
                     String author, String error) {
        Map<String, Object> toJson() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("path", path);
            map.put("className", className);
            map.put("name", className);
            map.put("version", version);
            map.put("author", author);
            map.put("error", error);
            return map;
        }
    }

    /**
     * Scans each path: a jar file is inspected directly; a directory
     * is walked (bounded depth) for {@code .jar} files. Missing
     * paths yield an error entry.
     */
    static List<RobotInfo> scan(List<Path> paths) {
        List<RobotInfo> out = new ArrayList<>();
        for (Path path : paths) {
            if (!Files.exists(path)) {
                out.add(new RobotInfo(path.toString(), null, null, null,
                        "path does not exist"));
            } else if (Files.isRegularFile(path)) {
                out.add(inspect(path));
            } else if (Files.isDirectory(path)) {
                List<Path> jars = new ArrayList<>();
                try (Stream<Path> walk = Files.walk(path, 4)) {
                    walk.filter(p -> Files.isRegularFile(p)
                                    && p.getFileName().toString()
                                            .toLowerCase().endsWith(".jar"))
                            .forEach(jars::add);
                } catch (IOException e) {
                    out.add(new RobotInfo(path.toString(), null, null, null,
                            "cannot scan directory: " + e.getMessage()));
                    continue;
                }
                jars.sort(Comparator.comparing(Path::toString));
                for (Path jar : jars) {
                    out.add(inspect(jar));
                }
            }
        }
        return out;
    }

    static RobotInfo inspect(Path jarPath) {
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            Properties found = null;
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                if (!entry.getName().endsWith(".properties")) {
                    continue;
                }
                Properties props = new Properties();
                try (InputStream in = jar.getInputStream(entry)) {
                    props.load(in);
                } catch (IllegalArgumentException e) {
                    return error(jarPath, "invalid .properties file "
                            + entry.getName());
                }
                String className = props.getProperty("robot.classname");
                if (className != null && !className.isBlank()) {
                    if (found != null) {
                        return error(jarPath,
                                "multiple .properties files declare robot.classname");
                    }
                    found = props;
                }
            }
            if (found == null) {
                return error(jarPath,
                        "no robot.classname in any .properties file — not a robot jar?");
            }
            return new RobotInfo(
                    jarPath.toAbsolutePath().toString(),
                    found.getProperty("robot.classname").trim(),
                    trimOrNull(found.getProperty("robot.version")),
                    trimOrNull(firstNonBlank(
                            found.getProperty("robot.author.name"),
                            found.getProperty("robot.author"))),
                    null);
        } catch (IOException e) {
            return error(jarPath, "cannot read jar: " + e.getMessage());
        }
    }

    private static RobotInfo error(Path jarPath, String message) {
        return new RobotInfo(jarPath.toAbsolutePath().toString(),
                null, null, null, message);
    }

    private static String trimOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }
}
