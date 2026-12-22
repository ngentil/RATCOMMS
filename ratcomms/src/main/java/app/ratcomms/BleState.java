package app.ratcomms;

/**
 * Is a board's Bluetooth really on, and what to say after "Keep open for 1 hour". From firmware 0.32.0 each board's
 * check-in says whether its Bluetooth is really on air (advertising, or a phone connected), not only how long its
 * timer has left; older firmware only has the timer. No Android, so the PC tests check it (pctest/BleStateTest).
 */
final class BleState {
    private BleState() {}

    static final int OPEN = 65535;          // no time limit
    static final long WAIT_MS = 20000;      // how long to wait for a board's own check-in after asking
    static final int HOUR_SET = 3400;       // seconds left that show "keep open for 1 hour" reached it
    static final long FAULT_GRACE_MS = 3000; // not on air this long while its timer runs: a fault, not a blip

    static final int UNKNOWN = 0, OFF = 1, ON = 2, FAULT = 3, TIMER_ONLY = 4;

    /**
     * What a board's row shows. ble = seconds left (-1 = its firmware doesn't say, OPEN = no limit). ON only while it's
     * really on air; TIMER_ONLY when its firmware (or the connected board's) can't say.
     */
    static int show(int ble, boolean airKnown, boolean air) {
        if (ble < 0) return UNKNOWN;
        if (ble == 0) return OFF;
        if (!airKnown) return TIMER_ONLY;
        return air ? ON : FAULT;
    }

    // What the Radio menu lets you tap. known = the board is being heard, so its state is what it says now; waiting = it was
    // asked and hasn't answered. State unknown: both stay usable, so a wrong guess never locks anyone out.

    /** "Turn ... Bluetooth on": not when it's already on. A fault can be opened again, and so can the board-to-board link. */
    static boolean canOn(boolean known, boolean waiting, int state, boolean onLink) {
        if (waiting) return false;
        return !known || onLink || (state != ON && state != TIMER_ONLY);
    }

    /** "Turn ... Bluetooth off": not when it's already off. */
    static boolean canOff(boolean known, boolean waiting, int state) {
        if (waiting) return false;
        return !known || state != OFF;
    }

    /** "Keep on 30 min" beside the countdown: only while it's on, counting down, and has less than that left (so it never cuts a longer time short). */
    static boolean canKeep(boolean known, int state, int ble, long leftMs, long keepMs) {
        return known && (state == ON || state == TIMER_ONLY) && ble != OPEN && leftMs > 0 && leftMs < keepMs - 5000;
    }

    /**
     * After "Keep open for 1 hour": the line to say about one board, or null while still waiting for it.
     * meKnows = the connected board's firmware passes the "on air" flags on (0.32.0).
     */
    static String afterKeep(String name, boolean lock, int ble, boolean airKnown, boolean air, boolean meKnows, long waitedMs) {
        return afterKeep(name, lock, ble, airKnown, air, meKnows, waitedMs, 3600);
    }

    /** Firmware that keeps Bluetooth on for longer than an hour, up to a day. */
    static final String DAY_FW = "0.35.0";

    /**
     * The same, for "Turn ... Bluetooth on" for wantSec seconds (1 minute to 24 hours, firmware 0.35.0). Older firmware
     * stops at an hour: that counts as on, and says so.
     */
    static String afterKeep(String name, boolean lock, int ble, boolean airKnown, boolean air, boolean meKnows, long waitedMs, int wantSec) {
        if (lock) return name + ": pairing lock on, so it stays shut. Only its pairing sequence opens it.";
        int upTo = Math.min(wantSec, 3600);
        int need = upTo >= 3600 ? HOUR_SET : upTo - Math.max(5, upTo / 20);
        boolean set = ble == OPEN || ble >= need;
        boolean capped = wantSec > 3600 && ble != OPEN && ble < wantSec * 9 / 10;
        String forHow = capped ? ": Bluetooth is on for 1 hour, as long as its firmware allows. Update it to " + DAY_FW + " for longer"
                : ": Bluetooth is on for " + GroupSet.duration(wantSec * 1000L);
        if (set && airKnown && air) return name + (ble == OPEN ? ": Bluetooth is on" : forHow);
        if (set && !airKnown) return name + (meKnows ? ": its timer is set, but its firmware can't confirm Bluetooth is really on until it's updated to " + Fw.BLE_AIR
                : ": its timer is set, but this board's firmware can't confirm Bluetooth is really on until it's updated to " + Fw.BLE_AIR);
        if (waitedMs < WAIT_MS) return null;
        if (set) return name + ": its timer is set, but its Bluetooth isn't broadcasting, so a phone can't find it. Switch it off and on";
        return "No answer from " + name + ", so its Bluetooth may still be off";
    }

    /**
     * After "Turn off Bluetooth": the line to say about one board, or null while still waiting. Firmware 0.32.1 shuts the
     * radio down completely before it says so, so "off" and not on air means the radio really is off.
     */
    static String afterOff(String name, int ble, boolean airKnown, boolean air, boolean meKnows, long waitedMs) {
        if (ble == 0 && airKnown && !air) return name + ": Bluetooth is off, radio shut down";
        if (ble == 0 && !airKnown) return name + (meKnows ? ": Bluetooth is off. Its firmware can't confirm the radio is shut down until it's updated to " + Fw.BLE_AIR
                : ": Bluetooth is off. This board's firmware can't confirm the radio is shut down until it's updated to " + Fw.BLE_AIR);
        if (waitedMs < WAIT_MS) return null;
        if (ble == 0) return name + ": says Bluetooth is off but it's still broadcasting. Switch it off and on";
        return "No answer from " + name + ", so its Bluetooth may still be on";
    }
}
