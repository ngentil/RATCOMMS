package app.ratcomms;

/** The start screen. Ratcomms opens on Connect a board; Ratwire brings its own (see Product). */
final class Front {
    private Front() {}

    /** Draws this product's own start screen and returns true, or false for the usual Connect a board. */
    static boolean home(MainActivity a) { return false; }

    /** May a board that's plugged in (or a tapped tag) open its pages? */
    static boolean boards(MainActivity a) { return true; }

    /** The vehicle type already picked before a board was connected, or null. */
    static String type() { return null; }

    /** The app is closing. */
    static void close() {}
}
