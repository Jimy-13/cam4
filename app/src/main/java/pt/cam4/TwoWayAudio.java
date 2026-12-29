package pt.cam4;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Envio de voz Push-to-Talk para videoporteiro Hikvision via ISAPI TwoWayAudio (G.711 u-law 8kHz). */
class TwoWayAudio {
    private final String host, user, pass;
    private final Consumer<String> onError;
    private volatile boolean talking;
    private Thread worker;

    TwoWayAudio(String host, String user, String pass, Consumer<String> onError) {
        this.host = host; this.user = user; this.pass = pass; this.onError = onError;
    }

    @SuppressLint("MissingPermission")
    void startTalking() {
        if (talking) return;
        talking = true;
        worker = new Thread(() -> {
            AudioRecord recorder = null;
            HttpURLConnection streamConn = null;
            try {
                // 1. Abrir canal de audio bidirecional no videoporteiro
                sendCommand("PUT", "/ISAPI/System/TwoWayAudio/channels/1/open", "");

                // 2. Iniciar stream de envio de audio (G.711 ulaw, 8000Hz, mono)
                String path = "/ISAPI/System/TwoWayAudio/channels/1/audioData";
                URL url = new URL("http" + "://" + host + path);
                String wwwAuth = getDigestChallenge("PUT", path);
                if (wwwAuth == null) throw new IOException("Sem autenticacao audio");

                streamConn = (HttpURLConnection) url.openConnection();
                streamConn.setConnectTimeout(3000);
                streamConn.setRequestMethod("PUT");
                streamConn.setDoOutput(true);
                streamConn.setChunkedStreamingMode(320);
                streamConn.setRequestProperty("Content-Type", "application/octet-stream");
                streamConn.setRequestProperty("Authorization", buildDigestHeader("PUT", path, wwwAuth));

                int minBuf = AudioRecord.getMinBufferSize(8000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                recorder = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 8000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(minBuf, 1600));
                recorder.startRecording();

                OutputStream out = streamConn.getOutputStream();
                short[] pcm = new short[320];
                byte[] ulaw = new byte[320];

                while (talking) {
                    int read = recorder.read(pcm, 0, pcm.length);
                    if (read > 0) {
                        for (int i = 0; i < read; i++) ulaw[i] = linearToUlaw(pcm[i]);
                        out.write(ulaw, 0, read);
                        out.flush();
                    }
                }
            } catch (Exception e) {
                if (talking) onError.accept("Audio: " + e.getMessage());
            } finally {
                if (recorder != null) {
                    try { recorder.stop(); recorder.release(); } catch (Exception ignored) {}
                }
                if (streamConn != null) {
                    try { streamConn.disconnect(); } catch (Exception ignored) {}
                }
                try { sendCommand("PUT", "/ISAPI/System/TwoWayAudio/channels/1/close", ""); } catch (Exception ignored) {}
            }
        });
        worker.start();
    }

    void stopTalking() {
        talking = false;
    }

    private void sendCommand(String method, String path, String body) throws Exception {
        String wwwAuth = getDigestChallenge(method, path);
        URL url = new URL("http" + "://" + host + path);
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(3000);
        c.setReadTimeout(3000);
        c.setRequestMethod(method);
        if (wwwAuth != null) c.setRequestProperty("Authorization", buildDigestHeader(method, path, wwwAuth));
        if (!body.isEmpty()) {
            c.setDoOutput(true);
            try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
        }
        c.getResponseCode();
        c.disconnect();
    }

    private String getDigestChallenge(String method, String path) throws Exception {
        URL url = new URL("http" + "://" + host + path);
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(3000);
        c.setRequestMethod(method);
        int code = c.getResponseCode();
        String auth = c.getHeaderField("WWW-Authenticate");
        c.disconnect();
        return (code == 401 && auth != null) ? auth : null;
    }

    private static byte linearToUlaw(short sample) {
        int sign = (sample >> 8) & 0x80;
        if (sign != 0) sample = (short) -sample;
        if (sample > 32635) sample = 32635;
        sample = (short) (sample + 0x84);
        int exponent = 7;
        for (int expMask = 0x4000; (sample & expMask) == 0 && exponent > 0; exponent--, expMask >>= 1) {}
        int mantissa = (sample >> (exponent + 3)) & 0x0F;
        return (byte) ~(sign | (exponent << 4) | mantissa);
    }

    private String buildDigestHeader(String method, String uri, String header) throws Exception {
        String realm = extractParam(header, "realm");
        String nonce = extractParam(header, "nonce");
        String qop = extractParam(header, "qop");
        String opaque = extractParam(header, "opaque");
        String nc = "00000001";
        byte[] cnonceBytes = new byte[8];
        new SecureRandom().nextBytes(cnonceBytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : cnonceBytes) sb.append(String.format("%02x", b));
        String cnonce = sb.toString();

        String ha1 = md5(user + ":" + realm + ":" + pass);
        String ha2 = md5(method + ":" + uri);
        String response = (qop != null && qop.contains("auth"))
            ? md5(ha1 + ":" + nonce + ":" + nc + ":" + cnonce + ":auth:" + ha2)
            : md5(ha1 + ":" + nonce + ":" + ha2);

        StringBuilder auth = new StringBuilder("Digest ");
        auth.append("username=\"").append(user).append("\", realm=\"").append(realm)
            .append("\", nonce=\"").append(nonce).append("\", uri=\"").append(uri).append("\", ");
        if (qop != null && qop.contains("auth")) {
            auth.append("qop=auth, nc=").append(nc).append(", cnonce=\"").append(cnonce).append("\", ");
        }
        auth.append("response=\"").append(response).append("\"");
        if (opaque != null) auth.append(", opaque=\"").append(opaque).append("\"");
        return auth.toString();
    }

    private static String extractParam(String header, String key) {
        Matcher m = Pattern.compile(key + "=\"([^\"]+)\"").matcher(header);
        if (m.find()) return m.group(1);
        Matcher m2 = Pattern.compile(key + "=([^,\\s]+)").matcher(header);
        return m2.find() ? m2.group(1) : null;
    }

    private static String md5(String s) throws Exception {
        byte[] digest = MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
