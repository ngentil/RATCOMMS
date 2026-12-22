package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class ChannelPickTest {
    static JSONObject board(String node, String state, int... busy) throws Exception {
        JSONObject b = new JSONObject().put("node", node).put("state", state);
        if (busy.length > 0) {
            JSONArray l = new JSONArray(), n = new JSONArray();
            for (int x : busy) { l.put(x); n.put(x / 10); }
            b.put("busy", l).put("nets", n);
        }
        return b;
    }

    static JSONObject stat(JSONObject... bs) throws Exception {
        JSONArray l = new JSONArray();
        for (JSONObject b : bs) l.put(b);
        return new JSONObject().put("state", "done").put("channel", 1).put("boards", l);
    }

    public static void main(String[] args) throws Exception {
        // The quietest here is busy at the far end: the pick has to be good at both.
        JSONObject s = stat(board("aa", "done", 60, 50, 40, 30, 20, 2, 5, 9, 12, 20, 30, 20, 10), board("bb", "done", 30, 30, 30, 20, 40, 80, 70, 50, 30, 20, 30, 20, 12));
        int[] w = ChannelPick.worst(s);
        assert w[5] == 80 && w[12] == 12 && w[0] == 60;
        assert ChannelPick.best(w, 1) == 13 && ChannelPick.suggest(w, 1) == 13;
        assert ChannelPick.headline(w, 1).equals("Channel 13 is clearly quieter than channel 1");
        assert ChannelPick.networks(s)[5] == 8;
        // Only a little better: stay.
        assert ChannelPick.suggest(w, 13) == 0 && ChannelPick.headline(w, 13).equals("You're already on a good channel");
        assert ChannelPick.suggest(w, 10) == 0 && ChannelPick.headline(w, 10).contains("only slightly quieter") : ChannelPick.headline(w, 10);
        // All the same: the one it's on.
        int[] flat = new int[13];
        for (int c = 1; c <= 13; c++) assert ChannelPick.best(flat, c) == c && ChannelPick.suggest(flat, c) == 0 : c;
        // A tie elsewhere goes to the one with quieter neighbours.
        int[] tie = {50, 0, 50, 50, 50, 50, 10, 10, 0, 10, 10, 50, 50};
        assert ChannelPick.best(tie, 5) == 9 : ChannelPick.best(tie, 5);
        // Boards left out are named, and don't count.
        Map<String, String> names = new LinkedHashMap<>();
        names.put("aa", "Gate TX"); names.put("bb", "Gate RX"); names.put("cc", "Shed RX"); names.put("dd", "House RX");
        JSONObject p = stat(board("AA", "done", new int[13]), board("bb", "unheard"), board("cc", "stopped"));
        List<String> out = ChannelPick.leftOut(p, names);
        assert out.size() == 3 && out.get(0).startsWith("Gate RX: didn't answer") && out.get(1).startsWith("Shed RX: stopped") && out.get(2).equals("House RX: not heard right now") : out;
        assert ChannelPick.worst(stat(board("aa", "stopped"))) == null && ChannelPick.worst(null) == null;
        assert ChannelPick.worst(stat(board("aa", "done", 1, 2))) == null : "a short answer isn't used";
        assert ChannelPick.progress(stat(board("aa", "done", new int[13]), board("bb", "checking")), names).equals("Gate RX is listening on every channel… (board 2 of 2)");
        System.out.println("ChannelPick ok");
    }
}
