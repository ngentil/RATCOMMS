package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * What's inside the encrypted backup, and reading older ones. Plain Java (no Android), tested on the PC.
 *
 * Version 1: {"v":1, "groups":[...]} with each group's shared key in the clear.
 * Version 2 (separate keys): the same, plus "secrets": {group id: that group's separate keys (see Keys)}. They sit
 * beside the groups, not in them, so an older app that restores a version 2 backup never stores them unsealed.
 */
final class BackupFormat {
    static final int VERSION = 2;

    private BackupFormat() {}

    static JSONObject make(JSONArray groups, JSONObject secrets, long saved) throws Exception {
        return new JSONObject().put("v", VERSION).put("app", "Ratcomms").put("saved", saved)
                .put("groups", groups).put("secrets", secrets == null ? new JSONObject() : secrets);
    }

    /** Any backup this app or an older one made, as {"groups":[...], "secrets":{...}}. */
    static JSONObject read(JSONObject plain) throws Exception {
        int v = plain.optInt("v", 1);
        if (v > VERSION) throw new Exception("This backup was made by a newer version of the app. Update the app to restore it.");
        JSONArray groups = plain.getJSONArray("groups");
        JSONObject secrets = v >= 2 && plain.optJSONObject("secrets") != null ? plain.getJSONObject("secrets") : new JSONObject();
        // Version 1: every group uses the shared group key only, so it's restored as it was (not moved yet).
        for (int i = 0; i < groups.length(); i++) {
            JSONObject g = groups.getJSONObject(i);
            g.remove("sec");   // never in a group itself
            if (v < 2) { g.remove("sep"); g.remove("moving"); g.remove("swap"); }
        }
        return new JSONObject().put("groups", groups).put("secrets", secrets);
    }
}
