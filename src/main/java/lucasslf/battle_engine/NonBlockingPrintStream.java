package lucasslf.battle_engine;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;

/**
 * A {@link PrintStream} front-end that never synchronizes on
 * itself or on an internal writer.
 *
 * <p>The stock {@code PrintStream} implementation synchronizes
 * every {@code print}/{@code println} on the stream (and then on
 * its buffered writer) for the whole write. These streams are
 * shared by every robot thread across every round, so one robot
 * thread that wedges mid-write — blocked downstream, stopped, or
 * simply never scheduled again while holding the monitor — made
 * every later {@code System.out.println} block forever: new
 * round threads piled up on the routing stream's lock and the
 * robot could not act at all (Augur vs Garm stall).
 *
 * <p>Here each call formats into a call-local byte array (no
 * shared state, no lock held while robot-supplied
 * {@code toString()} code runs) and hands the bytes to the sink
 * in one write. The sinks are bounded and non-blocking
 * (try-lock/drop in the console capture, lock-free context
 * buffering in the output guard, try-write for console recording
 * events), so a wedged earlier writer can at worst cause a
 * dropped console line, never a stalled robot. Per-thread
 * ordering is preserved; concurrent calls order by sink
 * acquisition, as with the stock stream.
 *
 * <p>Semantics otherwise mirror {@code PrintStream}: UTF-8,
 * {@code null} prints as {@code "null"} (except {@code char[]},
 * which throws), I/O failures set the error flag instead of
 * throwing, and {@code close()} only flushes — these streams
 * must survive robot code closing them.
 */
final class NonBlockingPrintStream extends PrintStream {

    private static final String NEWLINE = System.lineSeparator();

    private final OutputStream sink;
    private volatile boolean error;

    NonBlockingPrintStream(OutputStream sink) {
        // The superclass writer is never used: every entry point
        // below is overridden to bypass its synchronized writer.
        super(sink, true, StandardCharsets.UTF_8);
        this.sink = sink;
    }

    private void emit(byte[] bytes) {
        try {
            sink.write(bytes, 0, bytes.length);
        } catch (IOException e) {
            error = true;
        }
    }

    private void emit(String text) {
        emit(text.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void write(int b) {
        try {
            sink.write(b);
        } catch (IOException e) {
            error = true;
        }
    }

    @Override
    public void write(byte[] bytes) {
        Objects.requireNonNull(bytes);
        emit(bytes);
    }

    @Override
    public void write(byte[] bytes, int off, int len) {
        Objects.requireNonNull(bytes);
        try {
            sink.write(bytes, off, len);
        } catch (IOException e) {
            error = true;
        }
    }

    @Override
    public void flush() {
        try {
            sink.flush();
        } catch (IOException e) {
            error = true;
        }
    }

    @Override
    public void close() {
        // No-op beyond flush: robot code closing System.out or
        // robot.out must not silence later lines or rounds.
        flush();
    }

    @Override
    public boolean checkError() {
        flush();
        return error;
    }

    @Override
    protected void setError() {
        error = true;
    }

    @Override
    public void print(boolean value) {
        emit(String.valueOf(value));
    }

    @Override
    public void print(char value) {
        emit(String.valueOf(value));
    }

    @Override
    public void print(int value) {
        emit(String.valueOf(value));
    }

    @Override
    public void print(long value) {
        emit(String.valueOf(value));
    }

    @Override
    public void print(float value) {
        emit(String.valueOf(value));
    }

    @Override
    public void print(double value) {
        emit(String.valueOf(value));
    }

    @Override
    public void print(char[] value) {
        // Stock PrintStream throws NPE on a null char[].
        emit(new String(value));
    }

    @Override
    public void print(String value) {
        emit(value == null ? "null" : value);
    }

    @Override
    public void print(Object value) {
        emit(String.valueOf(value));
    }

    @Override
    public void println() {
        emit(NEWLINE);
    }

    @Override
    public void println(boolean value) {
        emit(String.valueOf(value) + NEWLINE);
    }

    @Override
    public void println(char value) {
        emit(value + NEWLINE);
    }

    @Override
    public void println(int value) {
        emit(value + NEWLINE);
    }

    @Override
    public void println(long value) {
        emit(value + NEWLINE);
    }

    @Override
    public void println(float value) {
        emit(value + NEWLINE);
    }

    @Override
    public void println(double value) {
        emit(value + NEWLINE);
    }

    @Override
    public void println(char[] value) {
        emit(new String(value) + NEWLINE);
    }

    @Override
    public void println(String value) {
        emit((value == null ? "null" : value) + NEWLINE);
    }

    @Override
    public void println(Object value) {
        emit(String.valueOf(value) + NEWLINE);
    }

    @Override
    public PrintStream printf(String format, Object... args) {
        return format(format, args);
    }

    @Override
    public PrintStream printf(Locale locale, String format,
                              Object... args) {
        return format(locale, format, args);
    }

    @Override
    public PrintStream format(String format, Object... args) {
        // Format to a local string first: no shared lock is held
        // while argument toString()/formattable code runs.
        emit(String.format(format, args));
        return this;
    }

    @Override
    public PrintStream format(Locale locale, String format,
                              Object... args) {
        emit(String.format(locale, format, args));
        return this;
    }

    @Override
    public PrintStream append(CharSequence sequence) {
        print(sequence == null ? "null" : sequence.toString());
        return this;
    }

    @Override
    public PrintStream append(CharSequence sequence, int start,
                              int end) {
        CharSequence text = sequence == null ? "null" : sequence;
        print(text.subSequence(start, end).toString());
        return this;
    }

    @Override
    public PrintStream append(char value) {
        print(value);
        return this;
    }
}
