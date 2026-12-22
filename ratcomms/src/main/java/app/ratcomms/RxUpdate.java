package app.ratcomms;

import android.util.Base64;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * Update RX boards through the TX (item 50, firmware 0.38.0). With the phone on the TX, by USB or Bluetooth: pick one RX
 * or all of them (one after the other). The phone sends each RX's own firmware to the TX in 2 KB pieces
 * ({"cmd":"rx_ota_*"}), and the TX passes it on over normal wireless, never LoRa. The RX checks it like an update over
 * Bluetooth (item 33): spare slot, SHA-256 and image checked before it switches, old firmware back if the new one doesn't
 * start, nothing changed if anything drops. A walkthrough in the plain style of the security upgrade (item 49) that stays
 * open until Finish.
 */
final class RxUpdate extends LivePage {
    static final String FW = "0.38.0";
    static final String ROW = "Update RX boards";

    /** One RX of this TX, and whether it can be updated this way. */
    static final class Rx {
        String node, name, why;   // why: null = it can
        Boards.Board bd;
        String fw = "";
    }

    private final List<Rx> queue = new ArrayList<>();
    private final List<String> done = new ArrayList<>(), skipped = new ArrayList<>();
    private int total;
    private Runnable cur = this::pick;
    private String problem;
    private volatile boolean stopping, userStop;

    private final String txNode;

    RxUpdate(MainActivity a) { super(a); txNode = a.info.optString("node"); }

    /** Offered on a TX whose firmware can pass updates on, when it has RXs in one of this phone's groups. */
    static boolean offered(MainActivity a) {
        JSONObject info = a.info;
        if (info == null || !info.optBoolean("rx_ota") || a.through()) return false;
        JSONObject g = a.store.groupOf(info.optString("node"));
        JSONObject rec = g == null ? null : Store.boardIn(g, info.optString("node"));
        JSONObject st = rec == null ? null : rec.optJSONObject("setup");
        return st != null && "tx".equals(st.optString("side")) && !rxs(g, info.optString("node")).isEmpty();
    }

    /** This TX's RXs on this phone, with why one can't be updated through it. */
    static List<Rx> rxs(JSONObject g, String tx) {
        List<Rx> l = new ArrayList<>();
        JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i), st = b.optJSONObject("setup");
            if (st == null || !"rx".equals(st.optString("side")) || !TxSet.of(st).contains(tx)) continue;
            Rx r = new Rx();
            r.node = b.optString("node");
            r.name = b.optString("name", "RX " + LinkTest.shortId(r.node));
            r.bd = Boards.byId(b.optString("board"));
            r.fw = b.optString("fw").replace("ratcomms ", "");
            r.why = why(st.optString("link"), b.optBoolean("bt_link"), r.bd, r.fw);
            l.add(r);
        }
        return l;
    }

    /** Why an RX can't be updated through its TX (null = it can). */
    static String why(String link, boolean btLink, Boards.Board bd, String fw) { return Radios.rxUpdateWhy(link, btLink, bd, fw); }

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        cur.run();
    }

    private void to(Runnable r) { cur = r; show(); }

    private String tx() { return txNode; }

    // ---------- 1. pick ----------

    private void pick() {
        a.title(ROW);
        JSONObject g = a.store.groupOf(tx());
        List<Rx> all = rxs(g, tx());
        String ver = a.bundledVersion();
        dim(a.page, "This TX passes the new firmware (" + ver + ") to its RX boards over normal wireless, one at a time. "
                + "Each RX checks it before it switches, and keeps its old firmware if anything goes wrong. It takes a few minutes for each RX.");
        LinearLayout l = a.list();
        final List<Rx> ok = new ArrayList<>();
        for (Rx r : all) {
            String line = (r.fw.isEmpty() ? "" : "On " + r.fw + ". ") + (r.why == null ? "Tap to update this one" : r.why);
            if (r.why == null) {
                ok.add(r);
                a.row(l, r.name, line, v -> start(java.util.Collections.singletonList(r)));
            } else a.row(l, r.name, line, v -> a.toastPage(r.name + ": " + r.why + "."));
        }
        if (ok.size() > 1) a.mainButton(a.page, "Update all " + ok.size(), v -> start(ok));
        else if (ok.isEmpty()) dim(a.page, "None of these can be updated through the TX. Update them by USB.");
        a.back(() -> a.boardPage());
    }

    private void start(List<Rx> l) {
        queue.clear();
        queue.addAll(l);
        done.clear();
        skipped.clear();
        total = l.size();
        stopping = false;
        a.guide = new MainActivity.Guide() {   // unplugging the TX doesn't close the walkthrough
            @Override public void arrived() {
                if (a.info != null && tx().equalsIgnoreCase(a.info.optString("node"))) to(RxUpdate.this::next);
                else to(RxUpdate.this::lost);   // another board: still waiting for the TX
            }
            @Override public void unplugged() { stopping = true; problem = "The TX was disconnected. Connect to it again to carry on."; to(RxUpdate.this::lost); }
        };
        to(this::next);
    }

    // ---------- 2. one RX at a time ----------

    private void next() {
        if (queue.isEmpty()) { to(this::finished); return; }
        final Rx r = queue.get(0);
        int n = done.size() + skipped.size() + 1;
        a.title("Updating " + r.name);
        dim(a.page, (total > 1 ? n + " of " + total + ". " : "") + "Giving " + r.name + " its new firmware through the TX. Keep the phone connected to the TX.");
        LinearLayout c = a.card();
        final TextView line = a.text(c, "Starting…", 15, true);
        final ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setKeepScreenOn(true);
        c.addView(bar);
        a.button(a.page, "Stop", v -> a.confirm("Stop updating " + r.name + "?", "It keeps the firmware it has now.", () -> { userStop = true; stopping = true; })).setAlpha(0.8f);
        a.busy = true;
        stopping = userStop = false;
        BleAgain.hold(a);
        work(() -> {
            String err = null;
            RxSend how = new RxSend();
            Node mine = a.node;   // the TX coming back starts a new worker: this one must not carry on beside it
            while (true) {
                err = null;
                try { send(r, how, (s, p) -> ui.post(() -> { line.setText(s); bar.setProgress(p); })); }
                catch (RxSend.Again e) {   // the air, not the update: the RX still has what it got, so carry on from there (0.48.0)
                    err = e.getMessage();
                    if (!stopping && a.node == mine && how.mayRetry()) {
                        final int at = how.barNow();
                        ui.post(() -> { line.setText("Lost touch with " + r.name + ". Carrying on where it was…"); bar.setProgress(at); });
                        sleep(2000);
                        if (!stopping && a.node == mine) continue;
                    }
                }
                catch (Exception e) { err = e.getMessage(); }
                if (err != null && !stopping && a.node == mine && BleAgain.down(a)) {   // Bluetooth to the TX dropped: the TX and the RX both still have it
                    ui.post(() -> line.setText("Bluetooth dropped. Connecting to the TX again…"));
                    if (BleAgain.join(a, 150000, () -> stopping) != null) { mine = a.node; continue; }
                }
                break;
            }
            final Node last = mine;
            // Only a Stop tells the RX to drop it. After anything else it keeps what it has for 10 minutes, ready to carry on.
            if (err != null && userStop) try { a.node.send(new JSONObject().put("cmd", "rx_ota_abort"), 2000); } catch (Exception ignored) {}
            final String fe = err;
            ui.post(() -> {
                if (a.node != null && a.node != last) return;
                a.busy = false;
                if (a.viaBle() && !BleAgain.release(a)) {   // that closed the page
                    a.guide = null;
                    a.toastPage("Bluetooth to the TX dropped. Connect to it again and tap " + ROW + " to carry on.");
                    return;
                }
                if (a.node == null) {   // the TX went while it was sending
                    problem = "The TX was disconnected. Connect to it again to carry on.";
                    to(this::lost);
                    return;
                }
                if (a.live != this) return;
                if (fe == null) {
                    done.add(r.name);
                    queue.remove(0);
                    markFw(r);
                    to(this::oneDone);
                } else if (stopping && problem != null) {
                    to(this::lost);
                } else {
                    problem = fe;
                    to(this::trouble);
                }
            });
        });
    }

    private interface Progress { void at(String line, int pct); }

    /** Sends one RX's firmware through the TX. Throws with plain words if it doesn't take. Runs on the worker. */
    private void send(Rx r, RxSend how, Progress pr) throws Exception {
        byte[] img = a.asset(r.bd.image + "-app.bin");
        String sha = BleUpdate.hex(MessageDigest.getInstance("SHA-256").digest(img));
        JSONObject b = a.node.send(new JSONObject().put("cmd", "rx_ota_begin").put("node", r.node).put("size", img.length).put("sha256", sha), 4000);
        if (b == null) throw new Exception("The TX didn't answer.");
        if (!b.optBoolean("ok")) throw new Exception(cap(b.optString("error", "The TX said no.")) + ".");
        int piece = Math.max(256, Math.min(2048, b.optInt("piece", 2048)));
        pr.at("Waiting for " + r.name + " to get ready…", Math.max(1, how.barNow()));
        // The RX says how much of this firmware it already has, from a try that was cut off.
        int off = 0, room = b.optInt("room", piece), got;
        while (true) {
            if (stopping) throw stopped(r);
            JSONObject s = state(r);
            if (s.optString("state").equals("sending")) { off = got = s.optInt("got"); break; }
            sleep(200);
        }
        how.start(got, img.length, System.currentTimeMillis());
        while (off < img.length) {
            if (stopping) throw stopped(r);
            int n = Math.min(piece, img.length - off);
            if (off - got + piece > room) {   // far enough ahead: wait for the RX to catch up
                sleep(a.viaBle() ? 120 : 50);
                got = state(r).optInt("got");
            } else {
                JSONObject q = new JSONObject().put("cmd", "rx_ota_data").put("off", off).put("b64", Base64.encodeToString(img, off, n, Base64.NO_WRAP));
                JSONObject d = a.node.poll(q, 5000);
                if (d == null) { off = state(r).optInt("have", off); continue; }   // lost on the way: ask how far it got
                if (d.optBoolean("ok")) {
                    off += n;
                    got = d.optInt("got", got);
                } else if (d.optBoolean("busy")) { sleep(50); got = d.optInt("got", got); }
                else if (d.has("at")) off = d.optInt("at");
                else state(r);   // says why, in words
            }
            show(r, how, got, img.length, pr);
        }
        while (got < img.length) {   // the last of it is still on its way
            if (stopping) throw stopped(r);
            sleep(a.viaBle() ? 120 : 50);
            got = state(r).optInt("got");
            show(r, how, got, img.length, pr);
        }
        pr.at(r.name + " is checking it…", 100);
        JSONObject e = a.node.send(new JSONObject().put("cmd", "rx_ota_end"), 4000);
        if (e != null && !e.optBoolean("ok")) throw new Exception(cap(e.optString("error")) + ".");
        long until = System.currentTimeMillis() + 30000;
        while (System.currentTimeMillis() < until) {
            String st;
            try { st = state(r).optString("state"); }
            catch (RxSend.Again gone) { break; }   // it may have restarted before the TX heard its "yes": listen for it below
            if (st.equals("done")) break;
            if (st.equals("sending")) a.node.send(new JSONObject().put("cmd", "rx_ota_end"), 4000);   // that one got lost
            sleep(300);
        }
        pr.at(r.name + " checked it and is restarting…", 100);
        // Heard again by the TX, freshly restarted: it runs the new firmware.
        until = System.currentTimeMillis() + 30000;
        sleep(4000);
        while (System.currentTimeMillis() < until) {
            JSONObject p = a.node.send(new JSONObject().put("cmd", "partners"), 3000);
            JSONArray ps = p == null ? null : p.optJSONArray("partners");
            for (int i = 0; ps != null && i < ps.length(); i++) {
                JSONObject x = ps.optJSONObject(i);
                if (x.optString("node").equalsIgnoreCase(r.node) && !x.optBoolean("gone") && x.optLong("up", 999) < 60 && x.optLong("age", 99999) < 5000) {
                    pr.at(r.name + " is back", 100);
                    return;
                }
            }
            sleep(1000);
        }
        throw new Exception(r.name + " took the new firmware but hasn't been heard since it restarted. Check its light.");
    }

    private static Exception stopped(Rx r) { return new Exception("Stopped. " + r.name + " keeps the firmware it has."); }

    /** How the TX is getting on, asked up to three times. Throws with its words if it gave up. */
    private JSONObject state(Rx r) throws Exception {
        JSONObject s = null;
        for (int i = 0; i < 3 && s == null; i++) s = a.node.poll(new JSONObject().put("cmd", "rx_ota_state"), 2500);
        if (s == null) throw new Exception("The TX stopped answering. " + r.name + " keeps the firmware it has.");
        if (s.optString("state").equals("failed")) {
            String why = cap(s.optString("error")) + ". " + r.name + " keeps the firmware it has.";
            if (s.optBoolean("again")) throw new RxSend.Again(why);
            throw new Exception(why);
        }
        if (s.optString("state").equals("idle")) throw new RxSend.Again("The TX restarted. " + r.name + " keeps the firmware it has.");
        return s;
    }

    private void show(Rx r, RxSend how, int got, int size, Progress pr) {
        int was = how.barNow();
        how.at(got);
        if (how.barNow() / 5 != was / 5) Trace.log("ota", got + " of " + size + " bytes" + how.left(System.currentTimeMillis()));
        pr.at("Sending to " + r.name + ": " + (got * 100L / size) + "%" + how.left(System.currentTimeMillis()), how.barNow());
    }

    /** The phone's record: the RX is on this app's firmware now. */
    private void markFw(Rx r) {
        try {
            JSONObject g = a.store.groupOf(tx()), rec = g == null ? null : Store.boardIn(g, r.node);
            if (rec == null) return;
            rec.put("fw", a.bundledVersion());
            a.store.putBoard(g.optString("id"), rec);
            a.backupSoon();
        } catch (Exception ignored) {}
    }

    // ---------- 3. after each ----------

    private void oneDone() {
        String last = done.get(done.size() - 1);
        if (queue.isEmpty()) { to(this::finished); return; }
        a.title(last + " is done ✓");
        dim(a.page, "Next: " + queue.get(0).name + " (" + queue.size() + " left).");
        a.mainButton(a.page, "Carry on", v -> to(this::next));
        a.button(a.page, "Stop here", v -> { for (Rx r : queue) skipped.add(r.name); queue.clear(); to(this::finished); }).setAlpha(0.8f);
    }

    private void trouble() {
        Rx r = queue.get(0);
        a.title("Problem");
        a.text(a.page, r.name + " didn't take the new firmware. It still works as before.", 16, true);
        if (problem != null) dim(a.page, problem);
        a.mainButton(a.page, "Try again", v -> to(this::next));
        a.button(a.page, "Skip it", v -> { skipped.add(r.name); queue.remove(0); to(this::next); });
    }

    private void lost() {
        a.title("Waiting for the TX");
        a.text(a.page, problem == null ? "Connect to the TX again to carry on." : problem, 16, true);
        if (!queue.isEmpty()) dim(a.page, queue.get(0).name + " keeps the firmware it has until it's done. " + (done.size() + skipped.size()) + " of " + total + " done so far.");
        a.button(a.page, "Finish for now", v -> { for (Rx x : queue) skipped.add(x.name); queue.clear(); to(this::finished); });
    }

    private void finished() {
        a.guide = null;
        if (skipped.isEmpty()) {
            a.title(total == 1 ? done.get(0) + " is updated" : "All " + total + " RX boards are updated");
            dim(a.page, "They're on " + a.bundledVersion() + " now.");
        } else {
            a.title(done.size() + " of " + total + " done");
            dim(a.page, String.join(", ", skipped) + (skipped.size() == 1 ? " still has" : " still have") + " the old firmware. "
                    + "You can update " + (skipped.size() == 1 ? "it" : "them") + " later from here or by USB.");
        }
        a.mainButton(a.page, "Finish", v -> { if (a.info != null) a.boardPage(); else a.home(); });
    }

    @Override void onStop() { stopping = true; }

    private static String cap(String s) { return s == null || s.isEmpty() ? "It said no" : Character.toUpperCase(s.charAt(0)) + s.substring(1); }

    private void dim(LinearLayout p, String t) {
        TextView v = a.text(p, t, 14, false);
        v.setTextColor(Cine.DIM);
        v.setPadding(0, 0, 0, 8 * a.dp);
    }
}
