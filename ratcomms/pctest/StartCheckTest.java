package app.ratcomms;

import org.json.JSONObject;

/** Start-up check: the words, and one log entry per power-up. */
public class StartCheckTest {
    public static void main(String[] args) throws Exception {
        assert StartCheck.words(null).equals("Update the firmware");
        assert StartCheck.words(new JSONObject().put("state", "ok").put("us", 85)).equals("Pin 0 rose in 85 µs");
        assert StartCheck.words(new JSONObject().put("state", "slow").put("us", 50000)).equals("Pin 0 was still low after 50.0 ms");
        assert StartCheck.words(new JSONObject().put("state", "held")).startsWith("Not measured: BOOT");
        assert StartCheck.time(1234).equals("1.2 ms");
        JSONObject rec = new JSONObject();
        assert StartCheck.log(rec, new JSONObject().put("state", "ok").put("us", 90).put("boot", 7), "0.30.0", 1);
        assert !StartCheck.log(rec, new JSONObject().put("state", "ok").put("us", 90).put("boot", 7), "0.30.0", 2) : "same power-up: logged once";
        assert StartCheck.log(rec, new JSONObject().put("state", "slow").put("us", 50000).put("boot", 8), "0.30.0", 3);
        assert !StartCheck.log(rec, new JSONObject().put("state", "held").put("boot", 9), "0.30.0", 4) : "no number, nothing to log";
        assert StartCheck.earlier(rec, 9, 5).equals("over 50.0 ms, 90 µs") : StartCheck.earlier(rec, 9, 5);
        assert StartCheck.earlier(rec, 8, 5).equals("90 µs");
        for (int b = 10; b < 60; b++) StartCheck.log(rec, new JSONObject().put("state", "ok").put("us", b).put("boot", b), "0.30.0", b);
        assert rec.getJSONArray("boot0_log").length() == StartCheck.KEEP;
        assert StartCheck.startedBy("crash").equals("crashed and restarted") && StartCheck.startedBy("power").equals("lost power") : "a crash isn't a power cut";
        assert StartCheck.startedBy("").equals("lost power or restarted") && StartCheck.startedBy("unknown").equals("lost power or restarted") : "older firmware can't say";
        assert StartCheck.crashWords(null).isEmpty() && StartCheck.crashWords(new JSONObject("{\"ok\":true,\"saved\":false}")).isEmpty() : "no report";
        assert StartCheck.crashWords(new JSONObject("{\"saved\":true,\"task\":\"loopTask\",\"pc\":\"0x42001234\",\"cause\":28,\"calls\":\"0x42001234\"}")).startsWith("task loopTask, at 0x42001234, cause 28") : "report in words";
        System.out.println("StartCheckTest ok");
    }
}
