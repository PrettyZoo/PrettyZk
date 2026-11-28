package com.dujie.app.web.api;

import io.javalin.http.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Serves the application log file to the UI by polling a byte offset.
 *
 * <p>The viewer used to consume Server-Sent Events, but that response was
 * completed as soon as the request handler returned: the browser reconnected
 * every few seconds, replayed the same history and never left the
 * "connecting" state. Polling keeps the contract stateless and correct.
 */
public class LogApi {

    private static final Logger LOG = LoggerFactory.getLogger(LogApi.class);

    /** History replayed for a fresh viewer, or after a rotation/truncation. */
    private static final int INITIAL_LINES = 200;

    /** Upper bound per response, so a burst of errors cannot stall the UI. */
    private static final int MAX_LINES = 2000;

    private static final int MAX_BYTES = 256 * 1024;

    /**
     * GET /api/logs/tail?offset=N
     *
     * <p>A missing, negative or stale offset replays the newest
     * {@link #INITIAL_LINES} lines and answers with {@code reset = true}. Every
     * other request returns the complete lines appended after {@code offset},
     * so the client never receives a line twice.
     */
    public void tail(Context ctx) {
        Path logPath = logPath();
        if (logPath == null) {
            ctx.status(500);
            ctx.json(Map.of("error", "user.home is not set, cannot read the log file"));
            return;
        }
        Map<String, Object> result = read(logPath, parseOffset(ctx.queryParam("offset")));
        if (result.containsKey("error")) {
            // Lets the viewer show "retrying" instead of pretending all is well.
            ctx.status(500);
        }
        ctx.json(result);
    }

    private Map<String, Object> read(Path path, long requested) {
        Map<String, Object> result = new LinkedHashMap<>();
        List<String> lines = new ArrayList<>();

        if (!Files.isRegularFile(path)) {
            // The log file appears with the first log event.
            result.put("offset", 0L);
            result.put("lines", lines);
            result.put("reset", true);
            return result;
        }

        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
            long size = file.length();
            // A missing, negative or stale offset replays history; anything else
            // continues exactly where the previous poll stopped.
            boolean reset = requested < 0 || requested > size;
            long offset = reset ? tailStart(file, size, INITIAL_LINES) : requested;
            file.seek(offset);
            int consumed = 0;
            int budget = (int) Math.min(MAX_BYTES, size - offset);
            if (budget > 0) {
                byte[] buffer = new byte[budget];
                consumed = collectLines(buffer, file.read(buffer), lines);
            }
            result.put("offset", offset + consumed);
            result.put("lines", lines);
            result.put("reset", reset);
            return result;
        } catch (Exception e) {
            LOG.error("Failed to read log file {}", path, e);
            result.put("offset", Math.max(requested, 0));
            result.put("lines", lines);
            result.put("reset", false);
            result.put("error", "Failed to read the log file");
            return result;
        }
    }

    /**
     * Turns the bytes read into complete lines and returns how many bytes were
     * consumed. A trailing partial line stays unread, so the next poll sees it
     * once the writer has finished it.
     */
    private static int collectLines(byte[] buffer, int read, List<String> lines) {
        int consumed = 0;
        int lineStart = 0;
        for (int i = 0; i < read; i++) {
            if (buffer[i] != '\n') {
                continue;
            }
            lines.add(decode(buffer, lineStart, i - lineStart));
            lineStart = i + 1;
            consumed = i + 1;
            if (lines.size() >= MAX_LINES) {
                break;
            }
        }
        if (consumed == 0 && read == MAX_BYTES) {
            // One line longer than the read budget: emit it truncated instead of
            // stalling the viewer forever. A short trailing fragment is left for
            // the next poll, so a half written line is never split in two.
            lines.add(decode(buffer, 0, read));
            consumed = read;
        }
        return consumed;
    }

    private static String decode(byte[] buffer, int start, int length) {
        int end = start + length;
        if (end > start && buffer[end - 1] == '\r') {
            end--;
        }
        return new String(buffer, start, end - start, StandardCharsets.UTF_8);
    }

    /** Offset of the first of the last {@code maxLines} lines, or 0. */
    private static long tailStart(RandomAccessFile file, long size, int maxLines) throws IOException {
        long end = size;
        long window = 8192;
        int newlines = 0;
        while (end > 0) {
            long start = Math.max(0, end - window);
            int length = (int) (end - start);
            byte[] buffer = new byte[length];
            file.seek(start);
            file.readFully(buffer);
            for (int i = length - 1; i >= 0; i--) {
                if (buffer[i] != '\n') {
                    continue;
                }
                newlines++;
                if (newlines > maxLines) {
                    return start + i + 1;
                }
            }
            end = start;
            window = Math.min(window * 2, MAX_BYTES);
        }
        return 0;
    }

    private static long parseOffset(String raw) {
        if (raw == null || raw.isBlank()) {
            return -1L;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static Path logPath() {
        String home = System.getProperty("user.home");
        if (home == null || home.isBlank()) {
            return null;
        }
        return Paths.get(home, ".prettyZoo", "log", "prettyZoo.log");
    }
}
