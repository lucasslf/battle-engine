package lucasslf.battle_engine.viewer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Bundled sample robots so first launch works with zero setup.
 * Sources ship as resources inside the viewer jar and are compiled
 * at runtime with the JDK compiler against the engine classes on
 * the viewer's own classpath, then packaged as ordinary robot jars
 * in the config directory. Requires running on a JDK (the normal
 * case for robot development); on a bare JRE this fails with a
 * clear message and the rest of the viewer still works.
 */
final class SampleRobots {

    /** className -> resource base name under /samples/. */
    private static final String[][] SAMPLES = {
        {"sample.Mover", "Mover"},
        {"sample.Shooter", "Shooter"},
        {"sample.PaintDemo", "PaintDemo"},
    };

    private SampleRobots() {
    }

    /** Compiles (once, cached) and returns the sample robot jars. */
    static synchronized List<Path> ensureJars(Path configDir) throws IOException {
        Path dir = configDir.resolve("samples-" + ViewerServer.VERSION);
        Files.createDirectories(dir);
        List<Path> jars = new ArrayList<>();
        for (String[] sample : SAMPLES) {
            String className = sample[0];
            String base = sample[1];
            Path jar = dir.resolve(base + ".jar");
            if (!Files.isRegularFile(jar)) {
                buildJar(className, base, dir, jar);
            }
            jars.add(jar);
        }
        return jars;
    }

    private static void buildJar(String className, String base,
                                 Path dir, Path jar) throws IOException {
        String source;
        try (InputStream in = SampleRobots.class
                .getResourceAsStream("/samples/" + base + ".java")) {
            if (in == null) {
                throw new IOException("sample source missing from viewer jar: " + base);
            }
            source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IOException("sample robots need a JDK (no system "
                    + "Java compiler found) — run the viewer with a JDK's java");
        }
        Path srcDir = Files.createTempDirectory(dir, "src-");
        Path pkgDir = srcDir.resolve("sample");
        Files.createDirectories(pkgDir);
        Path sourceFile = pkgDir.resolve(base + ".java");
        Files.writeString(sourceFile, source, StandardCharsets.UTF_8);
        Path classesDir = srcDir.resolve("classes");
        Files.createDirectories(classesDir);
        int rc = compiler.run(null, null, null,
                "-cp", System.getProperty("java.class.path"),
                "-d", classesDir.toString(),
                sourceFile.toString());
        if (rc != 0) {
            throw new IOException("compiling sample robot " + base
                    + " failed (javac exit " + rc + ")");
        }
        String properties = "robot.classname=" + className + "\n"
                + "robot.version=1.0\n"
                + "robot.author.name=battle-viewer samples\n";
        Path tmpJar = dir.resolve(base + ".jar.tmp");
        try (JarOutputStream out = new JarOutputStream(
                Files.newOutputStream(tmpJar))) {
            String classPath = className.replace('.', '/') + ".class";
            out.putNextEntry(new JarEntry(classPath));
            Files.copy(classesDir.resolve(classPath), out);
            out.closeEntry();
            out.putNextEntry(new JarEntry(
                    className.replace('.', '/') + ".properties"));
            out.write(properties.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        Files.move(tmpJar, jar);
    }
}
