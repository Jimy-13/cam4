package pt.cam4;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.net.Uri;
import java.net.URLDecoder;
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
    private boolean zoomMode, moving;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("cams", MODE_PRIVATE);
        vlc = new LibVLC(this, new ArrayList<>(Arrays.asList("--rtsp-tcp", "--no-audio", "--network-caching=600")));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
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
        setContentView(root);
        cells[0].requestFocus();
        if (url(0).isEmpty()) edit();
    }

    private String url(int i) { return prefs.getString("url" + i, ""); }

    @Override protected void onStart() { super.onStart(); startAll(); }
    @Override protected void onStop() { super.onStop(); stopAll(); }

    private int ptzIndex() {
        try { return Integer.parseInt(prefs.getString("ptzCam", "")) - 1; }
        catch (NumberFormatException e) { return -1; }
    }

    private void halt() {
        if (moving && ptz != null) ptz.stop();
        moving = false;
    }

    private void toast(String t) { Toast.makeText(this, t, Toast.LENGTH_SHORT).show(); }

    @Override public boolean dispatchKeyEvent(KeyEvent ev) {
        if (full < 0 || full != ptzIndex() || ptz == null) return super.dispatchKeyEvent(ev);
        boolean down = ev.getAction() == KeyEvent.ACTION_DOWN;
        float x = 0, y = 0, z = 0, v = 0.5f;
        switch (ev.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_LEFT: x = -v; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: x = v; break;
            case KeyEvent.KEYCODE_DPAD_UP: if (zoomMode) z = v; else y = v; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: if (zoomMode) z = -v; else y = -v; break;
            case KeyEvent.KEYCODE_CHANNEL_UP: z = v; break;
            case KeyEvent.KEYCODE_CHANNEL_DOWN: z = -v; break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (down && ev.getRepeatCount() == 0) {
                    zoomMode = !zoomMode;
                    toast(zoomMode ? "Cima/baixo: zoom" : "Setas: mover");
                }
                return true;
            default: return super.dispatchKeyEvent(ev);
        }
        if (!down) halt();
        else if (ev.getRepeatCount() == 0) { moving = true; ptz.move(x, y, z); }
        return true;
    }

    private void startAll() {
        stopAll();
        String host = prefs.getString("ptzHost", "");
        ptz = host.isEmpty() ? null : new Ptz(host, prefs.getString("ptzUser", ""),
            prefs.getString("ptzPass", ""), m -> runOnUiThread(() -> toast("PTZ: " + m)));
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
        p.setEventListener(ev -> {
            if (players[i] != p) return;
            if (ev.type == MediaPlayer.Event.Playing) labels[i].setText("Camara " + (i + 1));
            if (ev.type == MediaPlayer.Event.EncounteredError || ev.type == MediaPlayer.Event.EndReached) {
                labels[i].setText("Camara " + (i + 1) + ": sem ligacao, a tentar de novo");
                retry(i, p);
            }
        });

        String cleanUrl = u;
        String user = null;
        String pass = null;

        try {
            Uri parsed = Uri.parse(u);
            String userInfo = parsed.getEncodedUserInfo();
            if (userInfo != null && userInfo.contains(":")) {
                String[] parts = userInfo.split(":", 2);
                user = URLDecoder.decode(parts[0], "UTF-8");
                pass = URLDecoder.decode(parts[1], "UTF-8");
                cleanUrl = u.replaceFirst("://" + java.util.regex.Pattern.quote(userInfo) + "@", "://");
            }
        } catch (Exception ignored) {}

        Media media = new Media(vlc, Uri.parse(cleanUrl));
        media.addOption(":rtsp-tcp");
        media.addOption(":no-audio");
        media.addOption(":network-caching=600");
        if (user != null && pass != null) {
            media.addOption(":rtsp-user=" + user);
            media.addOption(":rtsp-pwd=" + pass);
        }
        media.setHWDecoderEnabled(false, false);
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
        zoomMode = false;
        int previous = full;
        full = n;
        for (int i = 0; i < 4; i++) cells[i].setVisibility(n < 0 || n == i ? View.VISIBLE : View.GONE);
        for (int r = 0; r < 2; r++) rows[r].setVisibility(n < 0 || n / 2 == r ? View.VISIBLE : View.GONE);
        int target = n < 0 ? previous : n;
        cells[target].requestFocus();
        cells[target].setBackgroundColor(n < 0 ? Color.YELLOW : Color.BLACK);
        if (n >= 0 && n == ptzIndex() && ptz != null) toast("PTZ: setas movem, OK muda para zoom, Voltar sai");
    }

    private void edit() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        EditText[] fields = new EditText[4];
        for (int i = 0; i < 4; i++) {
            fields[i] = new EditText(this);
            fields[i].setSingleLine();
            fields[i].setHint("Camara " + (i + 1) + ": rtsp://user:pass@ip:554/...");
            fields[i].setText(url(i));
            box.addView(fields[i]);
        }
        String[] keys = {"ptzCam", "ptzHost", "ptzUser", "ptzPass"};
        String[] hints = {"Numero da camara PTZ (1-4)", "PTZ: ip:porta ONVIF (ex. 192.168.1.103:80)",
            "PTZ: utilizador ONVIF", "PTZ: password ONVIF"};
        EditText[] extra = new EditText[4];
        for (int i = 0; i < 4; i++) {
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
        new AlertDialog.Builder(this).setTitle("Enderecos RTSP").setView(scroll)
            .setPositiveButton("Guardar", (d, w) -> {
                SharedPreferences.Editor e = prefs.edit();
                for (int i = 0; i < 4; i++) e.putString("url" + i, fields[i].getText().toString().trim());
for (int i = 0; i < 4; i++) e.putString(keys[i], extra[i].getText().toString().trim());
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
