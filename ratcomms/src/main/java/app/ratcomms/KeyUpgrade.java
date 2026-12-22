package app.ratcomms;

import android.widget.LinearLayout;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * "Upgrade this board's security" (item 49, wording approved by Nathan 21 Dec 2026): gives every board in the job that
 * still shares the one key its own key, one USB board after another, in a walkthrough that stays open while boards are
 * unplugged and plugged in (a MainActivity.Guide) and only closes on Finish or Back. The work itself is KeySync.move.
 */
final class KeyUpgrade extends LivePage implements MainActivity.Guide {
    private static final int START = 0, WORKING = 1, DONE_ONE = 2, WAITING = 3, PROBLEM = 4, ALL_DONE = 5;

    final String gid;
    private final List<String> todo = new ArrayList<>();      // nodes, in the order they'll be asked for
    private final Set<String> done = new LinkedHashSet<>(), skipped = new LinkedHashSet<>();
    private int total;
    private int step = START;
    private String current = "", note = "", problem = "";

    KeyUpgrade(MainActivity a, String gid) {
        super(a);
        this.gid = gid;
    }

    /** The card's approved words. `left` is how many boards in the job still need it, this one included. */
    static String cardText(int left) {
        return "Each board keeps a digital key inside it that lets it talk to the others. Right now every board in this job has the same key, like "
                + "one key that opens every door in the house. Upgrading gives each pair of boards its own key, so if someone steals the gate board, they "
                + "can't use its key to control the shed. Nothing else changes." + (left > 1 ? " " + left + " boards still to upgrade." : "");
    }

    static final String TITLE = "Upgrade this board's security";

    /** Boards in the job that still need it (their records say they have no key of their own). */
    static List<String> needing(JSONObject g) {
        List<String> l = new ArrayList<>();
        l.addAll(Keys.toUpgrade(g));
        return l;
    }

    /** "Not now" on the card: hidden for this board on this phone until the upgrade is started from its Security tab. */
    static boolean later(MainActivity a, String node) { return a.getSharedPreferences("upgrade_later", 0).getBoolean(node, false); }
    static void setLater(MainActivity a, String node, boolean on) { a.getSharedPreferences("upgrade_later", 0).edit().putBoolean(node, on).apply(); }

    private JSONObject group() { return a.store.group(gid); }

    private String nameOf(String node) {
        JSONObject g = group(), b = g == null ? null : Store.boardIn(g, node);
        String n = b == null ? "" : b.optString("name");
        return n.isEmpty() ? "Board " + node : n;
    }

    private String here() { return a.port != null && a.info != null ? a.info.optString("node") : ""; }

    /** Opens the start screen with every board still to do, the one on the cable first. */
    void begin() {
        JSONObject g = group();
        if (g == null) { a.home(); return; }
        // Opening this page changes nothing: the job only counts as being upgraded once a board is about to get its key (upgrade()).
        todo.clear();
        todo.addAll(needing(group()));
        String h = here();
        if (todo.remove(h)) todo.add(0, h);
        total = todo.size();
        for (String n : todo) setLater(a, n, false);
        step = todo.isEmpty() ? ALL_DONE : START;
        a.guide = this;
        show();
    }

    private int left() { return todo.size(); }

    // ---------- what the phone sees ----------

    @Override public void unplugged() {
        if (step == WORKING) return;   // the cable came out mid-way: the move reports it
        note = "";
        if (step != ALL_DONE && step != START) step = todo.isEmpty() ? ALL_DONE : WAITING;
        show();
    }

    @Override public void arrived() {
        String node = here();
        if (step == ALL_DONE) { show(); return; }
        if (todo.contains(node)) {
            if (!todo.get(0).equals(node)) note = "That's " + nameOf(node) + ". It needs doing too, so we'll do it now.";
            else note = "";
            if (step == START) { show(); return; }   // they tap Start themselves
            upgrade(node);
            return;
        }
        JSONObject g = group();
        if (done.contains(node) || (g != null && Store.boardIn(g, node) != null && Store.boardIn(g, node).optBoolean("keys")))
            note = "That's " + nameOf(node) + ", it's already done." + (todo.isEmpty() ? "" : " Plug in " + nameOf(todo.get(0)) + ".");
        else note = "That board isn't in this job." + (todo.isEmpty() ? "" : " Plug in " + nameOf(todo.get(0)) + ".");
        if (step != START) step = todo.isEmpty() ? ALL_DONE : WAITING;
        show();
    }

    // ---------- the work ----------

    private void upgrade(final String node) {
        current = node;
        step = WORKING;
        a.busy = true;
        a.progressPage("Upgrading", (note.isEmpty() ? "" : note + "\n\n") + "Giving " + nameOf(node) + " its own key… Keep it plugged in.");
        final JSONObject cfg = a.info == null ? null : a.info.optJSONObject("config");
        a.bg.execute(() -> {
            String bad = null;
            try { KeySync.startMove(a.store, gid); } catch (Exception e) { bad = "Couldn't save on this phone: " + e.getMessage(); }
            String err = bad != null ? bad : KeySync.move(a, gid, node, cfg);
            JSONObject inf = null;
            try { inf = a.node == null ? null : a.node.info(3); } catch (Exception ignored) {}
            final JSONObject fi = inf;
            a.runOnUiThread(() -> {
                a.busy = false;
                if (fi != null) a.info = fi;
                note = "";
                if (err != null) {
                    problem = err;
                    step = PROBLEM;
                } else {
                    todo.remove(node);
                    done.add(node);
                    step = todo.isEmpty() ? ALL_DONE : DONE_ONE;
                }
                if (a.port == null && step == DONE_ONE) step = WAITING;
                show();
            });
        });
    }

    // ---------- pages ----------

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        a.title("Upgrade security");
        if (!note.isEmpty() && step != WORKING) a.text(a.page, note, 15, true).setTextColor(MainActivity.AMBER_TEXT);
        switch (step) {
            case START: start(); break;
            case DONE_ONE: doneOne(); break;
            case WAITING: waiting(); break;
            case PROBLEM: problem(); break;
            case ALL_DONE: allDone(); return;
            default: break;
        }
        a.back("Finish", this::finish);
    }

    private void start() {
        List<String> names = new ArrayList<>();
        for (String n : todo) names.add(nameOf(n));
        a.text(a.page, "Let's give each board its own key. You'll plug into each one by USB. " + todo.size() + (todo.size() == 1 ? " board" : " boards")
                + " to do: " + String.join(", ", names) + ".", 15, false);
        a.mainButton(a.page, "Start", v -> {
            note = "";
            String h = here();
            if (todo.contains(h)) upgrade(h);
            else { step = WAITING; show(); }
        });
    }

    private void doneOne() {
        String next = nameOf(todo.get(0));
        a.text(a.page, nameOf(current) + " is done ✓. Unplug it and plug in the next board: " + next + " (" + left() + " left).", 15, false);
        list();
    }

    private void waiting() {
        String next = nameOf(todo.get(0));
        if (a.port != null && here().equals(todo.get(0))) { final String n = todo.get(0); ui.post(() -> upgrade(n)); return; }
        a.text(a.page, "Waiting for " + next + "… Plug in the USB cable.", 15, false);
        list();
    }

    private void problem() {
        a.text(a.page, nameOf(current) + " didn't take its new key. It still works as before. Try again, or skip it for now.", 15, false);
        if (problem != null && !problem.isEmpty()) a.text(a.page, plain(problem), 13, false).setTextColor(Cine.DIM);
        a.mainButton(a.page, "Try again", v -> {
            if (a.port != null && here().equals(current)) upgrade(current);
            else { note = "Plug " + nameOf(current) + " back in to try again."; step = WAITING; todo.remove(current); todo.add(0, current); show(); }
        });
        a.button(a.page, "Skip", v -> {
            todo.remove(current);
            skipped.add(current);
            step = todo.isEmpty() ? ALL_DONE : WAITING;
            note = todo.isEmpty() || a.port == null ? "" : "Unplug it and plug in " + nameOf(todo.get(0)) + ".";
            show();
        });
    }

    private void allDone() {
        int ok = total - skipped.size();
        if (skipped.isEmpty()) {
            a.text(a.page, "All " + total + (total == 1 ? " board has its own key" : " boards have their own keys") + " now. Each board only trusts the boards it talks to.", 15, false);
        } else {
            List<String> names = new ArrayList<>();
            for (String n : skipped) names.add(nameOf(n));
            a.text(a.page, ok + " of " + total + " boards done. " + String.join(", ", names) + (skipped.size() == 1 ? " still uses" : " still use")
                    + " the old shared key. You can finish it later from its Security tab.", 15, false);
        }
        a.mainButton(a.page, "Finish", v -> finish());
    }

    /** Which boards are done and which are still to do. */
    private void list() {
        LinearLayout c = a.card();
        for (String n : done) a.text(c, "✓  " + nameOf(n), 14, false);
        for (String n : skipped) a.text(c, "–  " + nameOf(n) + " (skipped)", 14, false);
        for (String n : todo) a.text(c, "○  " + nameOf(n), 14, false);
    }

    /** The reasons KeySync gives, in the walkthrough's plain words. */
    static String plain(String err) {
        if (err.contains("needs the USB cable")) return "It needs the USB cable: Bluetooth can't give a board a new key.";
        if (err.contains("firmware")) return "Its firmware is too old to keep a key of its own. Update its firmware first, then try again.";
        if (err.contains("didn't answer")) return "The board didn't answer. Check the cable and try again.";
        if (err.contains("refused")) return "The board said no to the new key.";
        if (err.contains("doesn't have this board")) return "This phone doesn't have this board in the job.";
        return err;
    }

    void finish() {
        a.guide = null;
        stop();
        if (a.port != null && a.info != null) a.boardPage(); else a.home();
    }
}
