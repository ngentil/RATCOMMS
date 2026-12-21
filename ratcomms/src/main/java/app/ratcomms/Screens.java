package app.ratcomms;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * What the start screen and a connected board's page show, and in what order (agreed 19 Dec 2026).
 * No board: only Connect a board and the two scans. Groups, Backup, Settings, the Feature map and Troubleshooting
 * all live on a connected board's page. No Android here, so it's tested on the PC (ratcomms/pctest).
 */
final class Screens {
    private Screens() {}

    static final String CONNECT = "Connect a board", HELP = "Need help connecting?",
            SCAN_USB = "Scan OTG USB interface", SCAN_BLE = "Scan Bluetooth interface";

    /** Rows on a connected board's page, and in its Board and Troubleshooting menus. */
    static final String GROUP = "group", LINK_TEST = "Link test", TEST_OUTPUTS = "Test outputs", STATS = "Board stats",
            SECURITY = "Security", TOOLS = "Tools", BOARD = "Board", TROUBLE = "Troubleshooting", GROUPS = "Your groups",
            DISCONNECT = "Disconnect Bluetooth", RADIO = "Radio",
            UPDATE = "Update firmware", COPY = "Copy this setup", LOAD = "Load a setup", FEATURE_MAP = "Feature map",
            BACKUP = "Backup", SETTINGS = "Settings", LIGHTS = "What the light means", RESTART_THIS = "Restart a board",
            RULES = "Rules", PROFILE = "Board profile";

    /** A board that answered but isn't running Ratcomms. Try again comes first: a set-up board may just be slow to start. */
    static final String NOT_YET = "This board isn't running Ratcomms yet", TRY_AGAIN = "Try again", RESTART = "Restart the board",
            INSTALL = "Install Ratcomms";

    /** The start screen with nothing connected: the buttons under Connect a board. */
    static List<String> start() { return Arrays.asList(SCAN_USB, SCAN_BLE); }

    /** A board that's plugged in but not running Ratcomms (or not answering yet). */
    static List<String> notRatcomms(boolean canRestart) {
        List<String> l = new ArrayList<>();
        l.add(TRY_AGAIN);
        if (canRestart) l.add(RESTART);
        l.add(INSTALL);
        return l;
    }

    /**
     * The connected board's page, top to bottom, after its live card and Set up / Change what this board does.
     * inGroup: the phone has it in one of its groups. set: it has a group key. groups: this phone has any groups to list.
     */
    static List<String> board(boolean inGroup, boolean set, boolean outputs, boolean ble, boolean groups) {
        List<String> l = new ArrayList<>();
        if (inGroup) l.add(GROUP);
        if (inGroup && set) l.add(LINK_TEST);
        if (outputs) l.add(TEST_OUTPUTS);
        l.add(STATS);   // Live status is part of it now
        if (set) l.add(RADIO);   // Bluetooth, channel, long range and LoRa for every board of the group (agreed 20 Dec 2026)
        if (set || inGroup) l.add(SECURITY);
        l.add(TOOLS);
        l.add(BOARD);
        l.add(TROUBLE);
        if (ble) l.add(DISCONNECT);
        if (groups) l.add(GROUPS);
        return l;
    }

    /** The Board menu's rows (Details and Wipe and forget sit around them). usb: connected by cable. */
    static List<String> boardMenu(boolean usb, boolean config, boolean discreet) { return boardMenu(usb, config, discreet, false, false); }

    /**
     * 0.36.0: Rules (every job but vehicles, agreed 21 Dec 2026) after Copy this setup, and Board profile (USB, firmware
     * that has profiles) right under Update firmware. Without them the menu is exactly as before.
     */
    static List<String> boardMenu(boolean usb, boolean config, boolean discreet, boolean rules, boolean profile) {
        List<String> l = new ArrayList<>();
        if (usb) l.add(UPDATE);
        if (usb && profile) l.add(PROFILE);
        if (config && rules) l.add(RULES);
        if (config) l.add(COPY);
        if (usb) l.add(LOAD);
        if (!discreet) l.add(FEATURE_MAP);
        l.add(BACKUP);
        l.add(SETTINGS);
        l.add(RESTART_THIS);   // this board or another it can reach now; asks "Are you sure?" first (Nathan, 21 Dec 2026)
        return l;
    }

    /** The Troubleshooting menu. */
    static List<String> trouble() { return Arrays.asList(LIGHTS); }

    /** The row that opens the board's own group. */
    static String groupRow(String name) { return "Group: " + name; }
}
