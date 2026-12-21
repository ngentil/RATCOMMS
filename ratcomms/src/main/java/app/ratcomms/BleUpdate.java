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

    private void run(Boards.Board bd) {
        final byte[] img;
        try { img = a.asset(bd.image + "-app.bin"); }
        catch (Exception e) { a.toastPage("This app has no firmware for " + bd.shown() + " (build problem)."); return; }
        a.busy = true;
        final Sequence sq = new Sequence(a, "Updating");
        a.text(a.page, "Keep the phone near the board.", 13, false).setTextColor(Cine.DIM);
        final long t0 = System.currentTimeMillis();
        a.bg.execute(() -> {
            String err = null;
            JSONObject inf = null;
            try {
                Node n = a.node;
                if (n == null) throw new Exception("The board isn't connected.");
                sq.step("Checking the firmware", 2);
                String sha = hex(MessageDigest.getInstance("SHA-256").digest(img));
                JSONObject r = n.send(new JSONObject().put("cmd", "ota_begin").put("size", img.length).put("sha256", sha), 6000);
                if (r == null) throw new Exception("No answer from the board.");
                if (!r.optBoolean("ok")) throw new Exception(r.optString("error", "The board said no."));
                int chunk = Math.max(256, Math.min(2048, r.optInt("chunk", 2048)));
                sq.done("board ready for " + (img.length / 1024) + " KB");
                sq.step("Sending the firmware", 5);
                int off = 0, misses = 0;
                while (off < img.length) {
                    int len = Math.min(chunk, img.length - off);
                    String b64 = Base64.encodeToString(img, off, len, Base64.NO_WRAP);
                    JSONObject q = new JSONObject().put("cmd", "ota_data").put("off", off).put("b64", b64);
                    JSONObject ans = null;
                    try { ans = n.send(q, 5000); } catch (Exception e) { Trace.log("ota", "piece at " + off + ": " + e.getMessage()); }
                    if (ans != null && ans.optBoolean("ok")) {
                        off = ans.optInt("got", off + len);
                        misses = 0;
                    } else if (ans != null && ans.has("got")) {
                        off = ans.optInt("got");   // the board says where to carry on from
                    } else {
                        if (ans != null) throw new Exception(ans.optString("error", "The board said no."));
                        if (++misses > 5) throw new Exception("The connection kept dropping. Nothing changed on the board.");
                        // Ask where it got to before sending again.
                        JSONObject st = n.send(new JSONObject().put("cmd", "ota_state"), 3000);
                        if (st == null || !st.optBoolean("on")) throw new Exception("The board stopped the update. Nothing changed.");
                        off = st.optInt("got");
                    }
                    sq.progress(5 + (int) (85L * off / img.length));
                }
                sq.done("firmware sent");
                sq.step("Board checking it", 92);
                JSONObject end = n.send(new JSONObject().put("cmd", "ota_end"), 15000);
                if (end == null) throw new Exception("No answer after sending. The board may still be checking it: reconnect in a minute.");
                if (!end.optBoolean("ok")) throw new Exception(end.optString("error", "The board said no."));
                sq.done("checked: restarting into it");
                sq.step("Restarting", 96);
                LivePage.sleep(6000);
                try { inf = n.info(6); } catch (Exception ignored) {}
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
                if (fi != null) a.info = fi;
                if (fe != null) {
                    a.boardPage();
                    a.failed("Didn't update: " + fe);
                } else if (fi == null) {
                    a.home();
                    a.toastPage("The board restarted into the new firmware. Connect to it again to check.");
                } else {
                    a.boardPage();
                    a.moment("WRITTEN", Product.NAME + " " + fi.optString("fw") + "  ·  checked  ·  "
                            + String.format("%.0fs", (System.currentTimeMillis() - t0) / 1000.0));
                }
            });
        });
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 0xff));
        return s.toString();
    }
}
