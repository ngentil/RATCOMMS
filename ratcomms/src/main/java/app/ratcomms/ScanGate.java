package app.ratcomms;

import java.util.ArrayDeque;

/**
 * Android quietly finds nothing (no error) when an app starts more than 5 Bluetooth looks within 30 seconds, so every
 * look in the app goes through here and waits until Android will listen again. No Android, so the PC tests check it.
 */
final class ScanGate {
    private ScanGate() {}

    static final int MAX = 5;               // starts Android allows...
    static final long WINDOW_MS = 31000;    // ...in 30 seconds, with a second to spare

    private static final ArrayDeque<Long> starts = new ArrayDeque<>();

    /** How long to wait before starting a look (0 = now). Times are elapsedRealtime(). */
    static synchronized long waitMs(long now) {
        while (!starts.isEmpty() && now - starts.peekFirst() >= WINDOW_MS) starts.removeFirst();
        return starts.size() < MAX ? 0 : WINDOW_MS - (now - starts.peekFirst());
    }

    /** A look was started now. */
    static synchronized void started(long now) {
        starts.addLast(now);
        while (starts.size() > MAX) starts.removeFirst();
    }

    static synchronized void clear() { starts.clear(); }
}
