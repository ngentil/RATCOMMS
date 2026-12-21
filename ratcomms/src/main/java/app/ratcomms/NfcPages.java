package app.ratcomms;

import android.app.AlertDialog;
import android.nfc.NdefMessage;
import android.nfc.NdefRecord;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.Ndef;
import android.nfc.tech.NdefFormatable;
import android.widget.EditText;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.Date;

/**
 * NFC: board tags (tap a box to see what's in it) and access cards (tap a client's card or fob to
 * add it to a group's allowed list).
 */
class NfcPages {
    static final String MIME = "application/vnd.ratcomms.board";

    private final MainActivity a;
    NfcPages(MainActivity a) { this.a = a; }

    private NfcAdapter nfc() {
        NfcAdapter n = NfcAdapter.getDefaultAdapter(a);
        if (n == null) { a.toastPage("This phone has no NFC."); return null; }
        if (!n.isEnabled()) { a.toastPage("Turn NFC on in the phone's settings first."); return null; }
        return n;
    }

    private static final int READ_FLAGS = NfcAdapter.FLAG_READER_NFC_A | NfcAdapter.FLAG_READER_NFC_B
            | NfcAdapter.FLAG_READER_NFC_F | NfcAdapter.FLAG_READER_NFC_V;

    void stopReading() {
        NfcAdapter n = NfcAdapter.getDefaultAdapter(a);
        if (n != null) try { n.disableReaderMode(a); } catch (Exception ignored) {}
    }

    // ---------------- board tags ----------------

    /** Writes the connected board's id onto an NFC sticker. */
    void writeTagPage(String node, String group) {
        NfcAdapter n = nfc();
        if (n == null) return;
        a.stopLive();
        a.page.removeAllViews();
        a.title("Write an NFC tag");
        a.text(a.page, "Hold an NFC sticker (NTAG213/215/216) flat against the back of the phone.", 15, false);
        a.text(a.page, "Stick it inside the box's lid. Tapping it later opens this board's details, even offline.", 13, false).setAlpha(0.7f);
        a.back("Cancel", () -> { stopReading(); a.boardPage(); });
        n.enableReaderMode(a, tag -> {
            String err = write(tag, node, group);
            a.runOnUiThread(() -> {
                stopReading();
                a.boardPage();
                if (err == null) a.moment("TAGGED", "box " + node + "  ·  tap to identify");
                else a.failed("Didn't write: " + err);
            });
        }, READ_FLAGS | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, null);
    }

    private String write(Tag tag, String node, String group) {
        try {
            byte[] payload = new JSONObject().put("node", node).put("group", group).toString().getBytes(StandardCharsets.UTF_8);
            NdefMessage msg = new NdefMessage(new NdefRecord[]{
                    NdefRecord.createMime(MIME, payload),
                    NdefRecord.createApplicationRecord(a.getPackageName())});
            Ndef nd = Ndef.get(tag);
            if (nd != null) {
                nd.connect();
                if (!nd.isWritable()) { nd.close(); return "the tag is locked"; }
                if (nd.getMaxSize() < msg.toByteArray().length) { nd.close(); return "the tag is too small"; }
                nd.writeNdefMessage(msg);
                nd.close();
                return null;
            }
            NdefFormatable f = NdefFormatable.get(tag);
            if (f != null) {
                f.connect();
                f.format(msg);
                f.close();
                return null;
            }
            return "this kind of tag can't hold data";
        } catch (Exception e) {
            return e.getMessage() == null ? "hold it still and try again" : e.getMessage();
        }
    }

    /** Reads a board tag from an NDEF intent; null if it isn't one of ours. */
    static JSONObject parse(android.content.Intent i) {
        try {
            android.os.Parcelable[] raw = i.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES);
            if (raw == null) return null;
            for (android.os.Parcelable p : raw)
                for (NdefRecord r : ((NdefMessage) p).getRecords())
                    if (r.getTnf() == NdefRecord.TNF_MIME_MEDIA && MIME.equals(new String(r.getType(), StandardCharsets.US_ASCII)))
                        return new JSONObject(new String(r.getPayload(), StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
        return null;
    }

    /** What the phone knows about a tagged board: works with no cable and no signal. */
    void tagPage(JSONObject tag) {
        a.stopLive();
        a.page.removeAllViews();
        String node = tag.optString("node");
        JSONObject g = a.store.groupOf(node);
        JSONObject b = g == null ? null : Store.boardIn(g, node);
        if (b == null) {
            a.title("Board " + node);
            JSONObject gg = a.store.group(tag.optString("group"));
            a.text(a.page, gg != null ? "Group " + gg.optString("name") + ", but this phone has no details for this board."
                    : "This board isn't in any group on this phone. Restore your backup, or plug the board in.", 15, false);
            a.button(a.page, "Home", v -> a.home());
            return;
        }
        a.title(b.optString("name"));
        Boards.Board bd = Boards.byId(b.optString("board"));
        LinearLayout c = a.card();
        a.text(c, SetupWizard.shownRole(b.optString("role")) + " in group " + g.optString("name"), 16, true);
        a.text(c, (bd != null ? bd.shown() : "Ratcomms module") + " · node " + node, 14, false);
        long up = b.optLong("updated");
        if (up > 0) a.text(c, "Last changed " + DateFormat.getDateTimeInstance().format(new Date(up)), 13, false).setAlpha(0.7f);
        LinearLayout w = a.card();
        a.text(w, "Wiring", 16, true);
        JSONArray ins = b.optJSONArray("inputs"), outs = b.optJSONArray("outputs");
        for (int i = 0; ins != null && i < ins.length(); i++) {
            JSONObject x = ins.optJSONObject(i);
            a.text(w, "IN" + x.optInt("ch") + " · " + x.optString("name") + (x.has("pin") && bd != null ? " → " + bd.label(x.optInt("pin")) : "")
                    + (x.has("kind") ? " (" + x.optString("kind") + ")" : "") + (x.has("dev") ? " · " + x.optString("dev") : ""), 14, false);
        }
        for (int i = 0; outs != null && i < outs.length(); i++) {
            JSONObject x = outs.optJSONObject(i);
            a.text(w, "OUT" + x.optInt("ch") + " · " + x.optString("name") + (x.has("pin") && bd != null ? " → " + bd.label(x.optInt("pin")) : "")
                    + (x.has("driven") ? " ← " + x.optString("driven") : ""), 14, false);
        }
        JSONObject wgj = b.optJSONObject("wiegand");
        if (wgj != null && bd != null)
            a.text(w, "Card reader: D0 → " + bd.label(wgj.optInt("d0")) + ", D1 → " + bd.label(wgj.optInt("d1")), 14, false);
        if ((ins == null || ins.length() == 0) && (outs == null || outs.length() == 0)) a.text(w, "Nothing wired.", 14, false);
        a.text(a.page, "Plug the board in (or connect over Bluetooth) to change anything.", 13, false).setAlpha(0.7f);
        a.button(a.page, "Home", v -> a.home());
    }

    // ---------------- access cards ----------------

    private Runnable cardsBack;

    /** The group's cards, with Back going to the page that opened them. */
    void cardsPage(String groupId, Runnable back) {
        cardsBack = back;
        cardsPage(groupId);
    }

    void cardsPage(String groupId) {
        a.stopLive();
        stopReading();
        a.page.removeAllViews();
        JSONObject g = a.store.group(groupId);
        if (g == null) { a.home(); return; }
        a.title("Cards · " + g.optString("name"));
        a.text(a.page, "Cards and fobs allowed on this group's card readers. After changing the list, plug in "
                + "(or connect to) each reader board and tap \"Send cards to this board\".", 14, false);
        JSONArray cs = a.store.cards(groupId);
        LinearLayout c = a.card();
        if (cs.length() == 0) a.text(c, "No cards yet.", 14, false);
        for (int i = 0; i < cs.length(); i++) {
            final JSONObject x = cs.optJSONObject(i);
            android.widget.TextView t = a.text(c, "• " + x.optString("name") + "  ·  " + x.optString("uid"), 15, false);
            t.setOnLongClickListener(v -> {
                a.confirm("Remove " + x.optString("name") + "?", "It stops working once the readers get the new list.", () -> {
                    try { a.store.removeCard(groupId, x.optString("uid")); a.backupSoon(); } catch (Exception ignored) {}
                    cardsPage(groupId);
                });
                return true;
            });
        }
        if (cs.length() > 0) a.text(a.page, "Long-press a card to remove it.", 12, false).setAlpha(0.6f);
        a.button(a.page, "Tap cards to add them", v -> enrolPage(groupId));
        a.back(() -> {
            Runnable b = cardsBack;
            cardsBack = null;
            if (b != null) b.run();
            else if (a.node != null && a.info != null) a.securityPage();
            else a.home();
        });
    }

    private void enrolPage(String groupId) {
        NfcAdapter n = nfc();
        if (n == null) return;
        a.page.removeAllViews();
        a.title("Tap a card");
        a.text(a.page, "Hold each card or fob against the back of the phone. Works with tap cards (MIFARE, DESFire, NTAG "
                + "and other 13.56 MHz). Old 125 kHz prox fobs can't be read by a phone: read those with a card reader "
                + "on a board instead (Card reader tester).", 14, false);
        a.back("Done", () -> { stopReading(); cardsPage(groupId); });
        n.enableReaderMode(a, tag -> {
            byte[] id = tag.getId();
            final String uid = EspLoader.hex(id, 0, id.length).toUpperCase();
            a.runOnUiThread(() -> askName(groupId, uid, () -> enrolPage(groupId)));
        }, READ_FLAGS | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK | NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS, null);
    }

    /** Asks for a name, then saves the card. Used by NFC enrolment and the Wiegand tester. */
    void askName(String groupId, String uid, Runnable then) {
        if (uid.length() < 6) { a.toastPage("That card's number is too short to use."); return; }
        String known = a.store.cardName(groupId, uid);
        final EditText e = new EditText(a);
        e.setHint("e.g. Dave's fob");
        if (known != null) e.setText(known);
        new AlertDialog.Builder(a)
                .setTitle(known != null ? "Already added: rename?" : "Card " + uid)
                .setView(e)
                .setPositiveButton("Save", (d, w) -> {
                    String name = e.getText().toString().trim();
                    try {
                        a.store.putCard(groupId, uid, name.isEmpty() ? "Card " + uid.substring(Math.max(0, uid.length() - 4)) : name);
                        a.backupSoon();
                        a.toastPage("Saved ✓ Tap the next card.");
                    } catch (Exception ex) { a.failed("Couldn't save: " + ex.getMessage()); }
                    if (then != null) then.run();
                })
                .setNegativeButton("Skip", (d, w) -> { if (then != null) then.run(); })
                .show();
    }
}
