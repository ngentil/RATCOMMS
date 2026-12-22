package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The Radio menu's rules and words (firmware 0.34.0): the group's normal wireless channel, changing it or long range
 * mode on every board at once, what a board's Bluetooth shows in a few words, and its LoRa settings. No Android, so
 * the PC tests check it (pctest/RadiosTest).
 */
final class Radios {
    private Radios() {}

    /** Firmware that takes a whole-group change and finds its group on another channel by itself. */
    static final String FW = "0.34.0";
    /** Radios off for a time and LoRa settings for the whole group (item 32). */
    static final String OFF_FW = "0.37.0";
    static final String LORA_NOTE = "Every LoRa board switches together in about 8 seconds. Use a frequency allowed where you are "
            + "(915 to 928 MHz in Australia). A higher spreading factor reaches further but is slower.";

    /** What turning a board's Wi-Fi off means, said before it's done: who can still reach it. */
    static String wifiOffAsk(String name, boolean mine, boolean lora, boolean viaBle, boolean viaUsb) {
        StringBuilder s = new StringBuilder(name + "'s normal wireless (Wi-Fi) shuts down until the time is up. Until then it can only be reached by LoRa, cable, Bluetooth or USB. ");
        if (lora) s.append("It uses LoRa, so its group can still reach it that way. ");
        else s.append("It doesn't use LoRa, so boards that only talk to it by normal wireless lose it until then, and their outputs go to their lost-link setting. ");
        if (mine) s.append(viaUsb ? "You stay connected by USB." : viaBle ? "You stay connected by Bluetooth." : "");
        else s.append("Your phone can still connect to it by Bluetooth while its Bluetooth is open.");
        return s.toString().trim();
    }

    /** Bluetooth power, set from here on any board of the group (item 51). */
    static final String POWER_FW = "0.47.0";
    static final String[] POWERS = {"default", "low", "normal", "high"};

    static String powerName(String level) {
        switch (level) {
            case "low": return "Low";
            case "normal": return "Normal";
            case "high": return "High";
            default: return "Default";
        }
    }

    /** What each choice means, in small print under it. */
    static String powerSmall(String level) {
        switch (level) {
            case "low": return "Less range, a little less power used. 0 dBm";
            case "normal": return "The middle. +9 dBm";
            case "high": return "The most range. +18 dBm. Needs a good power supply";
            default: return "The chip's own setting, as boards have always run. +9 dBm on today's boards";
        }
    }

    /** Firmware an RX needs to take an update from its TX over normal wireless (item 50). */
    static final String RX_UPDATE_FW = "0.38.0";

    /** Why an RX can't be updated through its TX (null = it can): plain words, each ending in what to do instead. */
    static String rxUpdateWhy(String link, boolean btLink, Boards.Board bd, String fw) {
        if ("lora".equals(link)) return "On LoRa, which is too slow for this: USB only";
        if ("cable".equals(link)) return "On the cable only: USB only";
        if ("bt".equals(link) || btLink) return "On the Bluetooth link: USB only";
        if (bd == null) return "This app doesn't know its board type: USB only";
        if (bd.flashSize <= 4 * 1024 * 1024) return "One firmware slot: USB only";
        if (Fw.parse(fw) != null && Fw.compare(fw, RX_UPDATE_FW) < 0) return "Needs firmware " + RX_UPDATE_FW + " or newer by USB first";
        return null;
    }

    /** null when fine, or what's wrong with the LoRa numbers typed. */
    static String loraProblem(String f, String sf, String p) {
        try {
            double mhz = Double.parseDouble(f.trim());
            int s = Integer.parseInt(sf.trim()), dbm = Integer.parseInt(p.trim());
            if (mhz < 137 || mhz > 1020) return "LoRa frequency must be 137 to 1020 MHz.";
            if (s < 7 || s > 12) return "Spreading factor must be 7 to 12.";
            if (dbm < -9 || dbm > 22 || dbm == 0) return "Power must be -9 to 22 dBm (not 0).";
            return null;
        } catch (Exception e) { return "Check the numbers."; }
    }

    static String oldLoraWords(JSONArray old, Map<String, String> names) {
        List<String> l = new ArrayList<>();
        for (int i = 0; old != null && i < old.length(); i++) {
            String n = old.optString(i).toLowerCase(Locale.ROOT);
            l.add(names.containsKey(n) ? names.get(n) : n);
        }
        return "Update the firmware on " + String.join(", ", l) + " to " + OFF_FW + " or newer first. Older firmware can't follow a LoRa change, "
                + "so it would lose the group.";
    }
    static final int CHANNEL_MAX = 13;   // Australia and Europe: 1-13

    /** The group's normal wireless channel (every group so far started on 1). */
    static int channel(JSONObject g) {
        int c = g == null ? 1 : g.optInt("channel", 1);
        return c < 1 || c > CHANNEL_MAX ? 1 : c;
    }

    static void setChannel(JSONObject g, int c) throws Exception {
        if (c < 1 || c > CHANNEL_MAX) throw new IllegalArgumentException("channel 1-" + CHANNEL_MAX);
        g.put("channel", c);
    }

    /**
     * Boards that would be left behind by a channel change: older firmware (or not checked yet) can't follow it and
     * can't look for the group afterwards. The connected board is checked by the board itself too.
     */
    static List<String> notReady(JSONObject g) {
        List<String> out = new ArrayList<>();
        JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            if (b == null) continue;
            String fw = b.optString("fw"), name = b.optString("name", b.optString("node"));
            if (fw.isEmpty()) out.add(name + " (firmware not checked yet: open its page)");
            else if (Fw.parse(fw) != null && Fw.compare(fw, FW) < 0) out.add(name + " (firmware " + fw.replace("ratcomms ", "") + ")");
        }
        return out;
    }

    /** The board's own "older firmware on another board" answer, with names where the phone knows them. */
    static String oldWords(JSONArray old, Map<String, String> names) {
        List<String> l = new ArrayList<>();
        for (int i = 0; old != null && i < old.length(); i++) {
            String n = old.optString(i), nm = names == null ? null : names.get(n.toLowerCase(Locale.ROOT));
            l.add(nm != null ? nm : "Board " + n);
        }
        return "Update the firmware on " + String.join(", ", l) + " to " + FW + " or newer first. Older firmware can't follow a channel change, "
                + "so it would be left on the old channel.";
    }

    /** What a channel change does, for the "Are you sure?". */
    static String channelAsk(String group, int from, int to) {
        return "Every board in " + group + " moves from channel " + from + " to " + to + " together, about 8 seconds after you tap Move. "
                + "A board that's off or out of range right now finds the group by itself, about a minute after it hears nobody. "
                + "Switches keep working, with a short pause while they move.";
    }

    /** One line per board after a change: who has it, and what happens to the others. Null name = the board's own id. */
    static List<String> after(JSONObject stat, Map<String, String> names) {
        List<String> out = new ArrayList<>();
        String state = stat == null ? "" : stat.optString("state");
        JSONArray bs = stat == null ? null : stat.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            String n = b.optString("node"), nm = names == null ? null : names.get(n.toLowerCase(Locale.ROOT));
            if (nm == null) nm = "Board " + n;
            if (b.optBoolean("ok")) out.add(nm + ": has it" + (state.equals("switched") ? ", switched" : ""));
            else if (state.equals("asking")) out.add(nm + ": asking…");
            else if (state.equals("switched")) out.add(nm + ": didn't answer. It finds the group by itself once it hears nobody");
            else out.add(nm + ": didn't answer");
        }
        return out;
    }

    /** The headline once it's over. */
    static String result(JSONObject stat, String what) {
        String state = stat == null ? "" : stat.optString("state");
        if (state.equals("switched")) return "Done: " + what + ".";
        if (state.equals("cancelled")) return "No other board answered, so nothing changed. Check they're switched on and in range, then try again.";
        return null;
    }

    /** A few words for a board's row on the board page: its Bluetooth right now. Empty when its firmware doesn't say. */
    static String bleShort(int ble, boolean airKnown, boolean air, boolean fault, long leftMs) {
        int st = BleState.show(ble, airKnown, air);
        if (st == BleState.UNKNOWN) return "";
        if (fault) return "Bluetooth fault";
        if (st == BleState.FAULT) return "Bluetooth starting";
        if (ble == BleState.OPEN) return "Bluetooth on";
        if (ble == 0) return "Bluetooth off";
        if (leftMs <= 0) return "Bluetooth closing";
        long s = (leftMs + 999) / 1000;
        return "Bluetooth " + (s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60));
    }

    /** Does this board use LoRa? Its setup record says for an RX; a TX sends on the group's link. */
    static boolean usesLora(JSONObject g, JSONObject board) {
        String gl = g == null ? "espnow" : g.optString("link", "espnow");
        JSONObject st = board == null ? null : board.optJSONObject("setup");
        if (st != null && "rx".equals(st.optString("side"))) return "lora".equals(st.optString("link"));
        return gl.equals("lora") || gl.equals("both");
    }

    /** "917.0 MHz, spreading factor 9, 14 dBm" from a group's or board's "lora" settings. */
    static String loraWords(JSONObject lora) {
        if (lora == null) return "Not known on this phone";
        return String.format(Locale.ROOT, "%.1f MHz, spreading factor %d, %d dBm", lora.optDouble("freq", 917.0), lora.optInt("sf", 9), lora.optInt("power", 14));
    }
}
