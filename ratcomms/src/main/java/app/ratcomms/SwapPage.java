package app.ratcomms;

import android.widget.EditText;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Replacing a dead board (low-threat jobs, USB only). Each board the dead one worked with is visited first: it
 * checks the job's pairing sequence itself (the app never stores or shows it), then takes a fresh key for the dead
 * board's place, so the old board is ignored from then on. Last, a new board takes over the dead one's setup and
 * pairing under its id. A job with no pairing sequence needs only the app and the cable; a vehicle without one
 * can't be swapped and has to be set up again.
 */
final class SwapPage implements MainActivity.Guide {
    private final MainActivity a;
    private final String gid;
    /** A pairing sequence being picked out: only in memory, only until it's checked, shown as dots. */
    private final List<JSONObject> steps = new ArrayList<>();
    private String pickSrc = "";

    SwapPage(MainActivity a, String gid) { this.a = a; this.gid = gid; }

    private JSONObject group() { return a.store.group(gid); }

    private String nameOf(JSONObject g, String node) {
        JSONObject b = g == null ? null : Store.boardIn(g, node);
        String n = b == null ? "" : b.optString("name");
        return n.isEmpty() ? "Board " + node : n;
    }

    private static String dead(JSONObject g) {
        JSONObject sw = g == null ? null : g.optJSONObject("swap");
        return sw == null ? "" : sw.optString("dead");
    }

    /** What the group page and a board's page say about a swap under way, or null. */
    static String underWay(JSONObject g) {
        String d = dead(g);
        if (d.isEmpty()) return null;
        JSONObject b = Store.boardIn(g, d);
        return "Replacing " + (b == null ? "board " + d : b.optString("name"));
    }

    /** True when a swap in this group can use the board on the cable as the new board. */
    static boolean wantsNewBoard(JSONObject g, JSONObject info) {
        String d = dead(g);
        if (d.isEmpty() || info == null) return false;
        String node = info.optString("node"), mac = info.optString("mac_node", node);
        if (node.equals(d)) return !mac.equals(d);                  // the new board, back for more keys
        return Store.boardIn(g, node) == null;                       // a board this job doesn't have yet
    }

    private boolean usb() { return a.node != null && !a.viaBle(); }

    // ---------- picking the dead board ----------

    void pick() {
        final JSONObject g = group();
        if (g == null) { a.home(); return; }
        if (!dead(g).isEmpty()) { steps(); return; }
        a.page.removeAllViews();
        a.title("Replace a dead board");
        if (!Keys.separate(g)) {
            a.text(a.page, "This job still uses one key shared by every board. Upgrade the job's security first, from the job's page. "
                    + "Then a dead board can be replaced and the old one is ignored if it comes back.", 14, false);
            a.back(() -> a.groupPage(gid));
            return;
        }
        a.text(a.page, "Pick the board that died. Then you'll plug in each board it worked with, one at a time by USB, and last the new board. "
                + "The new board takes over the dead one's setup and pairing. If the old one comes back, the others ignore it.", 14, false)
                .setTextColor(Cine.DIM);
        LinearLayout l = a.list();
        JSONArray b = Groups.boards(g);
        for (int i = 0; i < b.length(); i++) {
            final JSONObject x = b.optJSONObject(i);
            final String node = x.optString("node");
            boolean copy = x.optJSONObject("conf") != null;
            a.row(l, x.optString("name"), copy ? SetupWizard.shownRole(x.optString("role")) + "  ·  " + node
                    : "This phone has no copy of its setup. Set a new board up from scratch instead", copy ? v -> confirmStart(node) : null);
        }
        a.back(() -> a.groupPage(gid));
    }

    private void confirmStart(String deadNode) {
        try {
            JSONObject g = group();
            Set<String> surv = Keys.partners(g, deadNode, Keys.listens(g, deadNode));
            if (surv.isEmpty()) { a.toastPage(nameOf(g, deadNode) + " doesn't work with any other board here, so there's nothing to visit. Set the new board up from scratch."); return; }
            List<String> names = new ArrayList<>();
            for (String s : surv) names.add(nameOf(g, s));
            a.confirm("Replace " + nameOf(g, deadNode) + "?",
                    "You'll plug in " + String.join(", ", names) + " one at a time, then the new board. Each one you visit stops listening to the old board. "
                            + "Once you start, finish it: until every board is visited, the job is only half swapped.", () -> {
                        try {
                            JSONObject gg = group();
                            JSONObject sec = a.store.sec(gg);
                            Keys.swapStart(sec, gg, deadNode, Keys.partners(gg, deadNode, Keys.listens(gg, deadNode)));
                            gg.getJSONObject("swap").put("all", new JSONArray(surv));
                            gg.remove("sec");
                            a.store.putGroup(gg);
                            a.store.putSec(gid, sec);
                            a.backupSoon();
                        } catch (Exception e) { a.failed("Couldn't start: " + e.getMessage()); return; }
                        steps();
                    });
        } catch (Exception e) { a.failed(e.getMessage()); }
    }

    // ---------- where it stands ----------

    // Item 49: the swap visits several boards by USB, so it's a guide: unplugging one board shows the list again
    // instead of closing, and the next board plugged in comes back here. It ends on Done, Back or Stop replacing.
    @Override public void unplugged() { steps(); }
    @Override public void arrived() { steps(); }

    private void leave(Runnable to) { if (a.guide == this) a.guide = null; to.run(); }

    void steps() {
        final JSONObject g = group();
        if (g == null) { leave(a::home); return; }
        final String d = dead(g);
        if (d.isEmpty()) { leave(() -> a.groupPage(gid)); return; }
        a.guide = this;
        a.page.removeAllViews();
        a.title(underWay(g));
        JSONObject sw = g.optJSONObject("swap");
        Set<String> pend = Keys.pending(g, d);
        JSONArray all = sw.optJSONArray("all");
        LinearLayout c = a.card();
        a.text(c, "Boards to visit", 15, true);
        for (int i = 0; all != null && i < all.length(); i++) {
            String s = all.optString(i);
            a.text(c, (pend.contains(s) ? "○  " : "✓  ") + nameOf(g, s) + (pend.contains(s) ? "  ·  still listens to the old board" : "  ·  ignores the old board"), 14, false);
        }
        a.text(c, (sw.optBoolean("loaded") ? "✓  " : "○  ") + "The new board", 14, false);
        if (!pend.isEmpty() || !sw.optBoolean("loaded"))
            a.text(c, "Until every step is ticked the job is half swapped: the boards still to visit would still answer the old board.", 13, false)
                    .setTextColor(MainActivity.AMBER_TEXT);

        JSONObject info = a.info;
        String on = info == null ? "" : info.optString("node");
        if (!usb()) {
            a.text(a.page, "Plug the next board in with the USB cable. Replacing a board works over the cable only.", 14, false);
        } else if (pend.contains(on)) {
            a.mainButton(a.page, "Visit " + nameOf(g, on) + " now", v -> visit());
        } else if (wantsNewBoard(g, info)) {
            boolean back = on.equals(d);
            if (!back && pend.size() == (all == null ? 0 : all.length()))
                a.text(a.page, "Visit at least one board first, so the new board has someone to talk to.", 14, false);
            else a.mainButton(a.page, back ? "Give the new board its new keys" : "Use this board as the new " + nameOf(g, d), v -> loadNew(back));
        } else if (on.equals(d)) {
            a.text(a.page, "This is the old board. The boards you've visited ignore it now. Wipe it before you use it again.", 14, false);
        } else {
            a.text(a.page, "The board on the cable isn't part of this swap. Plug in a board from the list, or the new board.", 14, false);
        }
        if (pend.size() == (all == null ? 0 : all.length()) && !sw.optBoolean("loaded") && !sw.optBoolean("unsure"))
            a.button(a.page, "Stop replacing", v -> a.confirm("Stop replacing " + nameOf(g, d) + "?", "Nothing has changed on any board yet.", () -> {
                try {
                    JSONObject gg = group();
                    JSONObject sec = a.store.sec(gg);
                    Keys.swapCancel(sec, gg);
                    gg.remove("sec");
                    a.store.putGroup(gg);
                    a.store.putSec(gid, sec);
                    a.backupSoon();
                } catch (Exception e) { a.failed("Couldn't stop: " + e.getMessage()); return; }
                leave(() -> a.groupPage(gid));
            }));
        a.back(() -> leave(() -> a.groupPage(gid)));
    }

    // ---------- visiting a board that's still working ----------

    private void visit() {
        final JSONObject g = group();
        final String d = dead(g);
        a.busy = true;
        a.progressPage(underWay(g), "Asking the board…");
        a.bg.execute(() -> {
            JSONObject r = null;
            String err = null;
            try { r = a.node.send(new JSONObject().put("cmd", "swap_info").put("dead", d), 3000); }
            catch (Exception e) { err = e.getMessage(); }
            final JSONObject fr = r;
            final String fe = err != null ? err : r == null ? "The board didn't answer." : !r.optBoolean("ok")
                    ? (r.optBoolean("old_fw") ? "Update this board's firmware to " + Keys.MIN_FW + " or newer first." : r.optString("error")) : null;
            a.runOnUiThread(() -> {
                a.busy = false;
                if (fe != null) { steps(); a.failed(fe); return; }
                visitPage(fr);
            });
        });
    }

    private void visitPage(JSONObject r) {
        final JSONObject g = group();
        final String d = dead(g), here = nameOf(g, a.info.optString("node"));
        steps.clear();
        a.page.removeAllViews();
        a.title("Visit " + here);
        if (!r.optBoolean("separate") || r.optBoolean("old_key")) {
            a.text(a.page, here + " still uses the old shared key. Upgrade its security from its Security tab first.", 14, false);
            a.back(this::steps);
            return;
        }
        if (!r.optBoolean("partner")) {
            a.text(a.page, here + " doesn't know " + nameOf(g, d) + ". Is it the right board?", 14, false);
            a.back(this::steps);
            return;
        }
        String seq = r.optString("seq");
        if (seq.equals("unknown")) {
            a.text(a.page, here + " hasn't heard whether this job has a pairing sequence, so it won't take a new board. Set the job up again instead.", 14, false);
        } else if (seq.equals("none")) {
            if (r.optBoolean("vehicle") || vehicle(g)) {
                a.text(a.page, "This vehicle has no pairing sequence, so a board can't be swapped. Set the vehicle up again with the new board. "
                        + "A pairing sequence (Security page) lets you swap a board next time.", 14, false);
            } else {
                a.text(a.page, "This job has no pairing sequence, so the app and the USB cable are all it takes. " + here
                        + " will stop listening to the old board.", 14, false);
                a.mainButton(a.page, "Give it the new key", v -> swapIn());
            }
        } else {
            long locked = r.optLong("locked_s");
            if (locked > 0) {
                a.text(a.page, "Too many wrong tries. " + here + " takes another try in " + waitText(locked) + ", even if it loses power.", 14, false);
                a.button(a.page, "Check again", v -> visit());
            } else {
                a.text(a.page, "Enter this job's pairing sequence. " + here + " checks it itself; this phone doesn't keep it. "
                        + tries(r.optInt("tries_left")), 14, false);
                if (r.optBoolean("own_switches")) {
                    LinearLayout c = a.card();
                    a.text(c, "On " + here + "'s own switches", 15, true);
                    a.text(c, "Do the pairing sequence on its switches now, then tap below within 3 minutes.", 14, false);
                    a.mainButton(c, "I've done it on the switches", v -> check(new JSONObject()));
                }
                a.button(a.page, "Pick it out in the app", v -> picker());
            }
        }
        a.back(this::steps);
    }

    private static String waitText(long s) {
        long m = (s + 59) / 60;
        return m >= 120 ? (m / 60) + " hours" : m + (m == 1 ? " minute" : " minutes");
    }

    private static String tries(int left) {
        return left <= 0 ? "" : left + (left == 1 ? " try" : " tries") + " left before it makes you wait 10 minutes.";
    }

    /** Pick the sequence out step by step. Steps go in a list in memory, shown only as a count. */
    private void picker() {
        final JSONObject g = group();
        a.page.removeAllViews();
        a.title("Pairing sequence");
        a.text(a.page, "Add each step in order: the board the switch is on, which input, and how many presses (0 for a hold). "
                + "Once added, a step shows only as a dot.", 14, false).setTextColor(Cine.DIM);
        LinearLayout c = a.card();
        a.text(c, "Board", 13, true);
        JSONArray b = Groups.boards(g);
        if (pickSrc.isEmpty() && b.length() > 0) pickSrc = b.optJSONObject(0).optString("node");
        for (int i = 0; i < b.length(); i++) {
            final String n = b.optJSONObject(i).optString("node");
            a.button(c, (n.equals(pickSrc) ? "●  " : "○  ") + nameOf(g, n), v -> { pickSrc = n; picker(); });
        }
        a.text(c, "Input number (IN1 = 1)", 13, true);
        final EditText in = a.edit(c, "", "e.g. 2");
        in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        a.text(c, "Presses (0 = hold)", 13, true);
        final EditText pr = a.edit(c, "", "e.g. 3");
        pr.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        a.button(c, "Add step", v -> {
            int ni, np;
            try { ni = Integer.parseInt(in.getText().toString().trim()); np = Integer.parseInt(pr.getText().toString().trim()); }
            catch (Exception e) { a.toastPage("Fill in the input and the presses."); return; }
            if (ni < 1 || ni > 32 || np < 0 || np > 20) { a.toastPage("Input 1 to 32, presses 0 to 20."); return; }
            try { steps.add(new JSONObject().put("src", pickSrc).put("in", ni).put("presses", np)); } catch (Exception ignored) {}
            picker();
        });
        StringBuilder dots = new StringBuilder();
        for (int i = 0; i < steps.size(); i++) dots.append("● ");
        a.text(a.page, steps.isEmpty() ? "No steps yet" : steps.size() + (steps.size() == 1 ? " step: " : " steps: ") + dots.toString().trim(), 15, true);
        if (!steps.isEmpty()) {
            a.mainButton(a.page, "Check it", v -> {
                JSONArray arr = new JSONArray();
                for (JSONObject s : steps) arr.put(s);
                try { check(new JSONObject().put("steps", arr)); } catch (Exception ignored) {}
            });
            a.button(a.page, "Start again", v -> { steps.clear(); picker(); });
        }
        a.back(() -> { steps.clear(); visit(); });
    }

    /** The board checks the sequence (steps, or its own switches when `how` has none). */
    private void check(JSONObject how) {
        final String d = dead(group());
        a.busy = true;
        a.progressPage("Pairing sequence", "The board is checking it…");
        a.bg.execute(() -> {
            JSONObject r = null;
            String err = null;
            try {
                JSONObject q = new JSONObject().put("cmd", "swap_check").put("dead", d);
                if (how.has("steps")) q.put("steps", how.get("steps"));
                else q.put("switches", true);
                r = a.node.send(q, 5000);
            } catch (Exception e) { err = e.getMessage(); }
            steps.clear();                                   // gone from the phone, right or wrong
            final JSONObject fr = r;
            final String fe = err != null ? err : r == null ? "The board didn't answer." : null;
            a.runOnUiThread(() -> {
                a.busy = false;
                if (fe != null) { a.failed(fe); visit(); return; }
                if (fr.optBoolean("ok")) { swapIn(); return; }
                long locked = fr.optLong("locked_s");
                a.failed(fr.optString("error", "Not right") + (locked > 0 ? ". Next try in " + waitText(locked) : ". " + tries(fr.optInt("tries_left"))));
                visit();
            });
        });
    }

    private void unsure(boolean u) throws Exception {
        JSONObject g = group();
        JSONObject sw = g.getJSONObject("swap");
        if (u) sw.put("unsure", true); else sw.remove("unsure");
        a.store.putGroup(g);
    }

    /** The phone's own record: a board moved from older firmware may not know its job is a vehicle. */
    private static boolean vehicle(JSONObject g) {
        JSONArray b = Groups.boards(g);
        for (int i = 0; i < b.length(); i++) if (ComboPage.isVehicle(b.optJSONObject(i))) return true;
        return false;
    }

    /** The visited board takes a fresh key for the dead board's place. */
    private void swapIn() {
        final String d = dead(group()), here = a.info.optString("node");
        final boolean was = group().optJSONObject("swap").optBoolean("unsure");
        a.busy = true;
        a.progressPage(underWay(group()), "Giving it the new key…");
        a.bg.execute(() -> {
            String err = null;
            try {
                String fresh = Keys.random32();
                unsure(true);    // if the answer gets lost it may have taken the key: no "nothing has changed" then
                JSONObject r = a.node.send(new JSONObject().put("cmd", "swap_in").put("dead", d).put("key", fresh), 5000);
                if (r == null) throw new Exception("The board didn't answer.");
                if (!r.optBoolean("ok")) { if (!was) unsure(false); throw new Exception(r.optString("error", "The board said no.")); }
                JSONObject g = group();
                JSONObject sec = a.store.sec(g);
                Keys.swapVisited(sec, g, here, fresh, r.optString("floor", "0"));
                g.remove("sec");
                a.store.putGroup(g);
                a.store.putSec(gid, sec);
                a.backupSoon();
            } catch (Exception e) { err = e.getMessage(); }
            final String fe = err;
            a.runOnUiThread(() -> {
                a.busy = false;
                steps();
                if (fe != null) a.failed("Not done: " + fe);
                else a.moment("VISITED", "it ignores the old board now");
            });
        });
    }

    // ---------- the new board ----------

    private void loadNew(boolean again) {
        final JSONObject g0 = group();
        final String d = dead(g0);
        final JSONObject rec0 = Store.boardIn(g0, d), info = a.info;
        if (rec0 == null || rec0.optJSONObject("conf") == null) { a.failed("This phone has no copy of that board's setup."); return; }
        if (!again) {
            String ck = KeySync.check(a, g0, true);
            if (ck != null) { a.failed(ck); return; }
            String was = rec0.optString("board"), now = info.optString("board");
            if (!was.isEmpty() && !now.isEmpty() && !was.equals(now)) {
                a.failed("The new board is a different kind from the dead one, so its pins wouldn't match. Use the same kind of board, or set this one up from scratch.");
                return;
            }
            JSONObject other = a.store.groupOf(info.optString("node"));
            if (other != null) { a.failed("This board is in " + other.optString("name") + " already. Wipe it first."); return; }
        }
        a.busy = true;
        a.progressPage(underWay(g0), again ? "Giving it the new keys…" : "Loading the dead board's setup…");
        a.bg.execute(() -> {
            String err = null;
            boolean seqs = false, cards = false, codes = false;
            Set<String> left = null;
            boolean ghosted = false;
            try {
                JSONObject g = group(), rec = Store.boardIn(g, d), conf = rec.getJSONObject("conf");
                JSONObject gh = conf.optJSONObject("ghost");
                boolean ghost = gh != null && (gh.optJSONArray("outs") != null && gh.optJSONArray("outs").length() > 0
                        || gh.optJSONArray("ins") != null && gh.optJSONArray("ins").length() > 0);
                seqs = ghost || conf.optBoolean("pair_lock") || conf.optJSONArray("inputs") != null && conf.optJSONArray("inputs").length() > 0;
                ghosted = ghost;
                cards = conf.optBoolean("had_cards");
                codes = conf.optBoolean("had_codes");
                if (!again) {
                    JSONObject c = new JSONObject(conf.toString());
                    c.remove("had_cards");
                    c.remove("had_codes");
                    c.put("group", g.getString("id")).put("key", a.store.key(g));
                    c.put("channel", g.optInt("channel", 1)).put("encrypt", g.optBoolean("encrypt", true));
                    if (cards) c.put("cards", Store.cardUids(a.store.cards(gid)));
                    JSONObject r = a.node.send(new JSONObject().put("cmd", "config").put("config", c), 5000);
                    if (r == null) throw new Exception("The board didn't answer.");
                    if (!r.optBoolean("ok")) throw new Exception(r.optString("error", "The board refused the setup."));
                }
                JSONObject sec = a.store.sec(g);
                JSONObject k = Keys.forBoard(sec, g, d, Keys.listens(g, d), false);
                a.store.putSec(gid, sec);
                JSONObject r = a.node.send(new JSONObject().put("cmd", "keys").put("keys", k).put("as", d).put("ctr_from", Keys.counterFrom(g)), 5000);
                if (r == null) throw new Exception("The board didn't answer when given its keys.");
                if (!r.optBoolean("ok")) throw new Exception(r.optString("error", "The board refused its keys."));
                g = group();
                rec = Store.boardIn(g, d);
                rec.put("keys", true).put("replaced", System.currentTimeMillis()).put("mac", info.optString("mac_node")).put("fw", info.optString("fw"));
                a.store.putBoard(gid, rec);
                g = group();
                JSONObject sw = g.getJSONObject("swap");
                sw.put("loaded", true);
                left = Keys.pending(g, d);
                if (left.isEmpty()) g.remove("swap");
                a.store.putGroup(g);
                a.backupSoon();
                JSONObject inf = a.node.info(3);
                if (inf != null) a.info = inf;
            } catch (Exception e) { err = e.getMessage(); }
            final String fe = err;
            final boolean fs = seqs, fg = ghosted, fc = cards, fk = codes;
            final Set<String> fl = left;
            a.runOnUiThread(() -> {
                a.busy = false;
                if (fe != null) { steps(); a.failed("Not done: " + fe); return; }
                done(d, fl, fs, fg, fc, fk);
            });
        });
    }

    private void done(String d, Set<String> left, boolean seqs, boolean ghost, boolean cards, boolean codes) {
        JSONObject g = group();
        a.page.removeAllViews();
        a.title(left.isEmpty() ? "Board replaced" : "New board loaded");
        if (!left.isEmpty()) {
            List<String> n = new ArrayList<>();
            for (String s : left) n.add(nameOf(g, s));
            a.text(a.page, "Still to visit: " + String.join(", ", n) + ". They still listen to the old board and can't talk to the new one yet. "
                    + "Visit each, then plug the new board in again to give it their keys.", 14, false).setTextColor(MainActivity.AMBER_TEXT);
        } else {
            a.text(a.page, "The new board has taken over " + nameOf(g, d) + "'s setup and pairing. If the old board comes back, the others ignore it.", 14, false);
        }
        if (seqs) a.text(a.page, "Its switch sequences don't come across: record them again on the new board, on its Security page."
                + (ghost ? " Until you do, " + ComboPage.ghostName(vehicle(g)) + " is off: nothing is locked." : ""), 14, false);
        if (codes) a.text(a.page, "Keypad codes don't come across: enter them again on the new board.", 14, false);
        if (cards) a.text(a.page, "Access cards were loaded from this phone's list for the job.", 14, false).setTextColor(Cine.DIM);
        a.mainButton(a.page, left.isEmpty() ? "Done" : "Carry on", v -> { if (left.isEmpty()) leave(a::boardPage); else steps(); });
    }
}
