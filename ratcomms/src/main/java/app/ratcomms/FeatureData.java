package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The feature map's logic, with no Android in it (tested on the PC in pctest).
 * The list comes from docs/spec/features.json, copied into the app when it's built.
 * The user's own marks (Works, Didn't work) live on the phone and win over the list's status,
 * unless the feature has changed since: then it shows as "changed" (amber).
 */
final class FeatureData {
    static final String TESTED = "tested", BUILT = "built", FAILED = "failed", PLANNED = "planned", IDEA = "idea",
            CHANGED = "changed";

    static final class Feature {
        String id, group, name, what, where, product, side, changed, status, testedAt, page;
        boolean safety;
        final List<String> test = new ArrayList<>();

        /** Something you can test now: not planned and not an idea. */
        boolean testable() { return !PLANNED.equals(status) && !IDEA.equals(status); }
    }

    final List<String> groups = new ArrayList<>();
    final List<Feature> features = new ArrayList<>();
    final Map<String, String> statusNames = new LinkedHashMap<>();
    /** The security section (same file), or null. */
    JSONObject security;

    static FeatureData parse(String json) throws Exception {
        JSONObject o = new JSONObject(json);
        FeatureData d = new FeatureData();
        JSONArray g = o.getJSONArray("groups");
        for (int i = 0; i < g.length(); i++) d.groups.add(g.optString(i));
        JSONObject sn = o.optJSONObject("statuses");
        if (sn != null) for (java.util.Iterator<String> it = sn.keys(); it.hasNext(); ) { String k = it.next(); d.statusNames.put(k, sn.optString(k)); }
        JSONArray fs = o.getJSONArray("features");
        for (int i = 0; i < fs.length(); i++) {
            JSONObject x = fs.getJSONObject(i);
            Feature f = new Feature();
            f.id = x.optString("id");
            f.group = x.optString("group");
            f.name = x.optString("name");
            f.what = x.optString("what");
            f.where = x.optString("where");
            f.product = x.optString("product", "both");
            f.side = x.optString("side", "both");
            f.changed = x.optString("changed");
            f.status = x.optString("status", BUILT);
            f.testedAt = x.optString("tested_at");
            f.page = x.optString("page", "none");
            f.safety = x.optBoolean("safety", false);
            JSONArray t = x.optJSONArray("test");
            if (t != null) for (int k = 0; k < t.length(); k++) f.test.add(t.optString(k));
            d.features.add(f);
        }
        d.security = o.optJSONObject("security");
        return d;
    }

    Feature get(String id) {
        for (Feature f : features) if (f.id.equals(id)) return f;
        return null;
    }

    /**
     * What a feature shows as. marks: the user's own marks on this phone, by feature id
     * ({"mark": "works" | "failed" | "untested", "changed": the feature's version when marked, ...}).
     */
    static String shown(Feature f, JSONObject mark) {
        if (!f.testable()) return f.status;
        if (mark != null) {
            String m = mark.optString("mark");
            if (m.equals("untested")) return BUILT;
            if (m.equals("works") || m.equals("failed")) {
                if (!mark.optString("changed").equals(f.changed)) return CHANGED;
                return m.equals("works") ? TESTED : FAILED;
            }
        }
        if (TESTED.equals(f.status) || FAILED.equals(f.status)) {
            if (!f.testedAt.isEmpty() && !f.testedAt.equals(f.changed)) return CHANGED;
        }
        return f.status;
    }

    String shown(Feature f, Map<String, JSONObject> marks) { return shown(f, marks.get(f.id)); }

    /** How many testable features there are, and how many show as tested. */
    int[] progress(Map<String, JSONObject> marks) {
        int all = 0, done = 0;
        for (Feature f : features) {
            if (!f.testable()) continue;
            all++;
            if (TESTED.equals(shown(f, marks))) done++;
        }
        return new int[]{done, all};
    }

    /** Counts by shown status, in a fixed order: tested, changed, built, failed, planned, idea. */
    Map<String, Integer> counts(Map<String, JSONObject> marks) {
        Map<String, Integer> c = new LinkedHashMap<>();
        for (String s : new String[]{TESTED, CHANGED, BUILT, FAILED, PLANNED, IDEA}) c.put(s, 0);
        for (Feature f : features) {
            String s = shown(f, marks);
            c.put(s, c.getOrDefault(s, 0) + 1);
        }
        return c;
    }

    /**
     * The next one to test: safety features first, then the rest, in the list's order.
     * Ones that changed since they were tested come before ones never tested. skip: ids to pass over.
     */
    Feature next(Map<String, JSONObject> marks, java.util.Set<String> skip) {
        Feature best = null;
        int bestRank = Integer.MAX_VALUE;
        for (int i = 0; i < features.size(); i++) {
            Feature f = features.get(i);
            if (skip != null && skip.contains(f.id)) continue;
            String s = shown(f, marks);
            if (!s.equals(BUILT) && !s.equals(CHANGED)) continue;
            int rank = (f.safety ? 0 : 2) + (s.equals(CHANGED) ? 0 : 1);
            if (rank < bestRank) { best = f; bestRank = rank; }
        }
        return best;
    }

    /** Matches the search box: name, what it does, where it is, or its group. */
    static boolean matches(Feature f, String q) {
        if (q == null || q.trim().isEmpty()) return true;
        String s = (f.name + " " + f.what + " " + f.where + " " + f.group).toLowerCase(java.util.Locale.ROOT);
        for (String w : q.toLowerCase(java.util.Locale.ROOT).trim().split("\\s+")) if (!s.contains(w)) return false;
        return true;
    }

    /** Text to paste back: every mark made on this phone, plus the totals. */
    String share(Map<String, JSONObject> marks, String app, String today) {
        StringBuilder b = new StringBuilder();
        int[] p = progress(marks);
        b.append(Product.NAME + " feature map results\n");
        b.append("App ").append(app).append(", shared ").append(today).append("\n");
        b.append(p[0]).append(" of ").append(p[1]).append(" tested\n");
        String[][] parts = {{"works", "Works"}, {"failed", "Didn't work"}, {"untested", "Not tested yet"}};
        for (String[] part : parts) {
            StringBuilder s = new StringBuilder();
            for (Feature f : features) {
                JSONObject m = marks.get(f.id);
                if (m == null || !m.optString("mark").equals(part[0])) continue;
                s.append("- ").append(f.name).append(" [").append(f.id).append("]");
                if (!part[0].equals("untested")) {
                    s.append(": ").append(m.optString("date")).append(", app ").append(m.optString("app"))
                            .append(", firmware ").append(m.optString("fw"));
                    if (!m.optString("changed").equals(f.changed)) s.append(" (changed since)");
                }
                String note = m.optString("note").trim();
                if (!note.isEmpty()) s.append("\n  Note: ").append(note.replace("\n", " "));
                s.append("\n");
            }
            if (s.length() > 0) b.append("\n").append(part[1]).append(":\n").append(s);
        }
        return b.toString();
    }

    /** The mark to save when the user taps Works or Didn't work. */
    static JSONObject mark(Feature f, String mark, String note, String date, String app, String fw) throws Exception {
        return new JSONObject().put("mark", mark).put("note", note == null ? "" : note).put("date", date)
                .put("app", app).put("fw", fw).put("changed", f.changed);
    }
}
