package app.ratcomms;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Serial terminal for service ports (gate controllers, alarm panels, inverters): pick the speed,
 * type or tap saved commands, see what comes back as text or hex. Sends only when you tap.
 */
class TerminalPage extends LivePage {
    private static final String[] SPEEDS = {"9600 8N1", "19200 8N1", "38400 8N1", "57600 8N1", "115200 8N1",
            "4800 8N1", "2400 8N1", "9600 8E1", "19200 8E1"};
    private static final String[] ENDINGS = {"CR (\\r)", "LF (\\n)", "CR LF", "Nothing"};

    private final UsbSerial port;
    private final StringBuilder textOut = new StringBuilder();
    private final StringBuilder hexOut = new StringBuilder();
    private final SharedPreferences sp;

    TerminalPage(MainActivity a, UsbSerial p) {
        super(a);
        port = p;
        sp = a.getSharedPreferences("terminal", Context.MODE_PRIVATE);
    }

    @Override void build() {
        a.title("Serial terminal");
        LinearLayout c = a.card();
        a.text(c, "Speed", 13, true);
        final Spinner speed = a.spinner(c, Arrays.asList(SPEEDS), Math.max(0, Arrays.asList(SPEEDS).indexOf(sp.getString("speed", "9600 8N1"))));
        a.text(c, "Line ending", 13, true);
        final Spinner end = a.spinner(c, Arrays.asList(ENDINGS), sp.getInt("end", 0));
        final CheckBox hex = a.check(c, "Show as hex", false);
        LinearLayout out = a.card();
        final TextView view = mono(out);
        final EditText in = a.edit(a.page, "", "Type a command");
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        a.button(a.page, "Send", v -> send(in.getText().toString(), end.getSelectedItemPosition()));
        final LinearLayout macros = new LinearLayout(a);
        macros.setOrientation(LinearLayout.VERTICAL);
        a.page.addView(macros);
        final Runnable drawMacros = new Runnable() {
            @Override public void run() {
                macros.removeAllViews();
                JSONArray m = loadMacros();
                for (int i = 0; i < m.length(); i++) {
                    final JSONObject x = m.optJSONObject(i);
                    final int idx = i;
                    Button b = a.button(macros, "▶ " + x.optString("name"), v -> send(x.optString("text"), end.getSelectedItemPosition()));
                    b.setAlpha(0.85f);
                    final Runnable self = this;
                    b.setOnLongClickListener(v -> {
                        a.confirm("Delete \"" + x.optString("name") + "\"?", x.optString("text"), () -> {
                            JSONArray mm = loadMacros(), keep = new JSONArray();
                            for (int k = 0; k < mm.length(); k++) if (k != idx) keep.put(mm.opt(k));
                            sp.edit().putString("macros", keep.toString()).apply();
                            self.run();
                        });
                        return true;
                    });
                }
            }
        };
        drawMacros.run();
        a.button(a.page, "Save what's typed as a button", v -> {
            final String text = in.getText().toString();
            if (text.isEmpty()) { a.toastPage("Type the command first."); return; }
            final EditText nm = new EditText(a);
            nm.setHint("Button name, e.g. Open gate");
            new AlertDialog.Builder(a).setTitle("Save command").setView(nm)
                    .setPositiveButton("Save", (d, w) -> {
                        try {
                            JSONArray m = loadMacros();
                            m.put(new JSONObject().put("name", nm.getText().toString().trim().isEmpty() ? text : nm.getText().toString().trim()).put("text", text));
                            sp.edit().putString("macros", m.toString()).apply();
                        } catch (Exception ignored) {}
                        drawMacros.run();
                    }).setNegativeButton("Cancel", null).show();
        }).setAlpha(0.8f);
        a.text(a.page, "Long-press a saved button to delete it. Write \\x0D style escapes for raw bytes.", 12, false).setAlpha(0.6f);
        a.button(a.page, "Clear screen", v -> { synchronized (lock) { textOut.setLength(0); hexOut.setLength(0); } }).setAlpha(0.8f);
        a.button(a.page, "Back", v -> a.home()).setAlpha(0.7f);

        speed.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> av, android.view.View v, int pos, long id) {
                sp.edit().putString("speed", SPEEDS[pos]).apply();
                applySpeed(SPEEDS[pos]);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> av) {}
        });
        end.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> av, android.view.View v, int pos, long id) { sp.edit().putInt("end", pos).apply(); }
            @Override public void onNothingSelected(android.widget.AdapterView<?> av) {}
        });
        applySpeed(SPEEDS[speed.getSelectedItemPosition()]);
        work(() -> {
            byte[] buf = new byte[4096];
            try {
                while (running) {
                    int n = port.read(buf, 100);
                    if (n <= 0) continue;
                    synchronized (lock) {
                        for (int i = 0; i < n; i++) {
                            int b = buf[i] & 0xFF;
                            hexOut.append(String.format("%02X ", b));
                            if (b == '\n' || b == '\r') { if (b == '\n' || textOut.length() == 0 || textOut.charAt(textOut.length() - 1) != '\n') textOut.append('\n'); }
                            else if (b >= 32 && b < 127) textOut.append((char) b);
                            else textOut.append('·');
                        }
                        if (textOut.length() > 20000) textOut.delete(0, textOut.length() - 15000);
                        if (hexOut.length() > 30000) hexOut.delete(0, hexOut.length() - 20000);
                    }
                }
            } catch (Exception e) {
                status = "Stopped: " + e.getMessage();
            }
        });
        every(300, () -> { synchronized (lock) { view.setText(hex.isChecked() ? hexOut : textOut); } });
    }

    private JSONArray loadMacros() {
        try { return new JSONArray(sp.getString("macros", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    private void applySpeed(String s) {
        final String[] parts = s.split(" ");
        final int baud = Integer.parseInt(parts[0]);
        final String f = parts[1];
        a.bg.execute(() -> {
            try {
                port.setLines(false, false);
                port.setBaud(baud);
                int parity = f.charAt(1) == 'E' ? UsbSerial.PARITY_EVEN : f.charAt(1) == 'O' ? UsbSerial.PARITY_ODD : UsbSerial.PARITY_NONE;
                port.setFormat(parity, f.charAt(2) == '2' ? 2 : 1);
            } catch (Exception e) { status = "Couldn't set the speed: " + e.getMessage(); }
        });
    }

    /** Turns "\x0D", "\r", "\n", "\t" escapes into bytes. */
    static byte[] unescape(String s) {
        List<Byte> out = new ArrayList<>();
        byte[] raw = s.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < raw.length; i++) {
            if (raw[i] == '\\' && i + 1 < raw.length) {
                char c = (char) raw[i + 1];
                if (c == 'x' && i + 3 < raw.length) {
                    try { out.add((byte) Integer.parseInt(new String(raw, i + 2, 2, StandardCharsets.US_ASCII), 16)); i += 3; continue; }
                    catch (Exception ignored) {}
                }
                if (c == 'r') { out.add((byte) 13); i++; continue; }
                if (c == 'n') { out.add((byte) 10); i++; continue; }
                if (c == 't') { out.add((byte) 9); i++; continue; }
                if (c == '\\') { out.add((byte) '\\'); i++; continue; }
            }
            out.add(raw[i]);
        }
        byte[] b = new byte[out.size()];
        for (int i = 0; i < b.length; i++) b[i] = out.get(i);
        return b;
    }

    private void send(String text, int ending) {
        String e = ending == 0 ? "\r" : ending == 1 ? "\n" : ending == 2 ? "\r\n" : "";
        byte[] body = unescape(text), tail = e.getBytes(StandardCharsets.US_ASCII);
        final byte[] b = new byte[body.length + tail.length];
        System.arraycopy(body, 0, b, 0, body.length);
        System.arraycopy(tail, 0, b, body.length, tail.length);
        a.bg.execute(() -> {
            try {
                port.write(b, b.length);
                synchronized (lock) { textOut.append("\n» ").append(text).append('\n'); hexOut.append("\n» "); }
            } catch (Exception ex) { status = "Send failed: " + ex.getMessage(); }
        });
    }
}
