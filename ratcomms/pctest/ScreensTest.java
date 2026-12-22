package app.ratcomms;

import java.util.Arrays;
import java.util.List;

/** The start screen and the connected board's page, as agreed 19 Dec 2026. */
public class ScreensTest {
    public static void main(String[] args) {
        // Nothing connected: only the two scans under Connect a board. No groups, Backup, Settings or Troubleshooting.
        assert Screens.start().equals(Arrays.asList("Scan OTG USB interface", "Scan Bluetooth interface")) : Screens.start();
        assert Screens.CONNECT.equals("Connect a board");
        for (String r : Screens.start())
            assert !r.equals(Screens.GROUPS) && !r.equals(Screens.BACKUP) && !r.equals(Screens.SETTINGS) && !r.equals(Screens.TROUBLE) : r;

        // Plugged in but not running Ratcomms: try again first, never install first.
        assert Screens.notRatcomms(true).equals(Arrays.asList("Try again", "Restart the board", "Install Ratcomms"));
        assert Screens.notRatcomms(false).equals(Arrays.asList("Try again", "Install Ratcomms"));

        // A set-up board in a group, by USB, with outputs and other groups on the phone.
        List<String> b = Screens.board(true, true, true, false, true);
        assert b.equals(Arrays.asList(Screens.GROUP, "Outputs", "Board stats", "Radio", "Security", "Tools", "Board",
                "Troubleshooting", "Your groups")) : b;
        assert !b.contains("Link test") : "Link test is in Tools now (item 45)";
        assert Screens.board(true, true, true, false, true, true).indexOf("Readings") == 2 : "Readings after Outputs (item 47)";
        assert !b.contains("Readings") : "only on boards with real analog inputs";
        assert !b.contains("Live status") : "Live status is part of Board stats";
        assert !b.contains("Disconnect Bluetooth");
        assert b.indexOf(Screens.GROUP) == 0 : "its group comes right after setup";
        assert b.indexOf("Your groups") == b.size() - 1 : "the whole list is at the bottom";

        // Over Bluetooth: Disconnect, above the groups list.
        b = Screens.board(true, true, false, true, true);
        assert b.contains("Connect to another board") && b.indexOf("Connect to another board") < b.indexOf("Disconnect Bluetooth");
        assert b.contains("Disconnect Bluetooth") && b.indexOf("Disconnect Bluetooth") < b.indexOf("Your groups") : b;
        assert !b.contains("Outputs");

        // A blank board nobody has: no group link, no link test, no security, but stats, tools, board and troubleshooting stay.
        b = Screens.board(false, false, false, false, false);
        assert b.equals(Arrays.asList("Board stats", "Tools", "Board", "Troubleshooting")) : b;
        assert !b.contains("Radio") : "a blank board has no group to manage the radio of";

        // Set up by another phone: security, no link to a group this phone doesn't have.
        b = Screens.board(false, true, true, false, true);
        assert !b.contains(Screens.GROUP) && !b.contains("Link test") && b.contains("Security") : b;

        // Board menu: Feature map (hidden in Discreet mode), Backup and Settings live here now.
        List<String> m = Screens.boardMenu(true, true, false);
        assert m.equals(Arrays.asList("Update firmware", "Copy this setup", "Load a setup", "Feature map", "Backup", "Settings", "Restart a board")) : m;
        m = Screens.boardMenu(false, true, true);
        assert m.equals(Arrays.asList("Copy this setup", "Backup", "Settings", "Restart a board")) : "Bluetooth, discreet: " + m;

        // Tools (item 45): Link test first, for a set-up board in one of this phone's groups.
        assert Screens.tools(true, true, false).equals(Arrays.asList("Link test", "Site survey", "Relay finder", "Card reader tester", "Write an NFC tag"));
        assert !Screens.tools(false, false, false).contains("Link test");
        assert Screens.toolsLine(true).startsWith("Link test") && !Screens.toolsLine(false).contains("Link test");
        // Rewire this board (item 39): one plain line each side.
        assert Screens.REWIRE.equals("Rewire this board") && !Screens.rewireLine(true).equals(Screens.rewireLine(false));

        assert Screens.trouble().equals(Arrays.asList("What the light means"));
        assert Screens.groupRow("Front gate").equals("Group: Front gate");
        System.out.println("ScreensTest ok");
    }
}
