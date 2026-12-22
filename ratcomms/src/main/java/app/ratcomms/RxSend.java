package app.ratcomms;

/** Sending an RX its firmware through the TX: how far it is, how long is left, and whether to try again. No Android, so it runs in the PC tests. */
final class RxSend {
    /** The air let it down, not the update: asking again carries on from what the RX already has. */
    static final class Again extends Exception {
        Again(String why) { super(why); }
    }

    static final int TRIES = 2;   // in a row, with nothing more reaching the RX

    private int size = 1, got, first, best, tries;
    private long t0;

    /** A try starts, with the RX already holding `have` bytes. */
    void start(int have, int size, long now) {
        this.size = Math.max(1, size);
        got = first = have;
        t0 = now;
    }

    void at(int have) {
        got = have;
        if (have > best) { best = have; tries = 0; }
    }

    boolean mayRetry() { return ++tries <= TRIES; }

    /** The bar: 2 to 95 while sending. */
    int barNow() { return got == 0 ? 0 : 2 + (int) (93L * got / size); }

    /** ", about 3 min left", once it has gone long enough to say. */
    String left(long now) {
        long ms = now - t0, sent = got - first;
        if (ms < 5000 || sent < 4096 || got >= size) return "";
        long s = (size - got) * ms / sent / 1000;
        return s < 60 ? ", under a minute left" : ", about " + (s + 30) / 60 + " min left";
    }
}
