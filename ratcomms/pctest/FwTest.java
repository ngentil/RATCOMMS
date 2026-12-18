package app.ratcomms;

/** Firmware version checks: which boards are too old, and which commands aren't sent to them. */
public class FwTest {
    public static void main(String[] args) {
        assert Fw.older("ratcomms 0.21.0", "0.26.0");
        assert !Fw.older("ratcomms 0.26.0", "0.26.0");
        assert !Fw.older("ratcomms 0.27.0", "0.26.0");
        assert Fw.older("ratcomms 0.9.4", "0.10.0") : "numbers, not text";
        assert !Fw.older("", "0.26.0") : "unknown is never called old";
        assert !Fw.older("ratcomms 0.21.0", "none");
        assert Fw.missing("range", "ratcomms 0.20.3") != null;
        assert Fw.missing("range", "ratcomms 0.21.0") == null;
        assert Fw.missing("info", "ratcomms 0.1.0") == null : "old commands always go";
        assert Fw.missing("light", "") == null : "unknown version: send it";
        assert !Fw.atLeast("ratcomms 0.24.9", Fw.RX_LINKTEST);
        assert Fw.atLeast("ratcomms 0.25.0", Fw.RX_LINKTEST);
        System.out.println("FwTest ok");
    }
}
