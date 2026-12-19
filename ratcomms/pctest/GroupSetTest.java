package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

/** Group settings: the missing partner alert's default, words and the boards still to update. */
public class GroupSetTest {
    public static void main(String[] args) throws Exception {
        JSONObject gate = new JSONObject().put("boards", new JSONArray()
                .put(new JSONObject().put("node", "aa").put("name", "Gate TX").put("fw", "ratcomms 0.29.0").put("setup", new JSONObject().put("type", "gate")))
                .put(new JSONObject().put("node", "bb").put("name", "Gate RX").put("fw", "ratcomms 0.28.1").put("setup", new JSONObject().put("type", "gate")))
                .put(new JSONObject().put("node", "cc").put("name", "Shed RX").put("setup", new JSONObject().put("type", "gate"))));
        assert GroupSet.missing(gate) == 15 && !GroupSet.missingSet(gate) : "on by default, 15 minutes";
        assert GroupSet.stillToUpdate(gate).isEmpty() : "nothing to visit until it's changed";
        JSONObject car = new JSONObject().put("boards", new JSONArray().put(new JSONObject().put("setup", new JSONObject().put("type", "car"))));
        assert GroupSet.missing(car) == 0 : "off on vehicles";
        JSONObject oldBike = new JSONObject().put("boards", new JSONArray().put(new JSONObject().put("role", "Vehicle")));
        assert GroupSet.vehicle(oldBike);
        GroupSet.setMissing(car, 30);
        assert GroupSet.missing(car) == 30 : "a vehicle can have it turned on";
        GroupSet.setMissing(gate, 60);
        assert GroupSet.stillToUpdate(gate).toString().equals("[Gate TX, Shed RX]") : GroupSet.stillToUpdate(gate);
        assert GroupSet.tooOld(gate, Fw.MISSING).toString().equals("[Gate RX]");
        gate.getJSONArray("boards").getJSONObject(0).put("missing_applied", 60);
        assert GroupSet.stillToUpdate(gate).toString().equals("[Shed RX]");
        try { GroupSet.setMissing(gate, 121); assert false; } catch (IllegalArgumentException expected) {}
        assert GroupSet.missingWords(0).equals("Off");
        assert GroupSet.missingWords(1).equals("After 1 minute");
        assert GroupSet.missingWords(15).equals("After 15 minutes");
        assert GroupSet.missingWords(120).equals("After 2 hours");
        assert GroupSet.duration(65 * 60000L + 30000).equals("1 hour 5 minutes");
        assert GroupSet.missingLine("Gate RX", 22 * 60000L + 5000, true).equals("Gate RX hasn't come back since the power cut, 22 minutes");
        assert GroupSet.missingLine("Gate RX", 22 * 60000L, false).equals("Gate RX went quiet 22 minutes ago and hasn't come back");
        assert Fw.missing("missing", "ratcomms 0.28.1") != null && Fw.missing("missing", "ratcomms 0.29.0") == null;
        // long range mode: off until set, blocked on vehicles and LoRa-only groups, every board's firmware checked first
        assert !GroupSet.lr(gate) && GroupSet.lrStillToUpdate(gate).isEmpty();
        assert GroupSet.lrNotHere(gate) == null && GroupSet.lrNotHere(car) != null;
        assert GroupSet.lrNotHere(new JSONObject().put("link", "lora")) != null;
        assert GroupSet.lrNotReady(gate).toString().equals("[Gate TX (firmware 0.29.0), Gate RX (firmware 0.28.1), Shed RX (firmware not checked yet: open its page)]") : GroupSet.lrNotReady(gate);
        JSONArray bs = gate.getJSONArray("boards");
        for (int i = 0; i < 3; i++) bs.getJSONObject(i).put("fw", "ratcomms 0.31.0");
        assert GroupSet.lrNotReady(gate).isEmpty();
        GroupSet.setLr(gate, true);
        assert GroupSet.lrStillToUpdate(gate).size() == 3;
        bs.getJSONObject(1).put("lr_applied", true);
        bs.getJSONObject(2).put("lr_applied", false);
        assert GroupSet.lrStillToUpdate(gate).toString().equals("[Gate TX, Shed RX]");
        assert GroupSet.lrBlockedWords("brake input").equals("it sends the brake");
        System.out.println("GroupSetTest ok");
    }
}
