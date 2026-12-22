package app.ratcomms;

/**
 * Firmware versions: which board is older than the app's bundled firmware, and which commands a board has.
 * No Android, so the PC tests check it (pctest/FwTest).
 */
final class Fw {
    private Fw() {}

    /** "ratcomms 0.21.0" -> {0, 21, 0}; null when there's no version in it. */
    static int[] parse(String s) {
        if (s == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)\\.(\\d+)(?:\\.(\\d+))?").matcher(s);
        if (!m.find()) return null;
        return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), m.group(3) == null ? 0 : Integer.parseInt(m.group(3))};
    }

    /** Negative when a is older than b, 0 when the same. Unknown versions compare as equal (never "too old" by guesswork). */
    static int compare(String a, String b) {
        int[] x = parse(a), y = parse(b);
        if (x == null || y == null) return 0;
        for (int i = 0; i < 3; i++) if (x[i] != y[i]) return x[i] < y[i] ? -1 : 1;
        return 0;
    }

    /** The board's firmware is known and older than the one the app carries. */
    static boolean older(String board, String bundled) {
        return parse(board) != null && parse(bundled) != null && compare(board, bundled) < 0;
    }

    static boolean atLeast(String fw, String need) { return parse(fw) == null || compare(fw, need) >= 0; }

    /** Firmware that first had each command (see firmware/README.md). Commands not listed are older than all of these. */
    static String need(String cmd) {
        switch (cmd == null ? "" : cmd) {
            case "linktest": case "linkstat": case "blink": case "stats": return "0.19.0";
            case "partners": case "drops": case "ble_keep": case "lt": case "blinkstat": return "0.20.0";
            case "range": case "rangestat": case "ble_off": return "0.21.0";
            case "light": return "0.26.0";
            case "missing": return MISSING;
            case "crash": return "0.40.0";
            case "chanscan": case "chanstat": return ChannelPick.FW;
            case "radio": case "radiostat": return RADIO;
            case "ble_power": return Radios.POWER_FW;
            case "time": case "rules": case "board": return Rules.FW;   // rules, readings, the clock, board profiles (0.36.0)
            default: return null;
        }
    }

    /** Boards say whether their Bluetooth is really on air (check-ins and partners), and put it right when it isn't. */
    static final String BLE_AIR = "0.32.1";   // 0.32.0 said it, 0.32.1 also shuts the radio down when closed

    /** The Radio menu: whole-group channel and long range changes, and finding the group again (Radios.FW). */
    static final String RADIO = Radios.FW;

    /** Keep open from the app opens a board's Bluetooth past its pairing lock (Nathan, 20 Dec 2026). */
    static final String KEEP_PAST_LOCK = "0.34.1";

    /** The missing partner alert. */
    static final String MISSING = "0.29.0";

    /** A link test run from an RX needs this on the RX and on every TX it tests. */
    static final String RX_LINKTEST = "0.25.0";

    /** Null when the board has the command (or its version isn't known), else why it can't be sent. */
    static String missing(String cmd, String fw) {
        String n = need(cmd);
        if (n == null || atLeast(fw, n)) return null;
        int[] v = parse(fw);
        return "This board's firmware (" + v[0] + "." + v[1] + "." + v[2] + ") is too old for this: it needs " + n + " or newer. Update its firmware.";
    }
}
