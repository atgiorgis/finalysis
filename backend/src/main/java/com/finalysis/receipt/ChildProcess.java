package com.finalysis.receipt;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Runs one of the operating system's own tools as a child process (docs/plans/phase-10.md §25.3): a fixed command,
 * an empty environment, a time limit. Its output comes back as bytes and goes nowhere else: its error stream is
 * discarded, and nothing here writes to a log. A test replaces it to see the exact command.
 */
@FunctionalInterface
interface ChildProcess {

    /**
     * How a run ended.
     *
     * @param output what the process wrote to standard output, up to the cap; may be a receipt's text
     */
    record Outcome(boolean timedOut, int exitCode, byte[] output) {

        /** Never the output. */
        @Override
        public String toString() {
            return "Outcome[timedOut=" + timedOut + ", exitCode=" + exitCode + ", " + output.length + " bytes]";
        }
    }

    Outcome run(List<String> command, Duration limit, int maxOutputBytes) throws IOException, InterruptedException;

    /** The real one. */
    ChildProcess SYSTEM = (command, limit, maxOutputBytes) -> {
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.environment().clear();
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process process = builder.start();
        ByteArrayOutputStream collected = new ByteArrayOutputStream();
        Thread reader = Thread.ofVirtual().unstarted(() -> {
            try (InputStream in = process.getInputStream()) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    synchronized (collected) {
                        collected.write(buffer, 0, Math.min(read, Math.max(0, maxOutputBytes - collected.size())));
                    }
                }
            } catch (IOException e) {
                // the process was stopped: what was read so far is all there is
            }
        });
        try {
            process.getOutputStream().close();
            reader.start();
            boolean finished = process.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS);
            if (!finished) {
                process.destroyForcibly();
                return new Outcome(true, -1, new byte[0]);
            }
            reader.join(5_000);
            synchronized (collected) {
                return new Outcome(false, process.exitValue(), collected.toByteArray());
            }
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly(); // interrupted, or failed on the way: never left running
            }
        }
    };
}
