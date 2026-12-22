package app.ratcomms;

import android.util.Base64;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.security.MessageDigest;

/**
 * Update firmware over Bluetooth (item 33, firmware 0.37.0): the same firmware the USB update writes, sent in
 * 2048-byte pieces to the board's spare app slot. The board checks the whole image (SHA-256) before it switches to
 * it, so a dropped connection or a bad piece changes nothing; it keeps running the old firmware. If the new firmware
 * doesn't start properly, the board goes back to the old one by itself (bootloader rollback). Boards with one app
 * slot (huge_app) can only be updated by USB, and the page says so.
 */
final class BleUpdate {
    static final String FW = "0.37.0";
    private final MainActivity a;

    BleUpdate(MainActivity a) { this.a = a; }

    /** The board can take an update over Bluetooth: it has two app slots and firmware that knows how. */
    static boolean offered(JSONObject info) {
        return info != null && info.optBoolean("ota") && Fw.parse(info.optString("fw")) != null && Fw.compare(info.optString("fw"), FW) >= 0;
    }

    /** One line for a board that can't: why, in plain words. */
    static String why(JSONObject info) {
        if (info == null) return "";
        if (Fw.parse(info.optString("fw")) == null || Fw.compare(info.optString("fw"), FW) < 0)
            return "Updating over Bluetooth needs firmware " + FW + " or newer. Update this one by USB first.";
        if (!info.optBoolean("ota")) return "This board has one firmware slot, so it updates by USB only.";
        return "";
    }

    void show() {
        a.stopLive();
        a.page.removeAllViews();
        a.title(Screens.UPDATE);
        final Boards.Board bd = Boards.byId(a.info.optString("board"));
        final String have = a.info.optString("fw").replace("ratcomms ", "");
        final String bundled = a.bundledVersion();
        LinearLayout c = a.card();
        a.pair(c, "On the board", have);
        a.pair(c, "In this app", bundled);
        TextView t = a.text(a.page, "Over Bluetooth, keeps your settings. It takes a few minutes: keep the phone near the board. "
                + "The board keeps working until the end, then restarts once. If anything goes wrong it stays on the firmware it has.", 14, false);
        t.setTextColor(Cine.DIM);
        if (bd == null) {
            a.failed("This app doesn't know this board type, so it can't pick its firmware.");
            a.back(() -> a.boardPage());
            return;
        }
        if (!offered(a.info)) {
            a.text(a.page, why(a.info), 14, true).setTextColor(MainActivity.AMBER_TEXT);
            a.back(() -> a.boardPage());
            return;
        }
        a.mainButton(a.page, Fw.parse(bundled) != null && Fw.compare(bundled, have) <= 0 ? "Install it again" : "Update to " + bundled, v -> run(bd));
        a.back(() -> a.boardPage());
    }

    /** Asking again won't help: the board said no, or it can't be found any more. */
    private static final class Over extends Exception {
        Over(String why) { super(why); }
    }

    private static final long LOOK_MS = 150000;   // how long to look for a board that dropped off

    private void run(Boards.Board bd) {
        final byte[] img;
        try { img = a.asset(bd.image + "-app.bin"); }
        catch (Exception e) { a.toastPage("This app has no firmware for " + bd.shown() + " (build problem)."); return; }
        a.busy = true;
        final Sequence sq = new Sequence(a, "Updating");
        a.text(a.page, "Keep the phone near the board. If Bluetooth drops, it connects again and carries on.", 13, false).setTextColor(Cine.DIM);
        a.page.setKeepScreenOn(true);
        BleAgain.hold(a);
        final long t0 = System.currentTimeMillis();
        a.bg.execute(() -> {
            String err = null;
            JSONObject inf = null;
            try {
                if (a.node == null) throw new Over("The board isn't connected.");
                sq.step("Checking the firmware", 0);
                String sha = hex(MessageDigest.getInstance("SHA-256").digest(img));
                boolean begun = false, asked = false;   // asked: the whole image went, and the board was told to check it
                int off = 0, chunk = 2048, misses = 0, shown = -1, joins = 0;
                while (true) {
                    try {
                        // After a drop the board still has what it got (for a minute), so carry on from there.
                        JSONObject st = begun ? ask("ota_state", 3000) : null;
                        if (st != null && st.optBoolean("on") && st.optInt("size") == img.length) {
                            off = st.optInt("got");
                            sq.done("carrying on from " + (100L * off / img.length) + "%");
                        } else {
                            JSONObject r = a.node.send(new JSONObject().put("cmd", "ota_begin").put("size", img.length).put("sha256", sha), 6000);
                            if (r == null) throw new java.io.IOException("No answer from the board");
                            if (!r.optBoolean("ok")) throw new Over(r.optString("error", "The board said no."));
                            chunk = Math.max(256, Math.min(2048, r.optInt("chunk", 2048)));
                            off = 0;
                            sq.done(begun ? "the board had let go of it: from the start again" : "board ready for " + (img.length / 1024) + " KB");
                            begun = true;
                        }
                        sq.step("Sending the firmware", (int) (100L * off / img.length));   // the real share sent, the same as the log says
                        while (off < img.length) {
                            int len = Math.min(chunk, img.length - off);
                            String b64 = Base64.encodeToString(img, off, len, Base64.NO_WRAP);
                            JSONObject ans = a.node.poll(new JSONObject().put("cmd", "ota_data").put("off", off).put("b64", b64), 5000);
                            if (ans != null && ans.optBoolean("ok")) {
                                off = ans.optInt("got", off + len);
                                misses = 0;
                            } else if (ans != null && ans.has("got")) {
                                off = ans.optInt("got");   // the board says where to carry on from
                            } else {
                                if (ans != null) throw new Over(ans.optString("error", "The board said no."));
                                if (++misses > 5) throw new Over("The connection kept dropping. Nothing changed on the board.");
                                Trace.log("ota", "no answer for the piece at " + off);
                                JSONObject now = ask("ota_state", 3000);   // where it got to, before sending again
                                if (now == null) throw new java.io.IOException("No answer from the board");
                                if (!now.optBoolean("on")) break;
                                off = now.optInt("got");
                            }
                            int pct = (int) (100L * off / img.length);
                            if (pct / 5 != shown / 5) Trace.log("ota", pct + "% sent");
                            shown = pct;
                            sq.progress(pct);
                        }
                        if (off < img.length) continue;   // the board let go of it part way
                        sq.done("firmware sent");
                        sq.step("Board checking it", 100);
                        asked = true;
                        JSONObject end = a.node.send(new JSONObject().put("cmd", "ota_end"), 15000);
                        if (end == null) throw new java.io.IOException("No answer after sending");
                        if (!end.optBoolean("ok")) throw new Over(end.optString("error", "The board said no."));
                        sq.done("checked: restarting into it");
                        break;
                    } catch (java.io.IOException e) {
                        Trace.log("ota", "at " + off + ": " + e.getMessage());
                        if (!BleAgain.down(a) && ++misses <= 5) continue;   // still connected: only an answer went missing
                        sq.note("Bluetooth dropped. Connecting again…");
                        if (++joins > 12) throw new Over("Bluetooth keeps dropping. Move closer to the board, or update it by USB. It keeps the firmware it has.");
                        JSONObject back = BleAgain.join(a, LOOK_MS, () -> false);
                        if (back == null) throw new Over("Bluetooth dropped, and the board couldn't be found again. It keeps the firmware it has.");
                        misses = 0;
                        sq.done("connected again");
                        if (asked && back.optString("fw").endsWith(a.bundledVersion())) { inf = back; break; }   // it had taken it: only its answer was lost
                    }
                }
                if (inf == null) {
                    sq.step("Restarting", 100);
                    LivePage.sleep(6000);
                    inf = BleAgain.join(a, 45000, () -> false);
                }
                if (inf != null) {
                    sq.done(Product.NAME + " " + inf.optString("fw") + " online");
                    sq.step("Ready", 100);
                }
            } catch (Exception e) {
                err = e.getMessage();
                try { if (a.node != null) a.node.send(new JSONObject().put("cmd", "ota_abort"), 2000); } catch (Exception ignored) {}
            }
            final String fe = err;
            final JSONObject fi = inf;
            if (fe != null) sq.note(fe);
            sq.finish(() -> {
                a.busy = false;
                a.page.setKeepScreenOn(false);
                if (fi != null) a.info = fi;
                boolean here = BleAgain.release(a);   // gone: that has already closed the board's page
                if (fe != null && !here) a.toastPage("Didn't update: " + fe);
                else if (fe != null) {
                    a.boardPage();
                    a.failed("Didn't update: " + fe);
                } else if (fi == null || !here) {
                    if (here) a.home();
                    a.toastPage("The board restarted into the new firmware. Connect to it again to check.");
                } else {
                    a.boardPage();
                    a.moment("WRITTEN", Product.NAME + " " + fi.optString("fw") + "  ·  checked  ·  "
                            + String.format("%.0fs", (System.currentTimeMillis() - t0) / 1000.0));
                }
            });
        });
    }

    private JSONObject ask(String cmd, int ms) throws Exception { return a.node.send(new JSONObject().put("cmd", cmd), ms); }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 0xff));
        return s.toString();
    }
}
