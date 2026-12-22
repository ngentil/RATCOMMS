package app.ratcomms;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final String ACTION_PERM = Product.SHARE + ".USB_PERMISSION";

    private UsbManager um;
    Store store;
    BusTools tools;
    TerminalView term;
    android.content.SharedPreferences settings;
    boolean holdSteps = true;   // hold each install step on screen long enough to read (Settings)
    NfcPages nfc;
    BlePages blePages;
    LoadSetup loading;      // waiting for the file picker
    Runnable goLive;        // a loaded RX setup waits on the test page for this
    LivePage live;          // the page running a background job, if any
    BleLink ble;            // Bluetooth link to a board, or null
    final java.util.Map<Integer, Integer> foundRelays = new java.util.LinkedHashMap<>();  // pin -> 1 HIGH / 2 LOW

    final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private java.util.function.BooleanSupplier quietWhile;
    private boolean quietTicking;

    /**
     * Status light off while `on` holds (RX setup, Test outputs), so the output being tested is what you look at.
     * The board turns it back on by itself 15 s after the last ask, so unplugging or closing the app brings it back too.
     */
    void quietLight(java.util.function.BooleanSupplier on) {
        quietWhile = on;
        if (quietTicking) return;
        quietTicking = true;
        ui.post(new Runnable() {
            @Override public void run() {
                java.util.function.BooleanSupplier w = quietWhile;
                final Node nd = node;
                boolean keep = w != null && nd != null && w.getAsBoolean();
                if (nd != null) bg.execute(() -> {
                    try { nd.send(new JSONObject().put("cmd", "light").put("quiet", keep ? 15 : 0), 1500); } catch (Exception ignored) {}
                });
                if (keep) { ui.postDelayed(this, 5000); return; }
                quietWhile = null;
                quietTicking = false;
            }
        });
    }

    /** Stops any page that's polling the board or a bus. */
    void stopLive() {
        tools.stop();
        LivePage l = live;
        live = null;
        if (l != null) l.stop();
        if (page != null && page.getParent() != null) ((View) page.getParent()).setBackgroundColor(Cine.BG);   // after the red warning
    }

    boolean viaBle() { return node != null && node.overBluetooth(); }

    // ---------- permissions ----------
    private static final int REQ_PERMS = 11;
    private Runnable afterPerms;

    private static final int REQ_PERM_PAGE = 12;

    boolean allowed(String... perms) {
        for (String p : perms) if (checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }

    /** Asked before and turned down for good: Android won't show the question again, only its settings page can change it. */
    boolean blocked(String... perms) {
        for (String p : perms)
            if (!allowed(p) && settings.getBoolean("asked_" + p, false) && !shouldShowRequestPermissionRationale(p)) return true;
        return false;
    }

    private void noteAsked(String... perms) {
        android.content.SharedPreferences.Editor e = settings.edit();
        for (String p : perms) e.putBoolean("asked_" + p, true);
        e.apply();
    }

    /** From the Permissions page: ask, then show the page again. */
    void ask(String... perms) { requestPermissions(perms, REQ_PERM_PAGE); }

    void openAppSettings() {
        startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", getPackageName(), null)));
    }

    private static String permName(String p) {
        if (p.contains("LOCATION")) return "Location";
        if (p.contains("BLUETOOTH")) return "Bluetooth (Nearby devices)";
        if (p.contains("CAMERA")) return "Camera";
        if (p.contains("AUDIO")) return "Microphone";
        return "Storage";
    }

    /** Runs `then` once all `perms` are granted (asks if needed). */
    void withPerms(String[] perms, Runnable then) {
        List<String> need = new ArrayList<>();
        for (String p : perms) if (!allowed(p)) need.add(p);
        if (need.isEmpty()) { then.run(); return; }
        // Android 12 and up ignores a request for exact location unless approximate is asked for with it.
        if (need.contains(android.Manifest.permission.ACCESS_FINE_LOCATION) && !need.contains(android.Manifest.permission.ACCESS_COARSE_LOCATION))
            need.add(android.Manifest.permission.ACCESS_COARSE_LOCATION);
        String[] all = need.toArray(new String[0]);
        if (blocked(all)) { askInSettings(permName(all[0])); return; }
        afterPerms = then;
        requestPermissions(all, REQ_PERMS);
    }

    private void askInSettings(String what) {
        new AlertDialog.Builder(this).setTitle(what + " is turned off")
                .setMessage("This needs the " + what + " permission. Android won't ask again, so it has to be turned on in the app's settings, under Permissions.")
                .setPositiveButton("Open settings", (d, w) -> openAppSettings()).setNegativeButton("Not now", null).show();
    }

    /** For anything that uses GPS: asks for the permission, and checks the phone's location is switched on. */
    void withGps(Runnable then) {
        withPerms(PermPage.LOCATION, () -> {
            android.location.LocationManager lm = (android.location.LocationManager) getSystemService(LOCATION_SERVICE);
            boolean on = false;
            try { on = lm != null && lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER); } catch (Exception ignored) {}
            if (on) { then.run(); return; }
            new AlertDialog.Builder(this).setTitle("Location is off").setMessage("Turn on Location on this phone, then try again.")
                    .setPositiveButton("Turn it on", (d, w) -> startActivity(new Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)))
                    .setNegativeButton("Not now", null).show();
        });
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (res.length > 0) noteAsked(perms);
        if (req == REQ_PERM_PAGE) { if (live instanceof PermPage) live.show(); return; }
        if (req != REQ_PERMS) return;
        Runnable t = afterPerms;
        afterPerms = null;
        if (res.length == 0) return;   // the question was interrupted, not answered
        String missing = null;
        boolean rough = false;
        for (int i = 0; i < res.length; i++) {
            if (res[i] == android.content.pm.PackageManager.PERMISSION_GRANTED) { rough |= perms[i].endsWith("COARSE_LOCATION"); continue; }
            missing = perms[i];
        }
        if (missing == null) { if (t != null) t.run(); return; }
        if (rough && missing.endsWith("FINE_LOCATION")) failed("Choose Precise location: an approximate one is too rough to measure range.");
        else failed("That needs the " + permName(missing) + " permission. Try again and choose Allow.");
    }
    CanBus can;            // open candleLight adapter, or null
    UsbDevice canDev;
    Backup backup;
    final ExecutorService bg = Executors.newSingleThreadExecutor();

    UsbSerial port;      // open port, or null
    Node node;
    JSONObject info;     // last "info" from Ratcomms firmware, or null if none
    /** Missing partner alerts last reported, per group id: {"at", "from", "list"} (see GroupLive). This run of the app only. */
    final java.util.Map<String, JSONObject> missingSeen = new java.util.concurrent.ConcurrentHashMap<>();
    boolean busy;
    /**
     * A walkthrough that visits several boards (TX to its RX boards, the security upgrade, replacing a dead board):
     * while set, plugging and unplugging go to it instead of the home page, so it stays open until Finish.
     */
    interface Guide {
        void arrived();
        void unplugged();
    }
    Guide guide;
    /** This phone as the owner's: says yes to what an AI asks for (item 57). */
    OwnerPhone owner;

    /** A board answered: the guide decides what happens with it, or its own page opens. */
    void arrived() {
        if (guide != null) guide.arrived();
        else boardPage();
    }

    LinearLayout page;
    int dp;
    android.widget.FrameLayout root;

    /** A full-screen cinematic beat (LINKED, WRITTEN...). */
    void moment(String big, String small) { Cine.moment(root, big, small); }

    // ================= lifecycle =================

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = (int) getResources().getDisplayMetrics().density;
        um = (UsbManager) getSystemService(USB_SERVICE);
        store = new Store(this);
        owner = new OwnerPhone(this);
        settings = getSharedPreferences("settings", MODE_PRIVATE);
        Boards.discreet = settings.getBoolean("discreet", true);
        holdSteps = settings.getBoolean("hold", true);
        backup = new Backup(this, store);
        tools = new BusTools(this);
        nfc = new NfcPages(this);
        blePages = new BlePages(this);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Cine.BG);
        sv.setVerticalScrollBarEnabled(false);
        Cine.Page pg = new Cine.Page(this);
        pg.onClear = () -> { onBack = null; backOff = atRoot = false; drawBack(); };
        page = pg;
        page.setPadding(22 * dp, 36 * dp, 22 * dp, 48 * dp);
        sv.addView(page);
        root = new android.widget.FrameLayout(this);
        root.addView(sv, new android.widget.FrameLayout.LayoutParams(-1, -1));
        makeBack();
        setContentView(root);
        Trace.on = settings.getBoolean("installer", false);
        term = new TerminalView(this);
        term.sync();
        Trace.log("app", Product.NAME + " started");
        IntentFilter f = new IntentFilter(ACTION_PERM);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbRx, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(usbRx, f);
        if (Product.ASK_FIRST && !settings.getBoolean("perms_shown", false)) { new PermPage(this, true).show(); return; }
        home();
        if (!handleTag(getIntent())) lookForBoard();
    }

    /** The first-open permissions page is done: carry on as usual. */
    void firstOpenDone() {
        home();
        if (!handleTag(getIntent())) lookForBoard();
    }

    /** A tapped Ratcomms NFC tag: show what the phone knows about that board. */
    private boolean handleTag(Intent i) {
        if (i == null || !android.nfc.NfcAdapter.ACTION_NDEF_DISCOVERED.equals(i.getAction())) return false;
        JSONObject t = NfcPages.parse(i);
        if (t == null || !Front.boards(this)) return false;
        nfc.tagPage(t);
        return true;
    }

    /** Drops the Bluetooth link to a board. */
    void dropBle() {
        stopLive();
        BleLink l = ble;
        ble = null;
        if (viaBle()) { node = null; info = null; }
        if (l != null) bg.execute(l::close);
        home();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction())) lookForBoard();
        else handleTag(i);
    }

    @Override
    protected void onPause() {
        super.onPause();
        owner.stop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        owner.start();
        if (live instanceof PermPage) { live.show(); return; }   // back from Android's settings
        if (port == null && !busy) lookForBoard();
    }

    @Override
    public void onBackPressed() {
        if (term != null && term.isOpen()) { term.close(); return; }
        if (backOff) return;                          // flashing, or waiting for an answer: can't be cut off halfway
        if (onBack != null) { onBack.run(); return; }
        if (busy) return;
        if (!atRoot) { home(); return; }
        long now = System.currentTimeMillis();
        if (now - backAt < 2500) { super.onBackPressed(); return; }
        backAt = now;
        android.widget.Toast.makeText(this, "Press back again to close " + Product.NAME, android.widget.Toast.LENGTH_SHORT).show();
    }

    // ---------- the Back bar: fixed along the bottom of every page you can go back from ----------

    private LinearLayout backBar;
    private TextView backText;
    private Runnable onBack;
    private boolean backOff, atRoot;
    private long backAt;

    private void makeBack() {
        backBar = new LinearLayout(this);
        backBar.setOrientation(LinearLayout.VERTICAL);
        backBar.setBackgroundColor(Cine.CARD);
        View line = new View(this);
        line.setBackgroundColor(Cine.LINE);
        backBar.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, dp / 2 + 1)));
        backText = new TextView(this);
        backText.setTextSize(17);
        backText.setTypeface(Cine.MEDIUM);
        backText.setGravity(Gravity.CENTER);
        backText.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33D9A35B), null, Cine.box(0xFFFFFFFF, 0, 0, 0)));
        backText.setOnClickListener(v -> { if (!backOff && onBack != null) onBack.run(); });
        backBar.addView(backText, new LinearLayout.LayoutParams(-1, 58 * dp));
        root.addView(backBar, new android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        drawBack();
    }

    /** Shows the Back bar on this page. The phone's own back button does exactly the same. */
    void back(Runnable r) { back("Back", r); }

    void back(String label, Runnable r) {
        onBack = r;
        backOff = atRoot = false;
        backText.setText(label.equals("Back") ? "‹   Back" : label);
        drawBack();
    }

    /** Back is there but greyed out: something is running that mustn't be cut off. */
    void backLocked() {
        back(() -> {});
        backOff = true;
        drawBack();
    }

    /** The first page: nothing to go back to. Pressing the phone's back twice closes the app. */
    void rootPage() { atRoot = true; }

    private void drawBack() {
        if (backBar == null) return;
        boolean on = onBack != null;
        backBar.setVisibility(on ? View.VISIBLE : View.GONE);
        backText.setEnabled(!backOff);
        backText.setTextColor(backOff ? 0xFF5E5B57 : Cine.TEXT);
        View sv = (View) page.getParent();
        android.widget.FrameLayout.LayoutParams lp = (android.widget.FrameLayout.LayoutParams) sv.getLayoutParams();
        int m = on ? 59 * dp : 0;   // the page ends where the bar starts, so nothing hides under it
        if (lp.bottomMargin != m) { lp.bottomMargin = m; sv.setLayoutParams(lp); }
    }

    @Override
    protected void onDestroy() {
        Front.close();
        try { unregisterReceiver(usbRx); } catch (Exception ignored) {}
        // Let go of a board connected by Bluetooth. Left open, the phone stays connected after the app closes, so the
        // board stops broadcasting and the next search can't find it.
        BleLink l = ble;
        ble = null;
        if (l != null) l.close();
        final UsbSerial p = port;
        bg.execute(() -> { if (p != null) p.close(); });
        bg.shutdown();
        super.onDestroy();
    }

    private final BroadcastReceiver usbRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(i.getAction())) {
                UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (can != null && d != null && canDev != null && d.getDeviceName().equals(canDev.getDeviceName())) {
                    tools.stop();
                    final CanBus cb = can;
                    can = null; canDev = null;
                    bg.execute(cb::close);
                    home();
                    return;
                }
                if (port != null && d != null && d.getDeviceName().equals(port.dev.getDeviceName())) stopLive();
                if (port != null && d != null && d.getDeviceName().equals(port.dev.getDeviceName())) {
                    final UsbSerial p = port;
                    port = null; node = null; info = null;
                    bg.execute(p::close);
                    if (!busy) { if (guide != null) guide.unplugged(); else home(); }
                }
                return;
            }
            UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (d != null && um.hasPermission(d)) connect(d);
            else toastPage("USB permission wasn't given. Unplug and plug the board back in to try again.");
        }
    };

    // ================= USB =================

    private void lookForBoard() { lookForBoard(false); }

    /** "Scan OTG USB interface": looks for a board on the phone's USB port, and says so when there's nothing there. */
    private void scanUsb() {
        if (port != null || can != null || busy) return;
        boolean any = false;
        for (UsbDevice d : um.getDeviceList().values()) if (UsbSerial.forDevice(d) != null || CanBus.isGsUsb(d)) { any = true; break; }
        if (!any) { toastPage("Nothing found on the USB port. Check the cable carries data, not just charge, and the OTG adapter if your phone needs one."); return; }
        lookForBoard();
    }

    /** quiet: while waiting for a board to restart, ask Android for permission once per device, not every half second. */
    private void lookForBoard(boolean quiet) {
        if (port != null || can != null || busy || !Front.boards(this)) return;
        for (UsbDevice d : um.getDeviceList().values()) {
            if (UsbSerial.forDevice(d) == null && !CanBus.isGsUsb(d)) continue;
            if (um.hasPermission(d)) { connect(d); return; }
            if (quiet && !askedFor.add(d.getDeviceName())) return;
            Intent pi = new Intent(ACTION_PERM).setPackage(getPackageName());
            int fl = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
            um.requestPermission(d, PendingIntent.getBroadcast(this, 0, pi, fl));
            return;
        }
    }

    private void connect(UsbDevice d) {
        if (port != null || can != null || busy) return;
        if (CanBus.isGsUsb(d)) { connectCan(d); return; }
        UsbSerial ps = UsbSerial.forDevice(d);
        if (!ps.nativeUsb()) {
            // A USB-serial chip could be a board or a bus adapter wired to a client's bus:
            // ask before sending anything down it.
            // Only listening is safe though: a board powered up by the phone says what it is by itself.
            busy = true;
            progressPage("Connecting", "Looking at what's plugged in…");
            bg.execute(() -> {
                String err = null;
                JSONObject hi = null;
                try {
                    ps.open(um);
                    port = ps;
                    node = new Node(ps);
                    ps.setBaud(115200);
                    hi = node.listenHello(1500);
                } catch (Exception e) { err = e.getMessage(); ps.close(); port = null; node = null; }
                final String fe = err;
                final boolean ours = hi != null;
                runOnUiThread(() -> {
                    busy = false;
                    if (fe != null) { home(); failed("Couldn't open it: " + fe); }
                    else if (ours || guide != null) talkToBoard(ps, true);
                    else whatIsItPage();
                });
            });
            return;
        }
        talkToBoard(ps, false);
    }

    private void connectCan(UsbDevice d) {
        busy = true;
        progressPage("CAN adapter", "Opening…");
        bg.execute(() -> {
            CanBus.GsUsb g = new CanBus.GsUsb(d);
            String err = null;
            try { g.open(um); } catch (Exception e) { err = e.getMessage(); g.close(); }
            final String fe = err;
            runOnUiThread(() -> {
                busy = false;
                if (fe != null) { home(); failed("Couldn't open the CAN adapter: " + fe); return; }
                can = g;
                canDev = d;
                tools.canPage(g);
            });
        });
    }

    /** USB-serial chip: is it a board, or an adapter on someone's bus? */
    private void whatIsItPage() {
        tools.stop();
        info = null;
        page.removeAllViews();
        title("What did you plug in?");
        text(page, port.chipName(), 14, false);
        button(page, "A " + Product.NAME + " module", v -> talkToBoard(port, true));
        button(page, "RS-485 / Modbus adapter", v -> tools.modbusMenu(port));
        button(page, "CAN adapter (slcan, e.g. CANable)", v -> {
            try { port.setBaud(115200); port.setLines(false, false); } catch (Exception ignored) {}
            tools.canPage(new CanBus.Slcan(port));
        });
        button(page, "Serial terminal (service port)", v -> new TerminalPage(this, port).show());
        rootPage();
    }

    /**
     * Asks the board for Ratcomms info (sends a line of JSON down the port). A board that's still starting up
     * gets several seconds before the app gives up on it, and even then it isn't called new: a set-up board
     * that's slow to answer must never be offered a fresh install first.
     */
    private volatile boolean inInstaller;   // the last connect found the chip in its own installer, not running firmware
    private long leftInstaller;             // when the app last restarted one out of it (elapsed ms)
    private volatile boolean usbReopened;   // the last connect closed and reopened the port and still got no answer

    private void talkToBoard(UsbSerial given, boolean alreadyOpen) {
        busy = true;
        usbReopened = inInstaller = false;
        final TextView msg = progressPage("Connecting", "Checking board…");
        bg.execute(() -> {
            UsbSerial p = given;
            JSONObject inf = null, hi = null;
            String err = null;
            boolean restarted = false;
            try {
                if (!alreadyOpen) p.open(um);
                Node n = new Node(p);
                n.start();
                hi = n.listenHello(900);
                if (hi != null) {
                    final String who = helloName(hi);
                    runOnUiThread(() -> msg.setText("Checking " + who + "…"));
                }
                inf = n.info(3);
                long t0 = System.currentTimeMillis();
                boolean said = false;
                if (inf == null && hi == null && p.nativeUsb()) {
                    // Silent, but is it running at all? If BOOT read low at power-up the chip waits in its own installer and
                    // only a restart gets it out. Nothing is running then, so restarting can't drop an output. Once only:
                    // someone holding BOOT to install over a broken firmware must be able to stay there.
                    EspLoader l = new EspLoader(p);
                    inInstaller = l.inInstaller();
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (inInstaller && (leftInstaller == 0 || now - leftInstaller > 120000)) {
                        leftInstaller = now;
                        runOnUiThread(() -> msg.setText("It's waiting in install mode. Restarting it…"));
                        try { l.leaveInstaller(); } catch (IOException e) { Trace.log("esp", "restart: " + e.getMessage()); }
                        restarted = true;
                    }
                }
                while (!inInstaller && inf == null && System.currentTimeMillis() - t0 < 8000) {
                    if (!said && System.currentTimeMillis() - t0 > 2000) {
                        said = true;
                        runOnUiThread(() -> msg.setText("Still checking. A board that's starting up can take a few seconds…"));
                    }
                    inf = n.info(1);
                }
                if (inf == null && !inInstaller) {
                    // Seen on the bench: a board that stays silent after plugging in answers after a replug. Try the
                    // software version of that once (close and reopen the USB port) before saying it isn't answering.
                    Trace.log("usb", "no answer after " + (System.currentTimeMillis() - t0 + 2100) / 1000 + " s: closing and reopening the USB port");
                    runOnUiThread(() -> msg.setText("No answer yet. Reopening the USB connection…"));
                    p.close();
                    try { Thread.sleep(500); } catch (InterruptedException ignored) {}
                    p.open(um);
                    n = new Node(p);
                    n.start();
                    if (hi == null) hi = n.listenHello(900);
                    inf = n.info(3);
                    long t1 = System.currentTimeMillis();
                    while (inf == null && System.currentTimeMillis() - t1 < 3000) inf = n.info(1);
                    Trace.log("usb", inf != null ? "answered after reopening the USB port" : "still no answer after reopening the USB port");
                    usbReopened = inf == null;
                }
                port = p;
                node = n;
            } catch (Exception e) {
                err = e.getMessage();
                p.close();
                if (port == p) { port = null; node = null; }
            }
            final JSONObject fi = inf, fh = hi;
            final String fe = err;
            final boolean again = restarted && err == null;
            runOnUiThread(() -> {
                busy = false;
                if (again) { waitForRestart(p, rejoinUntil != 0 && !rejoinPlain, rejoinMoment); return; }
                info = fi;
                String m = rejoinMoment;
                boolean rejoin = rejoinUntil != 0;
                rejoinUntil = 0;
                rejoinMoment = null;
                if (fe != null) { if (rejoin) replugPage(); else { home(); failed("Couldn't open the board: " + fe); } }
                else if (info != null) {
                    arrived();
                    if (m != null) moment("WRITTEN", m);
                }
                else if (rejoin) replugPage();
                else notAnsweringPage(fh);
            });
        });
    }

    /** How a board names itself in its power-up line. */
    static String helloName(JSONObject hi) {
        String n = hi.optString("name");
        String r = hi.optString("role");
        for (int i = 0; i < SetupWizard.ROLE_TAGS.length; i++) if (SetupWizard.ROLE_TAGS[i].equals(r)) r = SetupWizard.ROLE_SHOWN[i];
        return !n.isEmpty() ? n : !r.isEmpty() ? "the " + r : "the board";
    }

    // ================= pages =================

    void home() {
        guide = null;
        goLive = null;
        stopLive();
        nfc.stopReading();
        if (viaBle() && info != null) { boardPage(); return; }
        if (port == null && can == null && Front.home(this)) return;
        page.removeAllViews();
        title(Product.NAME);
        if (port == null && can != null) {
            LinearLayout c = card();
            text(c, "CAN adapter connected", 18, true);
            button(c, "Open the CAN tool", v -> tools.canPage(can));
        } else if (port == null) {
            plugCard();   // nothing else until a board is connected: groups, backup and settings are on its page
        } else if (info != null) {
            boardPage();
            return;
        } else if (!port.nativeUsb()) {
            whatIsItPage();
            return;
        } else {
            notAnsweringPage(null);
            return;
        }
        rootPage();
    }

    /** Connect a board, for a product whose start screen is something else (Front). */
    void connectPage(String title, String note, Runnable back) {
        stopLive();
        page.removeAllViews();
        title(title);
        if (note != null) text(page, note, 14, false);
        plugCard();
        back(back);
        lookForBoard();   // already plugged in
    }

    /** The start screen's only card: connect a board by USB or Bluetooth. The how-to sits behind "Need help connecting?". */
    private void plugCard() {
        LinearLayout c = card();
        c.setPadding(18 * dp, 12 * dp, 18 * dp, 8 * dp);
        text(c, Screens.CONNECT, 16, true);
        for (String which : Screens.start()) {
            View.OnClickListener go;
            if (which.equals(Screens.SCAN_USB)) go = v -> scanUsb();
            else go = v -> blePages.scanPage();
            Button b = button(c, which, go);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, 48 * dp);
            lp.setMargins(0, 6 * dp, 0, 0);
            b.setLayoutParams(lp);
            // the theme's button padding cut the words off at 48dp tall: keep them on one centred line
            b.setPadding(6 * dp, 0, 6 * dp, 0);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setTextSize(14);
            b.setLetterSpacing(0.02f);
            b.setMaxLines(1);
            b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
        View gap = new View(this);
        c.addView(gap, new LinearLayout.LayoutParams(1, 8 * dp));
        final LinearLayout help = new LinearLayout(this);
        help.setOrientation(LinearLayout.VERTICAL);
        help.setVisibility(View.GONE);
        final TextView ask = flat(c, Screens.HELP, null);
        ask.setTextSize(14);
        ask.setTextColor(Cine.DIM);
        ask.setPadding(0, 0, 0, 0);
        ask.setOnClickListener(v -> {
            boolean open = help.getVisibility() != View.VISIBLE;
            help.setVisibility(open ? View.VISIBLE : View.GONE);
            ask.setText(open ? "Hide help" : Screens.HELP);
        });
        c.addView(help);
        text(help, "Use a USB-C cable (data, not charge-only). Android will ask to open " + Product.NAME + ": say yes.", 14, false);
        picture(help, R.drawable.board_s3_port, 200);
        text(help, "S3 boards with two ports: use the left one.", 13, true);
        text(help, "USB-RS485 and USB-CAN adapters work too: the app becomes a Modbus or CAN bus tool.", 13, false).setAlpha(0.7f);
    }

    private FeatureMap featureMap;

    /** Every feature and whether it's been tested. Hidden in Discreet mode. */
    FeatureMap featureMap() {
        if (featureMap == null) featureMap = new FeatureMap(this);
        return featureMap;
    }

    /** Warning text colour (amber). */
    static final int AMBER_TEXT = 0xFFF0C48A;

    /** The line under the Backup row (on the Board menu). */
    String backupLine() {
        if (!backup.ready()) return "Not set up";
        if (!backup.lastError().isEmpty()) return "Last try failed";
        long last = backup.last();
        return last == 0 ? "Not backed up yet" : "Last ran " + android.text.format.DateUtils.getRelativeTimeSpanString(last);
    }

    /** The board's Security tab. */
    void securityPage() { new BoardHome(this, BoardHome.SECURITY).show(); }

    /** Troubleshooting: what the board's status light is saying, every pattern animated as the board shows it. */
    void lightsPage() {
        new LightPage(this).show();
    }

    /** Your groups, at the bottom of a connected board's page: one compact row per group with boards in it. Empty groups are counted on one line with a way to clear them. */
    void groupsSection() {
        if (store.numberRepeats()) backupSoon();
        JSONArray gs = store.groups();
        if (gs.length() == 0) return;
        sub("Your groups");
        LinearLayout l = null;
        for (int i = 0; i < gs.length(); i++) {
            final JSONObject g = gs.optJSONObject(i);
            if (Groups.clearable(g)) continue;
            if (l == null) l = list();
            String about = Groups.contents(g);
            int cards = Groups.cardCount(g);
            if (Groups.empty(g) && cards > 0) about += ", " + cards + (cards == 1 ? " access card" : " access cards");
            TextView ab = row(l, g.optString("name"), about, v -> groupPage(g.optString("id")));
            List<String> w = Groups.warnings(g);
            if (!w.isEmpty()) {
                TextView t = text((LinearLayout) ab.getParent(), String.join("\n", w), 13, true);
                t.setTextColor(AMBER_TEXT);
                t.setPadding(0, 2 * dp, 0, 0);
            }
        }
        final int empty = Groups.clearableCount(gs);
        if (empty > 0) {
            LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            TextView n = text(r, empty + (empty == 1 ? " empty group" : " empty groups"), 14, false);
            n.setTextColor(Cine.DIM);
            n.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
            TextView clear = flat(r, "Clear them", v -> confirm("Clear " + empty + (empty == 1 ? " empty group?" : " empty groups?"),
                    "They have no boards in them. Groups with access cards saved are kept.", () -> {
                        store.clearEmpty();
                        backupSoon();
                        home();
                    }));
            clear.setTextColor(Cine.AMBER);
            page.addView(r);
        }
    }

    /** Works with nothing plugged in: only the phone's reminder goes (KeySync.cancelMove). */
    private void cancelUpgrade(String gid) {
        JSONObject g = store.group(gid);
        if (g == null) { home(); return; }
        java.util.List<String> done = new java.util.ArrayList<>();
        JSONArray bs = Groups.boards(g);
        for (int i = 0; i < bs.length(); i++) if (bs.optJSONObject(i).optBoolean("keys")) done.add(bs.optJSONObject(i).optString("name"));
        confirm("Cancel the security upgrade?", Keys.cancelWords(done), () -> {
            try {
                KeySync.cancelMove(store, gid);
                backupSoon();
            } catch (Exception e) { android.widget.Toast.makeText(this, "Couldn't save that: " + e.getMessage(), android.widget.Toast.LENGTH_LONG).show(); }
            groupPage(gid);
        });
    }

    /** One group: its boards, add an RX, rename, access cards, details, and forget at the bottom. */
    void groupPage(final String gid) {
        stopLive();
        final JSONObject g = store.group(gid);
        if (g == null) { home(); return; }
        page.removeAllViews();
        title(g.optString("name"));
        text(page, Groups.contents(g), 14, false).setTextColor(Cine.DIM);
        for (String w : Groups.warnings(g)) text(page, w, 14, true).setTextColor(AMBER_TEXT);
        java.util.List<String> toMove = KeySync.stillToMove(g);
        if (!toMove.isEmpty()) {
            LinearLayout mc = card();
            text(mc, "Security upgrade half done", 15, true).setTextColor(AMBER_TEXT);
            text(mc, "Still to upgrade: " + String.join(", ", toMove) + ". Until they're done every board keeps the old shared key too, "
                    + "so nothing stops working, but one stolen board could still be used to control the others.", 14, false);
            mainButton(mc, "Carry on", v -> new KeyUpgrade(this, gid).begin());
            button(mc, "Cancel upgrade", v -> cancelUpgrade(gid));
        }
        missingCards(g);
        JSONArray b = Groups.boards(g);
        if (b.length() > 0) {
            sub("Boards");
            LinearLayout c = card();
            for (int k = 0; k < b.length(); k++) {
                JSONObject x = b.optJSONObject(k);
                text(c, x.optString("name"), 15, true);
                text(c, SetupWizard.shownRole(x.optString("role")) + "  ·  " + x.optString("node"), 13, false).setTextColor(Cine.DIM);
            }
        }
        LinearLayout l = list();
        final JSONObject tx = Groups.tx(g);
        if (tx != null && tx.optJSONObject("setup") != null)
            row(l, "Add an RX", "Set up a board to answer " + tx.optString("name"),
                    v -> new ToRx(this, gid, tx.optString("node"), ToRx.PLUG_RX).open(ToRx.PLUG_RX));
        if (tx != null && tx.optJSONObject("setup") != null && !Job.vehicle(tx.optJSONObject("setup").optString("type")))
            row(l, "Add another TX", "More inputs for the same RX boards, like a second door", v -> new AddTx(this, gid).open());
        row(l, "Rename", "Only on this phone. The boards don't change", v -> renameGroup(gid));
        String swapping = SwapPage.underWay(g);
        if (swapping != null) row(l, swapping, "Carry on: boards still to visit, then the new board", v -> new SwapPage(this, gid).steps());
        else if (Keys.separate(g) && b.length() > 1)
            row(l, "Replace a dead board", "USB only. The new board takes over its setup and pairing", v -> new SwapPage(this, gid).pick());
        if (g.optBoolean("encrypt", true) && !Keys.separate(g) && !g.optBoolean("moving") && b.length() > 0)
            row(l, KeyUpgrade.TITLE, "Every board in this job has the same key. Give each one its own, by USB",
                    v -> new KeyUpgrade(this, gid).begin());
        if (b.length() > 1) {
            int mm = GroupSet.missing(g);
            boolean slow = !g.optString("link", "espnow").equals("espnow") && mm > 0 && mm < 5;
            row(l, "Missing partner alert", GroupSet.missingWords(mm) + (GroupSet.missingSet(g) ? "" : GroupSet.vehicle(g) ? ". Off on vehicles unless you turn it on" : ". The usual time")
                    + (slow ? ". Boards on LoRa wait at least 5 minutes" : ""),
                    v -> missingPick(gid));
        }
        if (b.length() > 0) {
            String not = GroupSet.lrNotHere(g);
            row(l, "Long range (slower, same boards)", not != null ? not : GroupSet.lrWords(GroupSet.lr(g)), v -> {
                if (GroupSet.lrNotHere(store.group(gid)) == null) lrPick(gid);
            });
        }
        if (Groups.showCards(g)) {
            int n = Groups.cardCount(g);
            row(l, "Access cards", n == 0 ? "None yet: add, name, remove" : n + (n == 1 ? " card" : " cards") + ": add, name, remove",
                    v -> nfc.cardsPage(gid, () -> groupPage(gid)));
        }
        final LinearLayout det = new LinearLayout(this);
        det.setOrientation(LinearLayout.VERTICAL);
        det.setVisibility(View.GONE);
        row(l, "Details", "Group ID and link", v -> det.setVisibility(det.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        page.addView(det);
        LinearLayout dc = new LinearLayout(this);
        dc.setOrientation(LinearLayout.VERTICAL);
        dc.setPadding(18 * dp, 4 * dp, 18 * dp, 10 * dp);
        det.addView(dc);
        pair(dc, "Group ID", g.optString("id"));
        String link = g.optString("link");
        pair(dc, "Link", link.equals("both") ? "Wi-Fi and LoRa" : link.equals("lora") ? "LoRa" : "Wi-Fi (ESP-NOW)");
        if (!link.equals("lora")) pair(dc, "Channel", String.valueOf(Radios.channel(g)));
        pair(dc, "Radio encryption", g.optBoolean("encrypt", true) ? "On" : "Off");
        final int cards = Groups.cardCount(g);
        Button del = button(page, "Forget this group", v -> confirm("Forget group " + g.optString("name") + "?",
                cards > 0 ? "Its " + cards + (cards == 1 ? " access card goes" : " access cards go") + " too. Boards keep working, but this phone can't add boards to it any more."
                        : "Boards keep working, but this phone can't add boards to it any more.", () -> {
                    store.deleteGroup(gid);
                    backupSoon();
                    home();
                }));
        del.setTextColor(0xFFF0A29B);
        del.setBackground(Cine.box(0, 0xFF8A3A35, 6 * dp, Math.max(1, dp)));
        back(this::home);
    }

    /** The group page's missing partner cards: what a board said last, boards still to give the new time, and boards too old. */
    private void missingCards(JSONObject g) {
        JSONObject seen = missingSeen.get(g.optString("id"));
        JSONArray l = seen == null ? null : seen.optJSONArray("list");
        long age = seen == null ? 0 : System.currentTimeMillis() - seen.optLong("at");
        if (l != null && l.length() > 0 && age < 2 * 3600000L) {
            LinearLayout c = card();
            c.setBackground(Cine.box(0xFF1F1810, 0x99D9A35B, 8 * dp, Math.max(1, dp / 2 + 1)));
            text(c, "A partner board hasn't come back", 15, true).setTextColor(AMBER_TEXT);
            for (int i = 0; i < l.length(); i++) {
                JSONObject x = l.optJSONObject(i);
                text(c, GroupSet.missingLine(x.optString("name"), x.optLong("ms") + age, x.optBoolean("never")) + ".", 14, false).setTextColor(AMBER_TEXT);
            }
            text(c, "As " + seen.optString("from") + " said " + GroupSet.ago(age) + ". Switch that board off and on, or plug it in by USB so the app can restart it.", 13, false).setTextColor(Cine.DIM);
        }
        java.util.List<String> lrTodo = GroupSet.lrStillToUpdate(g);
        if (!lrTodo.isEmpty()) {
            LinearLayout c = card();
            text(c, "Long range " + (GroupSet.lr(g) ? "on" : "off") + ": boards still to switch", 15, true);
            text(c, String.join(", ", lrTodo) + ". Connect to each one, by USB or Bluetooth, and open its page. They hear both modes meanwhile.", 14, false);
        }
        java.util.List<String> todo = GroupSet.stillToUpdate(g), old = GroupSet.tooOld(g, Fw.MISSING);
        if (!todo.isEmpty() || (!old.isEmpty() && GroupSet.missing(g) > 0)) {
            LinearLayout c = card();
            text(c, "Missing partner alert", 15, true);
            if (!todo.isEmpty())
                text(c, "Still to give the new time: " + String.join(", ", todo) + ". Connect to each one, by USB or Bluetooth, and open its page.", 14, false);
            if (!old.isEmpty() && GroupSet.missing(g) > 0)
                text(c, "No alert on older firmware: " + String.join(", ", old) + ". Update their firmware to " + Fw.MISSING + " or newer.", 14, false).setTextColor(Cine.DIM);
        }
    }

    /** Long range mode for normal wireless: on needs every board able to hear it; off is always allowed. */
    private void lrPick(final String gid) {
        JSONObject g = store.group(gid);
        if (g == null) return;
        final boolean on = GroupSet.lr(g);
        if (on) {
            confirm("Turn long range off?", "Each board goes back to normal speed when you next open its page. They hear both meanwhile, so nothing stops working.",
                    () -> lrSave(gid, false));
            return;
        }
        java.util.List<String> notReady = GroupSet.lrNotReady(g);
        if (!notReady.isEmpty()) {
            new android.app.AlertDialog.Builder(this).setTitle("Update these boards first")
                    .setMessage("Long range needs firmware " + GroupSet.LR_FW + " or newer on every board in the group, or a board could miss messages:\n\n"
                            + String.join("\n", notReady))
                    .setPositiveButton("OK", null).show();
            return;
        }
        confirm("Turn long range on?", "The same boards hear about 4 dB weaker signals, so they may reach further, often much less than that through walls. "
                + "Messages take 2 to 4 times longer, and the boards wait longer before sending again. It's not LoRa, and it works on every board.\n\n"
                + "Each board switches when you next open its page, by USB or Bluetooth. They hear both modes meanwhile, so nothing stops working. "
                + "Boards with a starter, a hold-to-run output or a brake stay on normal speed.", () -> lrSave(gid, true));
    }

    private void lrSave(String gid, boolean on) {
        try {
            JSONObject g = store.group(gid);
            GroupSet.setLr(g, on);
            store.putGroup(g);
            backupSoon();
        } catch (Exception x) { failed("Couldn't save: " + x.getMessage()); }
        groupPage(gid);
    }

    /** Picks the group's missing partner alert time. The boards get it when they're next connected. */
    private void missingPick(final String gid) {
        JSONObject g = store.group(gid);
        if (g == null) return;
        final int[] ch = GroupSet.MISSING_CHOICES;
        String[] names = new String[ch.length];
        int now = GroupSet.missing(g), at = -1;
        for (int i = 0; i < ch.length; i++) {
            names[i] = GroupSet.missingWords(ch[i]);
            if (ch[i] == now) at = i;
        }
        // A list can't have a message as well, so the title says it.
        new android.app.AlertDialog.Builder(this).setTitle("Warn when a partner hasn't answered for")
                .setSingleChoiceItems(names, at, (d, w) -> {
                    d.dismiss();
                    try {
                        JSONObject gg = store.group(gid);
                        GroupSet.setMissing(gg, ch[w]);
                        store.putGroup(gg);
                        backupSoon();
                    } catch (Exception x) { failed("Couldn't save: " + x.getMessage()); }
                    groupPage(gid);
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void renameGroup(final String gid) {
        JSONObject g = store.group(gid);
        if (g == null) return;
        final EditText e = new EditText(this);
        e.setText(g.optString("name"));
        e.setSingleLine(true);
        e.setSelectAllOnFocus(true);
        new android.app.AlertDialog.Builder(this).setTitle("Rename group").setView(e)
                .setPositiveButton("Save", (d, w) -> {
                    String n = e.getText().toString().trim();
                    if (n.isEmpty()) return;
                    try {
                        String got = store.renameGroup(gid, n);
                        backupSoon();
                        if (!got.equalsIgnoreCase(n)) toastPage("Another group is called " + n + ", so this one is " + got + ".");
                    } catch (Exception x) { failed("Couldn't rename: " + x.getMessage()); }
                    groupPage(gid);
                })
                .setNegativeButton("Cancel", null).show();
    }

    /** Plugged in, but nothing answered. Trying again comes first: a set-up board may just be slow to start. */
    private void notAnsweringPage(JSONObject hello) {
        page.removeAllViews();
        title("Board isn't answering");
        LinearLayout c = card();
        text(c, port.chipName() + " connected", 16, true);
        if (hello != null)
            text(c, "It says it's " + helloName(hello) + (hello.optBoolean("set_up") ? ", already set up" : "")
                    + ", but it didn't answer after that. It may still be starting up.", 14, false);
        else if (inInstaller)
            text(c, "It's waiting in install mode instead of running. Check its BOOT button isn't stuck and nothing is wired to pin 0, then unplug it and plug it back in. "
                    + "If you put it there on purpose, install below.", 14, false);
        else text(c, Screens.NOT_YET + ", or it's still starting up.", 14, false);
        if (usbReopened)
            text(c, "The app already closed and reopened the USB connection once. If it still won't answer, unplug the board and plug it back in.", 13, false).setTextColor(Cine.DIM);
        boolean canRestart = port.nativeUsb() && !inInstaller;
        for (String r : Screens.notRatcomms(canRestart)) {
            if (r.equals(Screens.TRY_AGAIN)) mainButton(c, r, v -> talkToBoard(port, true));
            else if (r.equals(Screens.RESTART))
                button(c, r, v -> confirm("Restart the board?", "Same as unplugging it, over the cable. Anything it's switching goes off while it starts up again.",
                        () -> restartBoard(port)));
            else {
                sub(Screens.INSTALL);
                installCard(hello != null && hello.optBoolean("set_up")
                        ? "Installing again clears this board's setup. Try again first."
                        : "Installing clears anything already on the board.");
            }
        }
        if (!port.nativeUsb()) back("Not a board? Back", this::whatIsItPage);
        else rootPage();
    }

    /** After an install that didn't finish: put the firmware on again. */
    private void installPage() {
        page.removeAllViews();
        title(Screens.INSTALL);
        installCard("Pick the board and install. This clears anything already on it.");
        if (!port.nativeUsb()) back("Not a board? Back", this::whatIsItPage);
        else rootPage();
    }

    private void installCard(String note) {
        LinearLayout c = card();
        text(c, note, 14, false);
        final Spinner sp = spinner(c, boardNames(), indexOf(Boards.guess(port)));
        button(c, Screens.INSTALL + " firmware", v -> askLive(() -> flash(Boards.ALL[sp.getSelectedItemPosition()], true)));
    }

    void boardPage() { new BoardHome(this, BoardHome.HOME).show(); }

    /** Re-sends the board's own settings with the group's current card list. */
    void sendCards(String gid) {
        try {
            JSONObject c = new JSONObject(info.getJSONObject("config").toString());
            c.remove("group");
            c.remove("codes_count");
            c.put("cards", Store.cardUids(store.cards(gid)));
            run("config", c, null);
        } catch (Exception e) { failed("Couldn't send: " + e.getMessage()); }
    }

    // ---------- settings ----------

    void settingsPage() {
        stopLive();
        page.removeAllViews();
        title("Settings");
        sub("Discretion");
        LinearLayout c = card();
        final CheckBox dis = check(c, "Discreet mode", settings.getBoolean("discreet", true));
        text(c, "Hides what hardware is inside: module types instead of board names, pins instead of chip pin names, "
                + "no chip or memory details. For filming and for working in front of clients.", 13, false).setAlpha(0.75f);
        text(c, "When it's on, long-press any page title to see the real details for 30 seconds.", 13, false).setAlpha(0.75f);
        dis.setOnCheckedChangeListener((b, on) -> {
            settings.edit().putBoolean("discreet", on).apply();
            Boards.discreet = on;
        });
        sub("On camera");
        LinearLayout h = card();
        final CheckBox hold = check(h, "Hold each install step on screen", holdSteps);
        text(h, "Every step shown is real work. This only keeps each one on screen for about half a second, so it "
                + "can be read in a video. The work itself is never slowed down.", 13, false).setAlpha(0.75f);
        hold.setOnCheckedChangeListener((b, on) -> {
            holdSteps = on;
            settings.edit().putBoolean("hold", on).apply();
        });
        sub("Installer");
        LinearLayout im = card();
        final CheckBox inst = check(im, "Installer mode", Trace.on);
        text(im, "Adds a >_ button at the top right of every page that opens a live terminal: every command and reply between "
                + "this phone and the module, the module's own log, and each flashing step. Keys and PINs are always "
                + "masked. Copy what's on screen, copy the whole session, or save it as a file.", 13, false).setAlpha(0.75f);
        inst.setOnCheckedChangeListener((b, on) -> {
            settings.edit().putBoolean("installer", on).apply();
            Trace.on = on;
            if (on) Trace.log("app", "installer mode on");
            term.sync();
        });
        sub("Permissions");
        LinearLayout pm = list();
        row(pm, "Permissions", "Location, Bluetooth, camera, microphone", v -> new PermPage(this, false).show());
        sub("About");
        LinearLayout ab = card();
        String ver = "";
        try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) {}
        text(ab, Product.NAME + " " + ver, 15, true);
        text(ab, "Module firmware in this app: " + bundledVersion(), 13, false).setAlpha(0.75f);
        back(this::backToBoardMenu);
    }

    /** Discreet mode: long-press a title to show the real hardware details for 30 seconds. */
    void reveal() {
        if (!settings.getBoolean("discreet", true)) return;
        Boards.discreet = false;
        toastPage("Hardware details shown for 30 seconds.");
        page.postDelayed(() -> Boards.discreet = settings.getBoolean("discreet", true), 30000);
    }

    // ---------- backup ----------

    private static final int REQ_UNLOCK = 7;

    /** Backs up in the background (network), then refreshes the home page if it's showing. */
    void backupSoon() {
        if (!backup.ready()) return;
        new Thread(() -> {
            backup.quietly();
        }).start();
    }

    void backupPage() {
        stopLive();
        page.removeAllViews();
        title("Backup");
        LinearLayout c = card();
        if (!backup.ready()) {
            text(c, "Your groups and their keys live only on this phone. Back them up (encrypted) to GitHub "
                    + "so a lost phone doesn't lock you out of a client's boards.", 14, false);
            button(c, "Set up backup", v -> backupSetupPage());
            button(c, "Restore from a backup", v -> restorePage()).setAlpha(0.8f);
            back(this::backToBoardMenu);
            return;
        }
        long last = backup.last();
        String err = backup.lastError();
        text(c, last == 0 ? "Not backed up yet" : "Last backup: "
                + android.text.format.DateUtils.getRelativeTimeSpanString(last), 15, true);
        text(c, "Encrypted, to " + backup.repo() + " (" + Backup.PATH + ")", 13, false).setAlpha(0.7f);
        if (!err.isEmpty()) text(c, "⚠ Last try failed: " + err, 13, false);
        button(c, "Back up now", v -> {
            progressPage("Backup", "Encrypting and uploading…");
            new Thread(() -> {
                String e = null;
                try { backup.now(); } catch (Exception x) { e = x.getMessage(); }
                final String fe = e;
                runOnUiThread(() -> { backupPage(); if (fe == null) moment("SEALED", "AES-256 · " + backup.repo()); else failed("Backup failed: " + fe); });
            }).start();
        });
        button(c, "Show recovery phrase", v -> unlockThen()).setAlpha(0.8f);
        button(c, "Restore from a backup", v -> restorePage()).setAlpha(0.7f);
        back(this::backToBoardMenu);
    }

    private void unlockThen() {
        android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (km != null && km.isDeviceSecure()) {
            Intent i = km.createConfirmDeviceCredentialIntent("Show recovery phrase", "Use your fingerprint or PIN");
            if (i != null) { startActivityForResult(i, REQ_UNLOCK); return; }
        }
        phrasePage(backup.phrase(), false);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == OwnerPhone.REQ_LOCK) owner.lockAnswered(res == RESULT_OK);
        if (req == REQ_UNLOCK && res == RESULT_OK) phrasePage(backup.phrase(), false);
        if (req == LoadSetup.REQ_PICK) {
            LoadSetup l = loading;
            loading = null;
            if (l != null && res == RESULT_OK && data != null && data.getData() != null && node != null) l.picked(data.getData());
        }
        if (req == TerminalView.REQ_SAVE && res == RESULT_OK && data != null && data.getData() != null) term.saveTo(data.getData());
        if (req == LinkTest.REQ_PLAN && res == RESULT_OK && data != null && data.getData() != null && live instanceof LinkTest)
            ((LinkTest) live).planPicked(data.getData());
    }

    private void backupSetupPage() {
        page.removeAllViews();
        title("Set up backup");
        LinearLayout c = card();
        text(c, "Where to keep it", 15, true);
        text(c, "A GitHub repo you own. Only an encrypted file goes there.", 13, false).setAlpha(0.7f);
        final EditText repo = edit(c, backup.repo(), "owner/repo");
        text(c, "GitHub token", 15, true);
        text(c, "A fine-grained token with Contents: Read and write on that one repo "
                + "(github.com → Settings → Developer settings → Fine-grained tokens).", 13, false).setAlpha(0.7f);
        final EditText tok = edit(c, "", "github_pat_…");
        tok.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        button(page, "Next", v -> {
            String r = repo.getText().toString().trim(), t = tok.getText().toString().trim();
            if (!r.matches("[\\w.-]+/[\\w.-]+") || t.isEmpty()) { toastPage("Fill in the repo (owner/repo) and the token."); return; }
            try {
                backup.setAccess(r, t);
                String p = backup.phrase();
                if (p == null) p = backup.newPhrase();
                phrasePage(p, true);
            } catch (Exception e) { failed("Couldn't save: " + e.getMessage()); }
        });
        back(this::backupPage);
    }

    /** Shows the 12 words. First time: the backup only starts once they're written down. */
    private void phrasePage(final String phrase, final boolean first) {
        if (phrase == null) { toastPage("No recovery phrase on this phone yet."); return; }
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);   // no screenshots
        page.removeAllViews();
        title("Recovery phrase");
        text(page, "These 12 words are the only way to open your backup on a new phone. "
                + "Write them on paper. Never put them in a message, email or photo.", 14, false);
        LinearLayout c = card();
        String[] w = phrase.split(" ");
        for (int i = 0; i < w.length; i++) text(c, (i + 1) + ".  " + w[i], 20, true);
        final CheckBox ok = first ? check(page, "I've written them down", false) : null;
        back(() -> { getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE); backupPage(); });
        button(page, first ? "Start backing up" : "Done", v -> {
            if (first && !ok.isChecked()) { toastPage("Tick the box once they're written down."); return; }
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
            if (!first) { backupPage(); return; }
            try { backup.keepPhrase(phrase); } catch (Exception e) { failed("Couldn't save: " + e.getMessage()); return; }
            progressPage("Backup", "Encrypting and uploading…");
            new Thread(() -> {
                String e = null;
                try { backup.now(); } catch (Exception x) { e = x.getMessage(); }
                final String fe = e;
                runOnUiThread(() -> { backupPage(); if (fe == null) moment("SEALED", "AES-256 · " + backup.repo()); else failed("Backup failed: " + fe); });
            }).start();
        });
    }

    private void restorePage() {
        page.removeAllViews();
        title("Restore from a backup");
        text(page, "This replaces the groups on this phone with the ones in the backup.", 14, false);
        LinearLayout c = card();
        text(c, "Repo", 15, true);
        final EditText repo = edit(c, backup.repo(), "owner/repo");
        text(c, "GitHub token", 15, true);
        final EditText tok = edit(c, "", "github_pat_…");
        tok.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        text(c, "Recovery phrase (12 words)", 15, true);
        final EditText words = edit(c, "", "word word word …");
        words.setSingleLine(false);
        words.setMinLines(3);
        words.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        button(page, "Restore", v -> confirm("Replace this phone's groups?", "Anything not in the backup is lost from this phone.", () -> {
            final String r = repo.getText().toString().trim(), t = tok.getText().toString().trim(), p = words.getText().toString();
            progressPage("Restoring", "Downloading and unlocking (takes a few seconds)…");
            new Thread(() -> {
                String e = null;
                int n = 0;
                try { n = backup.restore(r, t, p); } catch (Exception x) { e = x.getMessage(); }
                final String fe = e;
                final int fn = n;
                runOnUiThread(() -> {
                    if (fe != null) { restorePage(); failed("Didn't work: " + fe); }
                    else { home(); moment("RESTORED", fn + " group" + (fn == 1 ? "" : "s") + " back on this phone"); }
                });
            }).start();
        }));
        back(this::backupPage);
    }

    // ---------- test / status ----------

    void testPage() {
        stopLive();
        page.removeAllViews();
        title("Test outputs");
        final View here = page.getChildAt(0);
        quietLight(here::isAttachedToWindow);   // status light off while this page is up
        text(page, "Each tap switches the output on for 1 second. A starter needs the button held, and stops when you let go. "
                + "The status light stays off meanwhile, so the output is what you see.", 14, false);
        final TextView said = text(page, "", 13, false);
        said.setTextColor(0xFFF0C48A);
        said.setVisibility(View.GONE);
        if (goLive != null) {
            text(page, "Nothing on the TX can switch these yet. Check each one, then link it to the TX.", 14, true).setTextColor(0xFFF0C48A);
            final Runnable go = goLive;
            mainButton(page, "Go live", v -> go.run());
        }
        JSONObject cfg = info.optJSONObject("config");
        JSONArray outs = cfg == null ? null : cfg.optJSONArray("outputs");
        Boards.Board tb = Boards.byId(info.optString("board"));
        if (tb == null) tb = Boards.ALL[0];
        final Boards.Board fb = tb;
        for (int i = 0; outs != null && i < outs.length(); i++) {
            final JSONObject o = outs.optJSONObject(i);
            String label = o.optString("name", "Output " + o.optInt("ch")) + "  (" + fb.label(o.optInt("pin")) + ")";
            if (o.optBoolean("fresh")) {
                // A starter: runs only while held, so a mis-tap can't crank the engine (1 second at most).
                Button b = button(page, "Hold: " + label, null);
                b.setOnTouchListener((v, e) -> {
                    int act = e.getActionMasked();
                    boolean down = act == android.view.MotionEvent.ACTION_DOWN;
                    if (!down && act != android.view.MotionEvent.ACTION_UP && act != android.view.MotionEvent.ACTION_CANCEL) return true;
                    v.setPressed(down);
                    final Node nd = node;
                    if (nd == null) return true;
                    // Quietly, in order, without leaving the page (a progress page would lose the button while it's held).
                    bg.execute(() -> {
                        try { nd.send(new JSONObject().put("cmd", "out").put("ch", o.optInt("ch")).put("on", down).put("ms", down ? 1000 : 0), 3000); }
                        catch (Exception ignored) {}
                    });
                    return true;
                });
                continue;
            }
            // Each tap only changes its own button: the page stays put, scrolled where it was.
            final Button[] bt = new Button[1];
            bt[0] = button(page, label, v -> {
                final Node nd = node;
                if (nd == null) { home(); return; }
                bt[0].setText(label + "  ·  on");
                bg.execute(() -> {
                    String e;
                    try {
                        JSONObject r = nd.send(new JSONObject().put("cmd", "out").put("ch", o.optInt("ch")).put("on", true).put("ms", 1000), 3000);
                        e = r == null ? "No answer from the board." : !r.optBoolean("ok") ? r.optString("error", "The board said no.") : null;
                    } catch (Exception x) { e = "Couldn't reach the board: " + x.getMessage(); }
                    final String fe = e;
                    ui.post(() -> {
                        if (!bt[0].isAttachedToWindow()) return;
                        if (fe != null) { bt[0].setText(label); said.setText(o.optString("name", "Output") + ": " + fe); said.setVisibility(View.VISIBLE); return; }
                        said.setVisibility(View.GONE);
                        ui.postDelayed(() -> bt[0].setText(label), 1000);
                    });
                });
            });
        }
        back(() -> {
            if (goLive == null) { boardPage(); return; }
            confirm("Leave without going live?", "It stays on the board with nothing linked to the TX. Load the setup again to finish.",
                    () -> { goLive = null; boardPage(); });
        });
    }

    /** Live status is part of Board stats now: what's on right now, then how the board is doing. */
    void statusPage() { new StatsPage(this).show(); }

    void boardMenu() { new BoardHome(this, BoardHome.BOARD).show(); }

    /** Back from a page opened from the Board menu: to it while a board is connected, else the start screen. */
    void backToBoardMenu() { if (info != null && node != null) boardMenu(); else home(); }

    // ---------- commands ----------

    private void run(String cmd, JSONObject config) { run(cmd, config, null); }

    /** Sends config/reset, then re-reads info and shows the board page. */
    void run(String cmd, JSONObject config, Runnable onOk) {
        try {
            JSONObject c = new JSONObject().put("cmd", cmd);
            if (config != null) c.put("config", config);
            send(c, onOk);
        } catch (Exception e) { failed(e.getMessage()); }
    }

    void send(JSONObject c, Runnable onOk) {
        if (node == null) { home(); return; }
        final boolean reboots = c.optString("cmd").equals("reset");
        busy = true;
        progressPage("Working", "Sending to the board…");
        bg.execute(() -> {
            JSONObject r = null, inf = null;
            String err = null;
            try {
                r = node.send(c, 3000);
                if (r == null) err = "No answer from the board.";
                else if (!r.optBoolean("ok")) err = r.optString("error", "The board said no.");
                if (reboots) Thread.sleep(1500);
                inf = node.info(4);
            } catch (Exception e) { err = e.getMessage(); }
            final String fe = err;
            final JSONObject fi = inf;
            runOnUiThread(() -> {
                busy = false;
                if (fi != null) info = fi;
                if (fe == null && onOk != null) onOk.run();
                if (node == null) { home(); return; }
                if (c.optString("cmd").equals("out")) { testPage(); return; }
                boardPage();
                if (fe != null) failed(fe);
                else if (c.optString("cmd").equals("config")) {
                    JSONObject g = info == null ? null : store.groupOf(info.optString("node"));
                    JSONObject cf = info == null ? null : info.optJSONObject("config");
                    moment("LINKED", (cf != null ? cf.optString("name") : "board") + (g != null ? "  →  " + g.optString("name") : "")
                            + (cf != null && !cf.optBoolean("encrypt", true) ? "  ·  unencrypted" : "  ·  encrypted"));
                }
            });
        });
    }

    // ---------- flashing ----------

    void askLive(Runnable go) {
        new AlertDialog.Builder(this)
                .setTitle("Safety check")
                .setMessage("Is this board plugged into anything live? (mains, a relay board, an alarm panel, a powered circuit)\n\n"
                        + "Its pins switch on and off while it's being flashed.")
                .setPositiveButton("Yes", (d, w) -> new AlertDialog.Builder(this)
                        .setMessage("Unplug it from everything except your phone first, then try again.")
                        .setPositiveButton("OK", null).show())
                .setNegativeButton("No, only the phone", (d, w) -> go.run())
                .show();
    }

    void flash(Boards.Board bd, boolean full) {
        stopLive();
        final byte[] img;
        try { img = asset(bd.image + ".bin"); }
        catch (IOException e) { toastPage("This app has no firmware for " + bd.shown() + " (build problem)."); return; }
        final UsbSerial p = port;
        if (p == null) { home(); return; }
        busy = true;
        final Sequence sq = new Sequence(this, full ? "Installing" : "Updating");
        text(page, "Keep the cable plugged in.", 13, false).setTextColor(Cine.DIM);
        final long t0 = System.currentTimeMillis();
        final boolean d = Boards.discreet;
        bg.execute(() -> {
            String err = null;
            JSONObject inf = null;
            // The other boards are told it'll be quiet for a while, so none of them warns that it's missing (firmware 0.29.0).
            try {
                if (!full && node != null && info != null && info.optBoolean("has_key") && Fw.missing("missing", info.optString("fw")) == null)
                    node.send(new JSONObject().put("cmd", "missing").put("away", 600), 1500);
            } catch (Exception ignored) {}
            try {
                EspLoader l = new EspLoader(p);
                final String[] stage = {""};
                // Map the flasher's real stages onto the screen (and onto one 0-100 counter).
                EspLoader.Progress pr = (s, pc) -> {
                    String key = s.startsWith("Waking") ? "connect" : s;
                    boolean fresh = !key.equals(stage[0]);
                    stage[0] = key;
                    switch (key) {
                        case "connect":
                            if (fresh) sq.step("Establishing connection", 2);
                            break;
                        case "Compressing":
                            if (fresh) sq.step("Preparing firmware", 8);
                            break;
                        case "Erasing":
                            if (fresh) { sq.done("firmware prepared"); sq.step("Clearing memory", 12); }
                            break;
                        case "Writing":
                            if (fresh) { sq.done("memory cleared"); sq.step("Writing firmware", 18); }
                            sq.progress(18 + pc * 70 / 100);
                            break;
                        case "Checking":
                            if (fresh) { sq.done("firmware written"); sq.step("Verifying integrity", 90); }
                            break;
                        default:
                    }
                };
                l.connect(pr);
                if (l.chipId != 9) throw new IOException(d ? "This module isn't a type " + Product.NAME + " supports." : "This is an " + l.chip + ". The firmware here is for the ESP32-S3.");
                sq.done(d ? "module responding" : "bootloader answered · " + l.chip);
                l.changeBaud(460800);
                if (!d && !p.nativeUsb()) sq.done("link speed raised to 460 kbit/s");
                if (full) l.flash(img, 0, bd.flashSize, pr); else l.update(img, bd.flashSize, pr);
                sq.done(d ? "integrity verified" : "integrity verified (MD5)");
                sq.step("Starting " + Product.NAME, 94);
                l.hardReset();
                // On built-in USB the board drops off the phone when it restarts and comes back as a new
                // device a moment later; the old connection is dead then, so that's handled below, not here.
                try {
                    p.setBaud(115200);
                    Thread.sleep(1500);
                    Node n = new Node(p);
                    n.start();
                    inf = n.info(p.nativeUsb() ? 2 : 8);
                    if (inf != null) node = n;
                } catch (IOException e) {
                    if (!p.nativeUsb()) throw e;
                    Trace.log("app", "old USB connection gone after restart: " + e.getMessage());
                }
                if (inf != null) {
                    sq.done(Product.NAME + " " + inf.optString("fw") + " online");
                    sq.step("Ready", 100);
                }
            } catch (Exception e) {
                err = e.getMessage();
                try { p.setBaud(115200); p.setLines(false, false); } catch (Exception ignored) {}
            }
            final String fe = err;
            final JSONObject fi = inf;
            if (fe != null) sq.note(fe);
            sq.finish(() -> {
                busy = false;
                info = fi;
                if (fe != null) {
                    if (port != null && info == null) installPage(); else home();
                    failed("Didn't work: " + fe);
                } else if (info != null) {
                    arrived();
                    String secs = String.format("%.0fs", (System.currentTimeMillis() - t0) / 1000.0);
                    moment("WRITTEN", d ? Product.NAME + " " + info.optString("fw") + "  ·  verified  ·  " + secs
                            : bd.name + "  ·  " + (img.length / 1024) + " KB  ·  verified  ·  " + secs);
                } else if (p.nativeUsb()) {
                    String secs = String.format("%.0fs", (System.currentTimeMillis() - t0) / 1000.0);
                    waitForRestart(p, true, d ? Product.NAME + " installed  ·  verified  ·  " + secs
                            : bd.name + "  ·  " + (img.length / 1024) + " KB  ·  verified  ·  " + secs);
                } else {
                    home();
                    if (bd.id.equals("esp32s3-n16r8")) movePortPage();
                    else toastPage("Installed. Unplug the module and plug it back in.");
                }
            });
        });
    }

    byte[] asset(String path) throws IOException {
        try (InputStream in = getAssets().open(path)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    String bundledVersion() {
        try { return new String(asset("fw/VERSION")).trim(); } catch (IOException e) { return "none"; }
    }

    // ================= small UI helpers =================

    static String mb(long b) { return (b / (1024 * 1024)) + " MB"; }

    private List<String> boardNames() {
        List<String> l = new ArrayList<>();
        for (Boards.Board b : Boards.ALL) l.add(b.shown());
        return l;
    }

    private static int indexOf(Boards.Board b) {
        for (int i = 0; i < Boards.ALL.length; i++) if (Boards.ALL[i] == b) return i;
        return 0;
    }

    private static int pinIndex(Boards.Board b, int pin, int fallback) {
        for (int i = 0; i < b.pins.length; i++) if (b.pins[i] == pin) return i;
        return Math.max(0, Math.min(fallback, b.pins.length - 1));
    }

    TextView progressPage(String t, String msg) {
        page.removeAllViews();
        backLocked();
        title(t);
        Cine.Bar bar = new Cine.Bar(this);
        page.addView(bar, new LinearLayout.LayoutParams(-1, 3 * dp));
        // an endless slow sweep, quieter than a spinner
        android.animation.ValueAnimator va = android.animation.ValueAnimator.ofInt(0, 100);
        va.setDuration(1800);
        va.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        va.setRepeatMode(android.animation.ValueAnimator.REVERSE);
        va.addUpdateListener(x -> { if (bar.isAttachedToWindow() || x.getCurrentPlayTime() < 500) bar.set((int) x.getAnimatedValue()); else x.cancel(); });
        va.start();
        TextView m = text(page, msg, 15, false);
        m.setTextColor(Cine.DIM);
        m.setPadding(0, 14 * dp, 0, 0);
        return m;
    }

    void toastPage(String msg) { toast(msg, false); }

    /** Something went wrong: says so and, in installer mode, opens the terminal at what just happened. */
    void failed(String msg) { toast(msg, true); }

    private void toast(String msg, boolean error) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(msg);
        t.setTextSize(14);
        t.setTextColor(Cine.TEXT);
        t.setTypeface(Cine.LIGHT);
        t.setPadding(16 * dp, 14 * dp, 16 * dp, 14 * dp);
        box.addView(t);
        box.setBackground(Cine.box(0xFF17140F, 0x66D9A35B, 8 * dp, Math.max(1, dp / 2 + 1)));
        if (error && Trace.on) {
            Trace.log("app", msg);
            TextView o = new TextView(this);
            o.setText("Open terminal");
            o.setTextSize(14);
            o.setTextColor(Cine.AMBER);
            o.setTypeface(Cine.MEDIUM);
            o.setPadding(16 * dp, 6 * dp, 16 * dp, 16 * dp);
            o.setOnClickListener(v -> term.open());
            box.addView(o);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 0, 0, 16 * dp);
        page.addView(box, Math.min(2, page.getChildCount()), lp);
        box.setOnClickListener(v -> page.removeView(box));
        if (error) ((ScrollView) page.getParent()).smoothScrollTo(0, 0);   // it's at the top: make sure it's seen
    }

    void confirm(String t, String msg, Runnable yes) {
        new AlertDialog.Builder(this).setTitle(t).setMessage(msg)
                .setPositiveButton("Yes", (d, w) -> yes.run()).setNegativeButton("Cancel", null).show();
    }

    /** Hairline, then the title typed out in light type. */
    /** A drawing (vector) at a fixed height, centred. */
    void picture(ViewGroup parent, int res, int heightDp) {
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageResource(res);
        iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                (int) (heightDp * getResources().getDisplayMetrics().density));
        lp.topMargin = lp.bottomMargin = (int) (8 * getResources().getDisplayMetrics().density);
        parent.addView(iv, lp);
    }

    // ---------- after an install on built-in USB ----------

    /** Set while waiting for a board to come back after an install. */
    long rejoinUntil;
    String rejoinMoment;
    private boolean rejoinPlain;   // just a restart, nothing was installed
    private final java.util.Set<String> askedFor = new java.util.HashSet<>();

    /** The board restarted after the install and dropped off USB: wait for it to come back, no replug needed. */
    private void waitForRestart(UsbSerial old, boolean installed, String moment) {
        if (port == old) { port = null; node = null; info = null; }
        bg.execute(old::close);
        rejoinMoment = moment;
        rejoinPlain = !installed;
        rejoinUntil = System.currentTimeMillis() + 15000;
        askedFor.clear();
        progressPage(installed ? "Installed" : "Restarting", "Starting your board…");
        page.removeCallbacks(rejoinTick);
        page.postDelayed(rejoinTick, 700);
    }

    /**
     * Board menu, Restart this board: the firmware's own restart, over USB or Bluetooth. Its outputs go off while it starts.
     * Over USB the app waits for it to come back; over Bluetooth the link drops, and its Bluetooth opens again at power-up
     * (not with the pairing lock on).
     */
    void restartThis() { restartThis(null); }

    /** As restartThis(), with what to say instead once a Bluetooth connection drops (the Bluetooth link, item 30). */
    void restartThis(String afterBle) {
        if (node == null || busy) return;
        final boolean overBle = viaBle();
        final UsbSerial p = port;
        final BleLink l = ble;
        final JSONObject cf = info == null ? null : info.optJSONObject("config");
        final boolean lock = info != null && (info.optBoolean("pair_lock") || (cf != null && cf.optBoolean("pair_lock")));
        busy = true;
        stopLive();
        progressPage("Restarting", "Asking the board to restart…");
        if (l != null) l.gone = null;   // the drop that follows is expected
        bg.execute(() -> {
            String err = null;
            try {
                JSONObject r = node.send(new JSONObject().put("cmd", "reboot"), 3000);
                if (r != null && !r.optBoolean("ok")) err = r.optString("error", "The board said no.");
            } catch (Exception e) { if (!overBle) err = e.getMessage(); }   // over Bluetooth the answer can be lost as it restarts
            final String fe = err;
            runOnUiThread(() -> {
                busy = false;
                if (fe != null) { boardPage(); failed("Couldn't restart it: " + fe); return; }
                if (overBle) {
                    dropBle();
                    if (afterBle != null) toastPage(afterBle);
                    else toastPage(lock ? "Restarting. The pairing lock is on, so its Bluetooth only opens again with its pairing sequence, or Keep open in another board's Radio menu."
                            : "Restarting. Its Bluetooth opens again for 10 minutes once it's started: scan again in a few seconds.");
                } else if (p != null) waitForRestart(p, false, null);
                else home();
            });
        });
    }

    /** Restarts a silent board over its built-in USB (the chip does this itself, whatever the firmware is doing). */
    private void restartBoard(UsbSerial p) {
        if (p == null || busy) return;
        busy = true;
        progressPage("Restarting", "Restarting your board…");
        bg.execute(() -> {
            try { new EspLoader(p).hardReset(); } catch (Exception e) { Trace.log("usb", "restart: " + e.getMessage()); }
            runOnUiThread(() -> { busy = false; waitForRestart(p, false, null); });
        });
    }

    private final Runnable rejoinTick = new Runnable() {
        @Override public void run() {
            if (rejoinUntil == 0) return;
            if (busy || port != null) {   // talking to it now; talkToBoard finishes the job
                page.postDelayed(this, 500);
                return;
            }
            if (System.currentTimeMillis() > rejoinUntil) {
                rejoinUntil = 0;
                rejoinMoment = null;
                replugPage();
                return;
            }
            lookForBoard(true);
            page.postDelayed(this, 500);
        }
    };

    /** Only after about 15 s with no board: the one case where a replug is asked for. Install isn't offered again. */
    private void replugPage() {
        page.removeAllViews();
        title(rejoinPlain ? "Board isn't answering" : "Installed");
        LinearLayout c = card();
        text(c, "Unplug the board and plug it back in", 18, true);
        text(c, rejoinPlain ? "The app restarted it, but it didn't come back by itself."
                : "The firmware is on and checked. The board just didn't come back by itself after restarting.", 14, false);
        mainButton(page, "Look again", v -> lookForBoard());
        back(this::home);
    }

    /** Installed through the right-hand (USB-serial) port of an S3 board: Ratcomms talks on the left one. */
    private void movePortPage() {
        page.removeAllViews();
        title("Installed");
        LinearLayout c = card();
        text(c, "Now move the cable to the left port", 18, true);
        picture(c, R.drawable.board_s3_port, 240);
        text(c, Product.NAME + " talks through the left port. The right one can only install.", 14, false);
        button(page, "Done", v -> home()).setAlpha(0.8f);
        back(this::home);
    }

    void title(String s) {
        View line = new View(this);
        line.setBackgroundColor(Cine.AMBER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(28 * dp, Math.max(1, dp));
        lp.setMargins(0, 0, 0, 14 * dp);
        page.addView(line, lp);
        TextView t = new TextView(this);
        t.setTextSize(32);
        t.setTypeface(Cine.LIGHT);
        t.setTextColor(Cine.TEXT);
        t.setLetterSpacing(0.01f);
        t.setPadding(0, 0, 0, 18 * dp);
        LinearLayout top = new LinearLayout(this);
        top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        page.addView(top);
        term.in(top);
        Cine.typewrite(t, s);
        t.setOnLongClickListener(v -> { reveal(); return true; });
    }

    /** Section label, like a film credit: small, spaced, quiet. */
    void sub(String s) {
        TextView t = text(page, s.toUpperCase(), 11, false);
        t.setTypeface(Cine.MEDIUM);
        t.setLetterSpacing(0.32f);
        t.setTextColor(Cine.DIM);
        t.setPadding(0, 26 * dp, 0, 10 * dp);
    }

    LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(18 * dp, 16 * dp, 18 * dp, 16 * dp);
        c.setBackground(Cine.box(Cine.CARD, Cine.LINE, 6 * dp, Math.max(1, dp / 2 + 1)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 0, 0, 14 * dp);
        page.addView(c, lp);
        return c;
    }

    TextView text(ViewGroup parent, String s, int size, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(bold ? Cine.TEXT : 0xFFC9C5BE);
        t.setTypeface(bold ? Cine.MEDIUM : Cine.LIGHT);
        t.setLineSpacing(3 * dp, 1f);
        t.setPadding(0, 3 * dp, 0, 3 * dp);
        parent.addView(t);
        return t;
    }

    Button button(ViewGroup parent, String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        Cine.styleButton(b, dp);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, 52 * dp);
        lp.setMargins(0, 7 * dp, 0, 7 * dp);
        parent.addView(b, lp);
        return b;
    }

    /** The one main thing to do on a page. */
    Button mainButton(ViewGroup parent, String s, View.OnClickListener l) {
        Button b = button(parent, s, l);
        b.setBackground(Cine.box(Cine.AMBER, 0, 6 * dp, 0));
        b.setTextColor(0xFF17120A);
        return b;
    }

    /** A card's title with a small ON or OFF box beside it. Only a label: tapping it does nothing. */
    void titled(LinearLayout c, String title, boolean on) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        text(r, title, 17, true);
        TextView b = text(r, on ? "ON" : "OFF", 11, true);
        b.setLetterSpacing(0.08f);
        b.setTextColor(on ? 0xFF7FD08A : 0xFFB5B0A8);
        b.setPadding(8 * dp, 3 * dp, 8 * dp, 3 * dp);
        b.setBackground(Cine.box(on ? 0x2222C55E : 0, on ? 0xFF3E8F52 : 0xFF5E5B57, 4 * dp, Math.max(1, dp / 2 + 1)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = 10 * dp;
        b.setLayoutParams(lp);
        c.addView(r);
    }

    /** Greys a button out, or back. */
    static void enable(TextView b, boolean on) {
        b.setEnabled(on);
        b.setTextColor(on ? Cine.TEXT : 0xFF5E5B57);
        if (b.getBackground() != null) b.getBackground().setAlpha(on ? 255 : 90);
    }

    /** A quiet text button. */
    TextView flat(ViewGroup parent, String s, View.OnClickListener l) {
        TextView t = text(parent, s, 15, false);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(8 * dp, 0, 8 * dp, 0);
        t.setMinHeight(48 * dp);
        t.setMinWidth(64 * dp);
        t.setOnClickListener(l);
        return t;
    }

    /** A card of rows; fill it with row(). */
    LinearLayout list() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Cine.box(Cine.CARD, Cine.LINE, 8 * dp, Math.max(1, dp / 2 + 1)));
        c.setClipToOutline(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 7 * dp, 0, 10 * dp);
        page.addView(c, lp);
        return c;
    }

    /** A row that opens something: name, a line about it, an arrow. */
    TextView row(LinearLayout list, String name, String about, View.OnClickListener l) {
        if (list.getChildCount() > 0) {
            View line = new View(this);
            line.setBackgroundColor(Cine.LINE);
            list.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, dp / 2)));
        }
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(18 * dp, 11 * dp, 16 * dp, 11 * dp);
        r.setMinimumHeight(62 * dp);
        r.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33D9A35B), null, Cine.box(0xFFFFFFFF, 0, 0, 0)));
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        TextView n = text(t, name, 16, false), s = text(t, about, 13, false);
        n.setTextColor(Cine.TEXT);
        n.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        s.setTextColor(Cine.DIM);
        n.setPadding(0, 0, 0, 0);
        s.setPadding(0, 0, 0, 0);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        TextView go = text(r, "›", 22, false);
        go.setTextColor(Cine.DIM);
        go.setPadding(12 * dp, 0, 0, 3 * dp);
        go.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        r.setContentDescription(name + ". " + about);
        r.setOnClickListener(l);
        list.addView(r, new LinearLayout.LayoutParams(-1, -2));
        return s;
    }

    /** A label and its value on one line. */
    TextView pair(LinearLayout parent, String label, String value) {
        LinearLayout r = new LinearLayout(this);
        TextView a = text(r, label, 14, false), b = text(r, value, 14, false);
        a.setTextColor(Cine.DIM);
        b.setTextColor(Cine.TEXT);
        b.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        b.setGravity(Gravity.END);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.leftMargin = 12 * dp;
        b.setLayoutParams(lp);
        parent.addView(r);
        return b;
    }

    // ---------- saving reports ----------

    static String stamp() { return new java.text.SimpleDateFormat("yyyy-MM-dd HHmm", java.util.Locale.ROOT).format(new java.util.Date()); }

    /** Saves files in Downloads/Ratcomms. Android 10 and newer need no permission for that; older ones are asked. */
    void saveToPhone(java.util.Map<String, byte[]> files, Runnable saved) {
        if (Build.VERSION.SDK_INT < 29 && !allowed(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            withPerms(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, () -> saveToPhone(files, saved));
            return;
        }
        try {
            for (java.util.Map.Entry<String, byte[]> f : files.entrySet()) saveOne(f.getKey(), f.getValue());
            String first = files.keySet().iterator().next();
            android.widget.Toast.makeText(this, files.size() == 1 ? "Saved in Downloads/" + Product.NAME + ": " + first
                    : files.size() + " files saved in Downloads/" + Product.NAME, android.widget.Toast.LENGTH_LONG).show();
            if (saved != null) saved.run();
        } catch (Exception e) { failed("Couldn't save: " + e.getMessage()); }
    }

    void saveToPhone(String name, byte[] data) { saveToPhone(java.util.Collections.singletonMap(name, data), null); }

    private void saveOne(String name, byte[] data) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            android.content.ContentResolver cr = getContentResolver();
            android.content.ContentValues v = new android.content.ContentValues();
            v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, ShareFiles.mime(name));
            v.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/" + Product.NAME);
            v.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1);
            android.net.Uri u = cr.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (u == null) throw new IOException("the phone wouldn't make the file");
            try (java.io.OutputStream o = cr.openOutputStream(u)) {
                if (o == null) throw new IOException("the phone wouldn't open the file");
                o.write(data);
            } catch (IOException e) {
                cr.delete(u, null, null);
                throw e;
            }
            v.clear();
            v.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(u, v, null, null);
            return;
        }
        java.io.File d = new java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), Product.NAME);
        if (!d.isDirectory() && !d.mkdirs()) throw new IOException("no Downloads folder");
        java.io.File f = new java.io.File(d, name);
        int dot = name.lastIndexOf('.');
        for (int i = 1; f.exists(); i++) f = new java.io.File(d, name.substring(0, dot) + " (" + i + ")" + name.substring(dot));
        try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { o.write(data); }
        android.media.MediaScannerConnection.scanFile(this, new String[]{f.getPath()}, null, null);
    }

    /** Sends files to another app. */
    void shareFiles(java.util.Map<String, byte[]> files, String subject, String text) {
        try {
            ArrayList<android.net.Uri> us = new ArrayList<>();
            for (java.util.Map.Entry<String, byte[]> x : files.entrySet()) {
                java.io.File f = new java.io.File(ShareFiles.dir(this), x.getKey());
                try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { o.write(x.getValue()); }
                us.add(ShareFiles.uri(f));
            }
            Intent i = new Intent(us.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE);
            i.setType(us.size() == 1 ? ShareFiles.mime(files.keySet().iterator().next()) : "text/*");
            if (us.size() == 1) i.putExtra(Intent.EXTRA_STREAM, us.get(0)); else i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, us);
            android.content.ClipData cd = android.content.ClipData.newRawUri(subject, us.get(0));
            for (int k = 1; k < us.size(); k++) cd.addItem(new android.content.ClipData.Item(us.get(k)));
            i.setClipData(cd);   // passes the read permission on for every file
            i.putExtra(Intent.EXTRA_SUBJECT, subject).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (text != null) i.putExtra(Intent.EXTRA_TEXT, text);
            startActivity(Intent.createChooser(i, "Share"));
        } catch (Exception e) { failed("Couldn't share it: " + e.getMessage()); }
    }

    EditText edit(ViewGroup parent, String value, String hint) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextColor(Cine.TEXT);
        e.setHintTextColor(0xFF5E5B57);
        e.setTypeface(Cine.LIGHT);
        e.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Cine.LINE));
        parent.addView(e, new LinearLayout.LayoutParams(-1, -2));
        return e;
    }

    CheckBox check(ViewGroup parent, String s, boolean on) {
        CheckBox c = new CheckBox(this);
        c.setText(s);
        c.setChecked(on);
        c.setTextColor(0xFFC9C5BE);
        c.setTypeface(Cine.LIGHT);
        c.setButtonTintList(android.content.res.ColorStateList.valueOf(Cine.AMBER));
        parent.addView(c);
        return c;
    }

    ArrayAdapter<String> adapter(List<String> items) {
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, new ArrayList<>(items));
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        return a;
    }

    Spinner spinner(ViewGroup parent, List<String> items, int sel) {
        Spinner s = new Spinner(this);
        s.setAdapter(adapter(items));
        if (sel >= 0 && sel < items.size()) s.setSelection(sel);
        parent.addView(s, new LinearLayout.LayoutParams(-1, -2));
        return s;
    }
}
