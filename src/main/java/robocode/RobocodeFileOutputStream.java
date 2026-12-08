package robocode;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.AccessControlException;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * An output stream a robot can use to write to its data file.
 *
 * <p>Quota (probe-proven on the old engine 2026-12-02): the total
 * bytes in the robot's data directory may not exceed 200000. A
 * write that would exceed the quota is rejected whole — no partial
 * write — with an IOException; earlier writes stand. This is
 * per-directory total across all files, appends count the existing
 * length, and truncating an existing file frees its bytes first.
 * Only files in the calling robot's own data directory may be
 * written through this stream; anything else — including another
 * robot's data directory — is denied, as the old engine's
 * security manager denied it (GHSA-pf49-4j7p-xvx9). The binding
 * is the robot's thread group: the engine registers each robot's
 * directory against its host thread group, and a write is allowed
 * only from a thread in that group (spawned threads inherit it;
 * jar robots cannot name Thread/ThreadGroup at all under the
 * allowlist classloader, so they cannot join an opponent's
 * group). This also covers instance robots, which share a
 * classloader, and RobocodeFileWriter, which delegates here on
 * the caller's thread. Plain FileOutputStream bypass remains
 * possible until runtime sandboxing lands.
 */
public class RobocodeFileOutputStream extends OutputStream {

    public static final long DATA_QUOTA_BYTES = 200_000L;

    /**
     * Canonical data directory per robot thread group. Weak keys
     * so a finished battle's groups (and bindings) are
     * collectable; guarded by synchronization on the map itself.
     */
    private static final Map<ThreadGroup, String> DATA_DIRECTORY_BY_GROUP =
            new WeakHashMap<>();

    private final FileOutputStream out;
    private final String name;
    private final File directory;

    /**
     * Called by the engine when a robot's data directory is
     * created, binding it to that robot's thread group. Engine
     * only: a robot calling this to rebind its own group to an
     * opponent's (or any other) directory is denied — the caller
     * must be the engine's RobotHost, loaded by the same
     * classloader as this class, so a robot class that merely
     * shares the name/package under its own loader does not pass.
     */
    public static void registerDataDirectory(File dir, ThreadGroup group) {
        Class<?> caller = StackWalker
                .getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
                .getCallerClass();
        if (caller == null
                || !"lucasslf.battle_engine.RobotHost".equals(caller.getName())
                || caller.getClassLoader()
                        != RobocodeFileOutputStream.class.getClassLoader()) {
            throw new AccessControlException(
                    "access denied (\"java.io.FilePermission\" \""
                            + dir.getPath() + "\" \"write\")");
        }
        String canonical;
        try {
            canonical = dir.getCanonicalPath();
        } catch (IOException e) {
            canonical = dir.getAbsolutePath();
        }
        synchronized (DATA_DIRECTORY_BY_GROUP) {
            DATA_DIRECTORY_BY_GROUP.put(group, canonical);
        }
    }

    /** The data directory bound to the calling thread's group, or null. */
    private static String boundDirectory() {
        synchronized (DATA_DIRECTORY_BY_GROUP) {
            for (ThreadGroup group = Thread.currentThread().getThreadGroup();
                    group != null; group = group.getParent()) {
                String dir = DATA_DIRECTORY_BY_GROUP.get(group);
                if (dir != null) {
                    return dir;
                }
            }
        }
        return null;
    }

    private static File checkedDirectory(File file) throws IOException {
        File parent = file.getCanonicalFile().getParentFile();
        String bound = boundDirectory();
        if (parent == null || bound == null
                || !bound.equals(parent.getPath())) {
            throw new AccessControlException(
                    "access denied (\"java.io.FilePermission\" \"" + file.getPath()
                            + "\" \"write\")");
        }
        return parent;
    }

    public RobocodeFileOutputStream(File file) throws IOException {
        this.directory = checkedDirectory(file);
        this.out = new FileOutputStream(file);
        this.name = file.getName();
    }

    public RobocodeFileOutputStream(FileDescriptor fd) {
        this.directory = null;
        this.out = new FileOutputStream(fd);
        this.name = null;
    }

    public RobocodeFileOutputStream(String name) throws IOException {
        this(new File(name));
    }

    public RobocodeFileOutputStream(String name, boolean append) throws IOException {
        File file = new File(name);
        this.directory = checkedDirectory(file);
        this.out = new FileOutputStream(file, append);
        this.name = name;
    }

    private void checkQuota(int len) throws IOException {
        if (directory == null || len <= 0) {
            return;
        }
        long used = 0;
        File[] files = directory.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile()) {
                    used += f.length();
                }
            }
        }
        if (used + len > DATA_QUOTA_BYTES) {
            throw new IOException(
                    "You have reached your filesystem quota of: 200000 bytes.");
        }
    }

    @Override
    public void write(int b) throws IOException {
        checkQuota(1);
        out.write(b);
    }

    @Override
    public void write(byte[] b) throws IOException {
        checkQuota(b.length);
        out.write(b);
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
        checkQuota(len);
        out.write(b, off, len);
    }

    @Override
    public final void close() throws IOException {
        out.close();
    }

    @Override
    public final void flush() throws IOException {
        out.flush();
    }

    public final String getName() {
        return name;
    }
}
