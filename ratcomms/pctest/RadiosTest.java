package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

/** The Radio menu: the group's channel, who can follow a change, the answers after one, Bluetooth in a few words, LoRa. */
public class RadiosTest {
    public static void main(String[] args) throws Exception {
        JSONObject g = new JSONObject().put("name", "Gate").put("link", "espnow").put("boards", new JSONArray()
                .put(new JSONObject().put("node", "aa11bb22").put("name", "Gate TX").put("fw", "ratcomms 0.34.0").put("setup", new JSONObject().put("side", "tx")))
                .put(new JSONObject().put("node", "cc33dd44").put("name", "Gate RX").put("fw", "ratcomms 0.33.0").put("setup", new JSONObject().put("side", "rx").put("link", "air")))
                .put(new JSONObject().put("node", "ee55ff66").put("name", "Shed RX").put("setup", new JSONObject().put("side", "rx").put("link", "lora"))));
        assert Radios.channel(g) == 1 : "every group so far is on 1";
        Radios.setChannel(g, 6);
        assert Radios.channel(g) == 6;
        try { Radios.setChannel(g, 14); assert false; } catch (IllegalArgumentException expected) {}
        assert Radios.channel(new JSONObject().put("channel", 40)) == 1 : "nonsense reads as 1";
        assert Radios.notReady(g).toString().equals("[Gate RX (firmware 0.33.0), Shed RX (firmware not checked yet: open its page)]") : Radios.notReady(g);

        Map<String, String> names = new HashMap<>();
        names.put("cc33dd44", "Gate RX");
        assert Radios.oldWords(new JSONArray().put("cc33dd44").put("99887766"), names)
                .startsWith("Update the firmware on Gate RX, Board 99887766 to 0.34.0") : Radios.oldWords(new JSONArray().put("cc33dd44"), names);
        assert Radios.channelAsk("Gate", 1, 6).startsWith("Every board in Gate moves from channel 1 to 6 together");

        JSONObject stat = new JSONObject().put("state", "asking").put("boards", new JSONArray()
                .put(new JSONObject().put("node", "CC33DD44").put("ok", true)).put(new JSONObject().put("node", "99887766").put("ok", false)));
        assert Radios.after(stat, names).toString().equals("[Gate RX: has it, Board 99887766: asking…]") : Radios.after(stat, names);
        stat.put("state", "switched");
        assert Radios.after(stat, names).get(1).startsWith("Board 99887766: didn't answer. It finds the group by itself");
        assert Radios.result(stat, "channel 6").equals("Done: channel 6.");
        assert Radios.result(new JSONObject().put("state", "cancelled"), "x").startsWith("No other board answered, so nothing changed");
        assert Radios.result(new JSONObject().put("state", "asking"), "x") == null;

        // Bluetooth in a few words: never "on" from the timer alone when the firmware says it isn't on air
        assert Radios.bleShort(-1, false, false, false, 0).isEmpty();
        assert Radios.bleShort(0, true, false, false, 0).equals("Bluetooth off");
        assert Radios.bleShort(489, true, true, false, 489000).equals("Bluetooth 8:09");
        assert Radios.bleShort(489, true, false, false, 489000).equals("Bluetooth starting");
        assert Radios.bleShort(489, true, false, true, 489000).equals("Bluetooth fault");
        assert Radios.bleShort(BleState.OPEN, true, true, false, 0).equals("Bluetooth on");
        assert Radios.bleShort(3700, false, false, false, 3700000).equals("Bluetooth 1:01:40") : "older firmware: the timer";
        assert Radios.bleShort(5, true, true, false, -10).equals("Bluetooth closing");

        // LoRa: an RX by its own setup, a TX by the group's link
        JSONArray bs = g.getJSONArray("boards");
        assert !Radios.usesLora(g, bs.getJSONObject(0)) && !Radios.usesLora(g, bs.getJSONObject(1)) && Radios.usesLora(g, bs.getJSONObject(2));
        g.put("link", "both");
        assert Radios.usesLora(g, bs.getJSONObject(0)) && !Radios.usesLora(g, bs.getJSONObject(1));
        assert Radios.loraWords(new JSONObject().put("freq", 917.0).put("sf", 10).put("power", 17)).equals("917.0 MHz, spreading factor 10, 17 dBm");
        assert Radios.loraWords(null).startsWith("Not known");
                // Item 32: radios off for a time and LoRa for the whole group.
        assert Radios.loraProblem("917.0", "9", "14") == null;
        assert Radios.loraProblem("2400", "9", "14") != null && Radios.loraProblem("917", "6", "14") != null;
        assert Radios.loraProblem("917", "9", "0") != null && Radios.loraProblem("x", "9", "14") != null;
        String ask = Radios.wifiOffAsk("Gate RX", false, true, true, false);
        assert ask.contains("LoRa, cable, Bluetooth or USB") && ask.contains("still reach it that way") : ask;
        assert Radios.wifiOffAsk("Gate RX", false, false, true, false).contains("lost-link setting");
        assert Radios.wifiOffAsk("Gate RX", true, false, false, true).endsWith("You stay connected by USB.");
        java.util.Map<String, String> nm = new java.util.HashMap<>();
        nm.put("a1b2c3d4", "Shed RX");
        assert Radios.oldLoraWords(new org.json.JSONArray().put("A1B2C3D4"), nm).startsWith("Update the firmware on Shed RX to " + Radios.OFF_FW);
        // Item 50: which RXs the TX can update over normal wireless.
        Boards.Board big = Boards.byId("esp32s3-n16r8"), small = Boards.byId("kincony-a6v3");
        assert Radios.rxUpdateWhy("air", false, big, "0.38.0") == null;
        assert Radios.rxUpdateWhy("both", false, big, "") == null : "firmware not known on this phone: try, the TX says if it doesn't answer";
        assert Radios.rxUpdateWhy("lora", false, big, "0.38.0").contains("USB only");
        assert Radios.rxUpdateWhy("cable", false, big, "0.38.0").contains("USB only");
        assert Radios.rxUpdateWhy("air", true, big, "0.38.0").contains("Bluetooth link");
        assert Radios.rxUpdateWhy("air", false, small, "0.38.0").startsWith("One firmware slot");
        assert Radios.rxUpdateWhy("air", false, big, "0.37.0").contains("0.38.0");
        assert Radios.rxUpdateWhy("air", false, null, "0.38.0") != null;
        for (String l : Radios.POWERS) assert Radios.powerSmall(l).contains("dBm") : l;
        assert Radios.powerName("default").equals("Default") && Radios.powerName("high").equals("High") && Radios.POWERS[0].equals("default");
        assert Fw.missing("ble_power", "0.46.0") != null && Fw.missing("ble_power", "0.47.0") == null;
        System.out.println("Radios ok");
    }
}
