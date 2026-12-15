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
    private static final String ACTION_PERM = "app.ratcomms.USB_PERMISSION";

    private UsbManager um;
    Store store;
    BusTools tools;
    TerminalView term;
    android.content.SharedPreferences settings;
    boolean holdSteps = true;   // hold each install step on screen long enough to read (Settings)
    NfcPages nfc;
    BlePages blePages;
    LivePage live;          // the page running a background job, if any
    BleLink ble;            // Bluetooth link to a board, or null
    final java.util.Map<Integer, Integer> foundRelays = new java.util.LinkedHashMap<>();  // pin -> 1 HIGH / 2 LOW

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

    /** Runs `then` once all `perms` are granted (asks if needed). */
    void withPerms(String[] perms, Runnable then) {
        java.util.List<String> need = new java.util.ArrayList<>();
        for (String p : perms) if (checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED) need.add(p);
        if (need.isEmpty()) { then.run(); return; }
        afterPerms = then;
        requestPermissions(need.toArray(new String[0]), REQ_PERMS);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req != REQ_PERMS) return;
        boolean all = res.length > 0;
        for (int r : res) all &= r == android.content.pm.PackageManager.PERMISSION_GRANTED;
        Runnable t = afterPerms;
        afterPerms = null;
        if (all && t != null) t.run();
        else toastPage("That needs the permission you were asked for.");
    }
    CanBus can;            // open candleLight adapter, or null
    UsbDevice canDev;
    Backup backup;
    final ExecutorService bg = Executors.newSingleThreadExecutor();

    UsbSerial port;      // open port, or null
    Node node;
    JSONObject info;     // last "info" from Ratcomms firmware, or null if none
    boolean busy;
    private boolean webAfterInstall;   // install step: also switch the web setup page on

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
        page = new Cine.Page(this);
        page.setPadding(22 * dp, 36 * dp, 22 * dp, 48 * dp);
        sv.addView(page);
        root = new android.widget.FrameLayout(this);
        root.addView(sv, new android.widget.FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        Trace.on = settings.getBoolean("installer", false);
        term = new TerminalView(this);
        term.sync();
        Trace.log("app", "Ratcomms started");
        IntentFilter f = new IntentFilter(ACTION_PERM);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbRx, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(usbRx, f);
        home();
        if (!handleTag(getIntent())) lookForBoard();
        if (getIntent().hasExtra("uicheck")) { Fake.on = true; holdSteps = false; store.save(new JSONArray()); page.postDelayed(() -> Fake.run(this, new String[]{"fw 0.15.0",
"node aaaa0001",
"shot 01board",
"tap Set up this board",
"see New firmware first",
"shot 02oldfw",
"fw 0.16.0",
"node aaaa0001",
"tap Set up this board",
"see What are you setting up?",
"shot 03kinds",
"tap Alarm",
"see Which board is this?",
"shot 04sides",
"tap RatRX",
"see Set up the TX first.*",
"tap RatTX",
"tap Motion sensor",
"tap Door contact",
"tap Panic button",
"tap Arm key switch",
"type Garage sensor",
"tap + Add",
"see Garage sensor*",
"shot 05pick",
"tap Next: wire it up",
"see Motion sensor to",
"wait 2500",
"shot 06wire",
"tap Advanced  ▸",
"pick Pulse",
"shot 07adv",
"pick Momentary",
"back x",
"see What's wired to the TX?",
"tap Next: wire it up",
"tap Next: Door contact",
"tap Next: Panic button",
"shot 08panic",
"tap Next: Arm key switch",
"shot 09arm",
"tap Next: Garage sensor",
"tap Next",
"see Name this job",
"shot 10savetx",
"type Home alarm",
"tap Save to the TX",
"see TX is done",
"shot 11txdone",
"tap Finish",
"shot 12board",
"node aaaa0002",
"tap Set up this board",
"see RX for Home alarm",
"shot 13kinds",
"tap RX for Home alarm",
"see Where is this RX going?",
"shot 14place",
"tap House",
"see What does the House RX switch on?",
"tap Security light",
"tap Door chime",
"shot 15outs",
"tap Next: wire it up",
"see What sets it off?",
"shot 16siren",
"tap Test siren",
"see Done. If*",
"tap It's backwards (now: on when LOW)",
"tap Test siren",
"wait 900",
"tap Advanced  ▸",
"pick Fail secure",
"pick Normally closed",
"shot 17sirenadv",
"tap Next: Security light",
"tap Next: Door chime",
"tap Next: link the boards",
"see Cable",
"shot 18link",
"tap Cable",
"see Three wires between the boards",
"shot 19cable",
"tap Wireless only",
"see Stuck on",
"shot 20risk",
"hold Hold for 3 seconds to accept the risk",
"see All done",
"wait 1500",
"shot 21done",
"tap Secret switch combos",
"see Open the web setup page",
"shot 22combos",
"combo 3:80,3:80",
"tap Record it",
"see Too easy to do by accident.*",
"shot 23rec",
"combo 3:80,3:80,3:80,1:1600",
"tap Start over",
"see Press the panic button 3 times, then hold the motion sensor for 2 seconds.",
"shot 24rec",
"tap Save this combo",
"see Try it",
"shot 25saved",
"combo 3:80,3:80,3:80,1:1900",
"tap Try it",
"see ✓ That's it.*",
"shot 26try",
"tap Done",
"tap Back",
"shot 27board",
"node aaaa0001",
"tap Change what this board does",
"see What's wired to the TX?",
"tap Panic button",
"tap Window contact",
"tap Next: wire it up",
"tap Next: Door contact",
"tap Next: Window contact",
"tap Next: Arm key switch",
"tap Next: Garage sensor",
"tap Next",
"tap Save to the TX",
"see Now plug these in and save them again",
"shot 28again",
"node aaaa0002",
"see ⚠ The TX has changed*",
"shot 29stale",
"lora yes",
"node aaaa0003",
"tap Set up this board",
"tap Vehicle",
"tap Car / ute",
"shot 30sides",
"tap Ratwire TX",
"tap Horn button",
"tap Left indicator button",
"tap Right indicator button",
"tap Headlight switch",
"tap Start button",
"tap Use all the spare inputs",
"shot 31full",
"tap Next: wire it up",
"see Horn button to",
"shot 32horn"}), 3000); }
    }

    /** A tapped Ratcomms NFC tag: show what the phone knows about that board. */
    private boolean handleTag(Intent i) {
        if (i == null || !android.nfc.NfcAdapter.ACTION_NDEF_DISCOVERED.equals(i.getAction())) return false;
        JSONObject t = NfcPages.parse(i);
        if (t == null) return false;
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
    protected void onResume() {
        super.onResume();
        if (port == null && !busy) lookForBoard();
    }

    @Override
    public void onBackPressed() {
        if (term != null && term.isOpen()) { term.close(); return; }
        if (live instanceof Setup) { ((Setup) live).back(); return; }
        if (live instanceof ComboPage) { ((ComboPage) live).back(); return; }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        try { unregisterReceiver(usbRx); } catch (Exception ignored) {}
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
                    if (!busy) home();
                }
                return;
            }
            UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (d != null && um.hasPermission(d)) connect(d);
            else toastPage("USB permission wasn't given. Unplug and plug the board back in to try again.");
        }
    };

    // ================= USB =================

    private void lookForBoard() {
        if (port != null || can != null || busy) return;
        for (UsbDevice d : um.getDeviceList().values()) {
            if (UsbSerial.forDevice(d) == null && !CanBus.isGsUsb(d)) continue;
            if (um.hasPermission(d)) { connect(d); return; }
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
            busy = true;
            bg.execute(() -> {
                String err = null;
                try { ps.open(um); port = ps; node = new Node(ps); } catch (Exception e) { err = e.getMessage(); ps.close(); }
                final String fe = err;
                runOnUiThread(() -> {
                    busy = false;
                    if (fe != null) { home(); toastPage("Couldn't open it: " + fe); }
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
                if (fe != null) { home(); toastPage("Couldn't open the CAN adapter: " + fe); return; }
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
        button(page, "A Ratcomms module", v -> talkToBoard(port, true));
        button(page, "RS-485 / Modbus adapter", v -> tools.modbusMenu(port));
        button(page, "CAN adapter (slcan, e.g. CANable)", v -> {
            try { port.setBaud(115200); port.setLines(false, false); } catch (Exception ignored) {}
            tools.canPage(new CanBus.Slcan(port));
        });
        button(page, "Serial terminal (service port)", v -> new TerminalPage(this, port).show());
    }

    /** Asks the board for Ratcomms info (sends a line of JSON down the port). */
    private void talkToBoard(UsbSerial given, boolean alreadyOpen) {
        busy = true;
        progressPage("Connecting", "Talking to the board…");
        bg.execute(() -> {
            UsbSerial p = given;
            JSONObject inf = null;
            String err = null;
            try {
                if (!alreadyOpen) p.open(um);
                Node n = new Node(p);
                n.start();
                Thread.sleep(300);
                inf = n.info(3);
                port = p;
                node = n;
            } catch (Exception e) {
                err = e.getMessage();
                p.close();
                if (port == p) { port = null; node = null; }
            }
            final JSONObject fi = inf;
            final String fe = err;
            runOnUiThread(() -> {
                busy = false;
                info = fi;
                if (fe != null) { home(); toastPage("Couldn't open the board: " + fe); }
                else if (info != null) boardPage();
                else noFirmwarePage();
            });
        });
    }

    // ================= pages =================

    void home() {
        stopLive();
        nfc.stopReading();
        if (viaBle() && info != null) { boardPage(); return; }
        page.removeAllViews();
        title("Ratcomms");
        if (port == null && can != null) {
            LinearLayout c = card();
            text(c, "CAN adapter connected", 18, true);
            button(c, "Open the CAN tool", v -> tools.canPage(can));
        } else if (port == null) {
            LinearLayout c = card();
            text(c, "Plug a board into your phone", 18, true);
            text(c, "Use a USB-C cable (data, not charge-only). Android will ask to open Ratcomms: say yes.", 14, false);
            picture(c, R.drawable.board_s3_port, 200);
            text(c, "S3 boards with two ports: use the left one.", 13, true);
            text(c, "USB-RS485 and USB-CAN adapters work too: the app becomes a Modbus or CAN bus tool.", 13, false).setAlpha(0.7f);
            button(c, "Look again", v -> lookForBoard());
            button(c, "Boards nearby (Bluetooth)", v -> blePages.scanPage()).setAlpha(0.85f);
        } else if (info != null) {
            boardPage();
            return;
        } else if (!port.nativeUsb()) {
            whatIsItPage();
            return;
        } else {
            noFirmwarePage();
            return;
        }
        groupsSection();
        backupSection();
        button(page, "What the lights mean", v -> lightsPage()).setAlpha(0.7f);
        button(page, "Settings", v -> settingsPage()).setAlpha(0.7f);
    }

    /** The board's status light patterns (same as the firmware README). */
    void lightsPage() {
        page.removeAllViews();
        title("Lights");
        String[][] rows = {
            {"#1E88E5", "Blue, slow blink", "Waiting to be set up"},
            {"#1E88E5", "Blue, quick double blink", "A phone is connected"},
            {"#8E24AA", "Check colour, flashing then solid", "Bluetooth setup: flashing = press BOOT, solid = pressed"},
            {"#43A047", "Green heartbeat", "Running, all good"},
            {"#00ACC1", "Cyan heartbeat", "All good, Bluetooth open for changes (10 min after power-up)"},
            {"#FB8C00", "Amber heartbeat", "Running with encryption off"},
            {"#E53935", "Red, fast blink", "A partner board has gone quiet"},
            {"#E53935", "Red, slow blink", "Something on the board failed to start"},
            {"#EEEEEE", "White flash", "Sent or received a message"},
            {"#333333", "Off", "No power, or Ratcomms isn't running"},
        };
        LinearLayout c = card();
        float d = getResources().getDisplayMetrics().density;
        for (String[] r : rows) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            View dot = new View(this);
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            g.setColor(android.graphics.Color.parseColor(r[0]));
            dot.setBackground(g);
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams((int) (14 * d), (int) (14 * d));
            dl.rightMargin = (int) (12 * d);
            row.addView(dot, dl);
            LinearLayout t = new LinearLayout(this);
            t.setOrientation(LinearLayout.VERTICAL);
            text(t, r[1], 15, true);
            text(t, r[2], 13, false).setAlpha(0.75f);
            row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rl.bottomMargin = (int) (10 * d);
            c.addView(row, rl);
        }
        text(page, "Boards with a one-colour light use the same rhythm: slow blink = not set up, double flash = running, fast blink = problem.", 13, false).setAlpha(0.7f);
        button(page, "Back", v -> home()).setAlpha(0.8f);
    }

    private void groupsSection() {
        JSONArray gs = store.groups();
        if (gs.length() == 0) return;
        sub("Your groups");
        for (int i = 0; i < gs.length(); i++) {
            final JSONObject g = gs.optJSONObject(i);
            LinearLayout c = card();
            text(c, g.optString("name") + "  ·  " + g.optString("id"), 16, true);
            JSONArray b = g.optJSONArray("boards");
            if (b == null || b.length() == 0) text(c, "No boards yet", 14, false);
            else for (int k = 0; k < b.length(); k++) {
                JSONObject x = b.optJSONObject(k);
                text(c, "• " + x.optString("name") + " — " + SetupWizard.shownRole(x.optString("role")) + "  (" + x.optString("node") + ")", 14, false);
            }
            JSONArray cs = g.optJSONArray("cards");
            button(c, "Access cards" + (cs != null && cs.length() > 0 ? " (" + cs.length() + ")" : ""), v -> nfc.cardsPage(g.optString("id"))).setAlpha(0.85f);
            Button del = button(c, "Forget this group", v -> confirm("Forget group " + g.optString("name") + "?",
                    "Boards keep working, but this phone can't add boards to it any more.", () -> {
                        store.deleteGroup(g.optString("id"));
                        backupSoon();
                        home();
                    }));
            del.setAlpha(0.7f);
        }
    }

    private void noFirmwarePage() {
        page.removeAllViews();
        title("New board");
        LinearLayout c = card();
        text(c, port.chipName() + " connected", 16, true);
        text(c, "No Ratcomms firmware on it yet. Pick the board and install.", 14, false);
        final Spinner sp = spinner(c, boardNames(), indexOf(Boards.guess(port)));
        final CheckBox web = check(c, "Turn on the web setup page (installer use; off is safer)", false);
        button(c, "Install Ratcomms firmware", v -> askLive(() -> {
            webAfterInstall = web.isChecked();
            flash(Boards.ALL[sp.getSelectedItemPosition()], true);
        }));
        if (!port.nativeUsb()) button(page, "Not a board? Back", v -> whatIsItPage()).setAlpha(0.7f);
        groupsSection();
    }

    void boardPage() {
        stopLive();
        page.removeAllViews();
        String nodeId = info.optString("node");
        JSONObject stored = null;
        JSONObject g = store.groupOf(nodeId);
        if (g != null) stored = Store.boardIn(g, nodeId);
        JSONObject cfg = info.optJSONObject("config");
        String name = stored != null ? stored.optString("name") : cfg != null ? cfg.optString("name") : "";
        title(name.isEmpty() ? "Board " + nodeId : name);

        LinearLayout c = card();
        Boards.Board bd = Boards.byId(info.optString("board"));
        text(c, (bd != null ? bd.shown() : Boards.discreet ? "Ratcomms module" : info.optString("board")) + "  ·  node " + nodeId, 14, false);
        if (!Boards.discreet) text(c, info.optString("chip") + ", " + mb(info.optLong("flash")) + " flash, "
                + (info.optLong("psram") > 0 ? mb(info.optLong("psram")) + " PSRAM" : "no PSRAM")
                + "  ·  " + info.optString("fw"), 13, false).setAlpha(0.7f);
        if (g != null && info.has("has_key") && !info.optBoolean("has_key"))
            text(c, "Blank: not set up. This phone remembers it in " + g.optString("name") + " as "
                    + SetupWizard.shownRole(stored.optString("role")) + ", but the board has no settings.", 15, true);
        else if (g != null) text(c, "In group " + g.optString("name") + " as " + SetupWizard.shownRole(stored.optString("role")), 15, true);
        else if (info.optBoolean("has_key")) text(c, "Set up by another phone (not in your groups here)", 14, true);
        else text(c, "Not set up yet", 15, true);

        // Boards set up the older way keep opening in the older screens, so nothing they do gets lost.
        boolean older = stored != null && !stored.has("setup") && info.optBoolean("has_key");
        if (older) {
            button(page, "Change what this board does", v -> askLive(() -> new SetupWizard(this).start()));
            button(page, "Start again with the new setup", v -> askLive(() -> new Setup(this).start())).setAlpha(0.8f);
        } else {
            button(page, stored == null || !info.optBoolean("has_key") ? "Set up this board" : "Change what this board does", v -> askLive(() -> new Setup(this).start()));
        }
        if (g != null && Setup.stale(g, stored) && info.optBoolean("has_key"))
            text(c, "⚠ The TX has changed since this board was saved. Open its setup and save it again.", 14, true);
        if (cfg != null && cfg.optJSONArray("outputs") != null && cfg.optJSONArray("outputs").length() > 0)
            button(page, "Test outputs", v -> testPage());
        button(page, "Status", v -> statusPage());
        if (viaBle()) text(c, "Connected over Bluetooth", 13, true);
        boolean vehicle = stored != null && "Vehicle".equals(stored.optString("role"));   // older one-board vehicles
        if (vehicle && !ComboPage.hasPair(info))
            text(c, "⚠ No phone pairing combo yet. Set one under Switch combos to finish setting up this vehicle.", 14, true);
        if (info.has("web")) {
            boolean webOn = info.optBoolean("web");
            if (webOn && !info.optString("web_pass").isEmpty())
                text(c, "Web setup page: on. Do this board's web combo, join its Wi-Fi (same name as on Bluetooth) with password "
                        + info.optString("web_pass") + ", and a setup page opens for 10 minutes.", 13, false).setAlpha(0.8f);
            else text(c, "Web setup page: " + (webOn ? "on" : "off"), 13, false).setAlpha(0.8f);
            button(page, "Secret switch combos", v -> new ComboPage(this).show());
            button(page, webOn ? "Turn the web setup page off" : "Turn the web setup page on", v -> {
                try { send(new JSONObject().put("cmd", "set").put("web", !webOn), null); }
                catch (Exception e) { toastPage(e.getMessage()); }
            }).setAlpha(0.8f);
        }
        sub("Tools");
        button(page, "Site survey (signal from other boards)", v -> new SurveyPage(this).show());
        button(page, "Card reader tester (Wiegand)", v -> new WiegandPage(this).show());
        button(page, "Relay finder", v -> new RelayFinder(this).show());
        if (g != null) {
            final String gid = g.optString("id");
            button(page, "Write an NFC tag for this box", v -> nfc.writeTagPage(nodeId, gid));
            JSONArray cards = store.cards(gid);
            if (cards.length() > 0 && cfg != null && cfg.has("wiegand"))
                button(page, "Send cards to this board (" + cards.length() + ")", v -> sendCards(gid));
        }
        if (!older) button(page, "Detailed setup (card readers, two-way boards)", v -> askLive(() -> new SetupWizard(this).start())).setAlpha(0.7f);
        sub("Board");
        if (port != null) button(page, "Update firmware (keeps settings)", v -> askLive(() -> flash(bd != null ? bd : Boards.guess(port), false)));
        if (viaBle()) button(page, "Disconnect Bluetooth", v -> dropBle());
        button(page, "Settings", v -> settingsPage()).setAlpha(0.6f);
        Button r = button(page, "Wipe this board's settings", v -> confirm("Wipe settings?",
                "The board forgets its role, pins and group. Its outputs go off.", () -> run("reset", null)));
        r.setAlpha(0.7f);
    }

    /** Re-sends the board's own settings with the group's current card list. */
    private void sendCards(String gid) {
        try {
            JSONObject c = new JSONObject(info.getJSONObject("config").toString());
            c.remove("group");
            c.remove("codes_count");
            c.put("cards", Store.cardUids(store.cards(gid)));
            run("config", c, null);
        } catch (Exception e) { toastPage("Couldn't send: " + e.getMessage()); }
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
        text(im, "Adds a >_ button to every screen that opens a live terminal: every command and reply between "
                + "this phone and the module, the module's own log, and each flashing step. Keys and PINs are always "
                + "masked. Copy what's on screen, copy the whole session, or save it as a file.", 13, false).setAlpha(0.75f);
        inst.setOnCheckedChangeListener((b, on) -> {
            settings.edit().putBoolean("installer", on).apply();
            Trace.on = on;
            if (on) Trace.log("app", "installer mode on");
            term.sync();
        });
        sub("About");
        LinearLayout ab = card();
        String ver = "";
        try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) {}
        text(ab, "Ratcomms " + ver, 15, true);
        text(ab, "Module firmware in this app: " + bundledVersion(), 13, false).setAlpha(0.75f);
        button(page, "Back", v -> { if (info != null && node != null) boardPage(); else home(); }).setAlpha(0.7f);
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

    private void backupSection() {
        sub("Backup");
        LinearLayout c = card();
        if (!backup.ready()) {
            text(c, "Your groups and their keys live only on this phone. Back them up (encrypted) to GitHub "
                    + "so a lost phone doesn't lock you out of a client's boards.", 14, false);
            button(c, "Set up backup", v -> backupSetupPage());
            button(c, "Restore from a backup", v -> restorePage()).setAlpha(0.8f);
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
                runOnUiThread(() -> { home(); if (fe == null) moment("SEALED", "AES-256 · " + backup.repo()); else toastPage("Backup failed: " + fe); });
            }).start();
        });
        button(c, "Show recovery phrase", v -> unlockThen()).setAlpha(0.8f);
        button(c, "Restore from a backup", v -> restorePage()).setAlpha(0.7f);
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
        if (req == REQ_UNLOCK && res == RESULT_OK) phrasePage(backup.phrase(), false);
        if (req == TerminalView.REQ_SAVE && res == RESULT_OK && data != null && data.getData() != null) term.saveTo(data.getData());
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
            } catch (Exception e) { toastPage("Couldn't save: " + e.getMessage()); }
        });
        button(page, "Back", v -> home()).setAlpha(0.7f);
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
        button(page, first ? "Start backing up" : "Done", v -> {
            if (first && !ok.isChecked()) { toastPage("Tick the box once they're written down."); return; }
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
            if (!first) { home(); return; }
            try { backup.keepPhrase(phrase); } catch (Exception e) { toastPage("Couldn't save: " + e.getMessage()); return; }
            progressPage("Backup", "Encrypting and uploading…");
            new Thread(() -> {
                String e = null;
                try { backup.now(); } catch (Exception x) { e = x.getMessage(); }
                final String fe = e;
                runOnUiThread(() -> { home(); if (fe == null) moment("SEALED", "AES-256 · " + backup.repo()); else toastPage("Backup failed: " + fe); });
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
                    if (fe != null) { restorePage(); toastPage("Didn't work: " + fe); }
                    else { home(); moment("RESTORED", fn + " group" + (fn == 1 ? "" : "s") + " back on this phone"); }
                });
            }).start();
        }));
        button(page, "Back", v -> home()).setAlpha(0.7f);
    }

    // ---------- test / status ----------

    private void testPage() {
        page.removeAllViews();
        title("Test outputs");
        text(page, "Each tap switches the output on for 1 second.", 14, false);
        JSONObject cfg = info.optJSONObject("config");
        JSONArray outs = cfg == null ? null : cfg.optJSONArray("outputs");
        Boards.Board tb = Boards.byId(info.optString("board"));
        if (tb == null) tb = Boards.ALL[0];
        final Boards.Board fb = tb;
        for (int i = 0; outs != null && i < outs.length(); i++) {
            final JSONObject o = outs.optJSONObject(i);
            button(page, o.optString("name", "Output " + o.optInt("ch")) + "  (" + fb.label(o.optInt("pin")) + ")", v -> {
                try {
                    send(new JSONObject().put("cmd", "out").put("ch", o.optInt("ch")).put("on", true).put("ms", 1000), null);
                } catch (Exception ignored) {}
            });
        }
        button(page, "Back", v -> boardPage()).setAlpha(0.7f);
    }

    private void statusPage() {
        progressPage("Status", "Asking the board…");
        busy = true;
        bg.execute(() -> {
            JSONObject r = null;
            try { r = node.cmd("status", 1500); } catch (Exception ignored) {}
            final JSONObject fr = r;
            runOnUiThread(() -> {
                busy = false;
                page.removeAllViews();
                title("Status");
                LinearLayout c = card();
                if (fr == null) text(c, "No answer from the board.", 15, false);
                else {
                    text(c, fr.optBoolean("fault") ? "⚠ A board it listens to is missing" : "All good", 16, true);
                    text(c, "Up " + fr.optLong("uptime") + " s", 13, false);
                    JSONArray a = fr.optJSONArray("inputs");
                    for (int i = 0; a != null && i < a.length(); i++)
                        text(c, "Input " + a.optJSONObject(i).optInt("ch") + ": " + (a.optJSONObject(i).optBoolean("active") ? "ON" : "off"), 14, false);
                    a = fr.optJSONArray("outputs");
                    for (int i = 0; a != null && i < a.length(); i++)
                        text(c, "Output " + a.optJSONObject(i).optInt("ch") + ": " + (a.optJSONObject(i).optBoolean("on") ? "ON" : "off"), 14, false);
                    a = fr.optJSONArray("peers");
                    for (int i = 0; a != null && i < a.length(); i++) {
                        String nid = a.optJSONObject(i).optString("node");
                        text(c, "Board " + boardName(nid) + ": " + (a.optJSONObject(i).optBoolean("online") ? "online" : "NOT HEARD"), 14, false);
                    }
                }
                button(page, "Refresh", v -> statusPage());
                button(page, "Back", v -> boardPage()).setAlpha(0.7f);
            });
        });
    }

    private String boardName(String nid) {
        JSONObject g = store.groupOf(nid);
        JSONObject b = g == null ? null : Store.boardIn(g, nid);
        return b != null ? b.optString("name") + " (" + nid + ")" : nid;
    }

    // ---------- commands ----------

    private void run(String cmd, JSONObject config) { run(cmd, config, null); }

    /** Sends config/reset, then re-reads info and shows the board page. */
    void run(String cmd, JSONObject config, Runnable onOk) {
        try {
            JSONObject c = new JSONObject().put("cmd", cmd);
            if (config != null) c.put("config", config);
            send(c, onOk);
        } catch (Exception e) { toastPage(e.getMessage()); }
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
                if (fe != null) toastPage(fe);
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
        if (Fake.on) { go.run(); return; }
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
        try { img = asset(bd.image + (full ? ".bin" : "-app.bin")); }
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
                if (l.chipId != 9) throw new IOException(d ? "This module isn't a type Ratcomms supports." : "This is an " + l.chip + ". The firmware here is for the ESP32-S3.");
                sq.done(d ? "module responding" : "bootloader answered · " + l.chip);
                l.changeBaud(460800);
                if (!d && !p.nativeUsb()) sq.done("link speed raised to 460 kbit/s");
                l.flash(img, full ? 0 : 0x10000, bd.flashSize, pr);
                sq.done(d ? "integrity verified" : "integrity verified (MD5)");
                sq.step("Starting Ratcomms", 94);
                l.hardReset();
                p.setBaud(115200);
                Thread.sleep(1500);
                node.start();
                inf = node.info(8);
                if (inf != null && full && webAfterInstall) {
                    node.send(new JSONObject().put("cmd", "set").put("web", true), 3000);
                    inf = node.info(4);
                }
                if (inf != null) {
                    sq.done("Ratcomms " + inf.optString("fw") + " online");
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
                    if (port != null && info == null) noFirmwarePage(); else home();
                    toastPage("Didn't work: " + fe);
                } else if (info != null) {
                    boardPage();
                    String secs = String.format("%.0fs", (System.currentTimeMillis() - t0) / 1000.0);
                    moment("WRITTEN", d ? "Ratcomms " + info.optString("fw") + "  ·  verified  ·  " + secs
                            : bd.name + "  ·  " + (img.length / 1024) + " KB  ·  verified  ·  " + secs);
                } else {
                    home();
                    if (!p.nativeUsb() && bd.id.equals("esp32s3-n16r8")) movePortPage();
                    else toastPage("Installed. Unplug the module and plug it back in.");
                }
            });
        });
    }

    private byte[] asset(String path) throws IOException {
        try (InputStream in = getAssets().open(path)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    private String bundledVersion() {
        try { return new String(asset("fw/VERSION")).trim(); } catch (IOException e) { return "none"; }
    }

    // ================= small UI helpers =================

    private static String mb(long b) { return (b / (1024 * 1024)) + " MB"; }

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

    void progressPage(String t, String msg) {
        page.removeAllViews();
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
    }

    void toastPage(String msg) {
        TextView t = new TextView(this);
        t.setText(msg);
        t.setTextSize(14);
        t.setTextColor(Cine.TEXT);
        t.setTypeface(Cine.LIGHT);
        t.setPadding(16 * dp, 14 * dp, 16 * dp, 14 * dp);
        t.setBackground(Cine.box(0xFF17140F, 0x66D9A35B, 4 * dp, Math.max(1, dp / 2 + 1)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 0, 0, 16 * dp);
        page.addView(t, Math.min(2, page.getChildCount()), lp);
        t.setOnClickListener(v -> page.removeView(t));
    }

    void confirm(String t, String msg, Runnable yes) {
        if (Fake.on) { android.util.Log.i("UICHECK", "confirm: " + t); yes.run(); return; }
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

    /** Installed through the right-hand (USB-serial) port of an S3 board: Ratcomms talks on the left one. */
    private void movePortPage() {
        page.removeAllViews();
        title("Installed");
        LinearLayout c = card();
        text(c, "Now move the cable to the left port", 18, true);
        picture(c, R.drawable.board_s3_port, 240);
        text(c, "Ratcomms talks through the left port. The right one can only install.", 14, false);
        button(page, "Done", v -> home()).setAlpha(0.8f);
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
        page.addView(t);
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
