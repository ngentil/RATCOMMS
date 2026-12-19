package app.ratcomms;

/** Bluetooth looks: never more than Android allows, so a look is never silently empty. */
public class ScanGateTest {
    public static void main(String[] args) {
        ScanGate.clear();
        long t = 100000;
        for (int i = 0; i < ScanGate.MAX; i++) {
            assert ScanGate.waitMs(t + i * 1000) == 0 : "the first five start straight away";
            ScanGate.started(t + i * 1000);
        }
        long w = ScanGate.waitMs(t + 5000);
        assert w == ScanGate.WINDOW_MS - 5000 : w;   // the sixth waits until the first is 31 s old
        assert ScanGate.waitMs(t + ScanGate.WINDOW_MS) == 0 : "then it can go";
        ScanGate.started(t + ScanGate.WINDOW_MS);
        assert ScanGate.waitMs(t + ScanGate.WINDOW_MS + 1) == 1000 - 1 : "the next waits for the second one to age out";
        ScanGate.clear();
        assert ScanGate.waitMs(5) == 0;
        System.out.println("ScanGateTest ok");
    }
}
