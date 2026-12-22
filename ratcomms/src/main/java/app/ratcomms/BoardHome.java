package app.ratcomms;

import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The connected board's page: who's there, the one main thing to do, and a short list. Everything used less
 * often is a tap away under Tools, Board and Troubleshooting. Your groups are listed at the bottom: with no board
 * connected the start screen shows only Connect a board (see Screens for the order).
 */
class BoardHome extends LivePage {
    static final int HOME = 0, TOOLS = 1, BOARD = 2, SECURITY = 3, TROUBLE = 4;
    private final int which;

    BoardHome(MainActivity a, int which) { super(a); this.which = which; }

    private void go(int w) { new BoardHome(a, w).show(); }

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        if (which == TOOLS) tools();
        else if (which == BOARD) board();
        else if (which == SECURITY) security();
        else if (which == TROUBLE) trouble();
        else home();
    }

    private void home() {
        final JSONObject info = a.info, cfg = info.optJSONObject("config");
        String node = info.optString("node");
        JSONObject g = a.store.groupOf(node), stored = g == null ? null : Store.boardIn(g, node);
        boolean set = info.optBoolean("has_key");
        String name = stored != null ? stored.optString("name") : cfg != null ? cfg.optString("name") : "";
        a.title(name.isEmpty() ? "Board " + node : name);
        a.rootPage();
        TextView by = a.text(a.page, a.through() ? "Connected through " + a.blePages.nearName() : "Connected by " + (a.viaBle() ? "Bluetooth" : "USB"), 14, true);
        by.setTextColor(a.viaBle() ? 0xFF7DB2FF : Cine.DIM);
        by.setPadding(0, 0, 0, 10 * a.dp);
        // A partner that hasn't come back is said first of all (firmware 0.29.0), filled in by the live card's polling.
        final GroupLive live = set ? new GroupLive(a) : null;
        if (live != null) live.missingCard();
        final String ghost = ComboPage.ghostName(ComboPage.isVehicle(stored));

        // Older firmware than the app carries: said first, with the way to update it.
        String fw = info.optString("fw"), ours = a.bundledVersion();
        if (Fw.older(fw, ours)) {
            LinearLayout c = a.card();
            a.text(c, "Older firmware on this board", 15, true).setTextColor(MainActivity.AMBER_TEXT);
            a.text(c, "It has " + fw.replace("ratcomms ", "") + ". This app has " + ours + ". Some pages and tests won't work until it's updated. Its settings stay as they are.", 14, false);
            if (a.port != null) a.mainButton(c, "Update", v -> {
                Boards.Board bd = Boards.byId(info.optString("board"));
                a.askLive(() -> a.flash(bd != null ? bd : Boards.guess(a.port), false));
            });
            else a.text(c, "Plug it in with a USB cable to update it.", 13, false).setTextColor(Cine.DIM);
        }
        // Keep the firmware it's on in the phone's record, so other boards' pages (link test from an RX) can say when it's too old.
        if (stored != null && !fw.isEmpty() && !fw.equals(stored.optString("fw"))) {
            try { stored.put("fw", fw); a.store.putBoard(g.optString("id"), stored); } catch (Exception ignored) {}
        }

        // The Bluetooth link (item 30): "Restart to finish" until the board restarts, or that phones reach it by USB or the sequence only.
        String btl = BtLinkPage.line(info);
        if (btl != null) {
            LinearLayout c = a.card();
            a.text(c, btl, 15, true).setTextColor(MainActivity.AMBER_TEXT);
            if (info.optJSONObject("btlink").optBoolean("restart")) a.mainButton(c, "Restart to finish", v -> new BtLinkPage(a).show());
            else a.button(c, "Bluetooth link", v -> new BtLinkPage(a).show());
        }

        missingSetting(g, stored, info, fw, set);
        lrSetting(g, stored, info, set);
        // Start-up check (firmware 0.30.0): logged once per power-up, on every connect.
        JSONObject boot0 = info.optJSONObject("boot0");
        if (boot0 != null) {
            Trace.log("boot0", info.optString("node") + " " + StartCheck.words(boot0) + " (power-up " + boot0.optLong("boot") + ")");
            try { if (stored != null && StartCheck.log(stored, boot0, fw, System.currentTimeMillis())) a.store.putBoard(g.optString("id"), stored); } catch (Exception ignored) {}
        }

        crashLog(info);

        String mac = info.optString("mac_node");
        final boolean oldOne = stored != null && !stored.optString("mac").isEmpty() && !mac.isEmpty() && !mac.equals(stored.optString("mac"));
        // A board with its own keys keeps a copy of its setup (nothing secret) on the phone, so it can be replaced if it dies.
        if (!oldOne && stored != null && cfg != null && stored.optBoolean("keys") && set) {
            try {
                JSONObject copy = KeySync.copyConf(cfg);
                JSONObject was = stored.optJSONObject("conf");
                if (was != null) {   // keep what only the phone knew
                    if (was.optBoolean("had_cards")) copy.put("had_cards", true);
                    if (was.optBoolean("had_codes")) copy.put("had_codes", true);
                }
                if (was == null || !was.toString().equals(copy.toString())) { stored.put("conf", copy); a.store.putBoard(g.optString("id"), stored); }
            } catch (Exception ignored) {}
        }

        // Anything that needs doing comes first.
        if (oldOne) warn("This board was replaced by a new one. The other boards in " + g.optString("name") + " ignore it now. Wipe it before you use it again.");
        if (g != null && info.has("has_key") && !set)
            warn("This board is blank. The phone remembers it in " + g.optString("name") + " as " + SetupWizard.shownRole(stored.optString("role"))
                    + ", but the board has no settings.");
        if (g != null && set && Setup.stale(g, stored)) warn("The TX has changed since this board was saved. Open its setup and save it again.");
        boolean vehicle = stored != null && "Vehicle".equals(stored.optString("role"));   // older one-board vehicles
        if (vehicle && !ComboPage.hasPair(info)) warn("No pairing sequence yet. Record one under Security, Pairing lock and sequences, to finish setting up this vehicle.");
        if (set && Setup.unfinished(stored)) {   // a vehicle RX closed before its last step
            LinearLayout c = a.card();
            c.setBackground(Cine.box(0xFF1F1810, 0x99D9A35B, 8 * a.dp, Math.max(1, a.dp / 2 + 1)));
            a.text(c, "One step left", 15, true).setTextColor(MainActivity.AMBER_TEXT);
            a.text(c, "Connect the wire to the TX and test it, or accept running on radio only.", 14, false);
            a.mainButton(c, "Finish setup", v -> new Setup(a).finishWire());
        }
        if (set && !info.has("pair_lock")) warn("Update this board's firmware for the pairing lock and " + ghost + ".");
        if (set && brakeWaiting(cfg, info)) warn("Save this board's setup again to switch on brake priority.");
        // A dead board being replaced: this board is one to visit, the new board, or the old one back.
        if (g != null && SwapPage.underWay(g) != null) {
            final String gid = g.optString("id");
            LinearLayout c = a.card();
            a.text(c, SwapPage.underWay(g), 15, true).setTextColor(MainActivity.AMBER_TEXT);
            a.text(c, "The job is half swapped until every board on the list is visited and the new board is loaded.", 14, false);
            a.mainButton(c, "Carry on", v -> new SwapPage(a, gid).steps());
        }
        if (g == null) {
            JSONArray gs = a.store.groups();
            for (int i = 0; i < gs.length(); i++) {
                final JSONObject og = gs.optJSONObject(i);
                if (SwapPage.underWay(og) == null || !SwapPage.wantsNewBoard(og, info)) continue;
                final String gid = og.optString("id");
                LinearLayout c = a.card();
                a.text(c, SwapPage.underWay(og) + " in " + og.optString("name"), 15, true).setTextColor(MainActivity.AMBER_TEXT);
                a.text(c, "This board can be the new one. It takes over the dead board's setup and pairing.", 14, false);
                a.mainButton(c, "Use it", v -> new SwapPage(a, gid).steps());
            }
        }
        // Item 49: the security upgrade, in plain words, with Not now. It's also on the Security tab.
        if (g != null && set && stored != null && KeySync.on(g) && !stored.optBoolean("keys") && !KeyUpgrade.later(a, node)) {
            final String gid = g.optString("id");
            LinearLayout c = a.card();
            c.setBackground(Cine.box(0xFF1F1810, 0x99D9A35B, 8 * a.dp, Math.max(1, a.dp / 2 + 1)));
            a.text(c, KeyUpgrade.TITLE, 15, true).setTextColor(MainActivity.AMBER_TEXT);
            a.text(c, KeyUpgrade.cardText(KeyUpgrade.needing(g).size()), 14, false);
            if (a.viaBle() && !a.node.claiming()) a.text(c, "Plug it in with a USB cable to upgrade it.", 13, false).setTextColor(Cine.DIM);
            else a.mainButton(c, "Upgrade", v -> new KeyUpgrade(a, gid).begin());
            a.button(c, "Not now", v -> { KeyUpgrade.setLater(a, node, true); a.boardPage(); });
        }

        final TextView[] lightSays = {null};
        if (live != null && set && noLight(cfg)) lightSays[0] = standInLight(live);
        if (live != null) live.card(GroupLive.HOME);
        else {
            LinearLayout c = a.card();
            a.text(c, g != null ? "Not set up any more" : "Not set up yet", 15, true);
        }
        if (set && g == null) warn("Set up by another phone: it isn't in your groups here.");

        final boolean gateway = GatewayPage.here(a);
        final Boards.Board hw = Boards.byId(info.optString("board"));
        // Boards set up the older way keep opening in the older screens, so nothing they do gets lost.
        boolean older = stored != null && !stored.has("setup") && set;
        JSONArray ins = cfg == null ? null : cfg.optJSONArray("inputs"), outs = cfg == null ? null : cfg.optJSONArray("outputs");
        JSONObject st = stored == null ? null : stored.optJSONObject("setup");
        boolean isTx = st != null ? "tx".equals(st.optString("side")) : ins != null && ins.length() > 0;
        final boolean tx = isTx;
        // Item 39: "Rewire this board", with one plain line under it saying what it changes.
        if (gateway) {   // nothing to wire or switch
            a.mainButton(a.page, Screens.GATEWAY, v -> new GatewayPage(a).show());
        } else if (hw != null && hw.gateway) {   // it can't come first: it joins a TX that's there already
            a.text(a.page, "This is a gateway board. To use it, connect to a TX that's set up, open Board, and tap " + Screens.ADD_GATEWAY + ".", 16, true);
        } else if (older) {
            a.mainButton(a.page, Screens.REWIRE, v -> a.askLive(() -> new SetupWizard(a).start()));
            a.text(a.page, Screens.rewireLine(tx), 13, false).setTextColor(Cine.DIM);
            a.button(a.page, "Start again with the new setup", v -> a.askLive(() -> new Setup(a).start()));
        } else if (stored == null || !set) {
            a.mainButton(a.page, "Set up this board", v -> a.askLive(() -> new Setup(a).start()));
        } else {
            a.mainButton(a.page, Screens.REWIRE, v -> a.askLive(() -> new Setup(a).start()));
            a.text(a.page, Screens.rewireLine(tx), 13, false).setTextColor(Cine.DIM);
        }

        final JSONObject grp = g;
        LinearLayout l = a.list(), m = null;
        final boolean linkTest = g != null && set;
        for (String r : gateway ? Screens.gateway(g != null, a.viaBle(), a.store.groups().length() > 0) : Screens.board(g != null, set, outs != null && outs.length() > 0, a.viaBle(), a.store.groups().length() > 0, ReadingsPage.offered(a))) {
            switch (r) {
                case Screens.GROUP:
                    a.row(l, Screens.groupRow(grp.optString("name")), Groups.contents(grp), v -> a.groupPage(grp.optString("id")));
                    break;
                case Screens.GATEWAY: a.row(l, r, "Network cable, status page, log and alarms", v -> new GatewayPage(a).show()); break;
                case Screens.READINGS: a.row(l, r, ReadingsPage.line(a), v -> new ReadingsPage(a).show()); break;
                case Screens.OUTPUTS: a.row(l, r, "See them switch as it happens, and tap one to test it", v -> a.testPage()); break;
                case Screens.STATS: a.row(l, r, "What's on now, partners, uptime, restarts, dropouts", v -> new StatsPage(a).show()); break;
                case Screens.RADIO: a.row(l, r, "Bluetooth, channel, long range" + (useLora(cfg) ? ", LoRa" : "") + " and signal, for every board", v -> new RadioPage(a, null).show()); break;
                case Screens.GROUPS: a.groupsSection(); break;
                default:
                    if (m == null) m = a.list();
                    if (r.equals(Screens.SECURITY)) a.row(m, r, glance(cfg, stored), v -> go(SECURITY));
                    else if (r.equals(Screens.TOOLS)) a.row(m, r, Screens.toolsLine(linkTest), v -> go(TOOLS));
                    else if (r.equals(Screens.BOARD)) a.row(m, r, "Firmware, details, copy setup, " + (Boards.discreet ? "" : "feature map, ") + "backup, settings, wipe", v -> go(BOARD));
                    else if (r.equals(Screens.TROUBLE)) a.row(m, r, "What the light means", v -> go(TROUBLE));
                    else if (r.equals(Screens.SWITCH) && a.through()) a.row(m, "Back to " + a.blePages.nearName(), "The board you're going through", v -> a.backToNear());
                    else if (r.equals(Screens.SWITCH)) {
                        // The far board only has to be in range of this one, not of the phone (firmware 0.49.0).
                        if (info.optBoolean("via") && grp != null) a.row(m, Screens.THROUGH, "Reach a board that's too far for your phone", v -> a.blePages.throughPage());
                        a.row(m, r, "Lets go of this one and finds the other by Bluetooth", v -> a.blePages.switchPage());
                    }
                    else if (r.equals(Screens.DISCONNECT)) a.row(m, r, "Lets go of this board", v -> a.dropBle());
            }
        }

        if (live == null) return;
        work(() -> { while (running) { live.poll(); for (int i = 0, n = a.viaBle() ? 40 : 20; i < n && running; i++) sleep(50); } });   // every 2 s over Bluetooth, which is slower and shares the radio
        every(250, () -> {
            live.draw();
            if (lightSays[0] == null) return;
            JSONObject me = live.meNow;
            Lights.Row r = me == null ? null : Lights.row(me.optString("light"));
            lightSays[0].setText(r == null ? (me == null ? "Asking the board…" : "Update this board's firmware to see it here.") : r.name + ". " + r.means);
        });
    }

    /**
     * Restart a board (agreed 21 Dec 2026): this board, or another board of the group it can reach right now (firmware 0.33.0
     * for the far one). Both ask "Are you sure?" first, because outputs drop for a few seconds.
     */
    private void restartPick() {
        final GroupLive gl = new GroupLive(a);
        a.bg.execute(() -> {
            gl.poll();
            final java.util.LinkedHashMap<String, String> m = gl.reachable(System.currentTimeMillis());
            a.runOnUiThread(() -> {
                if (a.live != this) return;
                final String me = a.info.optString("node");
                final String[] nodes = m.keySet().toArray(new String[0]);
                String[] names = new String[nodes.length];
                for (int i = 0; i < nodes.length; i++) names[i] = m.get(nodes[i]) + (nodes[i].equalsIgnoreCase(me) ? " (this board)" : "");
                new android.app.AlertDialog.Builder(a).setTitle(nodes.length > 1 ? "Restart which board?" : "Restart this board? No other board is in reach right now.")
                        .setItems(names, (d, w) -> {
                            String node = nodes[w], name = m.get(node);
                            if (node.equalsIgnoreCase(me)) a.confirm("Restart " + name + "?",
                                    "Are you sure? Its outputs go off for a few seconds while it starts up again, so a gate relay drops."
                                            + (a.viaBle() ? " Bluetooth disconnects, and you connect again once it's started." : " The app waits for it to come back."),
                                    a::restartThis);
                            else a.confirm("Restart " + name + "?", "Are you sure? Its outputs go off for a few seconds while it starts up again, so a gate relay drops.", () -> {
                                a.toastPage("Asking " + name + " to restart…");
                                a.bg.execute(() -> {
                                    String msg;
                                    try { msg = GroupLive.restartAsk(a, node, name); } catch (Exception e) { msg = "Couldn't reach the board: " + e.getMessage(); }
                                    final String fm = msg;
                                    a.runOnUiThread(() -> a.toastPage(fm));
                                });
                            });
                        })
                        .setNegativeButton("Cancel", null).show();
            });
        });
    }

    static boolean useLora(JSONObject cfg) {
        String l = cfg == null ? "" : cfg.optString("link");
        return l.equals("lora") || l.equals("both");
    }

    /**
     * The group's missing partner alert time, given to this board when it differs (the group page lists the boards
     * still to visit). Older firmware can't take it: the group page names those instead.
     */
    private static String crashSeen = "";

    /** A crash report the board has saved (firmware 0.40.0): fetched once per connection's board and crash, so it's in the app's log to share. */
    private void crashLog(JSONObject info) {
        String id = info.optString("crash");
        if (id.isEmpty() || (info.optString("node") + id).equals(crashSeen)) return;
        crashSeen = info.optString("node") + id;
        a.bg.execute(() -> {
            try {
                String w = StartCheck.crashWords(a.node.send(new JSONObject().put("cmd", "crash"), 2500));
                if (!w.isEmpty()) Trace.log("crash", info.optString("node") + " last saved crash: " + w);
                else crashSeen = "";
            } catch (Exception ignored) { crashSeen = ""; }
        });
    }

    private void missingSetting(JSONObject g, JSONObject stored, JSONObject info, String fw, boolean set) {
        if (g == null || stored == null || !set || !info.has("missing_min")) return;
        final int want = GroupSet.missing(g), has = info.optInt("missing_min");
        final String gid = g.optString("id");
        if (!GroupSet.missingSet(g) || has == want) {
            if (stored.optInt("missing_applied", -2) != has) {
                try { stored.put("missing_applied", has); a.store.putBoard(gid, stored); } catch (Exception ignored) {}
            }
            return;
        }
        a.bg.execute(() -> {
            JSONObject r = null;
            try { r = a.node.send(new JSONObject().put("cmd", "missing").put("min", want), 2500); } catch (Exception ignored) {}
            final boolean ok = r != null && r.optBoolean("ok");
            a.runOnUiThread(() -> {
                if (!ok) return;   // tried again next time the page opens
                try {
                    info.put("missing_min", want);
                    stored.put("missing_applied", want);
                    a.store.putBoard(gid, stored);
                    a.backupSoon();
                } catch (Exception ignored) {}
            });
        });
    }

    /** The group's long range mode, given to this board when it differs (firmware 0.31.0), and said when this board can't use it. */
    private void lrSetting(JSONObject g, JSONObject stored, JSONObject info, boolean set) {
        JSONObject lr = info.optJSONObject("lr");
        if (g == null || stored == null || !set) return;
        final String gid = g.optString("id");
        if (lr == null) {
            if (GroupSet.lr(g)) warn("This group uses long range mode, which this board's firmware can't hear. Update its firmware.");
            return;
        }
        final boolean want = GroupSet.lr(g), has = lr.optBoolean("set");
        if (want && lr.has("blocked")) warn("Long range is on for this group, but this board stays at normal speed: " + GroupSet.lrBlockedWords(lr.optString("blocked")) + ".");
        if (!GroupSet.lrSet(g) || has == want) {
            if (!stored.has("lr_applied") || stored.optBoolean("lr_applied") != has) {
                try { stored.put("lr_applied", has); a.store.putBoard(gid, stored); } catch (Exception ignored) {}
            }
            return;
        }
        a.bg.execute(() -> {
            JSONObject r = null;
            try { r = a.node.send(new JSONObject().put("cmd", "lr").put("on", want), 2500); } catch (Exception ignored) {}
            final JSONObject fr = r;
            a.runOnUiThread(() -> {
                if (fr == null || !fr.optBoolean("ok")) return;   // tried again next time the page opens
                try {
                    if (fr.optJSONObject("lr") != null) info.put("lr", fr.optJSONObject("lr"));
                    stored.put("lr_applied", want);
                    a.store.putBoard(gid, stored);
                    a.backupSoon();
                } catch (Exception ignored) {}
            });
        });
    }

    /** The board has no status light of its own (KinCony and others): set up with no light pin, or one marked none. */
    static boolean noLight(JSONObject cfg) {
        JSONObject led = cfg == null ? null : cfg.optJSONObject("led");
        return led == null || led.optInt("pin", -1) < 0 || "none".equals(led.optString("type", "none"));
    }

    /** What its light would be doing, drawn here, since the board can't show it. Returns the line that says what it means. */
    private TextView standInLight(GroupLive live) {
        LinearLayout c = a.card();
        a.text(c, "Status light", 15, true);
        TextView why = a.text(c, "This board has no light of its own, so here's what it would be showing.", 13, false);
        why.setTextColor(Cine.DIM);
        LinearLayout row = new LinearLayout(a);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.addView(new Lights.LedView(a, t -> {
            JSONObject me = live.meNow;
            Lights.Row r = me == null ? null : Lights.row(me.optString("light"));
            return r == null ? 0 : r.p.at(t);
        }));
        TextView says = a.text(row, "Asking the board…", 14, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.leftMargin = 8 * a.dp;
        says.setLayoutParams(lp);
        c.addView(row);
        c.setOnClickListener(v -> a.lightsPage());
        return says;
    }

    /** It has a brake input from before brake priority, on firmware that can do it. */
    static boolean brakeWaiting(JSONObject cfg, JSONObject info) {
        JSONArray ins = cfg == null ? null : cfg.optJSONArray("inputs");
        if (ins == null || !atLeast(info.optString("fw"), 0, 20)) return false;
        for (int i = 0; i < ins.length(); i++) {
            JSONObject x = ins.optJSONObject(i);
            if (Job.brake(null, x.optString("name")) && x.optBoolean("fast") && !x.optBoolean("prio")) return true;
        }
        return false;
    }

    /** "ratcomms 0.20.0" is at least 0.20? */
    static boolean atLeast(String fw, int major, int minor) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)\\.(\\d+)").matcher(fw);
        if (!m.find()) return false;
        int a = Integer.parseInt(m.group(1)), b = Integer.parseInt(m.group(2));
        return a > major || (a == major && b >= minor);
    }

    private void warn(String s) {
        LinearLayout c = a.card();
        c.setBackground(Cine.box(0xFF1F1810, 0x99D9A35B, 8 * a.dp, Math.max(1, a.dp / 2 + 1)));
        TextView t = a.text(c, s, 14, false);
        t.setTextColor(0xFFF0C48A);
    }

    private void tools() {
        a.title("Tools");
        String node = a.info.optString("node");
        JSONObject g = a.store.groupOf(node), cfg = a.info.optJSONObject("config"), stored = g == null ? null : Store.boardIn(g, node);
        boolean set = a.info.optBoolean("has_key");
        JSONObject st = stored == null ? null : stored.optJSONObject("setup");
        JSONArray ins = cfg == null ? null : cfg.optJSONArray("inputs");
        final boolean tx = st != null ? "tx".equals(st.optString("side")) : ins != null && ins.length() > 0;
        boolean older = stored != null && !stored.has("setup") && a.info.optBoolean("has_key");
        final String gid = g == null ? null : g.optString("id");
        LinearLayout l = a.list();
        for (String r : Screens.tools(g != null && set, g != null, !older)) {
            switch (r) {
                case Screens.LINK_TEST:
                    a.row(l, r, tx ? "Signal, range, heat map and long test" : "Test messages to the TX, signal and range", v -> new LinkTest(a).show());
                    break;
                case Screens.SURVEY: a.row(l, r, "Signal from the other boards", v -> new SurveyPage(a).show()); break;
                case Screens.RELAYS: a.row(l, r, "Work out which pin drives which relay", v -> new RelayFinder(a).show()); break;
                case Screens.CARDS: a.row(l, r, "Check a Wiegand reader", v -> new WiegandPage(a).show()); break;
                case Screens.NFC: a.row(l, r, "Tap the box later to see what it is", v -> a.nfc.writeTagPage(node, gid)); break;
                case Screens.DETAILED: a.row(l, r, "Card readers and two-way boards", v -> a.askLive(() -> new SetupWizard(a).start())); break;
                default: break;
            }
        }
        a.back(() -> go(HOME));
    }

    /** On and off at a glance, for the Security row. */
    private String glance(JSONObject cfg, JSONObject stored) {
        String ghost = ComboPage.ghostName(ComboPage.isVehicle(stored));
        return (cfg != null && !cfg.optBoolean("encrypt", true) ? "Not encrypted" : "Encrypted")
                + " · pairing lock " + (cfg != null && cfg.optBoolean("pair_lock") ? "on" : "off")
                + " · " + ghost + " " + (ghostOn(cfg) ? "on" : "off");
    }

    private static boolean ghostOn(JSONObject cfg) {
        JSONObject gh = cfg == null ? null : cfg.optJSONObject("ghost");
        JSONArray o = gh == null ? null : gh.optJSONArray("outs"), i = gh == null ? null : gh.optJSONArray("ins");
        return (o != null && o.length() > 0) || (i != null && i.length() > 0);
    }

    private static boolean recorded(JSONObject cfg, String which) {
        JSONObject c = cfg == null ? null : cfg.optJSONObject("combos");
        JSONObject p = c == null ? null : c.optJSONObject(which);
        JSONArray s = p == null ? null : p.optJSONArray("steps");
        return s != null && s.length() > 0;
    }

    /** Everything to do with security, and nowhere else: what's on and off first, then a row for each. */
    private void security() {
        a.title("Security");
        final JSONObject cfg = a.info.optJSONObject("config");
        final String node = a.info.optString("node");
        final JSONObject g = a.store.groupOf(node), stored = g == null ? null : Store.boardIn(g, node);
        final boolean vehicle = ComboPage.isVehicle(stored), lockable = a.info.has("pair_lock");
        final String ghost = ComboPage.ghostName(vehicle);
        boolean enc = cfg == null || cfg.optBoolean("encrypt", true), lock = cfg != null && cfg.optBoolean("pair_lock"), gOn = ghostOn(cfg);

        LinearLayout c = a.card();
        a.text(c, "At a glance", 15, true);
        onOff(c, "Radio link", enc ? "Encrypted" : "Not encrypted", enc);
        onOff(c, "Pairing lock", !lockable ? "Update the firmware" : lock ? "On" : "Off", lock);
        onOff(c, ghost, !lockable ? "Update the firmware" : gOn ? "On" : "Off", gOn);
        onOff(c, "Pairing sequence", recorded(cfg, "pair") ? "Recorded" : "None yet", recorded(cfg, "pair"));
        if (vehicle) onOff(c, "Clear phones sequence", recorded(cfg, "reset") ? "Recorded" : "None yet", recorded(cfg, "reset"));
        final TextView phones = vehicle ? onOff(c, "Paired phones", "Asking…", false) : null;
        JSONArray cards = g == null ? new JSONArray() : a.store.cards(g.optString("id"));
        boolean reader = cfg != null && cfg.has("wiegand");
        if (reader || cards.length() > 0) onOff(c, "Access cards", cards.length() + (cards.length() == 1 ? " card" : " cards") + " in this group" + (reader ? "" : ", no reader on this board"), cards.length() > 0);
        if (!enc) {
            TextView w = a.text(c, "Anyone nearby could read or copy what this group sends. Turn encryption on in the board's setup unless you're just testing.", 13, false);
            w.setTextColor(0xFFF0C48A);
        }

        LinearLayout l = a.list();
        if (lockable) {
            a.row(l, "Pairing lock and sequences", vehicle ? "The pairing sequence, the lock, and the sequence that clears paired phones" : "The pairing sequence and the lock",
                    v -> new ComboPage(a).show());
            a.row(l, ghost, (vehicle ? "Lock" : "Hide") + " outputs behind a secret switch sequence", v -> new ComboPage(a).ghostFirst().show());
        }
        if (vehicle) a.row(l, "Paired phones", "Rider phones paired by Bluetooth. Clear them all with the clear phones sequence", v -> new ComboPage(a).show());
        if (g != null) {
            final String gid = g.optString("id");
            // Item 49: the security upgrade is here too, so "Not now" on the board page never leaves it out of reach.
            boolean needs = stored != null && a.info.optBoolean("has_key") && enc && !stored.optBoolean("keys")
                    && (KeySync.on(g) || !Keys.separate(g));
            if (needs) a.row(l, KeyUpgrade.TITLE, "Give each board its own key, one USB board after another", v -> new KeyUpgrade(a, gid).begin());
            a.row(l, "Access cards", "Cards and fobs for this group: add, name, remove", v -> a.nfc.cardsPage(gid, a::securityPage));
            if (cards.length() > 0 && reader)
                a.row(l, "Send cards to this board", cards.length() + (cards.length() == 1 ? " card" : " cards") + " in this group", v -> a.sendCards(gid));
        }
        a.back(() -> go(HOME));
        if (phones == null) return;
        work(() -> {   // the count of paired phones is only on the board
            String said;
            try {
                JSONObject r = a.node.send(new JSONObject().put("cmd", "status"), 2500);
                said = r == null || !r.has("phones") ? "Couldn't ask the board" : String.valueOf(r.optInt("phones"));
            } catch (Exception e) { said = "Couldn't ask the board"; }
            final String fs = said;
            ui.post(() -> { if (phones.isAttachedToWindow()) phones.setText(fs); });
        });
    }

    /** One line of the glance: the name, and what it's set to (amber when it's off and matters). Returns the value's text. */
    private TextView onOff(LinearLayout c, String name, String value, boolean on) {
        LinearLayout r = new LinearLayout(a);
        r.setPadding(0, 6 * a.dp, 0, 0);
        TextView n = a.text(r, name, 14, false);
        n.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        TextView v = a.text(r, value, 14, true);
        v.setTextColor(on ? Cine.TEXT : Cine.DIM);
        c.addView(r);
        return v;
    }

    /** "Add a gateway" shows for every job but a vehicle's. */
    private boolean gatewayRow() {
        JSONObject g = a.store.groupOf(a.info.optString("node")), c = a.info.optJSONObject("config");
        return !(g != null && GroupSet.vehicle(g)) && !Job.vehicle(c == null ? "" : c.optString("job")) && !GatewayPage.here(a);
    }

    private void board() {
        a.title("Board");
        final Boards.Board bd = Boards.byId(a.info.optString("board"));
        String fw = a.info.optString("fw").replace("ratcomms ", "");
        final java.util.List<String> rows = Screens.boardMenu(a.port != null, a.info.optJSONObject("config") != null, Boards.discreet,
                RulesPage.offered(a) && !GatewayPage.here(a), a.port == null && a.viaBle(), gatewayRow());
        if (ControlPage.onTx(a)) rows.add(rows.indexOf(Screens.ADD_GATEWAY) + 1, ControlPage.ROW);
        if (rows.contains(Screens.UPDATE)) {
            LinearLayout l = a.list();
            if (a.port != null)
                a.row(l, Screens.UPDATE, "On " + fw + ". Keeps your settings", v -> a.askLive(() -> a.flash(bd != null ? bd : Boards.guess(a.port), false)));
            else if (a.through()) a.row(l, Screens.UPDATE, "On " + fw + ". Go back to " + a.blePages.nearName() + " for this", v -> a.toastPage("Firmware can't go through another board. For an RX, go back to its TX and use " + RxUpdate.ROW + ". Or connect to this board itself."));
            else a.row(l, Screens.UPDATE, "On " + fw + ". Over Bluetooth, keeps your settings", v -> new BleUpdate(a).show());
            // Item 50: the TX passes new firmware to its RXs over normal wireless.
            if (RxUpdate.offered(a)) a.row(l, RxUpdate.ROW, "One or all of this TX's RXs, over normal wireless", v -> new RxUpdate(a).show());
        }
        LinearLayout c = a.card();
        a.text(c, "Details", 15, true);
        a.pair(c, "Board", Profiles.shown(a.info, bd));   // read-only (item 48): the board is picked when Ratcomms is installed
        a.pair(c, "Node", a.info.optString("node"));
        if (!Boards.discreet) {
            a.pair(c, "Chip", a.info.optString("chip"));
            a.pair(c, "Memory", MainActivity.mb(a.info.optLong("flash")) + " flash, "
                    + (a.info.optLong("psram") > 0 ? MainActivity.mb(a.info.optLong("psram")) + " PSRAM" : "no PSRAM"));
        }
        a.pair(c, "Firmware", fw);
        a.pair(c, "Missing partner alert", a.info.has("missing_min") ? GroupSet.missingWords(a.info.optInt("missing_min")) : "Update the firmware");
        JSONObject lr = a.info.optJSONObject("lr");
        a.pair(c, "Long range mode", lr == null ? "Update the firmware" : lr.optBoolean("on") ? "On (250 kbit)"
                : lr.optBoolean("set") && lr.has("blocked") ? "Set, but at normal speed: " + GroupSet.lrBlockedWords(lr.optString("blocked")) : "Off (normal speed)");
        JSONObject boot0 = a.info.optJSONObject("boot0");
        a.pair(c, "Start-up check", StartCheck.words(boot0));
        if (boot0 != null) {
            JSONObject gg = a.store.groupOf(a.info.optString("node")), rec = gg == null ? null : Store.boardIn(gg, a.info.optString("node"));
            String before = StartCheck.earlier(rec, boot0.optLong("boot"), 5);
            if (!before.isEmpty()) a.pair(c, "Earlier power-ups", before);
            a.text(c, StartCheck.HINT, 12, false).setTextColor(Cine.DIM);
        }
        if (!a.info.optString("crash").isEmpty()) a.pair(c, "Last crash saved", a.info.optString("crash") + (a.info.optString("start").equals("crash") || a.info.optString("start").equals("froze") ? " (just now)" : ""));
        LinearLayout l = a.list();
        for (String r : rows) {
            switch (r) {
                case Screens.RULES: a.row(l, r, RulesPage.line(a), v -> new RulesPage(a).show()); break;
                case Screens.COPY: a.row(l, r, "View it, save it to the phone or share it", v -> new PulledSetup(a).show()); break;
                case Screens.LOAD: a.row(l, r, "From a file copied off another board, over this cable", v -> new LoadSetup(a).pick()); break;
                case ControlPage.ROW: a.row(l, r, "Whether its gateway may ask this TX to switch outputs", v -> new ControlPage(a).show()); break;
                case Screens.ADD_GATEWAY: {
                    final String me = a.info.optString("node");
                    final JSONObject mg = a.store.groupOf(me);
                    final String no = GwNames.cant(mg, me, fw);
                    a.row(l, r, no != null ? no : "Writes down what happens here and shows it on the building's network", v -> {
                        if (no != null) a.toastPage(no + ".");
                        else new AddGateway(a, mg.optString("id"), me).open();
                    });
                    break;
                }
                case Screens.FEATURE_MAP: a.row(l, r, a.featureMap().line(), v -> a.featureMap().show()); break;
                case Screens.BACKUP: {
                    TextView bk = a.row(l, r, a.backupLine(), v -> a.backupPage());
                    if (!a.backup.ready() || a.backup.last() == 0 || !a.backup.lastError().isEmpty()) bk.setTextColor(MainActivity.AMBER_TEXT);
                    break;
                }
                case Screens.SETTINGS: a.row(l, r, "Discreet mode, filming, installer, permissions", v -> a.settingsPage()); break;
                case Screens.RESTART_THIS: a.row(l, r, "This board, or another one it can reach right now", v -> restartPick()); break;
                default: break;
            }
        }
        final String node = a.info.optString("node");
        JSONObject g = a.store.groupOf(node);
        final String in = g == null ? "" : " This phone takes it out of " + g.optString("name") + "; the other boards there stay.";
        android.widget.Button w = a.button(a.page, "Wipe and forget", v -> a.confirm("Wipe and forget this board?",
                "The board forgets its role, pins, group, paired rider phones, stats and long test log. Its outputs go off." + in,
                () -> a.run("reset", null, () -> {
                    try { a.store.removeBoard(node); a.backupSoon(); } catch (Exception e) { a.failed("Wiped, but this phone couldn't forget it: " + e.getMessage()); }
                })));
        w.setTextColor(0xFFF0A29B);
        w.setBackground(Cine.box(0, 0xFF8A3A35, 6 * a.dp, Math.max(1, a.dp)));
        a.text(a.page, "Clears everything on the board and takes it out of this phone's groups.", 13, false).setTextColor(Cine.DIM);
        a.back(() -> go(HOME));
    }

    /** Troubleshooting: what the board's status light means, and what it's showing right now. */
    private void trouble() {
        a.title(Screens.TROUBLE);
        LinearLayout l = a.list();
        for (String r : Screens.trouble())
            if (r.equals(Screens.LIGHTS)) a.row(l, r, "Every light pattern, and the one this board's showing now", v -> a.lightsPage());
        a.back(() -> go(HOME));
    }
}
