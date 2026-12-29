package pt.cam4;

import android.util.Base64;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.regex.*;

/** Controlo PTZ por ONVIF otimizado para Hikvision. */
class Ptz {
    private static final String ONVIF_BASE = "http" + "://www.onvif.org/";
    private static final String WSSE_BASE = "http" + "://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-";
    private static final String SOAP_ENV = "http" + "://www.w3.org/2003/05/soap-envelope";

    private final ExecutorService queue = Executors.newSingleThreadExecutor();
    private final String host, user, pass;
    private final Consumer<String> onError;
    private String ptzUrl, token;
    private long offset;
    private boolean synced;

    Ptz(String host, String user, String pass, Consumer<String> onError) {
        this.host = host; this.user = user; this.pass = pass; this.onError = onError;
    }

    void move(float x, float y, float z) {
        String action = ONVIF_BASE + "ver20/ptz/wsdl/ContinuousMove";
        String body = "<tptz:ContinuousMove xmlns:tptz=\"" + ONVIF_BASE + "ver20/ptz/wsdl\" xmlns:tt=\"" + ONVIF_BASE + "ver10/schema\">"
            + "<tptz:ProfileToken>%s</tptz:ProfileToken>"
            + "<tptz:Velocity><tt:PanTilt x=\"" + x + "\" y=\"" + y + "\"/>"
            + "<tt:Zoom x=\"" + z + "\"/></tptz:Velocity></tptz:ContinuousMove>";
        run(body, action);
    }

    void stop() {
        String action = ONVIF_BASE + "ver20/ptz/wsdl/Stop";
        String body = "<tptz:Stop xmlns:tptz=\"" + ONVIF_BASE + "ver20/ptz/wsdl\">"
            + "<tptz:ProfileToken>%s</tptz:ProfileToken>"
            + "<tptz:PanTilt>true</tptz:PanTilt><tptz:Zoom>true</tptz:Zoom></tptz:Stop>";
        run(body, action);
    }

    private void run(String body, String action) {
        queue.execute(() -> {
            try {
                if (!synced) connect();
                post(ptzUrl, String.format(body, token), action, true);
            } catch (Exception e) {
                synced = false;
                onError.accept(e.getMessage());
            }
        });
    }

    private void connect() throws Exception {
        String device = "http" + "://" + host + "/onvif/device_service";
        try {
            String t = post(device, "<tds:GetSystemDateAndTime xmlns:tds=\"" + ONVIF_BASE + "ver10/device/wsdl\"/>",
                ONVIF_BASE + "ver10/device/wsdl/GetSystemDateAndTime", false);
            String utc = find(t, "UTCDateTime>(.*?)UTCDateTime>");
            if (utc != null) {
                Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
                c.set(num(utc, "Year"), num(utc, "Month") - 1, num(utc, "Day"),
                      num(utc, "Hour"), num(utc, "Minute"), num(utc, "Second"));
                offset = c.getTimeInMillis() - System.currentTimeMillis();
            }
        } catch (Exception ignored) {}

        ptzUrl = "http" + "://" + host + "/onvif/PTZ";
        token = "Profile_1";

        try {
            String caps = post(device, "<tds:GetCapabilities xmlns:tds=\"" + ONVIF_BASE + "ver10/device/wsdl\">"
                + "<tds:Category>PTZ</tds:Category></tds:GetCapabilities>",
                ONVIF_BASE + "ver10/device/wsdl/GetCapabilities", true);
            String discoveredPtz = service(caps, "PTZ");
            if (discoveredPtz != null) ptzUrl = discoveredPtz;

            String mediaUrl = "http" + "://" + host + "/onvif/Media";
            String profiles = post(mediaUrl, "<trt:GetProfiles xmlns:trt=\"" + ONVIF_BASE + "ver10/media/wsdl\"/>",
                ONVIF_BASE + "ver10/media/wsdl/GetProfiles", true);
            for (String p : profiles.split("<(?:\\w+:)?Profiles ")) {
                if (p.contains("PTZConfiguration")) {
                    String found = find(p, "token=\"([^\"]+)\"");
                    if (found != null) { token = found; break; }
                }
            }
        } catch (Exception ignored) {}

        synced = true;
    }

    private String service(String xml, String name) {
        String url = find(xml, "<(?:\\w+:)?" + name + ">.*?XAddr>\\s*([^<\\s]+)");
        return url == null ? null : url.replaceFirst("//[^/]+", "//" + Matcher.quoteReplacement(host));
    }

    private static String find(String s, String regex) {
        Matcher m = Pattern.compile(regex, Pattern.DOTALL).matcher(s);
        return m.find() ? m.group(1) : null;
    }

    private static int num(String xml, String tag) {
        return Integer.parseInt(find(xml, tag + ">(\\d+)<"));
    }

    private String security() throws Exception {
        byte[] nonce = new byte[16];
        new SecureRandom().nextBytes(nonce);
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        String created = f.format(new Date(System.currentTimeMillis() + offset));
        MessageDigest sha = MessageDigest.getInstance("SHA-1");
        sha.update(nonce);
        sha.update(created.getBytes("UTF-8"));
        sha.update(pass.getBytes("UTF-8"));
        String name = user.replace("&", "&amp;").replace("<", "&lt;");
        return "<s:Header><wsse:Security xmlns:wsse=\"" + WSSE_BASE + "wssecurity-secext-1.0.xsd\" xmlns:wsu=\"" + WSSE_BASE + "wssecurity-utility-1.0.xsd\">"
            + "<wsse:UsernameToken><wsse:Username>" + name + "</wsse:Username>"
            + "<wsse:Password Type=\"" + WSSE_BASE + "username-token-profile-1.0#PasswordDigest\">"
            + Base64.encodeToString(sha.digest(), Base64.NO_WRAP) + "</wsse:Password>"
            + "<wsse:Nonce EncodingType=\"" + WSSE_BASE + "soap-message-security-1.0#Base64Binary\">"
            + Base64.encodeToString(nonce, Base64.NO_WRAP) + "</wsse:Nonce>"
            + "<wsu:Created>" + created + "</wsu:Created>"
            + "</wsse:UsernameToken></Security></s:Header>";
    }

    private String post(String url, String body, String action, boolean auth) throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
            + "<s:Envelope xmlns:s=\"" + SOAP_ENV + "\">"
            + (auth ? security() : "") + "<s:Body>" + body + "</s:Body></s:Envelope>";
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(4000);
            c.setReadTimeout(4000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/soap+xml; charset=utf-8; action=\"" + action + "\"");
            try (OutputStream o = c.getOutputStream()) { o.write(xml.getBytes("UTF-8")); }
            int code = c.getResponseCode();
            if (code != 200) {
                String err = "";
                try (InputStream es = c.getErrorStream()) {
                    if (es != null) {
                        Scanner s = new Scanner(es, "UTF-8").useDelimiter("\\A");
                        err = s.hasNext() ? s.next() : "";
                    }
                }
                String reason = find(err, "<(?:\\w+:)?Text[^>]*>([^<]+)");
                throw new IOException("ONVIF HTTP " + code + (reason != null ? ": " + reason : ""));
            }
            try (InputStream in = c.getInputStream()) {
                Scanner s = new Scanner(in, "UTF-8").useDelimiter("\\A");
                return s.hasNext() ? s.next() : "";
            }
        } finally {
            c.disconnect();
        }
    }
}
