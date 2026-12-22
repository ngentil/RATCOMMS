package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

public class OutWordsTest {
    public static void main(String[] args) throws Exception {
        JSONObject tx = new JSONObject().put("node", "0000000a").put("name", "Back door TX").put("inputs",
                new JSONArray().put(new JSONObject().put("ch", 1).put("name", "Open button")).put(new JSONObject().put("ch", 2)));
        JSONObject g = new JSONObject().put("boards", new JSONArray().put(tx));
        JSONObject s = new JSONObject("{\"outputs\":[{\"ch\":1,\"on\":true,\"n\":4,\"ago\":900,\"by\":\"input\",\"node\":\"0000000a\",\"in\":1},"
                + "{\"ch\":2,\"on\":false},{\"ch\":3,\"on\":true,\"n\":1,\"by\":\"app\"}]}");
        JSONObject o = OutWords.find(s, 1);
        assert OutWords.line(o, g, "9:28 pm").equals("Last on: Open button (Back door TX), 9:28 pm\nSwitched on 4 times since power-up") : OutWords.line(o, g, "9:28 pm");
        assert OutWords.by(o, null).equals("Input 1 (board 0000000a)") : "a board this phone doesn't know";
        assert OutWords.by(new JSONObject(o.toString()).put("in", 2), g).equals("Input 2 (Back door TX)") : "no name";
        assert OutWords.line(OutWords.find(s, 2), g, "").equals("Not switched since power-up");
        assert OutWords.line(OutWords.find(s, 3), g, "9 pm").startsWith("Last on: Tapped in the app, 9 pm\nSwitched on once");
        assert OutWords.line(new JSONObject().put("n", 2), g, "9 pm").startsWith("Last on: 9 pm\n") : "the board doesn't know why";
        assert OutWords.find(s, 9) == null && OutWords.find(null, 1) == null;
        System.out.println("OutWordsTest ok");
    }
}
