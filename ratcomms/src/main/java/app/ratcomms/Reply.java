package app.ratcomms;

/** Finds a board's answer in a line it sent. No Android (pctest). */
final class Reply {
    private Reply() {}

    /**
     * The JSON of an answer, or null. Over USB an answer starts with "@", but not always at the start of the line: the chip's own
     * messages come out of the same port and can be cut off by it ("... nvs_get_blob @{"ok":true}"). A save looked like it had failed
     * because of that (bench, 22 Dec 2026). Over Bluetooth only answers arrive, and the "@" has been seen to go missing on some phones.
     */
    static String json(String line, boolean ble) {
        if (ble && line.startsWith("{")) return line;
        int at = line.indexOf("@{");
        return at < 0 || line.startsWith("{") ? null : line.substring(at + 1);
    }

    /** A board's spot without the "TX" or "RX" that's added to it, so "2nd TX" doesn't become "2nd TX TX". */
    static String spot(String typed, String role) {
        String s = typed.trim(), cut = s.replaceAll("(?i)\\s+" + role + "$", "").trim();
        return cut.isEmpty() ? s : cut;
    }
}
