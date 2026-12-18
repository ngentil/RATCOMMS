package app.ratcomms;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The big list of inputs and outputs you can add to any job, grouped, each with its usual settings already
 * filled in (all still changeable on its wiring screen). Not there, or not quite right: "Custom".
 * No Android, so it's tested with Job on a PC.
 *
 * Input line:  id | name | type (mom/lat/tog/pul) | seconds (pul) | nc (y = normally closed) | light
 * Output line: id | name | flashes per minute (0 = steady) | keep running seconds | hold (y = fail secure, c = a starter) | light
 * Light: how the board's status light acts it out while testing: b blue, a amber, g = from the name (red for brake
 * and tail, yellow for headlights and fog, white for reverse and work lights, green otherwise); ~ = it flashes.
 */
final class Library {
    private Library() {}

    static final Map<String, List<String>> IN_GROUPS = new LinkedHashMap<>(), OUT_GROUPS = new LinkedHashMap<>();

    private static final String[][] INPUTS = {
        {"Lights", "Headlight switch|lat||n|g", "High beam switch|lat||n|b", "Full beam flash button|mom||n|b", "Low beam switch|lat||n|g",
            "Parking light switch|lat||n|g", "Fog light switch|lat||n|g", "Rear fog light switch|lat||n|g", "Driving light switch|lat||n|b",
            "Spotlight switch|lat||n|b", "Light bar button|tog||n|b", "Work light switch|lat||n|g", "Reverse light switch|lat||n|g",
            "Interior light switch|lat||n|g", "Dome light button|tog||n|g", "Puddle light button|pul|30|n|g", "Under-glow switch|lat||n|g",
            "Tail light switch|lat||n|g", "Number plate light switch|lat||n|g", "Dashboard light switch|lat||n|g",
            "Strobe switch|lat||n|a", "Rock lights switch|lat||n|g", "Camp light switch|lat||n|g", "Awning light switch|lat||n|g"},
        {"Indicators and signals", "Left indicator button|tog||n|g~", "Right indicator button|tog||n|g~", "Left indicator switch (held)|lat||n|g~",
            "Right indicator switch (held)|lat||n|g~", "Hazard switch|lat||n|a~", "Hazard button (held)|lat||n|a~", "Horn button|mom||n|g",
            "Air horn button|mom||n|g", "Second horn button|mom||n|g", "Brake switch|mom||n|g", "Brake pressure switch|mom||n|g",
            "Hand brake switch|lat||n|a", "Reverse gear switch|lat||n|g", "Neutral switch|lat||n|g", "Beacon switch|lat||n|a~",
            "Reverse alarm switch|lat||n|a"},
        {"Engine and drive", "Start button|mom||n|g", "Kill switch|lat||y|a", "Stop button|mom||n|a", "Ignition on|lat||n|g",
            "Accessory (ACC) position|lat||n|g", "Key in crank position|mom||n|g", "Clutch switch|mom||n|g", "Side stand switch|lat||n|a",
            "Gear position switch|lat||n|g", "Neutral light signal|lat||n|g", "Oil pressure switch|lat||n|a", "Coolant temp switch|lat||n|a",
            "Low fuel switch|lat||n|a", "Choke switch|lat||n|g", "Glow plug button|pul|10|n|a", "Exhaust brake switch|lat||n|g",
            "Cruise control button|tog||n|g", "Launch control button|tog||n|g", "Fan override switch|lat||n|g", "Fuel pump prime button|pul|5|n|g",
            "Quick shifter|mom||n|g", "Throttle closed switch|lat||n|g"},
        {"Body and doors", "Door switch|lat||n|g", "Bonnet switch|lat||n|a", "Boot switch|lat||n|g", "Lock button|mom||n|g",
            "Unlock button|mom||n|g", "Boot release button|pul|1|n|g", "Window up button|mom||n|g", "Window down button|mom||n|g",
            "Wiper switch|lat||n|g", "Washer button|mom||n|g", "Mirror fold button|tog||n|g", "Seat heater button|tog||n|g",
            "Heated grips button|tog||n|g", "Heated seat switch|lat||n|g", "Demister button|pul|600|n|g", "Sunroof button|mom||n|g",
            "Tonneau switch|mom||n|g", "Tailgate switch|lat||n|g"},
        {"Trailer, truck and machinery", "Tilt up button|mom||n|g", "Tilt down button|mom||n|g", "Slide out button|mom||n|g",
            "Slide in button|mom||n|g", "Winch in button|mom||n|g", "Winch out button|mom||n|g", "Winch free spool switch|lat||n|a",
            "PTO switch|lat||n|a", "Tipper up button|mom||n|g", "Tipper down button|mom||n|g", "Crane up button|mom||n|g",
            "Crane down button|mom||n|g", "Outrigger button|mom||n|g", "Hydraulic pump switch|lat||n|g", "Load light switch|lat||n|g",
            "Trailer brake switch|mom||n|g", "Jockey wheel button|mom||n|g", "Air suspension up|mom||n|g", "Air suspension down|mom||n|g",
            "Tow ball light switch|lat||n|g", "Remote stop button|mom||y|a"},
        {"Gates, doors and access", "Open button|pul|1|n|g", "Close button|pul|1|n|g", "Stop button (gate)|mom||y|a",
            "Exit button|pul|5|n|g", "Request to exit sensor|pul|5|n|g", "Door contact|mom||y|g", "Door held open sensor|lat||y|a",
            "Gate open limit switch|lat||n|g", "Gate closed limit switch|lat||n|g", "Safety beam|mom||y|a", "Keypad relay|pul|5|n|g",
            "Intercom button|pul|2|n|g", "Bell button|pul|2|n|g", "Key switch|lat||n|g", "Fire release input|lat||y|a",
            "Roller door up button|mom||n|g", "Roller door down button|mom||n|g", "Garage door button|pul|1|n|g", "Car detector loop|lat||n|g"},
        {"Security and safety", "Motion sensor|mom||y|a", "Window contact|mom||y|a", "Glass break sensor|mom||y|a",
            "Vibration sensor|mom||y|a", "Panic button|mom||n|a", "Tamper switch|mom||y|a", "Arm key switch|lat||n|g",
            "Smoke detector relay|lat||n|a", "Heat detector|lat||n|a", "Gas detector relay|lat||n|a", "Water leak sensor|lat||n|a",
            "Beam break sensor|mom||y|a", "Driveway sensor|mom||n|g", "Shed door contact|mom||y|a", "Safe contact|mom||y|a",
            "Duress button|mom||n|a", "Alarm panel output|lat||n|a", "Emergency stop|lat||y|a"},
        {"Home and building", "Light switch|lat||n|g", "Wall switch (latched)|lat||n|g", "Dimmer button|mom||n|g", "Fan switch|lat||n|g",
            "Exhaust fan button|pul|600|n|g", "Heater switch|lat||n|g", "Air con switch|lat||n|g", "Blind up button|mom||n|g",
            "Blind down button|mom||n|g", "Garden light switch|lat||n|g", "Pool light switch|lat||n|g", "Spa button|tog||n|g",
            "Hot water boost button|pul|3600|n|g", "Towel rail button|pul|3600|n|g", "Doorbell button|pul|2|n|g",
            "Occupancy sensor|lat||n|g", "Daylight sensor|lat||n|g", "Thermostat call|lat||n|g", "Timer clock contact|lat||n|g",
            "Scene button|pul|1|n|g"},
        {"Pumps, water and tanks", "Pump switch|lat||n|g", "Float switch|lat||n|g", "Tank full float|lat||n|g", "Tank low float|lat||y|a",
            "Pressure switch|lat||n|g", "Flow switch|lat||n|g", "Dry run sensor|lat||y|a", "Rain sensor|lat||n|g",
            "Irrigation zone button|pul|900|n|g", "Bore pump switch|lat||n|g", "Sump high level|lat||n|a", "Pump fault contact|lat||n|a",
            "Trough float|lat||n|g", "Dam level switch|lat||n|g"},
        {"Power and generators", "Generator start button|mom||n|g", "Generator stop button|mom||n|a", "Mains fail relay|lat||y|a",
            "Generator running signal|lat||n|g", "Low battery signal|lat||n|a", "Solar charging signal|lat||n|g", "Inverter fault|lat||n|a",
            "Isolator switch|lat||n|a", "Load shed button|tog||n|a", "Fault contact|lat||n|a", "Breaker tripped contact|lat||y|a",
            "Battery isolator switch|lat||n|a"},
        {"Farm, marine and outdoors", "Bilge float switch|lat||n|a", "Bilge pump switch|lat||n|g", "Anchor light switch|lat||n|g",
            "Navigation light switch|lat||n|g", "Deck light switch|lat||n|g", "Anchor winch up|mom||n|g", "Anchor winch down|mom||n|g",
            "Trim up button|mom||n|g", "Trim down button|mom||n|g", "Live well pump switch|lat||n|g", "Shed light switch|lat||n|g",
            "Feeder button|pul|10|n|g", "Electric fence fault|lat||n|a", "Stock gate contact|mom||n|g", "Frost sensor|lat||n|a",
            "Wind sensor|lat||n|a"},
    };

    private static final String[][] OUTPUTS = {
        {"Lights", "Headlight|0|0|y|g", "High beam|0|0|n|b", "Low beam|0|0|y|g", "Parking lights|0|0|y|g", "Fog lights|0|0|n|g",
            "Rear fog light|0|0|n|g", "Driving lights|0|0|n|b", "Spotlights|0|0|n|b", "Light bar|0|0|n|b", "Work lights|0|0|y|g",
            "Reverse lights|0|0|n|g", "Interior light|0|0|n|g", "Puddle lights|0|0|n|g", "Under-glow|0|0|n|g", "Tail lights|0|0|y|g",
            "Number plate light|0|0|y|g", "Rock lights|0|0|n|g", "Camp light|0|0|n|g", "Awning light|0|0|n|g", "Brake light|0|0|y|g",
            "Third brake light|0|0|y|g", "Daytime running lights|0|0|n|g"},
        {"Indicators and signals", "Left indicators|90|0|n|g", "Right indicators|90|0|n|g", "Hazard lights|90|0|n|a",
            "Beacons|90|0|y|a", "Strobe lights|120|0|n|a", "Flashing amber light|60|0|n|a", "Horn|0|0|n|g", "Air horn|0|0|n|g",
            "Reverse alarm|0|0|n|a", "Buzzer|0|0|n|a", "Indicator buzzer|0|0|n|g"},
        {"Engine and drive", "Starter relay|0|0|c|g", "Ignition relay|0|0|y|g", "Accessory relay|0|0|y|g", "Fuel pump relay|0|0|n|g",
            "Engine stop relay|0|0|n|a", "Fan relay|0|0|n|g", "Glow plugs|0|0|n|a", "Exhaust brake solenoid|0|0|n|g",
            "Cruise control enable|0|0|n|g", "Immobiliser relay|0|0|y|a", "Choke solenoid|0|0|n|g", "Oil warning light|0|0|n|a",
            "Neutral light|0|0|n|g", "Shift light|0|0|n|g"},
        {"Body and doors", "Central lock|0|0|n|g", "Central unlock|0|0|n|g", "Boot release|0|0|n|g", "Window up|0|0|n|g",
            "Window down|0|0|n|g", "Wipers|0|0|n|g", "Washer pump|0|0|n|g", "Mirror fold|0|0|n|g", "Heated seats|0|0|n|g",
            "Heated grips|0|0|n|g", "Demister|0|0|n|g", "Sunroof|0|0|n|g", "Tonneau motor|0|0|n|g", "Interior fan|0|0|n|g",
            "USB / accessory power|0|0|y|g", "Fridge power|0|0|y|g"},
        {"Trailer, truck and machinery", "Tilt up valve|0|0|n|g", "Tilt down valve|0|0|n|g", "Slide out valve|0|0|n|g",
            "Slide in valve|0|0|n|g", "Winch in|0|0|n|g", "Winch out|0|0|n|g", "PTO solenoid|0|0|n|a", "Tipper up|0|0|n|g",
            "Tipper down|0|0|n|g", "Hydraulic pump|0|0|n|g", "Crane up|0|0|n|g", "Crane down|0|0|n|g", "Outriggers|0|0|n|g",
            "Load lights|0|0|n|g", "Trailer brakes|0|0|n|g", "Jockey wheel motor|0|0|n|g", "Air suspension up|0|0|n|g",
            "Air suspension down|0|0|n|g", "Dump valve|0|0|n|a"},
        {"Gates, doors and access", "Gate open relay|0|0|n|g", "Gate close relay|0|0|n|g", "Gate stop relay|0|0|n|a",
            "Door strike (lock release)|0|0|n|g", "Mag lock|0|0|y|a", "Roller door up|0|0|n|g", "Roller door down|0|0|n|g",
            "Garage door trigger|0|0|n|g", "Boom gate|0|0|n|g", "Gate light|0|0|n|g", "Door bell|0|0|n|g", "Door chime|0|0|n|g",
            "Intercom release|0|0|n|g", "Traffic light red|0|0|n|a", "Traffic light green|0|0|n|g", "Gate warning light|60|0|n|a"},
        {"Security and safety", "Siren|0|120|n|a", "Strobe light|120|120|n|a", "Security light|0|60|n|g", "Alarm panel input|0|0|n|a",
            "Panic alarm|0|120|n|a", "Smoke alarm relay|0|0|n|a", "Evacuation sounder|0|0|n|a", "Camera trigger|0|0|n|g",
            "Fog cannon|0|0|n|a", "Warning light|0|0|n|a", "Emergency light|0|0|y|a", "Gas shut-off valve|0|0|y|a",
            "Water shut-off valve|0|0|y|a"},
        {"Home and building", "Lights|0|0|n|g", "Garden lights|0|0|n|g", "Pool light|0|0|n|g", "Pool pump|0|0|n|g", "Spa pump|0|0|n|g",
            "Fan|0|0|n|g", "Exhaust fan|0|0|n|g", "Heater|0|0|n|g", "Air con|0|0|n|g", "Blind up|0|0|n|g", "Blind down|0|0|n|g",
            "Hot water boost|0|0|n|g", "Towel rail|0|0|n|g", "Coffee machine|0|0|n|g", "Power point|0|0|n|g", "Christmas lights|0|0|n|g",
            "Sign light|0|0|n|g", "Ventilation|0|0|n|g"},
        {"Pumps, water and tanks", "Pump relay|0|0|n|g", "Bore pump|0|0|n|g", "Transfer pump|0|0|n|g", "Irrigation valve|0|0|n|g",
            "Solenoid valve|0|0|n|g", "Sump pump|0|0|n|g", "Pressure pump|0|0|n|g", "Tank full light|0|0|n|g", "Low level alarm|0|0|n|a",
            "Trough valve|0|0|n|g"},
        {"Power and generators", "Generator start relay|0|0|c|g", "Generator stop relay|0|0|n|a", "Transfer switch|0|0|y|a",
            "Load shed relay|0|0|n|a", "Inverter enable|0|0|y|g", "Battery charger|0|0|n|g", "Battery isolator|0|0|y|a",
            "Generator fault light|0|0|n|a", "Running light|0|0|n|g"},
        {"Farm, marine and outdoors", "Bilge pump|0|0|n|g", "Anchor light|0|0|y|g", "Navigation lights|0|0|y|g", "Deck lights|0|0|n|g",
            "Anchor winch up|0|0|n|g", "Anchor winch down|0|0|n|g", "Trim up|0|0|n|g", "Trim down|0|0|n|g", "Live well pump|0|0|n|g",
            "Shed lights|0|0|n|g", "Stock feeder|0|0|n|g", "Electric fence|0|0|y|a", "Bird scarer|0|0|n|a", "Frost fans|0|0|n|g"},
    };

    /** Inputs that may run a starter (held buttons only). */
    private static final java.util.Set<String> START = new java.util.HashSet<>(java.util.Arrays.asList(
            "Start button", "Key in crank position", "Generator start button"));

    /** The library's id for a name: stable, so a saved setup still finds its settings. */
    static String id(boolean out, String name) {
        return (out ? "L.o." : "L.i.") + name.toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
    }

    static boolean is(String id) { return id != null && id.startsWith("L."); }

    static {
        for (String[] g : INPUTS) {
            List<String> ids = new ArrayList<>();
            for (int k = 1; k < g.length; k++) {
                String[] f = g[k].split("\\|", -1);
                String id = id(false, f[0]);
                String light = f[4];
                int col = light.startsWith("b") ? 1 : light.startsWith("a") ? 2 : -1;   // g = work it out from the name
                int rate = light.endsWith("~") ? 90 : 0;
                Job.libIn(id, f[0], f[1], f[2].isEmpty() ? 5 : Integer.parseInt(f[2]), f[3].equals("y"), START.contains(f[0]), col, rate);
                ids.add(id);
            }
            IN_GROUPS.put(g[0], ids);
        }
        for (String[] g : OUTPUTS) {
            List<String> ids = new ArrayList<>();
            for (int k = 1; k < g.length; k++) {
                String[] f = g[k].split("\\|", -1);
                String id = id(true, f[0]);
                String light = f[4];
                int col = light.startsWith("b") ? 1 : light.startsWith("a") ? 2 : -1;
                Job.libOut(id, f[0], Integer.parseInt(f[1]), Integer.parseInt(f[2]), f[3].equals("y"), f[3].equals("c"), col);
                ids.add(id);
            }
            OUT_GROUPS.put(g[0], ids);
        }
    }

    /** Makes sure the library is loaded (its static block registers everything with Job). */
    static void load() {}
}
