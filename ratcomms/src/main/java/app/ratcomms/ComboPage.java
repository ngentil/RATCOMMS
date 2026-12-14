package app.ratcomms;

import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Switch combos: what a person does on the vehicle's own switches to open the web setup page, open phone
 * pairing, or clear paired phones. Each combo = conditions that hold the whole time ("while") + steps in order.
 * Three rows of each to start; add more up to the number of inputs there are. Sent with {"cmd":"set"}.
 */
final class ComboPage {
    static final String[] NAMES = {"web", "pair", "reset"};
    static final String[] TITLES = {"Open the web setup page", "Open phone pairing (3 minutes)", "Clear paired phones"};
    static final String[] HELP = {
            "Only works when the web setup page is switched on for this board.",
            "For the rider app. A vehicle board needs this before its setup is finished.",
            "Removes every paired phone. Wiring and settings stay as they are."};

    private final MainActivity a;
    /** Inputs a combo can use: "src:ch" -> label. */
    private final List<String> refs = new ArrayList<>(), labels = new ArrayList<>();
    private final Combo[] combos = new Combo[3];

    private static final class Row {
        int ref = -1;          // index into refs, -1 = empty
        boolean want = true;   // conditions: on / off
        int kind = 0;          // steps: 0 = press, 1 = hold
        int num = 1;           // presses, or seconds of hold
    }

    private static final class Combo {
        final List<Row> cond = new ArrayList<>(), step = new ArrayList<>();
    }

    ComboPage(MainActivity a) {
        this.a = a;
        String me = a.info.optString("node");
        JSONObject cfg = a.info.optJSONObject("config");
        addInputs(me, "", cfg == null ? null : cfg.optJSONArray("inputs"));
        // partner boards in the same group (the wiring map must already listen to them)
        JSONObject g = a.store.groupOf(me);
        JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            if (me.equals(b.optString("node"))) continue;
            addInputs(b.optString("node"), b.optString("name", "Board " + b.optString("node")) + ": ", b.optJSONArray("inputs"));
        }
        JSONObject have = cfg == null ? null : cfg.optJSONObject("combos");
        for (int k = 0; k < 3; k++) {
            combos[k] = new Combo();
            JSONObject x = have == null ? null : have.optJSONObject(NAMES[k]);
            JSONArray w = x == null ? null : x.optJSONArray("while"), s = x == null ? null : x.optJSONArray("steps");
            for (int i = 0; w != null && i < w.length(); i++) {
                JSONObject o = w.optJSONObject(i);
                Row r = new Row();
                r.ref = refs.indexOf(o.optString("src", me) + ":" + o.optInt("in"));
                r.want = o.optBoolean("want", true);
                combos[k].cond.add(r);
            }
            for (int i = 0; s != null && i < s.length(); i++) {
                JSONObject o = s.optJSONObject(i);
                Row r = new Row();
                r.ref = refs.indexOf(o.optString("src", me) + ":" + o.optInt("in"));
                if (o.has("presses")) { r.kind = 0; r.num = o.optInt("presses"); }
                else { r.kind = 1; r.num = Math.max(1, o.optInt("hold_ms") / 1000); }
                combos[k].step.add(r);
            }
            while (combos[k].cond.size() < 3) combos[k].cond.add(new Row());
            while (combos[k].step.size() < 3) combos[k].step.add(new Row());
        }
    }

    private void addInputs(String node, String prefix, JSONArray ins) {
        for (int i = 0; ins != null && i < ins.length(); i++) {
            JSONObject x = ins.optJSONObject(i);
            String nm = x.optString("name");
            refs.add(node + ":" + x.optInt("ch"));
            labels.add(prefix + (nm.isEmpty() ? "Input " + x.optInt("ch") : nm));
        }
    }

    /** True if the board already has a pairing combo. */
    static boolean hasPair(JSONObject info) {
        JSONObject cfg = info == null ? null : info.optJSONObject("config");
        JSONObject c = cfg == null ? null : cfg.optJSONObject("combos");
        JSONObject p = c == null ? null : c.optJSONObject("pair");
        JSONArray s = p == null ? null : p.optJSONArray("steps");
        return s != null && s.length() > 0;
    }

    void show() {
        a.stopLive();
        a.page.removeAllViews();
        a.title("Switch combos");
        LinearLayout top = a.card();
        a.text(top, "Each combo is done on the vehicle's own switches. \"While\" holds the whole time (like ignition on); "
                + "steps are done in order: up to 1.5 s between presses and 4 s between steps. Leave a row on \"—\" to skip it. "
                + "There's no built-in combo: build your own.", 13, false).setAlpha(0.75f);
        if (refs.isEmpty()) {
            a.text(top, "This board has no inputs to use. Set it up with some switches first.", 14, true);
            a.button(a.page, "Back", v -> a.boardPage());
            return;
        }
        List<String> opts = new ArrayList<>();
        opts.add("—");
        opts.addAll(labels);
        final List<Runnable> readBack = new ArrayList<>();
        for (int k = 0; k < 3; k++) {
            final Combo cb = combos[k];
            LinearLayout c = a.card();
            a.text(c, TITLES[k], 16, true);
            a.text(c, HELP[k], 12, false).setAlpha(0.65f);
            a.text(c, "While (all of these the whole time)", 13, true);
            for (final Row r : cb.cond) {
                final Spinner in = a.spinner(c, opts, r.ref + 1);
                final Spinner on = a.spinner(c, Arrays.asList("is on", "is off"), r.want ? 0 : 1);
                readBack.add(() -> { r.ref = in.getSelectedItemPosition() - 1; r.want = on.getSelectedItemPosition() == 0; });
            }
            if (cb.cond.size() < refs.size())
                a.button(c, "+ Add a condition", v -> { readAll(readBack); cb.cond.add(new Row()); show(); }).setAlpha(0.7f);
            a.text(c, "Steps (in order)", 13, true);
            for (final Row r : cb.step) {
                final Spinner in = a.spinner(c, opts, r.ref + 1);
                final Spinner kind = a.spinner(c, Arrays.asList("Press it this many times", "Hold it this many seconds"), r.kind);
                final EditText num = a.edit(c, String.valueOf(r.num), "Number");
                num.setInputType(InputType.TYPE_CLASS_NUMBER);
                readBack.add(() -> {
                    r.ref = in.getSelectedItemPosition() - 1;
                    r.kind = kind.getSelectedItemPosition();
                    try { r.num = Integer.parseInt(num.getText().toString().trim()); } catch (Exception e) { r.num = 1; }
                });
            }
            if (cb.step.size() < refs.size())
                a.button(c, "+ Add a step", v -> { readAll(readBack); cb.step.add(new Row()); show(); }).setAlpha(0.7f);
        }
        a.button(a.page, "Save combos", v -> {
            readAll(readBack);
            try {
                JSONObject all = build();
                a.send(new JSONObject().put("cmd", "set").put("combos", all), null);
            } catch (Exception e) { a.toastPage(e.getMessage()); }
        });
        a.button(a.page, "Back", v -> a.boardPage()).setAlpha(0.6f);
    }

    private static void readAll(List<Runnable> rs) { for (Runnable r : rs) r.run(); }

    private JSONObject build() throws Exception {
        JSONObject all = new JSONObject();
        for (int k = 0; k < 3; k++) {
            JSONArray w = new JSONArray(), s = new JSONArray();
            for (Row r : combos[k].cond) {
                if (r.ref < 0) continue;
                String[] p = refs.get(r.ref).split(":");
                w.put(new JSONObject().put("src", p[0]).put("in", Integer.parseInt(p[1])).put("want", r.want));
            }
            for (Row r : combos[k].step) {
                if (r.ref < 0) continue;
                String[] p = refs.get(r.ref).split(":");
                JSONObject o = new JSONObject().put("src", p[0]).put("in", Integer.parseInt(p[1]));
                if (r.kind == 0) {
                    if (r.num < 1 || r.num > 20) throw new Exception(TITLES[k] + ": presses must be 1 to 20.");
                    o.put("presses", r.num);
                } else {
                    if (r.num < 1 || r.num > 60) throw new Exception(TITLES[k] + ": hold must be 1 to 60 seconds.");
                    o.put("hold_ms", r.num * 1000);
                }
                s.put(o);
            }
            if (w.length() > 0 && s.length() == 0) throw new Exception(TITLES[k] + ": add at least one step.");
            if (s.length() > 0) all.put(NAMES[k], new JSONObject().put("while", w).put("steps", s));
        }
        return all;
    }
}
