package app.ratcomms;

/** Boards we have firmware for. Ids match the firmware builds (RC_BOARD / release file names). */
class Boards {
    /** Discreet mode: never show what hardware is inside (set from Settings). */
    static volatile boolean discreet = true;

    static class Board {
        final String id, name, image, ledType;
        final int flashSize, ledPin;
        boolean ledLow;          // status LED lights when the pin is LOW
        boolean gateway;         // a network port and no inputs or outputs: only ever a gateway (item 53)
        final int[] pins;        // pins offered for inputs and outputs
        final int[] suggestIn;   // first guess for push-button inputs
        final int[] suggestOut;  // first guess for relay outputs

        Board(String id, String name, String image, int flashMb, String ledType, int ledPin,
              int[] pins, int[] suggestIn, int[] suggestOut) {
            this.id = id; this.name = name; this.image = image; this.flashSize = flashMb * 1024 * 1024;
            this.ledType = ledType; this.ledPin = ledPin; this.pins = pins;
            this.suggestIn = suggestIn; this.suggestOut = suggestOut;
        }

        private final java.util.Map<Integer, String> labels = new java.util.HashMap<>();
        private String alias = Product.NAME + " module";

        Board ledLow() { ledLow = true; return this; }

        Board gateway() { gateway = true; return this; }

        /** Name shown in Discreet mode (no maker or chip). */
        Board alias(String a) { alias = a; return this; }

        /** Name for the screen: the Ratcomms name in Discreet mode, the real board otherwise. */
        String shown() { return discreet ? alias : name; }

        /** Names printed on the board for expander or special pins (e.g. "Relay 3"). */
        Board label(int pin, String name) { labels.put(pin, name); return this; }

        /** Labels a run of expander pins: first pin, count, prefix ("Relay" → Relay 1, Relay 2 …). */
        Board labels(int first, int count, String prefix, int startNo) {
            for (int i = 0; i < count; i++) labels.put(first + i, prefix + " " + (startNo + i));
            return this;
        }

        /** How the pin is shown: its board label, else "GPIO n". */
        String label(int pin) {
            String l = labels.get(pin);
            return l != null ? l : (discreet ? "Pin " : "GPIO ") + pin;
        }

        /** What else a pin can do, for the pin list (ESP32-S3: ADC on GPIO 1-20, touch on 1-14). */
        String extras(int pin) {
            StringBuilder s = new StringBuilder();
            if (pin >= 100 || discreet) return "";
            if (pin >= 1 && pin <= 20) s.append("analog");
            if (pin >= 1 && pin <= 14) s.append(s.length() > 0 ? ", " : "").append("touch");
            return s.toString();
        }
    }

    static final Board[] ALL = {
        new Board("esp32s3-n16r8", "ESP32-S3 DevKitC (N16R8)", "fw/ratcomms-esp32s3-n16r8", 16, "rgb", 48,
                new int[]{4, 5, 6, 7, 15, 16, 17, 18, 8, 9, 10, 11, 12, 13, 14, 1, 2, 21, 38, 39, 40, 41, 42, 47},
                new int[]{4, 5, 6, 7}, new int[]{15, 16, 17, 18}).alias(Product.NAME + " Core"),
        // Seeed XIAO ESP32S3: tiny, 8 MB PSRAM. Header D0-D10 = GPIO 1-9, 43, 44.
        new Board("xiao-esp32s3", "Seeed XIAO ESP32S3", "fw/ratcomms-xiao-s3", 8, "plain", 21,
                new int[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 43, 44},
                new int[]{1, 2, 3, 4}, new int[]{5, 6, 7, 8}).alias(Product.NAME + " Nano").ledLow()
                .label(1, "D0").label(2, "D1").label(3, "D2").label(4, "D3").label(5, "D4").label(6, "D5")
                .label(43, "D6").label(44, "D7").label(7, "D8").label(8, "D9").label(9, "D10"),
        new Board("heltec-wireless-stick-lite-v3", "Heltec Wireless Stick Lite V3", "fw/ratcomms-heltec-wsl-v3", 8,
                "plain", 35, new int[]{4, 5, 6, 7, 1, 2, 33, 34, 38, 39, 40, 41, 42, 47, 48},
                new int[]{4, 5, 6, 7}, new int[]{38, 39, 40, 41}).alias(Product.NAME + " Long Range L1"),
        new Board("lilygo-t3-s3", "LilyGO T3-S3 (SX1262 LoRa)", "fw/ratcomms-lilygo-t3s3", 4, "plain", 37,
                new int[]{4, 9, 10, 12, 15, 16, 21, 38, 39, 40, 41, 42, 47, 48},
                new int[]{4, 9, 10, 12}, new int[]{15, 16, 21, 38}).alias(Product.NAME + " Long Range L2"),
        // DIN-rail box: SX1262, CAN, RS-485, RS-232, Ethernet. Only the 10 A relay (GPIO 8) is free I/O.
        new Board("lilygo-tconnect-pro", "LilyGO T-Connect Pro (SX1262 LoRa)", "fw/ratcomms-lilygo-tconnect-pro", 16, "none", -1,
                new int[]{8}, new int[]{}, new int[]{8}).alias(Product.NAME + " Rail").label(8, "Relay"),
        new Board("m5-atoms3-lite", "M5Stack AtomS3 Lite", "fw/ratcomms-m5-atoms3-lite", 8, "rgb", 35,
                new int[]{5, 6, 7, 8, 38, 39, 1, 2, 41},
                new int[]{41, 5, 6}, new int[]{7, 8, 38, 39}).alias(Product.NAME + " Micro"),
        new Board("m5-atoms3r", "M5Stack AtomS3R", "fw/ratcomms-m5-atoms3r", 8, "none", -1,
                new int[]{5, 6, 7, 8, 38, 39, 1, 2, 41},
                new int[]{41, 5, 6}, new int[]{7, 8, 38, 39}).alias(Product.NAME + " Micro Plus"),
        // KinCony: relays and opto inputs are on I2C expanders (pin 100 + 16 * expander + bit).
        new Board("kincony-a6v3", "KinCony KC868-A6v3", "fw/ratcomms-kincony-a6v3", 4, "none", -1,
                concat(range(100, 6), range(116, 6), new int[]{15, 16}),
                range(116, 6), range(100, 6))
                .labels(100, 6, "Relay", 1).labels(116, 6, "Input", 1).alias(Product.NAME + " Relay 6"),
        new Board("kincony-a8v3", "KinCony KC868-A8v3", "fw/ratcomms-kincony-a8v3", 4, "none", -1,
                concat(range(100, 8), range(108, 8), new int[]{13, 14, 40, 48}),
                range(108, 8), range(100, 8))
                .labels(100, 8, "Relay", 1).labels(108, 8, "Input", 1).alias(Product.NAME + " Relay 8"),
        new Board("kincony-a16v3", "KinCony KC868-A16v3", "fw/ratcomms-kincony-a16v3", 4, "none", -1,
                concat(range(100, 8), range(116, 8), range(132, 8), range(148, 8), new int[]{38, 39, 40, 41, 47, 48}),
                concat(range(132, 8), range(148, 8)), concat(range(100, 8), range(116, 8)))
                .labels(100, 8, "Output", 1).labels(116, 8, "Output", 9)
                .labels(132, 8, "Input", 1).labels(148, 8, "Input", 9).alias(Product.NAME + " Relay 16"),
        // Built, not tested: the board hasn't arrived (Dec 2026). Every pin is taken by its network port, card slot and memory, or left alone.
        new Board("lilygo-teth-elite", "LilyGO T-ETH-ELite (gateway)", "fw/ratcomms-lilygo-teth-elite", 16, "plain", 38,
                new int[]{}, new int[]{}, new int[]{}).alias(Product.NAME + " Gateway").gateway(),
    };

    private static int[] range(int first, int n) {
        int[] r = new int[n];
        for (int i = 0; i < n; i++) r[i] = first + i;
        return r;
    }

    private static int[] concat(int[]... parts) {
        int n = 0;
        for (int[] p : parts) n += p.length;
        int[] r = new int[n];
        int k = 0;
        for (int[] p : parts) for (int v : p) r[k++] = v;
        return r;
    }

    static Board byId(String id) {
        if (id == null) return null;
        for (Board b : ALL) if (b.id.equals(id)) return b;
        return null;
    }

    /** Best guess from the USB chip: Heltec V3 boards use a CP2102. */
    static Board guess(UsbSerial s) {
        return s.dev.getVendorId() == UsbSerial.VID_SILABS ? byId("heltec-wireless-stick-lite-v3") : ALL[0];
    }
}
