package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What a job can have (vehicle, gate, alarm, pump, or blank) and how a setup turns into board settings.
 * TX boards carry inputs only, RX boards outputs only. No Android here, so it can be tested on a PC
 * (firmware/test/e2e).
 */
final class Job {
    private Job() {}

    static final int MAX = 16, MAX_MAPS = 40;

    static final String[] KINDS = {"vehicle", "gate", "alarm", "pump", "own"};
    static final String[] KIND_NAMES = {"Vehicle", "Gate or door", "Alarm", "Pump or generator", "Something else"};
    static final String[] KIND_HELP = {Vehicle.BRAND + ": bikes, utes, trucks and trailers", "Open and close buttons, door release",
            "Sensors, sirens, arm and disarm", "Start, stop, float switch", "Blank: add your own inputs and outputs"};
    /** Vehicle types come after picking "vehicle"; the others are their own type. */
    static final String[] VEHICLES = {"bike", "car", "truck", "trailer", "vown"};
    static final String[] VEHICLE_NAMES = {"Motorcycle", "Car / ute", "Truck", "Trailer / caravan", "Something else"};

    static final String[] TYPES = {"mom", "lat", "tog", "pul"};
    static final String[] TYPE_NAMES = {"Momentary: on only while held", "Latched: switch stays put, output follows it",
            "Toggle: press for on, press again for off", "Pulse: one press runs it for a set time"};

    static final String ARM = "arm";

    /** An input in the catalogue. */
    private static final class I {
        final String name, type; final int sec; final boolean lock, always;
        boolean nc;               // normally closed by default
        int col = -1, rate = -1;  // how the board's light acts it out in tests (-1 = work it out)
        I(String name, String type, int sec, boolean lock, boolean always) { this.name = name; this.type = type; this.sec = sec; this.lock = lock; this.always = always; }
    }

    /** An output in the catalogue. */
    private static final class O {
        final String name, note; final String[] by; final boolean flash, hold, crank, alarm; final int tail;
        int rate = 90, col = -1;  // flashes per minute; test light colour (-1 = work it out)
        O(String name, String[] by, String flags, int tail, String note) {
            this.name = name; this.by = by; this.tail = tail; this.note = note;
            flash = flags.contains("f"); hold = flags.contains("h"); crank = flags.contains("c"); alarm = flags.contains("a");
        }
    }

    private static final Map<String, I> IN = new LinkedHashMap<>();
    private static final Map<String, O> OUT = new LinkedHashMap<>();
    private static final Map<String, String[][]> LISTS = new LinkedHashMap<>();

    private static void in(String id, String name, String type) { IN.put(id, new I(name, type, 5, false, false)); }
    private static void in(String id, String name, String type, int sec, boolean lock, boolean always) { IN.put(id, new I(name, type, sec, lock, always)); }
    private static void out(String id, String name, String by, String flags, int tail, String note) {
        OUT.put(id, new O(name, by.split(","), flags, tail, note));
    }
    private static String[] l(String s) { return s.isEmpty() ? new String[0] : s.split(","); }
    private static void list(String type, String ins, String outs) { LISTS.put(type, new String[][]{l(ins), l(outs)}); }

    /** From the Library: an input anyone can add, with its usual settings. */
    static void libIn(String id, String name, String type, int sec, boolean nc, boolean lock, int col, int rate) {
        I x = new I(name, type, sec, lock, false);
        x.nc = nc; x.col = col; x.rate = rate;
        IN.put(id, x);
    }

    static final String CRANK = "The engine may crank. Check it's in neutral with the handbrake on before you test.";

    /** From the Library: an output anyone can add. rate > 0 = it flashes. crank = a starter, with a starter's rules. */
    static void libOut(String id, String name, int rate, int tail, boolean hold, boolean crank, int col) {
        O x = new O(name, new String[0], (rate > 0 ? "f" : "") + (hold ? "h" : "") + (crank ? "c" : ""), tail, crank ? CRANK : null);
        if (rate > 0) x.rate = rate;
        x.col = col;
        OUT.put(id, x);
    }

    static {
        in("horn", "Horn button", "mom");
        in("indl", "Left indicator button", "tog");
        in("indr", "Right indicator button", "tog");
        in("head", "Headlight switch", "lat");
        in("high", "High beam switch", "lat");
        in("brake", "Brake switch", "mom");
        in("rev", "Reverse gear switch", "lat");
        in("start", "Start button", "mom", 5, true, false);
        in("grips", "Heated grips button", "tog");
        in("bar", "Light bar button", "tog");
        in("beacon", "Beacon switch", "lat");
        in("work", "Work light switch", "lat");
        in("air", "Air horn button", "mom");
        in("tail", "Tail light switch", "lat");
        in("cabin", "Door switch", "lat");
        in("open", "Open button", "pul", 1, false, false);
        in("close", "Close button", "pul", 1, false, false);
        in("exit", "Exit button", "pul", 5, false, false);
        in("light", "Light switch", "lat");
        in("bell", "Bell button", "pul", 2, false, false);
        in("motion", "Motion sensor", "mom");
        in("door", "Door contact", "mom");
        in("window", "Window contact", "mom");
        in("panic", "Panic button", "mom", 5, false, true);
        in("tamper", "Tamper switch", "mom", 5, false, true);
        in(ARM, "Arm key switch", "lat");
        in("gstart", "Start button", "mom", 5, true, false);
        in("gstop", "Stop button", "mom");
        in("pump", "Pump switch", "lat");
        in("float", "Float switch", "lat");
        in("fault", "Fault contact", "lat");
        // A trailer's indicator feeds come from the tow vehicle already flashing: the lights follow them, steady.
        in("tindl", "Left indicator feed", "lat");
        in("tindr", "Right indicator feed", "lat");
        IN.get("tindl").rate = 0;
        IN.get("tindr").rate = 0;
        // Alarm sensors are normally closed, so a cut wire counts as set off.
        for (String id : new String[]{"motion", "door", "window", "tamper"}) IN.get(id).nc = true;

        String crank = CRANK;
        String gate = "The gate may move. Check it's clear before you test.";
        String sensors = "motion,door,window,panic,tamper";
        out("horn", "Horn", "horn", "", 0, null);
        out("indl", "Left indicators", "indl", "f", 0, null);
        out("indr", "Right indicators", "indr", "f", 0, null);
        out("head", "Headlight", "head", "h", 0, null);
        out("high", "High beam", "high", "", 0, null);
        out("brake", "Brake light", "brake", "h", 0, null);   // the link drops while braking: the light stays on
        out("rev", "Reverse lights", "rev", "", 0, null);
        out("start", "Starter relay", "start", "c", 0, crank);
        out("grips", "Heated grips", "grips", "", 0, null);
        out("bar", "Light bar", "bar", "", 0, null);
        out("beacon", "Beacons", "beacon", "h", 0, null);
        out("work", "Work lights", "work", "h", 0, null);
        out("air", "Air horn", "air", "", 0, null);
        out("tail", "Tail lights", "tail", "h", 0, null);
        out("cabin", "Interior light", "cabin", "", 0, null);
        out("gopen", "Gate open relay", "open", "", 0, gate);
        out("gclose", "Gate close relay", "close", "", 0, gate);
        out("lock", "Door lock release", "exit", "", 0, "People must always be able to get out, even if this board fails or loses power.");
        out("glight", "Gate light", "light", "", 0, null);
        out("dbell", "Door bell", "bell", "", 0, null);
        out("siren", "Siren", sensors, "a", 120, null);
        out("strobe", "Strobe light", sensors, "a", 120, null);
        out("slight", "Security light", "motion", "", 60, null);
        out("chime", "Door chime", "door", "", 0, null);
        out("gstart", "Starter relay", "gstart", "c", 0, "The engine may crank. Stand clear before you test.");
        out("gstop", "Engine stop relay", "gstop", "", 0, null);
        out("pumpr", "Pump relay", "pump,float", "", 0, "The pump may run. Check it's safe before you test.");
        out("warn", "Warning light", "fault", "", 0, null);
        out("tindl", "Left indicators", "tindl", "", 0, null);
        out("tindr", "Right indicators", "tindr", "", 0, null);

        String bike = "horn,indl,indr,head,high,brake,start,grips", car = "horn,indl,indr,head,high,brake,rev,start,bar",
                truck = "horn,indl,indr,head,high,brake,rev,start,beacon,work,air", trailer = "tail,tindl,tindr,brake,rev,cabin";
        list("bike", bike, bike);
        list("car", car, car);
        list("truck", truck, truck);
        list("trailer", trailer, trailer);
        list("vown", "", "");
        list("gate", "open,close,exit,light,bell", "gopen,gclose,lock,glight,dbell");
        list("alarm", sensors + "," + ARM, "siren,strobe,slight,chime");
        list("pump", "gstart,gstop,pump,float,fault", "gstart,gstop,pumpr,warn");
        list("own", "", "");
        Library.load();
    }

    static boolean known(String type) { return LISTS.containsKey(type); }
    static boolean vehicle(String type) { return Arrays.asList(VEHICLES).contains(type); }
    static String[] inputs(String type) { return LISTS.get(type)[0]; }
    static String[] outputs(String type) { return LISTS.get(type)[1]; }
    /**
     * How the board's status light acts a thing out while it's tested: {colour, flashes per minute (0 = solid)}.
     * Colours like a dashboard: 0 green (most things), 1 blue (high beam), 2 amber (hazards, beacons, warnings).
     * The catalogue says, else the name does (so "Full beam" or "Hazards" made up by hand still look right).
     */
    // Test light colours (the board's firmware uses the same numbers).
    static final int GREEN = 0, BLUE = 1, AMBER = 2, YELLOW = 3, RED = 4, WHITE = 5;
    static final int[] RGB = {0xFF22C55E, 0xFF3B82F6, 0xFFF59E0B, 0xFFFACC15, 0xFFEF4444, 0xFFF1F5F9};

    static int look(int known, String id, String name) {
        if (known >= 0) return known;
        String n = ((id == null ? "" : id) + " " + (name == null ? "" : name)).toLowerCase();
        if (n.matches(".*(indicator|blinker|turn signal).*") || "indl".equals(id) || "indr".equals(id)) return GREEN;
        if (n.matches(".*(high|full|main)[ -]?beam.*") || n.contains("spot") || n.contains("driving light") || n.contains("light bar")) return BLUE;
        if (n.matches(".*(hazard|beacon|warn|fault|alarm|siren|strobe|panic|tamper|kill|emergency|amber).*")) return AMBER;
        if (n.matches(".*(brake|tail|stop light|rear fog|red ).*") || "brake".equals(id) || "tail".equals(id)) return RED;
        if (n.matches(".*(revers|work light|interior|dome|puddle|number plate|camp|awning|deck|flood|security light|cabin|load light|courtesy).*")
                || "rev".equals(id) || "work".equals(id) || "cabin".equals(id)) return WHITE;
        if (n.matches(".*(headlight|head light|low beam|parking|fog|park light|daytime|drl).*") || "head".equals(id)) return YELLOW;
        return GREEN;
    }

    static int flashRate(int known, String id, String name) {
        if (known >= 0) return known;
        String n = ((id == null ? "" : id) + " " + (name == null ? "" : name)).toLowerCase();
        return id != null && (id.equals("indl") || id.equals("indr")) || n.matches(".*(indicator|blinker|hazard|beacon).*") ? 90 : 0;
    }

    /** {colour, flash rate} for an output under test. */
    static int[] look(Out o) {
        O x = OUT.get(o.id);
        return new int[]{look(x == null ? -1 : x.col, o.id, o.name), o.flash() ? Math.max(30, Math.min(150, o.rate)) : 0};
    }

    /** The "show" part of a live input check: how the board's light acts this input out. */
    static JSONObject show(In i) throws Exception {
        I x = IN.get(i.id);
        int col = look(x == null ? -1 : x.col, i.id, i.name), rate = flashRate(x == null ? -1 : x.rate, i.id, i.name);
        if (rate > 0 && i.rate > 0) rate = Math.max(30, Math.min(150, i.rate));   // the TX's own timing
        return new JSONObject().put("type", i.type).put("ms", (int) Math.round(i.sec * 1000)).put("rate", rate).put("col", col);
    }

    /** One line about a catalogue input's usual settings, for the pick list. */
    static String inSummary(String id) {
        I x = IN.get(id);
        if (x == null) return "";
        String t = x.type.equals("mom") ? "Momentary" : x.type.equals("lat") ? "Switch" : x.type.equals("tog") ? "Press on, press off"
                : "Runs " + secs(x.sec * 1000) + " per press";
        return t + (x.nc ? " · normally closed" : "") + (x.rate > 0 ? " · flashes" : "");
    }

    static String outSummary(String id) {
        O x = OUT.get(id);
        if (x == null) return "";
        String t = x.flash ? "Flashes " + x.rate + " a minute" : "Steady";
        if (x.tail > 0) t += " · keeps going " + secs(x.tail * 1000);
        if (x.hold) t += " · holds if the link drops";
        return t;
    }

    /** A catalogue input's usual switch type, or null for one made up. */
    static String inUsualType(String id) { I x = IN.get(id); return x == null ? null : x.type; }

    /** A switch type in plain words. */
    static String typeWords(String t) {
        return t.equals("lat") ? "stays put" : t.equals("tog") ? "springs back, press on and press off" : t.equals("pul") ? "springs back, each press runs it for a set time"
                : "springs back, on only while held";
    }

    static String inName(String id) { I x = IN.get(id); return x == null ? id : x.name; }
    static String outName(String id) { O x = OUT.get(id); return x == null ? id : x.name; }

    static String typeName(String type) {
        for (int i = 0; i < VEHICLES.length; i++) if (VEHICLES[i].equals(type)) return i == 4 ? "Vehicle" : VEHICLE_NAMES[i];
        for (int i = 0; i < KINDS.length; i++) if (KINDS[i].equals(type)) return i == 4 ? "Custom" : KIND_NAMES[i];
        return type;
    }

    // ================= what's on a board =================

    /** One input on a TX board. */
    static final class In {
        String id, name, type = "mom";
        int ch, pin = -1;
        double sec = 5;                 // pulse length
        boolean nc;                     // normally closed switch: open = on
        boolean always;                 // alarm: works even when disarmed
        double exit = 30, entry = 30;   // arm switch only
        // Timing, set here on the TX and copied to every RX it sets off: flashes per minute for anything that
        // flashes, and (press on / press off inputs) how long before it turns off by itself. -1 = not set
        // (an older setup): the RX's own settings are used.
        int rate = -1, off = -1;
        // Turns its outputs off by itself after this many seconds (0 = never), whatever the switch type. -1 = set up
        // before this existed: only press on / press off inputs on flashing outputs did, after "off".
        int auto = -1;
        int deb = 30;                   // debounce, ms
        boolean down;                   // sensor sends 3.3 V (pull-down, on when high) instead of switching to ground

        /** Flashes per minute (what the TX says, else the usual for this kind of input). */
        int rateOr(int fallback) { return rate > 0 ? rate : fallback; }
        /** The usual rate for this input: 90 for indicators and the like, else 0 (doesn't flash by itself). */
        int usualRate() { I x = IN.get(id); return flashRate(x == null ? -1 : x.rate, id, name); }
        /** Press on / press off inputs turn things off by themselves after this (seconds, 0 = never). */
        int offOr(int fallback) { return off >= 0 ? off : fallback; }
        boolean timed() { return type.equals("tog") || usualRate() > 0; }
        /** Flash timing is only worth asking about on things that flash by themselves (indicators, beacons). */
        boolean flashes() { return usualRate() > 0; }
        /** Seconds before an output it sets off turns off by itself (0 = never). */
        int autoFor(Out o) { return auto >= 0 ? auto : o.flash() && type.equals("tog") ? offOr(o.off) : 0; }
        /** Seconds it turns off after, as the wiring page shows it (older setups: what they did before). */
        int autoShown() { return auto >= 0 ? auto : type.equals("tog") && usualRate() > 0 ? offOr(20) : 0; }
        /** Can turn off by itself: not starters, the arm key or pulse inputs, which stop by themselves. */
        boolean canAuto() { return !lock() && !arm() && !type.equals("pul"); }
        /** Its own debounce can be picked: not starters, brakes or emergency stops, which keep their own. */
        boolean canDeb() { return !lock() && !brake(id, name) && !name.toLowerCase().matches(".*(emergency stop|e-stop|kill switch|panic|remote stop).*"); }
        /** The usual auto-off for a new input: indicators 20 s, heated grips and seats 30 min, interior lights 10 min. */
        static int usualAuto(String id, String name, String type, int usualRate) {
            if (type.equals("pul")) return 0;
            String n = name.toLowerCase();
            if (usualRate > 0 && type.equals("tog") && n.matches(".*(indicator|blinker|turn).*")) return 20;
            if (n.matches(".*(heated grip|heated seat|seat heater|grip heater).*")) return 1800;
            if ("cabin".equals(id) || n.matches(".*(interior|dome|puddle|cabin) light.*")) return 600;
            return 0;
        }

        boolean lock() { I x = IN.get(id); return x != null && x.lock; }
        boolean arm() { return ARM.equals(id); }
        boolean custom() { return !IN.containsKey(id); }
        /** Not one of this job's usual inputs: added from the library or made up. */
        boolean extra() { return custom() || Library.is(id); }

        static In make(String id, String name) {
            In r = new In();
            r.id = id;
            I x = IN.get(id);
            r.name = x == null ? name : x.name;
            if (x != null) { r.type = x.type; r.sec = x.sec; r.always = x.always; r.nc = x.nc; }
            int ur = r.usualRate();
            r.rate = ur > 0 ? ur : -1;   // doesn't flash by itself: an RX output set to flash keeps its own timing
            r.auto = r.lock() || r.arm() ? 0 : usualAuto(id, r.name, r.type, ur);
            r.off = r.auto;
            return r;
        }

        JSONObject json() throws Exception {
            return new JSONObject().put("id", id).put("name", name).put("type", type).put("ch", ch).put("pin", pin).put("sec", sec)
                    .put("nc", nc).put("always", always).put("exit", exit).put("entry", entry).put("rate", rate).put("off", off)
                    .put("auto", auto).put("deb", deb).put("down", down);
        }

        static In from(JSONObject o) {
            In r = new In();
            r.id = o.optString("id");
            r.name = o.optString("name");
            r.type = o.optString("type", "mom");
            r.ch = o.optInt("ch");
            r.pin = o.optInt("pin", -1);
            r.sec = o.optDouble("sec", 5);
            r.nc = o.optBoolean("nc");
            r.always = o.optBoolean("always");
            r.exit = o.optDouble("exit", 30);
            r.entry = o.optDouble("entry", 30);
            r.rate = o.optInt("rate", -1);
            r.off = o.optInt("off", -1);
            r.auto = o.optInt("auto", -1);
            r.deb = o.optInt("deb", 30);
            r.down = o.optBoolean("down");
            return r;
        }
    }

    /** One output on an RX board. */
    static final class Out {
        String id, name;
        int ch, pin = -1;
        boolean low = true;             // relay module switches on LOW
        boolean secure, nc;             // fail secure; wired to the normally closed contact
        boolean armed;                  // alarm: only when armed (inputs marked "always" still work)
        double tail;                    // keep running after the inputs stop
        int rate = 90, off = 20;        // indicators
        boolean flashing;               // flashes while on (indicators, beacons); the library and you can set it
        List<Integer> by = new ArrayList<>();   // TX input channels that set it off
        int run;                        // starter: TX input that says the engine is running (0 = none)
        boolean tested;                 // this session only

        boolean flash() { return flashing; }
        boolean crank() { O x = OUT.get(id); return x != null && x.crank; }
        String note() { O x = OUT.get(id); return x == null ? null : x.note; }

        static Out make(String id, String name) {
            Out r = new Out();
            r.id = id;
            O x = OUT.get(id);
            r.name = x == null ? name : x.name;
            if (x != null) { r.secure = x.hold; r.armed = x.alarm; r.tail = x.tail; r.flashing = x.flash; r.rate = x.rate; }
            return r;
        }

        JSONObject json() throws Exception {
            return new JSONObject().put("id", id).put("name", name).put("ch", ch).put("pin", pin).put("low", low).put("secure", secure)
                    .put("nc", nc).put("armed", armed).put("tail", tail).put("rate", rate).put("off", off).put("flash", flashing).put("by", new JSONArray(by)).put("run", run).put("v", 2);
        }

        static Out from(JSONObject o) {
            Out r = new Out();
            r.id = o.optString("id");
            r.name = o.optString("name");
            r.ch = o.optInt("ch");
            r.pin = o.optInt("pin", -1);
            r.low = o.optBoolean("low", true);
            r.secure = o.optBoolean("secure");
            r.nc = o.optBoolean("nc");
            // Saved before brake lights held on when the link drops: they do now (it can still be changed).
            if ("brake".equals(r.id) && o.optInt("v") < 2 && !r.nc) r.secure = true;
            r.armed = o.optBoolean("armed");
            r.tail = o.optDouble("tail", 0);
            r.rate = o.optInt("rate", 90);
            r.off = o.optInt("off", 20);
            O x = OUT.get(r.id);
            r.flashing = o.has("flash") ? o.optBoolean("flash") : x != null && x.flash;
            JSONArray b = o.optJSONArray("by");
            for (int i = 0; b != null && i < b.length(); i++) r.by.add(b.optInt(i));
            r.run = o.optInt("run");
            return r;
        }
    }

    /** Where an RX output's timing comes from, in words, or null if it doesn't flash. */
    static String timingFrom(Out o, List<In> tx) {
        if (!o.flash()) return null;
        for (In i : tx) {
            if (!o.by.contains(i.ch)) continue;
            String s = "Timing comes from the TX (" + i.name + "): flashes " + i.rateOr(o.rate) + " a minute";
            if (i.type.equals("pul")) s += " for " + secs((int) Math.round(i.sec * 1000));
            else { int off = i.autoFor(o); if (off > 0) s += ", turns off by itself after " + secs(off * 1000); else if (i.type.equals("tog")) s += ", stays on until pressed again"; }
            return s + ". Change it on the TX.";
        }
        return "Timing comes from the TX input that sets it off.";
    }

    /** {colour, flash rate} for testing an RX output, with the flash rate the TX gives it. */
    static int[] look(Out o, List<In> tx) {
        int[] l = look(o);
        if (l[1] > 0) for (In i : tx) if (o.by.contains(i.ch) && i.rate > 0) { l[1] = Math.max(30, Math.min(150, i.rate)); break; }
        return l;
    }

    /** A spare made by "Use all the spare inputs" (named Input 1, Input 2...), not something chosen. */
    static boolean spare(In i) { return i.custom() && i.name.matches("Input \\d+"); }

    static boolean hasArm(List<In> tx) { return armOf(tx) != null; }
    static In armOf(List<In> tx) { for (In i : tx) if (i.arm()) return i; return null; }

    /** Inputs that may set this output off. A starter only takes buttons that must be held. */
    static List<In> choices(Out o, List<In> tx) {
        List<In> r = new ArrayList<>();
        for (In i : tx) {
            if (i.arm()) continue;
            if (o.crank() && !(i.type.equals("mom") && (i.lock() || i.custom()))) continue;
            r.add(i);
        }
        return r;
    }

    /** The inputs an output normally answers to, as channels. */
    static List<Integer> usual(Out o, List<In> tx, String type) {
        O x = OUT.get(o.id);
        List<Integer> r = new ArrayList<>();
        if (x == null) return r;
        for (In i : choices(o, tx)) if (Arrays.asList(x.by).contains(i.id) || (x.alarm && i.custom() && type.equals("alarm"))) r.add(i.ch);
        return r;
    }

    /** TX inputs that can say the engine is running, for blocking the starter. */
    static List<In> runSignals(List<In> tx) {
        List<In> r = new ArrayList<>();
        for (In i : tx)
            if (i.name.toLowerCase().matches(".*(oil pressure|running|alternator|charge light|charging signal|d\\+|ignition feedback).*") && !i.arm() && !i.lock()) r.add(i);
        return r;
    }

    /** An oil pressure switch is on (closed) with no pressure, so the engine runs while it's off. */
    static boolean runWhenOn(In i) { return !i.name.toLowerCase().contains("oil pressure"); }

    /** "Left" or "right" indicators, by catalogue id or by name. */
    static boolean side(Out o, String lr) {
        if (o.id.equals("ind" + lr.charAt(0)) || o.id.equals("tind" + lr.charAt(0))) return true;
        return o.name.toLowerCase().matches(".*" + lr + ".*(indicator|blinker).*") && o.flash();
    }

    /** The output that works the other way (up and down, in and out...), or null. */
    static Out opposite(Out o, List<Out> outs) {
        String n = " " + o.name.toLowerCase() + " ";
        String[][] pairs = {{"up", "down"}, {"in", "out"}, {"open", "close"}, {"lock", "unlock"}, {"extend", "retract"}, {"raise", "lower"},
                {"forward", "reverse"}, {"left", "right"}};
        for (String[] p : pairs)
            for (int k = 0; k < 2; k++) {
                String a = " " + p[k] + " ", b = " " + p[1 - k] + " ";
                if (!n.contains(a)) continue;
                String want = n.replace(a, b);
                for (Out x : outs) if (x != o && (" " + x.name.toLowerCase() + " ").equals(want) && !x.flash() && !o.flash()) return x;
            }
        return null;
    }

    /** Repeated quickly while held, so boards notice a lost link at once. Not for sensors, which can stay on for days. */
    static boolean fast(In i, String type) { return i.type.equals("mom") && !type.equals("alarm") && !i.arm(); }

    /** A brake input: sent ahead of everything else and repeated fastest while it's held. */
    static boolean brake(String id, String name) {
        return "brake".equals(id) || (name != null && name.toLowerCase().matches("(front |rear |foot |hand )?(brake|stop light)( lever| pedal| light)?( switch| button)?"));
    }

    /** What an output does when things go wrong: "off", "on" or "hold". */
    static String onLink(Out o) { return o.secure ? "hold" : o.nc ? "on" : "off"; }
    static String onPower(Out o) { return o.nc ? "on" : "off"; }

    static int freeCh(Set<Integer> used) { for (int c = 1; c <= MAX; c++) if (!used.contains(c)) return c; return 0; }

    // ================= board settings =================

    static JSONArray inputsJson(List<In> ins, String type) throws Exception {
        JSONArray a = new JSONArray();
        for (In i : ins) {
            boolean down = i.down && !vehicle(type) && i.pin < 100;   // expander pins only pull up
            JSONObject o = new JSONObject().put("ch", i.ch).put("pin", i.pin).put("pull", down ? "down" : "up")
                    .put("active_low", down ? i.nc : !i.nc).put("name", i.name);
            if (i.deb != 30 && i.canDeb()) o.put("deb", i.deb);
            if (fast(i, type)) o.put("fast", true);
            if (fast(i, type) && vehicle(type) && brake(i.id, i.name)) o.put("prio", true);
            a.put(o);
        }
        return a;
    }

    static final int CRANK_MS = 10000;

    static JSONArray outputsJson(List<Out> outs, List<In> tx, String type, String link, String txNode) throws Exception {
        JSONArray a = new JSONArray();
        for (Out o : outs) {
            JSONObject j = new JSONObject().put("ch", o.ch).put("pin", o.pin).put("active_low", o.low).put("name", o.name);
            if (o.crank()) {
                j.put("fresh", true);   // also stops within a second of losing the TX (0.2 s on a cable)
                if (vehicle(type)) {
                    j.put("crank_ms", CRANK_MS);
                    for (In i : tx)
                        if (i.ch == o.run && o.run > 0) j.put("run", new JSONObject().put("src", txNode).put("in", i.ch).put("want", runWhenOn(i)));
                }
            } else {
                if (o.secure) j.put("fail", "secure");
                if (o.nc) j.put("relay", "nc");
                if (o.tail > 0) j.put("tail_ms", Math.round(o.tail * 1000));
                if (o.tail > 0 && o.flash()) j.put("flash_ms", 30000 / Math.max(30, Math.min(150, o.rate)));   // keeps flashing as it runs on
                Out x = opposite(o, outs);
                if (x != null) j.put("opp", x.ch);   // both wanted at once: neither
                // Anything that only runs while a button is held can stop just as quickly as a starter.
                boolean quick = !o.secure && !o.nc && o.tail <= 0 && !o.flash() && !link.equals("lora") && !o.by.isEmpty();
                for (In i : tx) if (o.by.contains(i.ch) && !fast(i, type)) quick = false;
                if (quick) j.put("fast", true);
            }
            a.put(j);
        }
        return a;
    }

    /** The rules: which TX input does what to which output. */
    static JSONArray mapJson(String txNode, List<Out> outs, List<In> tx) throws Exception {
        JSONArray a = new JSONArray();
        boolean arm = hasArm(tx);
        Out left = null, right = null;
        for (Out o : outs) { if (left == null && side(o, "left")) left = o; if (right == null && side(o, "right")) right = o; }
        for (Out o : outs) {
            Set<Integer> ok = new HashSet<>();
            for (In i : choices(o, tx)) ok.add(i.ch);
            for (In i : tx) {
                if (!o.by.contains(i.ch) || !ok.contains(i.ch)) continue;
                JSONObject m = new JSONObject().put("src", txNode).put("in", i.ch).put("out", o.ch).put("invert", false);
                long sec = Math.max(100, Math.round(i.sec * 1000));
                if (arm && o.armed && !i.always) {
                    // The siren's own "keep running" time does the rest.
                    m.put("mode", "pulse").put("ms", o.tail > 0 ? 1000 : 5000).put("armed", true);
                } else if (o.flash()) {
                    int half = 30000 / Math.max(30, Math.min(150, i.rateOr(o.rate)));   // timing comes from the TX
                    boolean press = i.type.equals("tog") || i.type.equals("pul");
                    m.put("mode", press ? "flash" : "flash_hold").put("ms", half);
                    if (press) {
                        long cancel = i.type.equals("pul") ? sec : i.autoFor(o) * 1000L;
                        if (cancel > 0) m.put("cancel_ms", cancel);
                        Out other = o == left ? right : o == right ? left : null;
                        // A hazard switch drives both sides: starting one mustn't stop the other.
                        if (other != null && !other.by.contains(i.ch)) m.put("other", other.ch);
                    } else if (i.autoFor(o) > 0) m.put("off_ms", i.autoFor(o) * 1000L);
                } else if (o.crank()) m.put("mode", "follow").put("ms", 0);   // the starter has its own cranking limit
                else if (i.type.equals("tog")) {
                    m.put("mode", "toggle").put("ms", 0);
                    if (i.autoFor(o) > 0) m.put("off_ms", i.autoFor(o) * 1000L);
                }
                else if (i.type.equals("pul")) m.put("mode", "pulse").put("ms", sec);
                else {
                    m.put("mode", "follow").put("ms", 0);
                    if (i.autoFor(o) > 0) m.put("off_ms", i.autoFor(o) * 1000L);
                }
                a.put(m);
            }
        }
        return a;
    }

    /** The arm switch, or null if nothing on this board waits for it. */
    static JSONObject armJson(String txNode, List<Out> outs, List<In> tx) throws Exception {
        In a = armOf(tx);
        if (a == null) return null;
        for (Out o : outs)
            if (o.armed) return new JSONObject().put("src", txNode).put("in", a.ch)
                    .put("exit_ms", Math.round(a.exit * 1000)).put("entry_ms", Math.round(a.entry * 1000));
        return null;
    }

    /** First problem with an RX setup, or null. */
    static String problem(List<Out> outs, List<In> tx, String link) throws Exception {
        for (Out o : outs) if (o.crank() && link.equals("lora")) return "Long range is too slow to trust with the " + o.name.toLowerCase() + ".";
        int n = mapJson("00000000", outs, tx).length();
        if (n > MAX_MAPS) return "That's " + n + " links between inputs and outputs. A board takes " + MAX_MAPS + ": untick a few.";
        return null;
    }

    // ================= pins =================

    /** Pins for inputs (or outputs) in the order to hand them out. Two are kept for the cable link when there's room. */
    static List<Integer> pins(Boards.Board b, boolean outputs) {
        List<Integer> r = new ArrayList<>();
        Set<Integer> relays = new HashSet<>(), opto = new HashSet<>();
        for (int p : b.suggestOut) if (p >= 100) relays.add(p);
        for (int p : b.suggestIn) if (p >= 100) opto.add(p);
        int[] cable = cable(b);
        for (int p : outputs ? b.suggestOut : b.suggestIn) if (p >= 100) r.add(p);
        for (int p : b.pins) {
            if (r.contains(p) || relays.contains(p) || opto.contains(p)) continue;
            if (cable != null && (p == cable[0] || p == cable[1])) continue;
            r.add(p);
        }
        return r;
    }

    /** {tx, rx} pins for the cable between two boards, or null if this board is too small to spare them. */
    static int[] cable(Boards.Board b) {
        List<Integer> real = new ArrayList<>();
        for (int p : b.pins) if (p < 100) real.add(p);
        if (real.size() < 12) return null;
        return new int[]{real.get(real.size() - 2), real.get(real.size() - 1)};
    }

    /** A combo in plain words. cond: "key switch on" / "key switch off"; steps: {name, presses or 0, hold seconds}. */
    /** A switch sequence in words. Each step: {input name, presses, hold ms, keep held (optional Boolean)}. */
    static String say(List<String> cond, List<Object[]> steps) {
        StringBuilder s = new StringBuilder();
        if (!cond.isEmpty()) {
            s.append("With the ");
            for (int i = 0; i < cond.size(); i++) s.append(i > 0 ? " and " : "").append(cond.get(i).toLowerCase());
            s.append(": ");
        }
        for (int i = 0; i < steps.size(); i++) {
            Object[] x = steps.get(i);
            int presses = (Integer) x[1], hold = (Integer) x[2];
            boolean keep = x.length > 3 && Boolean.TRUE.equals(x[3]);
            if (i > 0) s.append(", then ");
            if (presses > 0) s.append("press the ").append(((String) x[0]).toLowerCase()).append(' ')
                    .append(presses == 1 ? "once" : presses == 2 ? "twice" : presses + " times");
            else if (hold <= 0) s.append("press or hold the ").append(((String) x[0]).toLowerCase());   // order only: any length
            else s.append("hold the ").append(((String) x[0]).toLowerCase()).append(" for ").append(secs(hold));
            if (keep) s.append(" and keep it held");
        }
        if (s.length() > 0) s.setCharAt(0, Character.toUpperCase(s.charAt(0)));
        return s.append('.').toString();
    }

    /** 2500 -> "2.5 seconds", 1000 -> "1 second". */
    static String secs(int ms) {
        String n = ms % 1000 == 0 ? String.valueOf(ms / 1000) : String.valueOf(ms / 100 / 10.0);
        return n + (ms == 1000 ? " second" : " seconds");
    }
}
