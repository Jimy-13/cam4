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

/** Controlo PTZ minimo por ONVIF. Os pedidos correm em fila, numa so thread. */
class Ptz {
    private final ExecutorService queue = Executors.newSingleThreadExecutor();
    private final String host, user, pass;
    private final Consumer<String> onError;
    private String ptzUrl, token;
    private long offset;

    Ptz(String host, String user, String pass, Consumer<String> onError) {
        this.host = host; this.user = user; this.pass = pass; this.onError = onError;
    }

    void move(float x, float y, float z) {
        run("<ContinuousMove xmlns=\"http://www.onvif.org/ver20/ptz/wsdl\"><ProfileToken>%s</ProfileToken>"
            + "<Velocity><PanTilt xmlns=\"http://www.onvif.org/ver10/schema\" x=\"" + x + "\" y=\"" + y + "\"/>"
            + "<Zoom xmlns=\"http://www.onvif.org/ver10/schema\" x=\"" + z + "\"/></Velocity></ContinuousMove>");
    }

    void stop() {
        run("<Stop xmlns=\"http://www.onvif.org/ver20/ptz/wsdl\"><ProfileToken>%s</ProfileToken>"
            + "<PanTilt>true</PanTilt><Zoom>true</Zoom></Stop>");
    }

    private void run(String body) {
        queue.execute(() -> {
            try {
                if (token == null) connect();
                post(ptzUrl, String.format(body, token), true);
            } catch (Exception e) {
                onError.accept(e.getMessage());
            }
        });
    }

    private void connect() throws Exception {
        String device = "http://" + host + "/onvif/device_service";
        String t = post(device, "<GetSystemDateAndTime xmlns=\"http://www.onvif.org/ver10/device/wsdl\"/>", false);
        String utc = find(t, "UTCDateTime>(.*?)UTCDateTime>");
        if (utc != null) {
            Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
            c.set(num(utc, "Year"), num(utc, "Month") - 1, num(utc, "Day"),
                  num(utc, "Hour"), num(utc, "Minute"), num(utc, "Second"));
            offset = c.getTimeInMillis() - System.currentTimeMillis();
        }
        String caps = post(device, "<GetCapabilities xmlns=\"http://www.onvif.org/ver10/device/wsdl\">"
            + "<Category>All</Category></GetCapabilities>", true);
        String media = service(caps, "Media");
        String ptz = service(caps, "PTZ");
        if (media == null || ptz == null) throw new IOException("a camara nao anuncia PTZ");
        String profiles = post(media, "<GetProfiles xmlns=\"http://www.onvif.org/ver10/media/wsdl\"/>", true);
        String found = null;
        for (String p : profiles.split("<(?:\\w+:)?Profiles ")) {
            if (p.contains("PTZConfiguration")) { found = find(p, "token=\"([^\"]+)\""); break; }
        }
        if (found == null) throw new IOException("sem perfil PTZ");
        ptzUrl = ptz;
        token = found;
    }

    /** Endereco do servico, sempre com o IP e porta escritos pelo utilizador. */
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
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        String created = f.format(new Date(System.currentTimeMillis() + offset));
        MessageDigest sha = MessageDigest.getInstance("SHA-1");
        sha.update(nonce);
        sha.update(created.getBytes("UTF-8"));
        sha.update(pass.getBytes("UTF-8"));
        String wsse = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-";
        String name = user.replace("&", "&amp;").replace("<", "&lt;");
        return "<s:Header><Security xmlns=\"" + wsse + "wssecurity-secext-1.0.xsd\"><UsernameToken>"
            + "<Username>" + name + "</Username>"
            + "<Password Type=\"" + wsse + "username-token-profile-1.0#PasswordDigest\">"
            + Base64.encodeToString(sha.digest(), Base64.NO_WRAP) + "</Password>"
            + "<Nonce>" + Base64.encodeToString(nonce, Base64.NO_WRAP) + "</Nonce>"
            + "<Created xmlns=\"" + wsse + "wssecurity-utility-1.0.xsd\">" + created + "</Created>"
            + "</UsernameToken></Security></s:Header>";
    }

    private String post(String url, String body, boolean auth) throws Exception {
        String xml = "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\">"
            + (auth ? security() : "") + "<s:Body>" + body + "</s:Body></s:Envelope>";
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(4000);
            c.setReadTimeout(4000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/soap+xml; charset=utf-8");
            try (OutputStream o = c.getOutputStream()) { o.write(xml.getBytes("UTF-8")); }
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("ONVIF HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                Scanner s = new Scanner(in, "UTF-8").useDelimiter("\\A");
                return s.hasNext() ? s.next() : "";
            }
        } finally {
            c.disconnect();
        }
    }
}
