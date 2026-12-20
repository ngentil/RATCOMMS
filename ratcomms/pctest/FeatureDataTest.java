package app.ratcomms;

import org.json.JSONObject;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

/** The feature map's logic, against the real docs/spec/features.json. */
public class FeatureDataTest {
    public static void main(String[] args) throws Exception {
        String json = new String(Files.readAllBytes(Paths.get("../../docs/spec/features.json")), "UTF-8");
        FeatureData d = FeatureData.parse(json);
        assert d.features.size() > 50 : "too few features";
        HashSet<String> ids = new HashSet<>();
        for (FeatureData.Feature f : d.features) {
            assert ids.add(f.id) : "same id twice: " + f.id;
            assert d.groups.contains(f.group) : f.id + " has an unknown group " + f.group;
            assert !f.name.isEmpty() && !f.what.isEmpty() : f.id + " needs a name and a sentence";
            assert f.test.size() >= 1 && f.test.size() <= 3 : f.id + " needs 1 to 3 test steps";
            assert f.status.matches("tested|built|failed|planned|idea") : f.id + " status " + f.status;
            assert f.product.matches("ratcomms|ratwire|both") : f.id + " product";
            assert f.side.matches("tx|rx|both") : f.id + " side";
            assert f.page.matches("none|home|groups|board|linktest|testout|status|stats|lights|security|tools|boardinfo|settings|backup|nearby|radio")
                    : f.id + " page " + f.page;
            if (f.testable()) assert !f.changed.isEmpty() : f.id + " needs the version it last changed in";
            // nothing is marked tested in the file unless the user said so (and then it says when)
            if (f.status.equals("tested")) assert !f.testedAt.isEmpty() : f.id + " tested needs tested_at";
        }
        Map<String, JSONObject> marks = new HashMap<>();
        int[] p = d.progress(marks);
        assert p[1] > 0;

        // Test next: safety first
        FeatureData.Feature n = d.next(marks, null);
        assert n != null && n.safety : "safety first";

        // Works -> tested; changed since -> changed; untested -> built
        FeatureData.Feature f = d.features.get(0);
        marks.put(f.id, FeatureData.mark(f, "works", "", "2026-12-18", "3.189", "0.26.0"));
        assert d.shown(f, marks).equals("tested");
        assert d.progress(marks)[0] == p[0] + 1;
        String was = f.changed;
        f.changed = "9.999";
        assert d.shown(f, marks).equals("changed") : "changed since you tested it";
        f.changed = was;
        marks.put(f.id, FeatureData.mark(f, "failed", "light stayed off", "2026-12-18", "3.189", "no board"));
        assert d.shown(f, marks).equals("failed");
        marks.put(f.id, new JSONObject().put("mark", "untested"));
        assert d.shown(f, marks).equals("built");

        // The file's own tested status, then a change after it
        FeatureData.Feature g = new FeatureData.Feature();
        g.status = "tested"; g.changed = "3.200"; g.testedAt = "3.200";
        assert FeatureData.shown(g, (JSONObject) null).equals("tested");
        g.changed = "3.210";
        assert FeatureData.shown(g, (JSONObject) null).equals("changed");

        // Planned and ideas never count and can't be marked
        for (FeatureData.Feature x : d.features) if (!x.testable()) {
            marks.put(x.id, FeatureData.mark(x, "works", "", "", "", ""));
            assert d.shown(x, marks).equals(x.status);
        }

        // Search
        assert FeatureData.matches(d.get("st-crank-limit"), "crank");
        assert !FeatureData.matches(d.get("st-crank-limit"), "heat map");

        // Share text
        marks.clear();
        FeatureData.Feature h = d.get("st-crank-limit");
        marks.put(h.id, FeatureData.mark(h, "failed", "kept cranking", "2026-12-18", "3.189", "0.26.0"));
        String s = d.share(marks, "3.189", "2026-12-18");
        assert s.contains("Didn't work:") && s.contains("st-crank-limit") && s.contains("kept cranking") : s;
        assert d.next(marks, null) != h : "a failed one isn't next";

        // Test next skips the ones passed over
        HashSet<String> skip = new HashSet<>();
        FeatureData.Feature a1 = d.next(new HashMap<>(), skip);
        skip.add(a1.id);
        assert d.next(new HashMap<>(), skip) != a1;
        // the security section: every row filled in, and only Yes / No / Optional / Planned
        assert d.security != null : "security section missing";
        org.json.JSONArray si = d.security.getJSONArray("items");
        assert si.length() >= 18 : "security list is short";
        HashSet<String> sids = new HashSet<>();
        for (int i = 0; i < si.length(); i++) {
            org.json.JSONObject x = si.getJSONObject(i);
            assert sids.add(x.getString("id")) : "security id twice " + x.getString("id");
            for (String k : new String[]{"ratwire", "low", "adv"})
                assert x.getString(k).matches("Yes|No|Optional|Planned") : x.getString("id") + " " + k;
            for (String k : new String[]{"name", "stops", "not_stops", "default", "where"})
                assert !x.getString(k).trim().isEmpty() : x.getString("id") + " needs " + k;
            // Ratwire never gets Adversarial-only protections
            if (x.getString("id").matches("pin|biometrics|tamper")) assert x.getString("ratwire").equals("No") : x.getString("id");
        }
        System.out.println("FeatureDataTest ok (" + d.features.size() + " features, " + p[1] + " testable)");
    }
}
