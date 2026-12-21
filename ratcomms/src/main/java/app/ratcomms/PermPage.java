package app.ratcomms;

import android.Manifest;
import android.os.Build;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** What the app may use and why: shown once on first open, and from Settings. Every one can be skipped. */
class PermPage extends LivePage {
    static final String[] LOCATION = {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION};

    private final boolean first;

    PermPage(MainActivity a, boolean first) { super(a); this.first = first; }

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        a.title("Permissions");
        a.text(a.page, "Allow what you'll use. Skip any of them and the app asks again when a tool needs it.", 14, false);
        one("Location", "Range test, heat map and site survey map", LOCATION);
        if (Build.VERSION.SDK_INT >= 31) one("Bluetooth", "Connecting to boards without a cable", BlePages.perms());
        one("Camera", "Relay finder: sees which relay's light came on", Manifest.permission.CAMERA);
        one("Microphone", "Relay finder: hears which relay clicked", Manifest.permission.RECORD_AUDIO);
        LinearLayout c = a.card();
        a.text(c, "Saving files", 16, true);
        a.text(c, Build.VERSION.SDK_INT >= 29 ? "Nothing to allow. Reports are saved in Downloads, in a " + Product.NAME + " folder."
                : "Asked the first time you save a report. Reports go in Downloads, in a " + Product.NAME + " folder.", 13, false).setTextColor(Cine.DIM);
        if (first) a.rootPage(); else a.back(a::settingsPage);
        a.mainButton(a.page, first ? "Continue" : "Done", v -> {
            a.settings.edit().putBoolean("perms_shown", true).apply();
            if (first) a.firstOpenDone(); else a.settingsPage();
        });
    }

    private void one(String name, String why, String... perms) {
        LinearLayout c = a.card();
        LinearLayout row = new LinearLayout(a);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        LinearLayout t = new LinearLayout(a);
        t.setOrientation(LinearLayout.VERTICAL);
        row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        a.text(t, name, 16, true);
        a.text(t, why, 13, false).setTextColor(Cine.DIM);
        if (a.allowed(perms)) {
            TextView ok = a.text(row, "Allowed", 14, true);
            ok.setTextColor(0xFF7FD08A);
        } else {
            boolean blocked = a.blocked(perms);
            Button b = a.button(row, blocked ? "Settings" : "Allow", v -> { if (blocked) a.openAppSettings(); else a.ask(perms); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, 46 * a.dp);
            lp.leftMargin = 12 * a.dp;
            b.setLayoutParams(lp);
            b.setPadding(16 * a.dp, 0, 16 * a.dp, 0);
        }
        c.addView(row);
    }
}
