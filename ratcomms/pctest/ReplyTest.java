package app.ratcomms;

public class ReplyTest {
    public static void main(String[] args) {
        assert Reply.json("@{\"ok\":true}", false).equals("{\"ok\":true}");
        assert Reply.json("[332562][E][Preferences.cpp:503] getBytesLength(): nvs_get_blob @{\"ok\":true,\"node\":\"1b3fb7e4\"}", false)
                .equals("{\"ok\":true,\"node\":\"1b3fb7e4\"}") : "the chip's own message ran into the answer";
        assert Reply.json("# Board 1b3fbe1c answered", false) == null && Reply.json("", false) == null;
        assert Reply.json("{\"ok\":true}", false) == null : "over USB an answer has its @";
        assert Reply.json("{\"ok\":true}", true).equals("{\"ok\":true}") && Reply.json("@{\"ok\":true}", true).equals("{\"ok\":true}");
        assert Reply.json("{\"a\":\"@{\"}", true).equals("{\"a\":\"@{\"}");
        assert Reply.spot("2nd TX", "TX").equals("2nd") && Reply.spot("Back door", "TX").equals("Back door") && Reply.spot("tx", "TX").equals("tx");
        System.out.println("ReplyTest ok");
    }
}
