package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Vehicle profiles (brand: {@link #BRAND}): a catalogue of optional features for motorbikes, cars and
 * trailers. Ticked features decide which inputs and outputs the board needs and turn into ordinary
 * map entries on the board itself (see the firmware's router: flash, brake, level, gestures, interlocks).
 * Everything runs on one board: its own inputs drive its own outputs.
 */
final class Vehicle {
    /** The name people see for the vehicle side. Change it here only. */
    static final String BRAND = "Ratwire";

    static final int BIKE = 1, CAR = 2, TRAILER = 4, TRUCK = 8;
    static final String[] TYPES = {"Motorcycle", "Car / ute", "Trailer / caravan", "Truck"};
    static final int[] TYPE_BITS = {BIKE, CAR, TRAILER, TRUCK};

    /** An input or output signal some feature needs. */
    static final class Sig {
        final String id, name;
        Sig(String id, String name) { this.id = id; this.name = name; }
    }

    static final Map<String, Sig> IN = new LinkedHashMap<>(), OUT = new LinkedHashMap<>();
    private static void in(String id, String name) { IN.put(id, new Sig(id, name)); }
    private static void out(String id, String name) { OUT.put(id, new Sig(id, name)); }

    static {
        in("ign", "Ignition / key on");
        in("ind_l", "Left indicator");
        in("ind_r", "Right indicator");
        in("hazard", "Hazard button");
        in("beam", "High beam switch");
        in("pass", "Flash-to-pass button");
        in("horn", "Horn button");
        in("brake", "Brake switch (lever / pedal)");
        in("start", "Start button");
        in("kill", "Kill switch (closed = run)");
        in("clutch", "Clutch switch (lever pulled)");
        in("neutral", "Neutral switch");
        in("stand", "Side-stand switch (closed = stand down)");
        in("secret", "Hidden button");
        in("grips", "Heated grips button");
        in("seat", "Heated seat button");
        in("aux", "Aux lights button");
        in("fog", "Fog lights button");
        in("bar", "Light bar button");
        in("reverse", "Reverse gear switch");
        in("door", "Door switch");
        in("lock", "Lock button");
        in("unlock", "Unlock button");
        in("boot", "Boot release button");
        in("win_up", "Window up button");
        in("win_down", "Window down button");
        in("camp", "Camp lights button");
        in("winch_in", "Winch in button");
        in("winch_out", "Winch out button");
        in("comp", "Air compressor button");
        in("diff", "Diff lock button");
        in("t_tail", "Tail lights feed from the car");
        in("t_stop", "Stop lights feed from the car");
        in("t_left", "Left indicator feed from the car");
        in("t_right", "Right indicator feed from the car");
        in("t_rev", "Reverse feed from the car");
        in("breakaway", "Breakaway switch");
        in("beacon", "Beacon switch");
        in("work", "Work lights switch");
        in("air_horn", "Air horn button");
        in("exh_brake", "Exhaust brake switch");
        in("pto", "PTO switch");
        in("hb_bar", "Headboard light bar switch");

        out("ind_l", "Left indicator lamps");
        out("ind_r", "Right indicator lamps");
        out("low", "Headlight (low beam)");
        out("high", "High beam");
        out("drl", "Daytime running lights");
        out("tail", "Tail light");
        out("brake", "Brake light");
        out("horn", "Horn");
        out("starter", "Starter relay");
        out("ignition", "Ignition / main power relay");
        out("immob", "Hidden kill relay (off = cut)");
        out("grips", "Heated grips");
        out("seat", "Heated seat");
        out("usb", "USB / accessory power");
        out("aux", "Aux lights");
        out("fog", "Fog lights");
        out("bar", "Light bar");
        out("rev_light", "Reverse lights");
        out("rev_cam", "Reverse camera power");
        out("interior", "Interior light");
        out("puddle", "Puddle / approach lights");
        out("lock", "Lock actuators");
        out("unlock", "Unlock actuators");
        out("boot", "Boot release");
        out("win_up", "Window motor up");
        out("win_down", "Window motor down");
        out("camp", "Camp lights");
        out("fridge", "Fridge");
        out("inverter", "Inverter / 240 V");
        out("winch_in", "Winch in solenoid");
        out("winch_out", "Winch out solenoid");
        out("comp", "Air compressor");
        out("diff", "Diff lock solenoid");
        out("siren", "Siren");
        out("beacon", "Beacons");
        out("work", "Work lights");
        out("rev_alarm", "Reverse alarm");
        out("air_horn", "Air horn solenoid");
        out("exh_brake", "Exhaust brake solenoid");
        out("pto", "PTO solenoid");
        out("hb_bar", "Headboard light bar");
    }

    /** Settings shared by the features (all have sensible defaults). */
    static final class Settings {
        int flashPerMin = 90;     // indicators: road rules allow 60-120
        int cancelS = 20;         // indicator self-cancel (0 = off)
        boolean stalk;            // indicators on a latching switch/stalk instead of push buttons
        int brakeFlashes = 4;
        int killPresses = 5;
        int levels = 3;           // heater levels
        int courtesyS = 20;
        int followMeS = 30;

        JSONObject json() throws Exception {
            return new JSONObject().put("flash", flashPerMin).put("cancel", cancelS).put("stalk", stalk)
                    .put("brake_flashes", brakeFlashes).put("kill_presses", killPresses).put("levels", levels)
                    .put("courtesy", courtesyS).put("follow_me", followMeS);
        }

        void read(JSONObject o) {
            if (o == null) return;
            flashPerMin = o.optInt("flash", flashPerMin);
            cancelS = o.optInt("cancel", cancelS);
            stalk = o.optBoolean("stalk", stalk);
            brakeFlashes = o.optInt("brake_flashes", brakeFlashes);
            killPresses = o.optInt("kill_presses", killPresses);
            levels = o.optInt("levels", levels);
            courtesyS = o.optInt("courtesy", courtesyS);
            followMeS = o.optInt("follow_me", followMeS);
        }

        int halfMs() { return 30000 / Math.max(30, Math.min(150, flashPerMin)); }
    }

    /** Turns ticked features into map entries for one board. */
    static final class Ctx {
        final String node;
        final Map<String, Integer> inCh, outCh;
        final Set<String> on;
        final Settings s;
        final JSONArray map = new JSONArray();

        Ctx(String node, Map<String, Integer> inCh, Map<String, Integer> outCh, Set<String> on, Settings s) {
            this.node = node; this.inCh = inCh; this.outCh = outCh; this.on = on; this.s = s;
        }

        boolean has(String feature) { return on.contains(feature); }

        JSONObject e(String in, String out, String mode, int ms) {
            JSONObject o = new JSONObject();
            try {
                o.put("src", node).put("in", inCh.get(in)).put("out", outCh.get(out)).put("mode", mode).put("ms", ms).put("invert", false);
            } catch (Exception ignored) {}
            map.put(o);
            return o;
        }

        JSONObject req(JSONObject e, String in, boolean want, boolean any) {
            try {
                JSONArray r = e.optJSONArray("req");
                if (r == null) { r = new JSONArray(); e.put("req", r); }
                JSONObject c = new JSONObject().put("src", node).put("in", inCh.get(in)).put("want", want);
                if (any) c.put("any", true);
                r.put(c);
            } catch (Exception ignored) {}
            return e;
        }

        JSONObject put(JSONObject e, String k, Object v) {
            try { e.put(k, v); } catch (Exception ignored) {}
            return e;
        }
    }

    interface Builder { void build(Ctx c); }

    static final class Feature {
        final String id, group, name, help;
        final int types;
        final String[] ins, outs;
        final Builder b;

        Feature(String id, int types, String group, String name, String help, String[] ins, String[] outs, Builder b) {
            this.id = id; this.types = types; this.group = group; this.name = name; this.help = help;
            this.ins = ins; this.outs = outs; this.b = b;
        }
    }

    private static String[] a(String... s) { return s; }

    static final List<Feature> ALL = new ArrayList<>();
    private static void f(String id, int types, String group, String name, String help, String[] ins, String[] outs, Builder b) {
        ALL.add(new Feature(id, types, group, name, help, ins, outs, b));
    }

    static {
        final int BC = BIKE | CAR | TRUCK, CT = CAR | TRUCK;
        // ---------- lights ----------
        f("indicators", BC, "Lights", "Indicators", "Proper flash rate. Push-button style: press to start, press again (or the other side) to stop, with self-cancel.",
                a("ind_l", "ind_r"), a("ind_l", "ind_r"), c -> {
                    int h = c.s.halfMs();
                    if (c.s.stalk) {
                        c.e("ind_l", "ind_l", "flash_hold", h);
                        c.e("ind_r", "ind_r", "flash_hold", h);
                    } else {
                        JSONObject l = c.e("ind_l", "ind_l", "flash", h), r = c.e("ind_r", "ind_r", "flash", h);
                        c.put(l, "other", c.outCh.get("ind_r"));
                        c.put(r, "other", c.outCh.get("ind_l"));
                        if (c.s.cancelS > 0) { c.put(l, "cancel_ms", c.s.cancelS * 1000); c.put(r, "cancel_ms", c.s.cancelS * 1000); }
                    }
                });
        f("hazards", BC, "Lights", "Hazard lights", "One press: both sides flash together. Press again to stop.",
                a("hazard"), a("ind_l", "ind_r"), c -> {
                    c.e("hazard", "ind_l", "flash", c.s.halfMs());
                    c.e("hazard", "ind_r", "flash", c.s.halfMs());
                });
        f("headlight", BC, "Lights", "Headlight on with ignition", null, a("ign"), a("low"), c -> c.e("ign", "low", "follow", 0));
        f("high_beam", BC, "Lights", "High beam", "On while the high-beam switch is on.", a("beam"), a("high"), c -> c.e("beam", "high", "follow", 0));
        f("pass", BC, "Lights", "Flash-to-pass", "High beam while the button is held.", a("pass"), a("high"), c -> c.e("pass", "high", "follow", 0));
        f("drl", BC, "Lights", "Daytime running lights", null, a("ign"), a("drl"), c -> c.e("ign", "drl", "follow", 0));
        f("tail", BC, "Lights", "Tail light with ignition", null, a("ign"), a("tail"), c -> c.e("ign", "tail", "follow", 0));
        f("brake_light", BC, "Lights", "Brake light", null, a("brake"), a("brake"), c -> {
            if (c.has("brake_flash")) c.put(c.e("brake", "brake", "brake", 60), "count", c.s.brakeFlashes);
            else c.e("brake", "brake", "follow", 0);
        });
        f("brake_flash", BC, "Lights", "Brake light flashes first", "A few quick flashes, then solid while braking. Check it's legal where you ride (often show/off-road only).",
                a("brake"), a("brake"), c -> { if (!c.has("brake_light")) c.put(c.e("brake", "brake", "brake", 60), "count", c.s.brakeFlashes); });
        f("aux", BC, "Lights", "Aux / spot lights", "Press on, press off.", a("aux"), a("aux"), c -> c.e("aux", "aux", "toggle", 0));
        f("fog", CT, "Lights", "Fog lights", null, a("fog"), a("fog"), c -> c.e("fog", "fog", "toggle", 0));
        f("bar", CT, "Lights", "Light bar", null, a("bar"), a("bar"), c -> c.e("bar", "bar", "toggle", 0));
        f("follow_me", BC, "Lights", "Follow-me-home light", "On with the ignition and stays on a while after you switch off.",
                a("ign"), a("puddle"), c -> c.e("ign", "puddle", "delay_off", c.s.followMeS * 1000));
        f("reverse", CT, "Lights", "Reverse lights", null, a("reverse"), a("rev_light"), c -> c.e("reverse", "rev_light", "follow", 0));
        f("rev_cam", CT, "Lights", "Reverse camera on in reverse", null, a("reverse"), a("rev_cam"), c -> c.e("reverse", "rev_cam", "follow", 0));
        f("courtesy", CT, "Lights", "Interior light", "On with the door, fades off a while after it shuts.",
                a("door"), a("interior"), c -> c.e("door", "interior", "delay_off", c.s.courtesyS * 1000));

        // ---------- engine & safety ----------
        f("horn", BC, "Controls", "Horn", null, a("horn"), a("horn"), c -> c.e("horn", "horn", "follow", 0));
        f("ignition", BC, "Controls", "Ignition / main power relay", "Switches the bike's or car's main power with the key (or keyless later).",
                a("ign"), a("ignition"), c -> {
                    JSONObject e = c.e("ign", "ignition", "follow", 0);
                    if (c.has("kill")) c.req(e, "kill", true, false);
                    if (c.has("stand_cut")) { c.req(e, "stand", false, true); c.req(e, "neutral", true, true); }
                });
        f("starter", BC, "Controls", "Push-button start", "Starter runs while the button is held. The board only switches the starter solenoid or relay coil; on a truck, use a starter relay that drives the solenoid.", a("start"), a("starter"), c -> {
            JSONObject e = c.e("start", "starter", "follow", 0);
            if (c.has("kill")) c.req(e, "kill", true, false);
            if (c.has("start_safety")) { c.req(e, "clutch", true, true); c.req(e, "neutral", true, true); }
        });
        f("start_safety", BIKE, "Controls", "Start only with clutch in or in neutral", "Needs push-button start.", a("clutch", "neutral"), a(), c -> {});
        f("kill", BIKE, "Controls", "Kill switch", "Stops the starter and the ignition relay when switched off.", a("kill"), a(), c -> {});
        f("stand_cut", BIKE, "Controls", "Side-stand cut-out", "Ignition relay drops if the stand is down while in gear. Needs the ignition relay.",
                a("stand", "neutral"), a(), c -> {});
        f("immob", BC, "Security", "Hidden kill switch (secret code)", "Press a hidden button a set number of times quickly to arm or disarm. Wire the relay so OFF cuts the fuel pump or ignition: it starts cut after power-up.",
                a("secret"), a("immob"), c -> c.put(c.put(c.e("secret", "immob", "toggle", 0), "gesture", "multi"), "presses", c.s.killPresses));

        // ---------- comfort ----------
        f("grips", BIKE, "Comfort", "Heated grips", "Each press steps up a level, then off.", a("grips"), a("grips"),
                c -> c.put(c.put(c.e("grips", "grips", "level", 0), "gesture", "short"), "count", c.s.levels));
        f("seat", BC, "Comfort", "Heated seat", "Each press steps up a level, then off.", a("seat"), a("seat"),
                c -> c.put(c.put(c.e("seat", "seat", "level", 0), "gesture", "short"), "count", c.s.levels));
        f("usb", BC, "Comfort", "USB / accessory power with ignition", null, a("ign"), a("usb"), c -> c.e("ign", "usb", "follow", 0));

        // ---------- body ----------
        f("locking", CT, "Body", "Central locking", "Short pulses to the lock and unlock actuators.", a("lock", "unlock"), a("lock", "unlock"), c -> {
            c.e("lock", "lock", "pulse", 500);
            c.e("unlock", "unlock", "pulse", 500);
        });
        f("welcome", CAR, "Body", "Welcome lights on unlock", "Puddle lights on for 30 s when you unlock.", a("unlock"), a("puddle"),
                c -> c.e("unlock", "puddle", "pulse", 30000));
        f("boot", CAR, "Body", "Boot release", null, a("boot"), a("boot"), c -> c.e("boot", "boot", "pulse", 800));
        f("windows", CT, "Body", "Power window", "Moves while held; up and down can never run together.", a("win_up", "win_down"), a("win_up", "win_down"), c -> {
            c.req(c.e("win_up", "win_up", "follow", 0), "win_down", false, false);
            c.req(c.e("win_down", "win_down", "follow", 0), "win_up", false, false);
        });

        // ---------- 4WD & camping ----------
        f("camp", CAR | TRAILER, "4WD & camping", "Camp lights", null, a("camp"), a("camp"), c -> c.e("camp", "camp", "toggle", 0));
        f("camp_mode", CAR | TRAILER, "4WD & camping", "Camp mode", "The camp button also switches the fridge and inverter on/off together.",
                a("camp"), a("camp", "fridge", "inverter"), c -> {
                    if (!c.has("camp")) c.e("camp", "camp", "toggle", 0);
                    c.e("camp", "fridge", "toggle", 0);
                    c.e("camp", "inverter", "toggle", 0);
                });
        f("winch", CAR, "4WD & camping", "Winch", "In and out while held; never both at once.", a("winch_in", "winch_out"), a("winch_in", "winch_out"), c -> {
            c.req(c.e("winch_in", "winch_in", "follow", 0), "winch_out", false, false);
            c.req(c.e("winch_out", "winch_out", "follow", 0), "winch_in", false, false);
        });
        f("comp", CAR, "4WD & camping", "Air compressor", null, a("comp"), a("comp"), c -> c.e("comp", "comp", "toggle", 0));
        f("diff", CAR, "4WD & camping", "Diff lock", null, a("diff"), a("diff"), c -> c.e("diff", "diff", "toggle", 0));

        // ---------- trailer ----------
        f("t_lights", TRAILER, "Trailer", "Trailer lights", "Takes the car's light feeds (through a 12 V input converter) and drives the trailer lamps.",
                a("t_tail", "t_stop", "t_left", "t_right"), a("tail", "brake", "ind_l", "ind_r"), c -> {
                    c.e("t_tail", "tail", "follow", 0);
                    c.e("t_stop", "brake", "follow", 0);
                    c.e("t_left", "ind_l", "follow", 0);
                    c.e("t_right", "ind_r", "follow", 0);
                });
        f("t_reverse", TRAILER, "Trailer", "Trailer reverse lights", null, a("t_rev"), a("rev_light"), c -> c.e("t_rev", "rev_light", "follow", 0));
        f("breakaway", TRAILER, "Trailer", "Breakaway alarm", "Siren while the breakaway switch is pulled.", a("breakaway"), a("siren"), c -> c.e("breakaway", "siren", "follow", 0));
        // ---------- truck ----------
        f("beacon", TRUCK, "Truck", "Beacons", "Press on, press off.", a("beacon"), a("beacon"), c -> c.e("beacon", "beacon", "toggle", 0));
        f("work", TRUCK, "Truck", "Work lights", "Press on, press off.", a("work"), a("work"), c -> c.e("work", "work", "toggle", 0));
        f("rev_alarm", TRUCK, "Truck", "Reverse alarm", "Beeps while in reverse.", a("reverse"), a("rev_alarm"), c -> c.e("reverse", "rev_alarm", "follow", 0));
        f("air_horn", TRUCK, "Truck", "Air horn", "Sounds while the button is held.", a("air_horn"), a("air_horn"), c -> c.e("air_horn", "air_horn", "follow", 0));
        f("exh_brake", TRUCK, "Truck", "Exhaust brake", "On while its switch is on.", a("exh_brake"), a("exh_brake"), c -> c.e("exh_brake", "exh_brake", "follow", 0));
        f("pto", TRUCK, "Truck", "PTO", "On while its switch is on.", a("pto"), a("pto"), c -> c.e("pto", "pto", "follow", 0));
        f("hb_bar", TRUCK, "Truck", "Headboard light bar", "Press on, press off.", a("hb_bar"), a("hb_bar"), c -> c.e("hb_bar", "hb_bar", "toggle", 0));
        f("t_interior", TRAILER, "Trailer", "Interior light on the door", null, a("door"), a("interior"), c -> c.e("door", "interior", "delay_off", c.s.courtesyS * 1000));
    }

    // ---------- custom features (made in the wizard, any vehicle type) ----------
    static final String[] CUSTOM_ACTIONS = {"On while the switch is on", "Press on, press off", "On for a set time",
            "Flashes (press on, press off)", "Stays on a while after the switch goes off"};
    static final String[] CUSTOM_MODES = {"follow", "toggle", "pulse", "flash", "delay_off"};

    /** One custom feature: its own switch input and its own output. */
    static final class Custom {
        String name = "";
        int action = 0;     // index into CUSTOM_ACTIONS
        int seconds = 1;    // for timed actions; flash uses tenths: speed 0.4 s
        JSONObject json() throws Exception { return new JSONObject().put("name", name).put("action", action).put("seconds", seconds); }
        static Custom from(JSONObject o) {
            Custom c = new Custom();
            c.name = o.optString("name");
            c.action = Math.max(0, Math.min(CUSTOM_ACTIONS.length - 1, o.optInt("action")));
            c.seconds = Math.max(1, o.optInt("seconds", 1));
            return c;
        }
        int ms() { return action == 3 ? 400 : seconds * 1000; }
        boolean timed() { return action == 2 || action == 4; }
    }

    static final List<Custom> CUSTOM = new ArrayList<>();
    private static final Set<String> customIds = new LinkedHashSet<>();

    /** Replaces the custom features (the wizard calls this). Their ids are custom_N / cin_N / cout_N. */
    static void setCustom(List<Custom> list) {
        for (String id : customIds) { ALL.removeIf(f -> f.id.equals(id)); }
        IN.keySet().removeIf(k -> k.startsWith("cin_"));
        OUT.keySet().removeIf(k -> k.startsWith("cout_"));
        customIds.clear();
        CUSTOM.clear();
        CUSTOM.addAll(list);
        for (int i = 0; i < list.size(); i++) {
            final Custom c = list.get(i);
            final String fid = "custom_" + i, ci = "cin_" + i, co = "cout_" + i;
            String nm = c.name.isEmpty() ? "Custom " + (i + 1) : c.name;
            in(ci, nm + " switch");
            out(co, nm);
            customIds.add(fid);
            ALL.add(new Feature(fid, BIKE | CAR | TRAILER | TRUCK, "Custom", nm, CUSTOM_ACTIONS[c.action], a(ci), a(co),
                    x -> x.e(ci, co, CUSTOM_MODES[c.action], c.ms())));
        }
    }

    static List<Feature> forType(int typeIdx) {
        List<Feature> r = new ArrayList<>();
        for (Feature f : ALL) if ((f.types & TYPE_BITS[typeIdx]) != 0 && !f.id.startsWith("custom_")) r.add(f);
        return r;
    }

    static Feature byId(String id) {
        for (Feature f : ALL) if (f.id.equals(id)) return f;
        return null;
    }

    /** The inputs (or outputs) the ticked features need, in catalogue order. */
    static List<String> needed(Set<String> on, boolean inputs) {
        Set<String> want = new LinkedHashSet<>();
        for (Feature f : ALL) {
            if (!on.contains(f.id)) continue;
            for (String s : inputs ? f.ins : f.outs) want.add(s);
            if (!inputs) continue;
        }
        // features that only add conditions still need the thing they guard
        List<String> order = new ArrayList<>();
        for (String id : (inputs ? IN : OUT).keySet()) if (want.contains(id)) order.add(id);
        return order;
    }

    /** Map entries for the ticked features. inCh / outCh: signal id -> channel (1-16). */
    static JSONArray build(String node, Set<String> on, Settings s, Map<String, Integer> inCh, Map<String, Integer> outCh) {
        Ctx c = new Ctx(node, inCh, outCh, on, s);
        for (Feature f : ALL) if (on.contains(f.id)) f.b.build(c);
        return c.map;
    }

    /** Problems with a selection (empty = fine). */
    static List<String> problems(Set<String> on) {
        List<String> p = new ArrayList<>();
        if (on.contains("start_safety") && !on.contains("starter")) p.add("\"Start only with clutch in or in neutral\" needs Push-button start.");
        if (on.contains("stand_cut") && !on.contains("ignition")) p.add("Side-stand cut-out needs the Ignition / main power relay.");
        if (on.contains("kill") && !on.contains("starter") && !on.contains("ignition")) p.add("The kill switch needs Push-button start or the Ignition relay.");
        if (on.contains("brake_flash") && on.contains("brake_light")) { /* fine: one brake output */ }
        if (needed(on, true).size() > 16) p.add("That needs " + needed(on, true).size() + " inputs; a board takes 16.");
        if (needed(on, false).size() > 16) p.add("That needs " + needed(on, false).size() + " outputs; a board takes 16.");
        return p;
    }
}
