package app.ratcomms;

public class TraceTest {
    public static void main(String[] x) {
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 680; i++) big.append("Ab+/");
        String plain = "{\"cmd\":\"rx_ota_data\",\"off\":2048,\"b64\":\"" + big + "\"}";
        assert Trace.mask(plain).equals("{\"cmd\":\"rx_ota_data\",\"off\":2048,\"b64\":\"… 2720 characters\"}") : Trace.mask(plain);
        String esc = "{\"auth\":\"0123456789abcdef\",\"c\":\"{\\\"off\\\":0,\\\"b64\\\":\\\"" + big.toString().replace("/", "\\\\\\/") + "\\\"}\"}";
        String m = Trace.mask(esc);
        assert m.length() < 120 && m.contains("01234567…") && m.endsWith(" characters\\\"}\"}") : m;
        assert Trace.mask("\"b64\":\"short\"").equals("\"b64\":\"short\"") && Trace.mask("b64").equals("b64");
        Trace.on = true;
        for (int i = 0; i < 50; i++) Trace.log("app", "line " + i);
        assert Trace.tail(3).trim().split("\n").length == 3 && Trace.tail(3).contains("line 49") : Trace.tail(3);
        Trace.on = false;
        System.out.println("TraceTest ok");
    }
}
