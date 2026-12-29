package pt.cam4;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.regex.*;

/** Controlo PTZ nativo Hikvision ISAPI (com autenticacao HTTP Digest). */
class Ptz {
    private final ExecutorService queue = Executors.newSingleThreadExecutor();
    private final String host, user, pass;
    private final Consumer<String> onError;

    Ptz(String host, String user, String pass, Consumer<String> onError) {
        this.host = host; this.user = user; this.pass = pass; this.onError = onError;
    }

    void move(float x, float y, float z) {
        int pan = Math.round(x * 60);
        int tilt = Math.round(y * 60);
        int zoom = Math.round(z * 60);
        send(pan, tilt, zoom);
    }

    void stop() {
        send(0, 0, 0);
    }

    private void send(int pan, int tilt, int zoom) {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
            + "<PTZData><pan>" + pan + "</pan><tilt>" + tilt + "</tilt><zoom>" + zoom + "</zoom></PTZData>";
        queue.execute(() -> {
            try {
                putIsapi("/ISAPI/PTZCtrl/channels/1/continuous", xml);
            } catch (Exception e) {
                onError.accept(e.getMessage());
            }
        });
    }

    private void putIsapi(String path, String xml) throws Exception {
        String urlStr = "http" + "://" + host + path;
        URL url = new URL(urlStr);

        // 1. Primeiro pedido para obter o desafio WWW-Authenticate Digest da Hikvision
        HttpURLConnection c1 = (HttpURLConnection) url.openConnection();
        c1.setConnectTimeout(3000);
        c1.setReadTimeout(3000);
        c1.setRequestMethod("PUT");
        c1.setDoOutput(true);
        c1.setRequestProperty("Content-Type", "application/xml");
        try (OutputStream o = c1.getOutputStream()) {
            o.write(xml.getBytes(StandardCharsets.UTF_8));
        }

        int code1 = c1.getResponseCode();
        if (code1 == 200) {
            c1.disconnect();
            return;
        }
        String wwwAuth = c1.getHeaderField("WWW-Authenticate");
        c1.disconnect();

        if (code1 != 401 || wwwAuth == null || !wwwAuth.toLowerCase(Locale.US).startsWith("digest")) {
            throw new IOException("ISAPI HTTP " + code1);
        }

        // 2. Calcular resposta Digest e enviar comando PTZ autenticado
        String authHeader = buildDigestHeader("PUT", path, wwwAuth);
        HttpURLConnection c2 = (HttpURLConnection) url.openConnection();
        c2.setConnectTimeout(3000);
        c2.setReadTimeout(3000);
        c2.setRequestMethod("PUT");
        c2.setDoOutput(true);
        c2.setRequestProperty("Content-Type", "application/xml");
        c2.setRequestProperty("Authorization", authHeader);
        try (OutputStream o = c2.getOutputStream()) {
            o.write(xml.getBytes(StandardCharsets.UTF_8));
        }

        int code2 = c2.getResponseCode();
        c2.disconnect();
        if (code2 != 200) {
            throw new IOException("ISAPI Auth HTTP " + code2);
        }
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
        String response;
        if (qop != null && qop.contains("auth")) {
            response = md5(ha1 + ":" + nonce + ":" + nc + ":" + cnonce + ":auth:" + ha2);
        } else {
            response = md5(ha1 + ":" + nonce + ":" + ha2);
        }

        StringBuilder auth = new StringBuilder("Digest ");
        auth.append("username=\"").append(user).append("\", ");
        auth.append("realm=\"").append(realm).append("\", ");
        auth.append("nonce=\"").append(nonce).append("\", ");
        auth.append("uri=\"").append(uri).append("\", ");
        if (qop != null && qop.contains("auth")) {
            auth.append("qop=auth, nc=").append(nc).append(", cnonce=\"").append(cnonce).append("\", ");
        }
        auth.append("response=\"").append(response).append("\"");
        if (opaque != null) {
            auth.append(", opaque=\"").append(opaque).append("\"");
        }
        return auth.toString();
    }

    private static String extractParam(String header, String key) {
        Matcher m = Pattern.compile(key + "=\"([^\"]+)\"").matcher(header);
        if (m.find()) return m.group(1);
        Matcher m2 = Pattern.compile(key + "=([^,\\s]+)").matcher(header);
        return m2.find() ? m2.group(1) : null;
    }

    private static String md5(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] digest = md.digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
