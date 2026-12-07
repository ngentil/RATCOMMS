package app.ratcomms;

import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Phone-as-bus-tool pages: Modbus RTU (USB-RS485 dongle) and CAN (candleLight / slcan adapter).
 * Listening never transmits. Anything that sends on a client's bus asks first.
 */
class BusTools {
    private static final int HOT_MS = 3000;   // "just changed" highlight

    private final MainActivity a;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean running;
    private Thread worker;
    private Runnable refresher;
    private final Object lock = new Object();
    private volatile String status = "";
    private long mark;   // "changed since mark" reference time

    BusTools(MainActivity a) { this.a = a; }

    /** Stops any running tool (called when leaving the page or unplugging). */
    void stop() {
        running = false;
        if (refresher != null) ui.removeCallbacks(refresher);
        refresher = null;
        Thread w = worker;
        worker = null;
        if (w != null) try { w.join(1500); } catch (InterruptedException ignored) {}
    }

    private void startWorker(Runnable body) {
        stop();
        running = true;
        worker = new Thread(() -> {
            try { body.run(); } catch (Exception e) { status = "Stopped: " + e.getMessage(); }
            running = false;
        });
        worker.start();
    }

    private void every(int ms, Runnable r) {
        refresher = new Runnable() {
            @Override public void run() {
                if (refresher != this) return;
                r.run();
                ui.postDelayed(this, ms);
            }
        };
        ui.post(refresher);
    }

    private void back(Runnable to) {
        a.button(a.page, "Back", v -> { stop(); to.run(); }).setAlpha(0.7f);
    }

    private TextView mono(LinearLayout parent) {
        TextView t = a.text(parent, "", 13, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        return t;
    }

    private static void hot(SpannableStringBuilder sb, String s, int color) {
        int st = sb.length();
        sb.append(s);
        sb.setSpan(new ForegroundColorSpan(color), st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new StyleSpan(Typeface.BOLD), st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private int hotColor() { return 0xFFE8710A; }

    // =====================================================================
    // Modbus
    // =====================================================================

    void modbusMenu(UsbSerial p) {
        stop();
        a.page.removeAllViews();
        a.title("Modbus / RS-485");
        a.text(a.page, p.chipName() + " adapter. Wire its A and B to the bus (if nothing shows up, swap A and B).", 14, false);
        LinearLayout c = a.card();
        a.text(c, "Listen (safe)", 16, true);
        a.text(c, "Only listens to the traffic already on the bus: finds the speed, the devices, and the registers being read or written. Sends nothing.", 13, false).setAlpha(0.8f);
        a.button(c, "Listen", v -> modbusListen(p));
        LinearLayout d = a.card();
        a.text(d, "Ask the bus (sends)", 16, true);
        a.text(d, "For a bus with no controller of its own running, or with the client's OK. Talking while another controller is polling can confuse it.", 13, false).setAlpha(0.8f);
        a.button(d, "Find devices", v -> askSend(() -> modbusScan(p)));
        a.button(d, "Watch a device's registers", v -> askSend(() -> modbusWatchSetup(p)));
        back(a::home);
    }

    private void askSend(Runnable go) {
        a.confirm("Send on this bus?", "This transmits on the client's Modbus bus. Make sure their own controller is off "
                + "or that sending won't upset anything (pumps, VFDs, alarms).", go);
    }

    private List<String> speedNames(boolean withAuto) {
        List<String> l = new ArrayList<>();
        if (withAuto) l.add("Auto-detect");
        l.addAll(Modbus.SPEEDS.keySet());
        return l;
    }

    private static void setSpeed(UsbSerial p, int[] sp) throws Exception {
        p.setBaud(sp[0]);
        p.setFormat(sp[1], sp[2]);
    }

    // ---------- listen ----------

    private void modbusListen(UsbSerial p) {
        stop();
        a.page.removeAllViews();
        a.title("Listening");
        LinearLayout top = a.card();
        final Spinner sp = a.spinner(top, speedNames(true), 0);
        final TextView st = a.text(top, "", 14, true);
        final Modbus.Learner L = new Modbus.Learner();
        final Modbus.Splitter split = new Modbus.Splitter();
        final String[] speed = {""};
        LinearLayout row = new LinearLayout(a);
        a.page.addView(row);
        a.button(a.page, "Start / restart", v -> runListen(p, sp, L, split, speed));
        a.button(a.page, "Mark now (then poke the gear)", v -> mark = System.currentTimeMillis());
        a.button(a.page, "Clear", v -> { synchronized (lock) { L.clear(); } });
        LinearLayout out = a.card();
        final TextView view = mono(out);
        back(() -> modbusMenu(p));
        every(500, () -> {
            st.setText(status);
            view.setText(render(L, speed[0], split));
        });
        runListen(p, sp, L, split, speed);
    }

    private void runListen(UsbSerial p, Spinner sp, Modbus.Learner L, Modbus.Splitter split, String[] speed) {
        final int sel = sp.getSelectedItemPosition();
        startWorker(() -> {
            byte[] buf = new byte[4096];
            try {
                String chosen;
                if (sel == 0) {
                    chosen = null;
                    int best = 0;
                    for (Map.Entry<String, int[]> e : Modbus.SPEEDS.entrySet()) {
                        if (!running) return;
                        status = "Trying " + e.getKey() + "…";
                        setSpeed(p, e.getValue());
                        split.reset();
                        int frames = 0;
                        long end = System.currentTimeMillis() + 2500;
                        while (running && System.currentTimeMillis() < end) {
                            int n = p.read(buf, 100);
                            if (n > 0) frames += split.feed(buf, n).size();
                        }
                        if (frames > best && frames * 8 > split.junk) { best = frames; chosen = e.getKey(); }
                        if (frames >= 6 && split.junk < 8) break;   // clearly right
                    }
                    if (chosen == null) {
                        status = "Nothing heard. Check the wiring (try swapping A and B) and that something on the bus is talking.";
                        return;
                    }
                } else {
                    chosen = sp.getItemAtPosition(sel).toString();
                }
                setSpeed(p, Modbus.SPEEDS.get(chosen));
                speed[0] = chosen;
                split.reset();
                status = "Listening at " + chosen;
                while (running) {
                    int n = p.read(buf, 100);
                    if (n <= 0) continue;
                    List<Modbus.Frame> fs = split.feed(buf, n);
                    long now = System.currentTimeMillis();
                    synchronized (lock) { for (Modbus.Frame f : fs) L.add(f, now); }
                }
            } catch (Exception e) {
                status = "Stopped: " + e.getMessage();
            }
        });
    }

    private CharSequence render(Modbus.Learner L, String speed, Modbus.Splitter split) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        long now = System.currentTimeMillis();
        synchronized (lock) {
            sb.append(L.frames + " frames · " + L.devices.size() + " devices" + (split.junk > 0 ? " · " + split.junk + " noise bytes" : "") + "\n");
            if (mark > 0) sb.append("★ = changed since your mark\n");
            for (Modbus.Device d : L.devices.values()) {
                sb.append("\nDevice " + d.addr + "  (" + d.frames + " frames" + (d.exceptions > 0 ? ", " + d.exceptions + " errors" : "") + ")\n");
                for (Map.Entry<Integer, Modbus.Reg> e : d.regs.entrySet()) {
                    Modbus.Reg r = e.getValue();
                    String line = "  " + Modbus.regName(e.getKey()) + " = " + r.value
                            + (e.getKey() / 100000 >= 3 ? String.format(" (0x%04X)", r.value) : "")
                            + (r.changes > 0 ? "  ↺" + r.changes : "") + (mark > 0 && r.changedAt >= mark ? "  ★" : "") + "\n";
                    if (r.changedAt > 0 && now - r.changedAt < HOT_MS) hot(sb, line, hotColor());
                    else sb.append(line);
                }
            }
            if (!L.log.isEmpty()) {
                sb.append("\nWrites seen:\n");
                for (String s : L.log) sb.append("  " + s + "\n");
            }
        }
        return sb;
    }

    // ---------- scan ----------

    private void modbusScan(UsbSerial p) {
        stop();
        a.page.removeAllViews();
        a.title("Find devices");
        LinearLayout c = a.card();
        a.text(c, "Speed", 13, true);
        final Spinner sp = a.spinner(c, speedNames(false), 0);
        a.text(c, "Addresses", 13, true);
        final Spinner range = a.spinner(c, Arrays.asList("1 to 32 (quick)", "1 to 247 (all)"), 0);
        final TextView st = a.text(a.page, "", 14, true);
        final List<String> found = new ArrayList<>();
        LinearLayout out = a.card();
        final TextView view = mono(out);
        a.button(a.page, "Start", v -> {
            final int[] speed = Modbus.SPEEDS.get(sp.getSelectedItem().toString());
            final int last = range.getSelectedItemPosition() == 0 ? 32 : 247;
            synchronized (lock) { found.clear(); }
            startWorker(() -> {
                byte[] buf = new byte[512];
                try {
                    setSpeed(p, speed);
                    Modbus.Splitter split = new Modbus.Splitter();
                    for (int addr = 1; addr <= last && running; addr++) {
                        status = "Asking address " + addr + " of " + last + "…";
                        byte[] req = Modbus.request(addr, 3, 0, 1);
                        while (p.read(buf, 5) > 0) { /* drop old bytes */ }
                        split.reset();
                        p.write(req, req.length);
                        long end = System.currentTimeMillis() + 120 + 11 * 1000 * 12 / speed[0];
                        boolean hit = false;
                        while (!hit && System.currentTimeMillis() < end) {
                            int n = p.read(buf, 30);
                            if (n <= 0) continue;
                            for (Modbus.Frame f : split.feed(buf, n)) {
                                if (f.addr() != addr || Arrays.equals(f.b, req)) continue;   // our own echo
                                hit = true;
                                String what = f.exception() ? "answers (register 0 not available, error " + (f.b[2] & 0xFF) + ")"
                                        : "answers, holding register 40001 = " + (f.b.length >= 7 ? f.u16(3) : -1);
                                synchronized (lock) { found.add("Device " + addr + ": " + what); }
                            }
                        }
                    }
                    status = running ? "Done. Found " + found.size() + "." : "Stopped.";
                } catch (Exception e) {
                    status = "Stopped: " + e.getMessage();
                }
            });
        });
        back(() -> modbusMenu(p));
        every(300, () -> {
            st.setText(status);
            synchronized (lock) { view.setText(found.isEmpty() ? "Nothing yet." : String.join("\n", found)); }
        });
    }

    // ---------- watch ----------

    private void modbusWatchSetup(UsbSerial p) {
        stop();
        a.page.removeAllViews();
        a.title("Watch a device");
        LinearLayout c = a.card();
        a.text(c, "Speed", 13, true);
        final Spinner sp = a.spinner(c, speedNames(false), 0);
        a.text(c, "Device address", 13, true);
        final EditText addr = a.edit(c, "1", "1-247");
        addr.setInputType(InputType.TYPE_CLASS_NUMBER);
        a.text(c, "What to read", 13, true);
        final Spinner table = a.spinner(c, Arrays.asList("Holding registers (4xxxx)", "Input registers (3xxxx)", "Coils (0xxxx)", "Discrete inputs (1xxxx)"), 0);
        a.text(c, "First register (0-based) and how many", 13, true);
        final EditText start = a.edit(c, "0", "start");
        start.setInputType(InputType.TYPE_CLASS_NUMBER);
        final EditText count = a.edit(c, "20", "how many (max 60)");
        count.setInputType(InputType.TYPE_CLASS_NUMBER);
        a.button(a.page, "Start watching", v -> {
            try {
                int ad = Integer.parseInt(addr.getText().toString().trim());
                int s = Integer.parseInt(start.getText().toString().trim());
                int n = Math.max(1, Math.min(60, Integer.parseInt(count.getText().toString().trim())));
                int fn = new int[]{3, 4, 1, 2}[table.getSelectedItemPosition()];
                if (ad < 1 || ad > 247) throw new Exception();
                modbusWatch(p, Modbus.SPEEDS.get(sp.getSelectedItem().toString()), ad, fn, s, n);
            } catch (Exception e) {
                a.toastPage("Check the address (1-247), start and count.");
            }
        });
        back(() -> modbusMenu(p));
    }

    private void modbusWatch(UsbSerial p, int[] speed, int addr, int fn, int start, int count) {
        stop();
        a.page.removeAllViews();
        a.title("Device " + addr);
        final TextView st = a.text(a.page, "", 14, true);
        final Modbus.Learner L = new Modbus.Learner();
        a.button(a.page, "Mark now (then poke the gear)", v -> mark = System.currentTimeMillis());
        LinearLayout out = a.card();
        final TextView view = mono(out);
        startWorker(() -> {
            byte[] buf = new byte[1024];
            Modbus.Splitter split = new Modbus.Splitter();
            try {
                setSpeed(p, speed);
                byte[] req = Modbus.request(addr, fn, start, count);
                Modbus.Frame reqF = new Modbus.Frame(req);
                int ok = 0, miss = 0;
                while (running) {
                    long t0 = System.currentTimeMillis();
                    split.reset();
                    while (p.read(buf, 5) > 0) { /* drop */ }
                    p.write(req, req.length);
                    boolean got = false;
                    long end = t0 + 400;
                    while (!got && System.currentTimeMillis() < end) {
                        int n = p.read(buf, 30);
                        if (n <= 0) continue;
                        for (Modbus.Frame f : split.feed(buf, n)) {
                            if (Arrays.equals(f.b, req) || f.addr() != addr) continue;
                            long now = System.currentTimeMillis();
                            synchronized (lock) { L.add(reqF, now); L.add(f, now); }
                            got = true;
                        }
                    }
                    if (got) ok++; else miss++;
                    status = got ? "Reading every second · " + ok + " good, " + miss + " missed" : "No answer (" + miss + " missed). Check the address and speed.";
                    long wait = 1000 - (System.currentTimeMillis() - t0);
                    if (wait > 0) Thread.sleep(wait);
                }
            } catch (Exception e) {
                status = "Stopped: " + e.getMessage();
            }
        });
        back(() -> modbusWatchSetup(p));
        every(500, () -> {
            st.setText(status);
            view.setText(render(L, "", new Modbus.Splitter()));
        });
    }

    // =====================================================================
    // CAN
    // =====================================================================

    private static final class CanRow {
        int id, dlc;
        boolean ext;
        long count, first, last;
        final byte[] data = new byte[8];
        final long[] changed = new long[8];
        boolean everChanged;
    }

    void canPage(CanBus bus) {
        stop();
        a.page.removeAllViews();
        a.title("CAN bus");
        a.text(a.page, bus.name() + ". Listen-only: it never transmits or acknowledges.", 14, false);
        LinearLayout top = a.card();
        List<String> rates = new ArrayList<>();
        rates.add("Auto-detect");
        for (int r : CanBus.RATES) rates.add(r / 1000 + " kbit/s");
        final Spinner sp = a.spinner(top, rates, 0);
        final TextView st = a.text(top, "", 14, true);
        final TreeMap<Long, CanRow> rows = new TreeMap<>();
        final boolean[] onlyChanging = {false};
        a.button(a.page, "Start / restart", v -> runCan(bus, sp, rows));
        a.button(a.page, "Mark now (then poke the machine)", v -> mark = System.currentTimeMillis());
        a.button(a.page, "Show only IDs that change", v -> {
            onlyChanging[0] = !onlyChanging[0];
            ((android.widget.Button) v).setText(onlyChanging[0] ? "Show all IDs" : "Show only IDs that change");
        });
        a.button(a.page, "Clear", v -> { synchronized (lock) { rows.clear(); } });
        LinearLayout out = a.card();
        final TextView view = mono(out);
        a.button(a.page, "Back", v -> { stop(); bus.stop(); a.home(); }).setAlpha(0.7f);
        every(400, () -> {
            st.setText(status);
            view.setText(renderCan(rows, onlyChanging[0]));
        });
        runCan(bus, sp, rows);
    }

    private void runCan(CanBus bus, Spinner sp, TreeMap<Long, CanRow> rows) {
        final int sel = sp.getSelectedItemPosition();
        startWorker(() -> {
            List<CanBus.Frame> fs = new ArrayList<>();
            try {
                int rate;
                if (sel == 0) {
                    rate = -1;
                    int best = 0;
                    for (int r : CanBus.RATES) {
                        if (!running) return;
                        status = "Trying " + r / 1000 + " kbit/s…";
                        try { bus.start(r, true); } catch (Exception e) { continue; }
                        int good = 0, bad = 0;
                        long end = System.currentTimeMillis() + 1500;
                        while (running && System.currentTimeMillis() < end) {
                            fs.clear();
                            bus.read(fs, 100);
                            for (CanBus.Frame f : fs) if (f.error) bad++; else good++;
                            if (bus instanceof CanBus.Slcan && ((CanBus.Slcan) bus).refused) {
                                status = "This adapter refused listen-only mode, so it won't be used (it would acknowledge traffic on the client's bus).";
                                bus.stop();
                                return;
                            }
                        }
                        bus.stop();
                        if (good > best && good > bad) { best = good; rate = r; }
                        if (good >= 20 && bad == 0) break;
                    }
                    if (rate < 0) {
                        status = "Nothing heard. Check CAN-H / CAN-L, that the bus is awake (ignition on), and that it's terminated (60 Ω between H and L).";
                        return;
                    }
                } else {
                    rate = CanBus.RATES[sel - 1];
                }
                bus.start(rate, true);
                status = "Listening at " + rate / 1000 + " kbit/s";
                while (running) {
                    fs.clear();
                    bus.read(fs, 100);
                    if (bus instanceof CanBus.Slcan && ((CanBus.Slcan) bus).refused) {
                        status = "This adapter refused listen-only mode.";
                        break;
                    }
                    long now = System.currentTimeMillis();
                    synchronized (lock) {
                        for (CanBus.Frame f : fs) {
                            if (f.error) continue;
                            long key = (f.ext ? 1L << 32 : 0) | (f.id & 0xFFFFFFFFL);
                            CanRow r = rows.get(key);
                            if (r == null) {
                                rows.put(key, r = new CanRow());
                                r.id = f.id; r.ext = f.ext; r.first = now;
                                System.arraycopy(f.data, 0, r.data, 0, 8);
                            } else {
                                for (int i = 0; i < 8; i++) if (r.data[i] != f.data[i]) { r.changed[i] = now; r.everChanged = true; }
                                System.arraycopy(f.data, 0, r.data, 0, 8);
                            }
                            r.dlc = f.dlc;
                            r.count++;
                            r.last = now;
                        }
                    }
                }
                bus.stop();
            } catch (Exception e) {
                status = "Stopped: " + e.getMessage();
            }
        });
    }

    private CharSequence renderCan(TreeMap<Long, CanRow> rows, boolean onlyChanging) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        long now = System.currentTimeMillis();
        synchronized (lock) {
            sb.append(rows.size() + " IDs" + (mark > 0 ? " · ★ = changed since your mark" : "") + "\n\n");
            for (CanRow r : rows.values()) {
                if (onlyChanging && !r.everChanged) continue;
                double secs = Math.max(1, (r.last - r.first) / 1000.0);
                String rate = r.count > 1 ? String.format("%4.0f/s", (r.count - 1) / secs) : "   1x";
                sb.append(String.format(r.ext ? "%08X" : "     %03X", r.id)).append(" ").append(rate).append(" ");
                boolean star = false;
                for (int i = 0; i < r.dlc; i++) {
                    String b = String.format("%02X ", r.data[i] & 0xFF);
                    if (r.changed[i] > 0 && now - r.changed[i] < HOT_MS) hot(sb, b, hotColor());
                    else sb.append(b);
                    if (mark > 0 && r.changed[i] >= mark) star = true;
                }
                sb.append(star ? " ★\n" : "\n");
            }
        }
        return sb;
    }
}
