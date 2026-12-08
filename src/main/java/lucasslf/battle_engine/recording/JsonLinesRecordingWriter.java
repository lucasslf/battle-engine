package lucasslf.battle_engine.recording;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Writes the recording as JSON Lines (one event per line) to a file
 * or any {@link Writer}. Used by the demo, the self-test and the
 * local tooling; battle-service will add a Mongo writer behind the
 * same interface.
 */
public final class JsonLinesRecordingWriter implements RecordingWriter {

    private final Writer out;
    private final ReentrantLock lock = new ReentrantLock();

    public JsonLinesRecordingWriter(Path file) throws IOException {
        this(Files.newBufferedWriter(file, StandardCharsets.UTF_8));
    }

    public JsonLinesRecordingWriter(Writer out) {
        // Large buffer, no per-event flush: a battle records tens
        // of thousands of events and flushing each one was a
        // syscall per line. close() flushes; a crashed battle's
        // recording is invalid either way (no battle_ended).
        this.out = new BufferedWriter(out, 64 * 1024);
    }

    @Override
    public void writeEvent(String json) throws IOException {
        lock.lock();
        try {
            writeLocked(json);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean tryWriteEvent(String json) throws IOException {
        if (!lock.tryLock()) {
            return false;
        }
        try {
            writeLocked(json);
            return true;
        } finally {
            lock.unlock();
        }
    }

    private void writeLocked(String json) throws IOException {
        out.write(json);
        out.write('\n');
    }

    @Override
    public void close() throws IOException {
        lock.lock();
        try {
            out.close();
        } finally {
            lock.unlock();
        }
    }
}
