package com.patricia.overlay.engine;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Runs the Patricia 5.1 executable and talks UCI to it.
 *
 * Only one search runs at a time. A newer request replaces an older one.
 * Callbacks run on the engine reader thread, so the UI layer must post them.
 */
public final class PatriciaEngine implements Closeable {

    public static final class Line {
        public final int multipv;
        public final int depth;
        public final int scoreCp;
        public final boolean hasScore;
        public final boolean mate;
        public final int mateIn;
        public final String move;
        public final List<String> pv;

        Line(int multipv, int depth, int scoreCp, boolean hasScore,
             boolean mate, int mateIn, String move, List<String> pv) {
            this.multipv = multipv;
            this.depth = depth;
            this.scoreCp = scoreCp;
            this.hasScore = hasScore;
            this.mate = mate;
            this.mateIn = mateIn;
            this.move = move;
            this.pv = pv;
        }

        /** Evaluation from the side-to-move's point of view. */
        public String scoreText() {
            if (!hasScore) return "";
            if (mate) {
                return mateIn >= 0 ? "M" + mateIn : "-M" + Math.abs(mateIn);
            }
            double pawns = scoreCp / 100.0;
            return String.format(Locale.US, "%+.2f", pawns);
        }
    }

    public interface Listener {
        void onReady(String name);

        void onError(String message);

        void onResult(long requestId, List<Line> lines, String bestMove, int depth);
    }

    private static final class Request {
        final long id;
        final String fen;
        final int movetimeMs;

        Request(long id, String fen, int movetimeMs) {
            this.id = id;
            this.fen = fen;
            this.movetimeMs = movetimeMs;
        }
    }

    private final File binary;
    private final Listener listener;
    private final int threads;
    private final int hashMb;
    private final int multiPv;
    private final int moveOverheadMs;

    private final Object lock = new Object();
    private final Map<Integer, Line> currentLines = new LinkedHashMap<>();

    private Process process;
    private BufferedWriter writer;
    private Thread readerThread;

    private boolean ready;
    private boolean closed;
    private boolean busy;
    private boolean cancelled;
    private Request active;
    private Request pending;
    private int lastDepth;
    private int maxDepth;

    public PatriciaEngine(File binary, Listener listener, int threads, int hashMb,
                          int multiPv, int moveOverheadMs) {
        this.binary = binary;
        this.listener = listener;
        this.threads = Math.max(1, threads);
        this.hashMb = Math.max(8, hashMb);
        this.multiPv = Math.max(1, Math.min(5, multiPv));
        this.moveOverheadMs = Math.max(0, moveOverheadMs);
    }

    public boolean start() {
        try {
            ProcessBuilder pb = new ProcessBuilder(binary.getAbsolutePath());
            pb.redirectErrorStream(true);
            pb.directory(binary.getParentFile());
            process = pb.start();
            writer = new BufferedWriter(new OutputStreamWriter(
                    process.getOutputStream(), StandardCharsets.UTF_8));
            readerThread = new Thread(this::readLoop, "PatriciaEngine");
            readerThread.setDaemon(true);
            readerThread.start();
            sendRaw("uci");
            return true;
        } catch (Exception e) {
            listener.onError("Cannot start Patricia: " + shortMessage(e));
            return false;
        }
    }

    public void analyze(long requestId, String fen, int movetimeMs) {
        synchronized (lock) {
            if (!ready || closed) return;
            pending = new Request(requestId, fen, movetimeMs);
            if (busy) {
                if (!cancelled) {
                    cancelled = true;
                    sendRaw("stop");
                }
            } else {
                launchPendingLocked();
            }
        }
    }

    public void cancel() {
        synchronized (lock) {
            pending = null;
            if (busy && !cancelled) {
                cancelled = true;
                sendRaw("stop");
            }
        }
    }

    public boolean isReady() {
        synchronized (lock) {
            return ready && !closed;
        }
    }

    @Override
    public void close() {
        Process p;
        Thread t;
        synchronized (lock) {
            if (closed) return;
            closed = true;
            ready = false;
            pending = null;
            if (busy) {
                cancelled = true;
                sendRaw("stop");
            }
            sendRaw("quit");
            p = process;
            t = readerThread;
        }
        try {
            if (t != null) t.join(600);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        if (p != null) {
            p.destroy();
            try {
                if (!p.waitFor(400, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly();
                }
            } catch (InterruptedException ignored) {
                p.destroyForcibly();
                Thread.currentThread().interrupt();
            }
        }
    }

    private void readLoop() {
        String unexpected = null;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                handleLine(line);
            }
        } catch (IOException e) {
            if (!closed) unexpected = shortMessage(e);
        } finally {
            boolean notify;
            boolean wasReady;
            synchronized (lock) {
                notify = !closed;
                wasReady = ready;
                ready = false;
                busy = false;
                active = null;
                pending = null;
            }
            if (notify) {
                listener.onError(wasReady
                        ? "Patricia stopped unexpectedly."
                        : "Patricia could not start" + (unexpected == null ? "." : ": " + unexpected));
            }
        }
    }

    private void handleLine(String line) {
        Runnable callback = null;
        synchronized (lock) {
            if (closed) return;
            if (line.startsWith("id name ")) {
                // Name is read from the normal UCI handshake below.
            }
            if (line.equals("uciok")) {
                sendRaw("setoption name Threads value " + threads);
                sendRaw("setoption name Hash value " + hashMb);
                sendRaw("setoption name MultiPV value " + multiPv);
                sendRaw("setoption name Move_Overhead value " + moveOverheadMs);
                sendRaw("isready");
            } else if (line.equals("readyok") && !ready) {
                ready = true;
                callback = () -> listener.onReady("Patricia 5.1");
            } else if (line.startsWith("info ")) {
                if (ready && busy && !cancelled) parseInfoLocked(line);
            } else if (line.startsWith("bestmove")) {
                if (busy) callback = finishSearchLocked(line);
            }
        }
        if (callback != null) callback.run();
    }

    private Runnable finishSearchLocked(String line) {
        String[] tok = line.trim().split("\\s+");
        String best = tok.length > 1 ? tok[1] : "(none)";
        Request done = active;
        boolean wasCancelled = cancelled;
        active = null;
        busy = false;
        cancelled = false;

        List<Line> lines = new ArrayList<>(currentLines.values());
        Collections.sort(lines, (a, b) -> Integer.compare(a.multipv, b.multipv));
        if (lines.isEmpty() && !wasCancelled && !"(none)".equals(best) && done != null) {
            lines.add(new Line(1, maxDepth, 0, false, false, 0, best,
                    Collections.singletonList(best)));
        }
        final int depth = maxDepth;
        Runnable dispatch = null;
        if (!wasCancelled && done != null) {
            final long id = done.id;
            final List<Line> resultLines = lines;
            dispatch = () -> listener.onResult(id, resultLines, best, depth);
        }

        if (pending != null) {
            launchPendingLocked();
        }
        return dispatch;
    }

    private void launchPendingLocked() {
        if (pending == null || !ready) return;
        active = pending;
        pending = null;
        busy = true;
        cancelled = false;
        currentLines.clear();
        lastDepth = 0;
        maxDepth = 0;
        sendRaw("position fen " + active.fen);
        sendRaw("go movetime " + active.movetimeMs);
    }

    private void parseInfoLocked(String line) {
        String[] tok = line.split("\\s+");
        int multipv = 1;
        int depth = lastDepth;
        int scoreCp = 0;
        int mateIn = 0;
        boolean mate = false;
        boolean hasScore = false;
        boolean bound = false;
        List<String> pv = null;

        int i = 1;
        while (i < tok.length) {
            String t = tok[i];
            switch (t) {
                case "multipv":
                    if (i + 1 < tok.length) {
                        multipv = parseInt(tok[i + 1], 1);
                        i += 2;
                    } else {
                        i++;
                    }
                    break;
                case "depth":
                    if (i + 1 < tok.length) {
                        depth = parseInt(tok[i + 1], depth);
                        i += 2;
                    } else {
                        i++;
                    }
                    break;
                case "score":
                    if (i + 2 < tok.length && "cp".equals(tok[i + 1])) {
                        scoreCp = parseInt(tok[i + 2], 0);
                        hasScore = true;
                        mate = false;
                        i += 3;
                    } else if (i + 2 < tok.length && "mate".equals(tok[i + 1])) {
                        mateIn = parseInt(tok[i + 2], 0);
                        hasScore = true;
                        mate = true;
                        i += 3;
                    } else {
                        i++;
                    }
                    break;
                case "lowerbound":
                case "upperbound":
                    bound = true;
                    i++;
                    break;
                case "pv":
                    pv = new ArrayList<>();
                    for (int j = i + 1; j < tok.length; j++) pv.add(tok[j]);
                    i = tok.length;
                    break;
                default:
                    i++;
                    break;
            }
        }
        if (bound || !hasScore || pv == null || pv.isEmpty()) return;
        lastDepth = depth;
        if (depth > maxDepth) maxDepth = depth;
        currentLines.put(multipv, new Line(multipv, depth, scoreCp, true,
                mate, mateIn, pv.get(0), pv));
    }

    private static int parseInt(String s, int fallback) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private void sendRaw(String command) {
        if (writer == null) return;
        try {
            writer.write(command);
            writer.write('\n');
            writer.flush();
        } catch (IOException ignored) {
            // The reader thread reports a stopped engine.
        }
    }

    private static String shortMessage(Exception e) {
        String m = e.getMessage();
        return (m == null || m.isEmpty()) ? e.getClass().getSimpleName() : m;
    }
}
