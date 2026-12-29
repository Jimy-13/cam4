package pt.cam4;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Arrays;
import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.util.VLCVideoLayout;

public class MainActivity extends Activity {
    private final FrameLayout[] cells = new FrameLayout[4];
    private final VLCVideoLayout[] views = new VLCVideoLayout[4];
    private final TextView[] labels = new TextView[4];
    private final LinearLayout[] rows = new LinearLayout[2];
    private final MediaPlayer[] players = new MediaPlayer[4];
    private LibVLC vlc;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private int full = -1;
    private Ptz ptz;
    private TwoWayAudio intercom;
    private boolean moving;
    private LinearLayout ptzOverlay;
    private Button defaultPtzBtn;
    private Button micBtn;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("cams", MODE_PRIVATE);
        vlc = new LibVLC(this, new ArrayList<>(Arrays.asList("--rtsp-tcp", "--network-caching=600")));

        FrameLayout master = new FrameLayout(this);
        master.setBackgroundColor(Color.BLACK);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < 4; i++) {
            if (i % 2 == 0) {
                rows[i / 2] = new LinearLayout(this);
                root.addView(rows[i / 2], new LinearLayout.LayoutParams(-1, 0, 1));
            }
            final int n = i;
            cells[i] = new FrameLayout(this);
            cells[i].setPadding(4, 4, 4, 4);
            cells[i].setFocusable(true);
            cells[i].setOnFocusChangeListener((v, f) -> v.setBackgroundColor(f && full < 0 ? Color.YELLOW : Color.BLACK));
            cells[i].setOnClickListener(v -> showFull(full < 0 ? n : -1));
            cells[i].setOnLongClickListener(v -> { edit(); return true; });
            views[i] = new VLCVideoLayout(this);
            views[i].setFocusable(false);
            views[i].setDescendantFocusability(FrameLayout.FOCUS_BLOCK_DESCENDANTS);
            cells[i].addView(views[i]);
            labels[i] = new TextView(this);
            labels[i].setTextColor(Color.WHITE);
            labels[i].setPadding(16, 8, 16, 8);
            cells[i].addView(labels[i], new FrameLayout.LayoutParams(-2, -2));
            rows[i / 2].addView(cells[i], new LinearLayout.LayoutParams(0, -1, 1));
        }
        master.addView(root, new FrameLayout.LayoutParams(-1, -1));

        ptzOverlay = buildPtzOverlay();
        ptzOverlay.setVisibility(View.GONE);
        FrameLayout.LayoutParams overlayParams = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        overlayParams.setMargins(0, 0, 36, 36);
        master.addView(ptzOverlay, overlayParams);

        micBtn = buildMicButton();
        micBtn.setVisibility(View.GONE);
        FrameLayout.LayoutParams micParams = new FrameLayout.LayoutParams(160, 160, Gravity.BOTTOM | Gravity.END);
        micParams.setMargins(0, 0, 48, 48);
        master.addView(micBtn, micParams);

        setContentView(master);
        cells[0].requestFocus();
        if (prefs.getString("url0", "").isEmpty()) edit();
    }

    private Button buildMicButton() {
        Button b = new Button(this);
        b.setText("🎤");
        b.setTextSize(32f);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.argb(210, 40, 40, 40));
        b.setFocusable(true);

        b.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 101);
                    return true;
                }
                v.setBackgroundColor(Color.rgb(210, 30, 30));
                if (intercom != null) intercom.startTalking();
                toast("A falar...");
            } else if (event.getAction() == MotionEvent.ACTION_UP || event.getAction() == MotionEvent.ACTION_CANCEL) {
                v.setBackgroundColor(Color.argb(210, 40, 40, 40));
                if (intercom != null) intercom.stopTalking();
            }
            return true;
        });
        return b;
    }

    private LinearLayout buildPtzOverlay() {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.HORIZONTAL);
        container.setGravity(Gravity.CENTER_VERTICAL);
        container.setBackgroundColor(Color.argb(170, 20, 20, 20));
        container.setPadding(16, 16, 16, 16);

        GridLayout dpad = new GridLayout(this);
        dpad.setRowCount(3);
        dpad.setColumnCount(3);
        dpad.addView(new View(this), gridParams(0, 0));
        dpad.addView(makePtzButton("▲", 0f, 0.5f, 0f), gridParams(0, 1));
        dpad.addView(new View(this), gridParams(0, 2));
        dpad.addView(makePtzButton("◀", -0.5f, 0f, 0f), gridParams(1, 0));
        defaultPtzBtn = makePtzButton("■", 0f, 0f, 0f);
        dpad.addView(defaultPtzBtn, gridParams(1, 1));
        dpad.addView(makePtzButton("▶", 0.5f, 0f, 0f), gridParams(1, 2));
        dpad.addView(new View(this), gridParams(2, 0));
        dpad.addView(makePtzButton("▼", 0f, -0.5f, 0f), gridParams(2, 1));
        dpad.addView(new View(this), gridParams(2, 2));
        container.addView(dpad);

        LinearLayout zoomBox = new LinearLayout(this);
        zoomBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams zp = new LinearLayout.LayoutParams(-2, -2);
        zp.setMargins(20, 0, 0, 0);
        zoomBox.addView(makePtzButton("Z +", 0f, 0f, 0.5f));
        Button zOut = makePtzButton("Z -", 0f, 0f, -0.5f);
        LinearLayout.LayoutParams btnMargin = new LinearLayout.LayoutParams(110, 80);
        btnMargin.setMargins(0, 10, 0, 0);
        zOut.setLayoutParams(btnMargin);
        zoomBox.addView(zOut);
        container.addView(zoomBox, zp);
        return container;
    }

    private GridLayout.LayoutParams gridParams(int r, int c) {
        GridLayout.LayoutParams p = new GridLayout.LayoutParams(GridLayout.spec(r), GridLayout.spec(c));
        p.width = 95; p.height = 80; p.setMargins(4, 4, 4, 4);
        return p;
    }

    private Button makePtzButton(String label, float x, float y, float z) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(16f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.argb(200, 60, 60, 60));
        b.setLayoutParams(new LinearLayout.LayoutParams(110, 80));
        b.setFocusable(true);
        b.setPadding(0, 0, 0, 0);

        b.setOnFocusChangeListener((v, hasFocus) -> {
            v.setBackgroundColor(hasFocus ? Color.rgb(230, 180, 0) : Color.argb(200, 60, 60, 60));
            ((Button) v).setTextColor(hasFocus ? Color.BLACK : Color.WHITE);
            if (!hasFocus) halt();
        });

        b.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    if (x == 0f && y == 0f && z == 0f) { if (ptz != null) ptz.stop(); moving = false; }
                    else if (ptz != null) { moving = true; ptz.move(x, y, z); }
                } else if (event.getAction() == KeyEvent.ACTION_UP) halt();
                return true;
            }
            return false;
        });

        b.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                if (x == 0f && y == 0f && z == 0f) { if (ptz != null) ptz.stop(); moving = false; }
                else if (ptz != null) { moving = true; ptz.move(x, y, z); }
            } else if (event.getAction() == MotionEvent.ACTION_UP || event.getAction() == MotionEvent.ACTION_CANCEL) halt();
            return true;
        });
        return b;
    }

    private boolean isHomeNetwork() {
        String homeSsid = prefs.getString("homeSsid", "").trim();
        if (homeSsid.isEmpty()) return true;
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkInfo net = cm != null ? cm.getActiveNetworkInfo() : null;
        if (net == null || net.getType() != ConnectivityManager.TYPE_WIFI) return false;
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        WifiInfo info = wm != null ? wm.getConnectionInfo() : null;
        String ssid = info != null ? info.getSSID().replace("\"", "") : "";
        return ssid.equalsIgnoreCase(homeSsid);
    }

    private String url(int i) {
if (!isHomeNetwork()) {
String ext = prefs.getString("extUrl" + i, "");
if (!ext.isEmpty()) return ext;
}
return prefs.getString("url" + i, "");
}
@Override protected void onStart() { super.onStart(); startAll(); }
@Override protected void onStop() { super.onStop(); stopAll(); }
private int ptzIndex() {
try { return Integer.parseInt(prefs.getString("ptzCam", "")) - 1; }
catch (NumberFormatException e) { return -1; }
}
private int doorIndex() {
try { return Integer.parseInt(prefs.getString("doorCam", "2")) - 1; }
catch (NumberFormatException e) { return 1; }
}
private void halt() {
if (moving && ptz != null) ptz.stop();
moving = false;
}
private void toast(String t) { Toast.makeText(this, t, Toast.LENGTH_SHORT).show(); }
private void startAll() {
stopAll();
String host = prefs.getString("ptzHost", "");
ptz = host.isEmpty() ? null : new Ptz(host, prefs.getString("ptzUser", ""),
prefs.getString("ptzPass", ""), m -> runOnUiThread(() -> toast("PTZ: " + m)));
String doorUrl = url(doorIndex());
try {
Uri du = Uri.parse(doorUrl);
if (du.getHost() != null) {
String dUser = "admin", dPass = "mouroes335";
if (du.getUserInfo() != null && du.getUserInfo().contains(":")) {
String[] p = du.getUserInfo().split(":", 2);
dUser = p[0]; dPass = p[1];
}
intercom = new TwoWayAudio(du.getHost() + ":80", dUser, dPass, m -> runOnUiThread(() -> toast(m)));
}
} catch (Exception ignored) {}
for (int i = 0; i < 4; i++) {
String u = url(i);
labels[i].setText("Camara " + (i + 1) + (u.isEmpty() ? " (sem endereco)" : ""));
if (!u.isEmpty()) start(i, u);
}
}
private void start(int i, String u) {
MediaPlayer p = new MediaPlayer(vlc);
players[i] = p;
p.attachViews(views[i], null, false, true);
p.setVolume(full == i ? 100 : 0);
p.setEventListener(ev -> {
if (players[i] != p) return;
if (ev.type == MediaPlayer.Event.Playing) {
labels[i].setText("Camara " + (i + 1));
p.setVolume(full == i ? 100 : 0);
}
if (ev.type == MediaPlayer.Event.EncounteredError || ev.type == MediaPlayer.Event.EndReached) {
labels[i].setText("Camara " + (i + 1) + ": sem ligacao, a tentar de novo");
retry(i, p);
}
});
Media media = new Media(vlc, Uri.parse(u));
media.addOption(":rtsp-tcp");
media.addOption(":network-caching=600");
p.setMedia(media);
media.release();
p.play();
}
private void close(MediaPlayer p) {
p.setEventListener(null);
p.stop();
p.detachViews();
p.release();
}
private void retry(int i, MediaPlayer old) {
handler.postDelayed(() -> {
if (players[i] != old) return;
close(old);
start(i, url(i));
}, 5000);
}
private void stopAll() {
halt();
if (intercom != null) intercom.stopTalking();
handler.removeCallbacksAndMessages(null);
for (int i = 0; i < 4; i++) {
if (players[i] != null) close(players[i]);
players[i] = null;
}
}
@Override protected void onDestroy() {
vlc.release();
super.onDestroy();
}
private void showFull(int n) {
halt();
if (intercom != null) intercom.stopTalking();
int previous = full;
full = n;
for (int i = 0; i < 4; i++) {
cells[i].setVisibility(n < 0 || n == i ? View.VISIBLE : View.GONE);
if (players[i] != null) players[i].setVolume(n == i ? 100 : 0);
}
for (int r = 0; r < 2; r++) rows[r].setVisibility(n < 0 || n / 2 == r ? View.VISIBLE : View.GONE);
boolean showPtz = (n >= 0 && n == ptzIndex() && ptz != null);
ptzOverlay.setVisibility(showPtz ? View.VISIBLE : View.GONE);
boolean showMic = (n >= 0 && n == doorIndex() && intercom != null);
micBtn.setVisibility(showMic ? View.VISIBLE : View.GONE);
if (n < 0) {
cells[previous].requestFocus();
cells[previous].setBackgroundColor(Color.YELLOW);
} else if (showPtz) {
cells[n].setBackgroundColor(Color.BLACK);
defaultPtzBtn.requestFocus();
} else {
cells[n].requestFocus();
cells[n].setBackgroundColor(Color.BLACK);
}
}
private void edit() {
LinearLayout box = new LinearLayout(this);
box.setOrientation(LinearLayout.VERTICAL);
EditText[] fields = new EditText[4];
for (int i = 0; i < 4; i++) {
fields[i] = new EditText(this);
fields[i].setSingleLine();
fields[i].setHint("Casa - Camara " + (i + 1) + ": rtsp://...");
fields[i].setText(prefs.getString("url" + i, ""));
box.addView(fields[i]);
}
EditText ssidField = new EditText(this);
ssidField.setSingleLine();
ssidField.setHint("Nome Wi-Fi de Casa (para troca auto)");
ssidField.setText(prefs.getString("homeSsid", ""));
box.addView(ssidField);
EditText[] extFields = new EditText[4];
for (int i = 0; i < 4; i++) {
extFields[i] = new EditText(this);
extFields[i].setSingleLine();
extFields[i].setHint("Rua (4G) - Camara " + (i + 1) + ": rtsp://...");
extFields[i].setText(prefs.getString("extUrl" + i, ""));
box.addView(extFields[i]);
}
String[] keys = {"ptzCam", "ptzHost", "ptzUser", "ptzPass", "doorCam"};
String[] hints = {"Numero da camara PTZ (1-4)", "PTZ: ip:porta (ex. 192.168.1.252:80)",
"PTZ: utilizador", "PTZ: password", "Numero do Videoporteiro (ex. 2)"};
EditText[] extra = new EditText[5];
for (int i = 0; i < 5; i++) {
extra[i] = new EditText(this);
extra[i].setSingleLine();
extra[i].setHint(hints[i]);
extra[i].setText(prefs.getString(keys[i], ""));
if (i == 3) extra[i].setInputType(android.text.InputType.TYPE_CLASS_TEXT
| android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
box.addView(extra[i]);
}
ScrollView scroll = new ScrollView(this);
scroll.addView(box);
new AlertDialog.Builder(this).setTitle("Configuracao Camaras").setView(scroll)
.setPositiveButton("Guardar", (d, w) -> {
SharedPreferences.Editor e = prefs.edit();
for (int i = 0; i < 4; i++) e.putString("url" + i, fields[i].getText().toString().trim());
e.putString("homeSsid", ssidField.getText().toString().trim());
for (int i = 0; i < 4; i++) e.putString("extUrl" + i, extFields[i].getText().toString().trim());
for (int i = 0; i < 5; i++) e.putString(keys[i], extra[i].getText().toString().trim());
e.apply();
startAll();
})
.setNegativeButton("Cancelar", null).show();
}
@Override public boolean onKeyDown(int code, KeyEvent ev) {
if (code == KeyEvent.KEYCODE_MENU) { edit(); return true; }
return super.onKeyDown(code, ev);
}
@Override public void onBackPressed() {
if (full >= 0) showFull(-1); else super.onBackPressed();
}
}
