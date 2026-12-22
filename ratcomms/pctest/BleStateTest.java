package app.ratcomms;

/** Bluetooth really on: what a board's row shows, and the answer after "Keep open for 1 hour". */
public class BleStateTest {
    public static void main(String[] args) {
        // Rows: only "on" while it's really on air.
        assert BleState.show(-1, false, false) == BleState.UNKNOWN;
        assert BleState.show(0, true, false) == BleState.OFF;
        assert BleState.show(0, false, false) == BleState.OFF : "off is off, whatever the firmware";
        assert BleState.show(3599, true, true) == BleState.ON;
        assert BleState.show(BleState.OPEN, true, true) == BleState.ON;
        assert BleState.show(3599, true, false) == BleState.FAULT : "timer running but not broadcasting";
        assert BleState.show(BleState.OPEN, true, false) == BleState.FAULT;
        assert BleState.show(3599, false, false) == BleState.TIMER_ONLY : "older firmware: only the timer is known";

        // After "Keep open for 1 hour".
        assert BleState.afterKeep("RX", false, 3598, true, true, true, 900).equals("RX: Bluetooth is on for 1 hour");
        assert BleState.afterKeep("RX", false, BleState.OPEN, true, true, true, 900).equals("RX: Bluetooth is on");
        assert BleState.afterKeep("RX", false, 0, true, false, true, 5000) == null : "still waiting";
        assert BleState.afterKeep("RX", false, 3598, true, false, true, 5000) == null : "timer set, may still be starting";
        assert BleState.afterKeep("RX", false, 300, true, true, true, 5000) == null : "an old timer isn't the answer to this ask";
        assert BleState.afterKeep("RX", false, 0, true, false, true, 20000).equals("No answer from RX, so its Bluetooth may still be off");
        assert BleState.afterKeep("RX", false, -1, false, false, true, 25000).startsWith("No answer from RX") : "never heard";
        assert BleState.afterKeep("RX", false, 3598, true, false, true, 20000).startsWith("RX: its timer is set, but its Bluetooth isn't broadcasting");
        // Older firmware: the timer is set, but it can't say whether it's on air.
        assert BleState.afterKeep("RX", false, 3598, false, false, true, 800).equals("RX: its timer is set, but its firmware can't confirm Bluetooth is really on until it's updated to 0.32.1");
        assert BleState.afterKeep("RX", false, 3598, false, false, false, 800).contains("this board's firmware");
        // Any time from 1 minute to 24 hours (firmware 0.35.0); older firmware stops at an hour and says so.
        assert BleState.afterKeep("RX", false, 1795, true, true, true, 900, 1800).equals("RX: Bluetooth is on for 30 minutes");
        assert BleState.afterKeep("RX", false, 58, true, true, true, 900, 60).equals("RX: Bluetooth is on for 1 minute");
        assert BleState.afterKeep("RX", false, 86390, true, true, true, 900, 86400).equals("RX: Bluetooth is on for 24 hours") : BleState.afterKeep("RX", false, 86390, true, true, true, 900, 86400);
        assert BleState.afterKeep("RX", false, 3598, true, true, true, 900, 7200).startsWith("RX: Bluetooth is on for 1 hour, as long as its firmware allows");
        assert BleState.afterKeep("RX", false, 300, true, true, true, 5000, 1800) == null : "an old timer isn't the answer";
        // Pairing lock: listed, and stays shut.
        assert BleState.afterKeep("Shed RX", true, 0, true, false, true, 0).equals("Shed RX: pairing lock on, so it stays shut. Only its pairing sequence opens it.");
        // Never says only "Asked".
        for (long w : new long[]{0, 19999, 20000, 60000})
            for (int ble : new int[]{-1, 0, 300, 3598, BleState.OPEN}) {
                String s = BleState.afterKeep("RX", false, ble, true, false, true, w);
                assert s == null || !s.startsWith("Asked") : s;
                assert w < BleState.WAIT_MS || s != null : "always answers once the wait is over";
            }
        // After "Turn off Bluetooth": only "off" once its radio is really shut down.
        assert BleState.afterOff("RX", 0, true, false, true, 300).equals("RX: Bluetooth is off, radio shut down");
        assert BleState.afterOff("RX", 3500, true, true, true, 300) == null : "still on: wait";
        assert BleState.afterOff("RX", 0, true, true, true, 5000) == null : "timer off but still broadcasting: give it the wait";
        assert BleState.afterOff("RX", 0, true, true, true, 20000).startsWith("RX: says Bluetooth is off but it's still broadcasting");
        assert BleState.afterOff("RX", 3500, true, true, true, 20000).equals("No answer from RX, so its Bluetooth may still be on");
        assert BleState.afterOff("RX", -1, false, false, true, 20000).startsWith("No answer from RX");
        assert BleState.afterOff("RX", 0, false, false, true, 300).startsWith("RX: Bluetooth is off. Its firmware can't confirm");
        assert BleState.afterOff("RX", 0, false, false, false, 300).contains("This board's firmware");
        for (long w : new long[]{0, 19999, 20000}) for (int ble : new int[]{-1, 0, 300, BleState.OPEN}) {
            String s = BleState.afterOff("RX", ble, true, ble != 0, true, w);
            assert w < BleState.WAIT_MS || s != null : "always answers once the wait is over";
        }
        // The Radio menu's buttons go by what the board says.
        for (int st : new int[]{BleState.ON, BleState.TIMER_ONLY}) assert !BleState.canOn(true, false, st, false) && BleState.canOff(true, false, st) : "on: only off";
        assert BleState.canOn(true, false, BleState.OFF, false) && !BleState.canOff(true, false, BleState.OFF) : "off: only on";
        assert BleState.canOn(true, false, BleState.FAULT, false) && BleState.canOff(true, false, BleState.FAULT) : "a fault: either";
        for (int st = 0; st <= 4; st++) {
            assert BleState.canOn(false, false, st, false) && BleState.canOff(false, false, st) : "not heard: both usable";
            assert !BleState.canOn(true, true, st, false) && !BleState.canOff(true, true, st) && !BleState.canOn(false, true, st, true) : "waiting for its answer: neither";
        }
        assert BleState.canKeep(true, BleState.ON, 580, 580000, 1800000) : "ten minutes left: can top up";
        assert !BleState.canKeep(true, BleState.ON, 1799, 1799000, 1800000) && !BleState.canKeep(true, BleState.ON, 7200, 7200000, 1800000) : "never cuts a longer time short";
        assert !BleState.canKeep(true, BleState.OFF, 0, 0, 1800000) && !BleState.canKeep(true, BleState.ON, BleState.OPEN, 1, 1800000) && !BleState.canKeep(false, BleState.ON, 580, 580000, 1800000) : "off, no limit, or not heard";
        System.out.println("Bluetooth state ok");
    }
}
