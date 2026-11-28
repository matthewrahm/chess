package ui;

import client.ServerFacade;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Drives actual blocking console input while socket callbacks arrive on other threads. */
final class LiveConsoleHarness implements AutoCloseable {
    private final PipedInputStream input = new PipedInputStream();
    private final PipedOutputStream commands = new PipedOutputStream(input);
    private final Capture capture = new Capture();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Future<?> task;

    LiveConsoleHarness(int port) throws Exception {
        var output = new PrintStream(capture, true, StandardCharsets.UTF_8);
        task = executor.submit(() -> new ConsoleClient(new ServerFacade(port), new ConsoleInput(input, null), output).run());
    }

    void send(String text) throws Exception {
        commands.write(text.getBytes(StandardCharsets.UTF_8));
        commands.flush();
    }

    int mark() {
        return capture.text().length();
    }

    String text() {
        return capture.text();
    }

    void await(String expected) throws Exception {
        awaitAfter(0, expected);
    }

    void awaitAfter(int offset, String expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        synchronized (capture) {
            while (!capture.text().substring(offset).contains(expected)) {
                long remaining = deadline - System.nanoTime();
                assertTrue(remaining > 0, () -> "Missing: " + expected + "\nOutput:\n" + text());
                TimeUnit.NANOSECONDS.timedWait(capture, remaining);
            }
        }
    }

    @Override
    public void close() throws Exception {
        commands.close();
        try {
            task.get(8, TimeUnit.SECONDS);
        } finally {
            input.close();
            executor.shutdownNow();
        }
    }

    private static final class Capture extends OutputStream {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        @Override
        public synchronized void write(int value) {
            bytes.write(value);
            notifyAll();
        }

        @Override
        public synchronized void write(byte[] buffer, int offset, int length) {
            bytes.write(buffer, offset, length);
            notifyAll();
        }

        synchronized String text() {
            return bytes.toString(StandardCharsets.UTF_8);
        }
    }
}
