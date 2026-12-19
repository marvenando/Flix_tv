package pk.cinejoy.tv;

import android.os.Build;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.security.SecureRandom;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight zero-dependency LAN sync & Send-to-TV manager over local Wi-Fi.
 * - TV runs a tiny UDP discovery responder (48393) + HTTP receiver (48392).
 * - Phone discovers TV on the same Wi-Fi to Send URL or merge Watch History.
 */
public final class LanSyncManager {

    private static final String TAG = "CineJoyLAN";
    public static final int HTTP_PORT = 48392;
    public static final int UDP_PORT = 48393;
    private static final String DISCOVER_REQ = "CINEJOY_DISCOVER_V1";
    private static final String DISCOVER_RES_PREFIX = "CINEJOY_TV|";
    private static final String HEADER_TOKEN = "X-CineJoy-Token";
    private static final int MAX_BODY_BYTES = 512 * 1024;

    public interface TvServerCallback {
        boolean isAllowedUrl(String url);
        void onOpenUrl(String url);
        String getLocalHistoryJson();
        void onApplyMergedHistory(String mergedJson);
    }

    public static final class TvDevice {
        public final String ip;
        public final int port;
        public final String name;
        public final String token;

        public TvDevice(String ip, int port, String name, String token) {
            this.ip = ip;
            this.port = port;
            this.name = name;
            this.token = (token != null) ? token : "";
        }
    }

    private volatile boolean running = false;
    private volatile String sessionToken = "";
    private DatagramSocket udpSocket;
    private ServerSocket httpServer;
    private ExecutorService clientPool;

    private static String generateToken() {
        byte[] b = new byte[12];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(24);
        for (byte x : b) {
            sb.append(String.format(Locale.US, "%02x", x & 0xFF));
        }
        return sb.toString();
    }

    public void startTvServer(final TvServerCallback cb) {
        if (running) return;
        running = true;
        sessionToken = generateToken();
        clientPool = Executors.newFixedThreadPool(4);

        // 1. UDP Discovery Responder
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    udpSocket = new DatagramSocket(null);
                    udpSocket.setReuseAddress(true);
                    udpSocket.bind(new InetSocketAddress(UDP_PORT));
                    byte[] buf = new byte[256];
                    while (running) {
                        DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                        udpSocket.receive(pkt);
                        if (!isLocalAddress(pkt.getAddress())) continue;
                        String msg = new String(pkt.getData(), 0, pkt.getLength(), "UTF-8").trim();
                        if (DISCOVER_REQ.equals(msg)) {
                            String model = (Build.MODEL != null && Build.MODEL.trim().length() > 0)
                                    ? Build.MODEL.replace("|", " ").trim() : "Android TV";
                            byte[] reply = (DISCOVER_RES_PREFIX + model + "|" + HTTP_PORT + "|" + sessionToken).getBytes("UTF-8");
                            DatagramPacket resp = new DatagramPacket(reply, reply.length, pkt.getAddress(), pkt.getPort());
                            udpSocket.send(resp);
                        }
                    }
                } catch (Exception e) {
                    if (running) Log.w(TAG, "UDP responder stopped: " + e.getMessage());
                }
            }
        }, "CineJoyLanUdp").start();

        // 2. Tiny HTTP Receiver (bounded pool)
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    httpServer = new ServerSocket();
                    httpServer.setReuseAddress(true);
                    httpServer.bind(new InetSocketAddress(HTTP_PORT));
                    while (running) {
                        final Socket client = httpServer.accept();
                        ExecutorService pool = clientPool;
                        if (pool == null || pool.isShutdown()) {
                            try { client.close(); } catch (Exception ignored) {}
                            break;
                        }
                        try {
                            pool.execute(new Runnable() {
                                @Override
                                public void run() {
                                    handleHttpClient(client, cb);
                                }
                            });
                        } catch (Exception ex) {
                            try { client.close(); } catch (Exception ignored) {}
                        }
                    }
                } catch (Exception e) {
                    if (running) Log.w(TAG, "HTTP server stopped: " + e.getMessage());
                }
            }
        }, "CineJoyLanHttp").start();
    }

    public void stopTvServer() {
        running = false;
        sessionToken = "";
        try { if (udpSocket != null) udpSocket.close(); } catch (Exception ignored) {}
        try { if (httpServer != null) httpServer.close(); } catch (Exception ignored) {}
        if (clientPool != null) {
            try { clientPool.shutdownNow(); } catch (Exception ignored) {}
            clientPool = null;
        }
        udpSocket = null;
        httpServer = null;
    }

    private static boolean isLocalAddress(InetAddress addr) {
        if (addr == null) return false;
        return addr.isLoopbackAddress() || addr.isSiteLocalAddress() || addr.isLinkLocalAddress();
    }

    private void handleHttpClient(Socket client, TvServerCallback cb) {
        try {
            if (!isLocalAddress(client.getInetAddress())) {
                return;
            }
            client.setSoTimeout(5000);
            InputStream in = client.getInputStream();
            OutputStream out = client.getOutputStream();

            // Read HTTP headers byte-by-byte until \r\n\r\n
            ByteArrayOutputStream headerBuf = new ByteArrayOutputStream();
            int b;
            int state = 0;
            while ((b = in.read()) != -1) {
                headerBuf.write(b);
                if (headerBuf.size() > 8192) break;
                if ((state == 0 || state == 2) && b == '\r') state++;
                else if ((state == 1 || state == 3) && b == '\n') {
                    state++;
                    if (state == 4) break;
                } else state = 0;
            }
            String headerText = headerBuf.toString("UTF-8");
            String[] lines = headerText.split("\r\n");
            if (lines.length == 0) return;

            String[] reqLine = lines[0].split(" ");
            if (reqLine.length < 2) return;
            String method = reqLine[0];
            String path = reqLine[1];

            int contentLength = 0;
            String providedToken = "";
            for (int i = 1; i < lines.length; i++) {
                String lower = lines[i].toLowerCase(Locale.US);
                if (lower.startsWith("content-length:")) {
                    try {
                        contentLength = Integer.parseInt(lines[i].substring(15).trim());
                    } catch (Exception ignored) {}
                } else if (lower.startsWith("x-cinejoy-token:")) {
                    providedToken = lines[i].substring(16).trim();
                }
            }

            // Require per-session LAN discovery token (blocks unauthenticated LAN & browser CORS/CSRF attacks)
            String expected = sessionToken;
            if (expected == null || expected.length() == 0 || !expected.equals(providedToken)) {
                writeHttpResponse(out, 401, "text/plain", "Unauthorized");
                return;
            }

            if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
                writeHttpResponse(out, 413, "text/plain", "Payload Too Large");
                return;
            }

            String body = "";
            if (contentLength > 0) {
                byte[] bodyBytes = new byte[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int r = in.read(bodyBytes, read, contentLength - read);
                    if (r == -1) break;
                    read += r;
                }
                body = new String(bodyBytes, 0, read, "UTF-8");
            }

            if ("POST".equalsIgnoreCase(method) && "/open".equals(path)) {
                String url = body.trim();
                if ((url.startsWith("http://") || url.startsWith("https://")) && cb.isAllowedUrl(url)) {
                    cb.onOpenUrl(url);
                    writeHttpResponse(out, 200, "text/plain", "OK");
                } else {
                    writeHttpResponse(out, 403, "text/plain", "Forbidden URL");
                }
            } else if ("GET".equalsIgnoreCase(method) && "/history".equals(path)) {
                String json = cb.getLocalHistoryJson();
                if (json == null || json.length() == 0) json = "{}";
                writeHttpResponse(out, 200, "application/json", json);
            } else if ("POST".equalsIgnoreCase(method) && "/history".equals(path)) {
                String trimmed = body.trim();
                try {
                    JSONObject parsed = new JSONObject(trimmed);
                    cb.onApplyMergedHistory(parsed.toString());
                    writeHttpResponse(out, 200, "text/plain", "OK");
                } catch (Exception ex) {
                    writeHttpResponse(out, 400, "text/plain", "Invalid JSON");
                }
            } else {
                writeHttpResponse(out, 404, "text/plain", "Not Found");
            }
        } catch (Exception e) {
            Log.w(TAG, "Client handler error: " + e.getMessage());
        } finally {
            try { client.close(); } catch (Exception ignored) {}
        }
    }

    private static String reasonForCode(int code) {
        if (code == 200) return "OK";
        if (code == 400) return "Bad Request";
        if (code == 401) return "Unauthorized";
        if (code == 403) return "Forbidden";
        if (code == 404) return "Not Found";
        if (code == 413) return "Payload Too Large";
        return "Error";
    }

    private static void writeHttpResponse(OutputStream out, int code, String contentType, String body) throws Exception {
        byte[] bytes = body.getBytes("UTF-8");
        String header = "HTTP/1.1 " + code + " " + reasonForCode(code) + "\r\n"
                + "Content-Type: " + contentType + "; charset=utf-8\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(header.getBytes("UTF-8"));
        out.write(bytes);
        out.flush();
    }

    // ---- Phone Client Methods (run on background thread) ----

    public static TvDevice discoverTv(int timeoutMs) {
        DatagramSocket socket = null;
        try {
            socket = new DatagramSocket();
            socket.setBroadcast(true);
            socket.setSoTimeout(timeoutMs);

            byte[] req = DISCOVER_REQ.getBytes("UTF-8");
            // Send to global broadcast
            try {
                socket.send(new DatagramPacket(req, req.length, InetAddress.getByName("255.255.255.255"), UDP_PORT));
            } catch (Exception ignored) {}

            // Also send to each active IPv4 interface broadcast (more reliable on Android Wi-Fi routers)
            try {
                Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
                while (ifaces != null && ifaces.hasMoreElements()) {
                    NetworkInterface nif = ifaces.nextElement();
                    if (nif.isLoopback() || !nif.isUp()) continue;
                    for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                        InetAddress bc = ia.getBroadcast();
                        if (bc != null) {
                            try {
                                socket.send(new DatagramPacket(req, req.length, bc, UDP_PORT));
                            } catch (Exception ignored) {}
                        }
                    }
                }
            } catch (Exception ignored) {}

            byte[] buf = new byte[256];
            DatagramPacket pkt = new DatagramPacket(buf, buf.length);
            socket.receive(pkt);
            String reply = new String(pkt.getData(), 0, pkt.getLength(), "UTF-8").trim();
            if (reply.startsWith(DISCOVER_RES_PREFIX)) {
                String[] parts = reply.split("\\|");
                String name = (parts.length >= 2) ? parts[1] : "CineJoy TV";
                int port = (parts.length >= 3) ? Integer.parseInt(parts[2]) : HTTP_PORT;
                String token = (parts.length >= 4) ? parts[3] : "";
                return new TvDevice(pkt.getAddress().getHostAddress(), port, name, token);
            }
        } catch (Exception e) {
            Log.d(TAG, "No TV discovered: " + e.getMessage());
        } finally {
            if (socket != null) socket.close();
        }
        return null;
    }

    public static boolean sendUrlToTv(TvDevice tv, String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL("http://" + tv.ip + ":" + tv.port + "/open");
            conn = (HttpURLConnection) u.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            conn.setDoOutput(true);
            byte[] data = urlStr.getBytes("UTF-8");
            conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
            conn.setRequestProperty(HEADER_TOKEN, tv.token);
            conn.setFixedLengthStreamingMode(data.length);
            OutputStream os = conn.getOutputStream();
            os.write(data);
            os.flush();
            os.close();
            return conn.getResponseCode() == 200;
        } catch (Exception e) {
            Log.w(TAG, "sendUrlToTv failed: " + e.getMessage());
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static String fetchTvHistory(TvDevice tv) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL("http://" + tv.ip + ":" + tv.port + "/history");
            conn = (HttpURLConnection) u.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(5000);
            conn.setRequestProperty(HEADER_TOKEN, tv.token);
            if (conn.getResponseCode() != 200) return null;
            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            return sb.toString();
        } catch (Exception e) {
            Log.w(TAG, "fetchTvHistory failed: " + e.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static boolean pushTvHistory(TvDevice tv, String mergedJson) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL("http://" + tv.ip + ":" + tv.port + "/history");
            conn = (HttpURLConnection) u.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(5000);
            conn.setDoOutput(true);
            byte[] data = mergedJson.getBytes("UTF-8");
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty(HEADER_TOKEN, tv.token);
            conn.setFixedLengthStreamingMode(data.length);
            OutputStream os = conn.getOutputStream();
            os.write(data);
            os.flush();
            os.close();
            return conn.getResponseCode() == 200;
        } catch (Exception e) {
            Log.w(TAG, "pushTvHistory failed: " + e.getMessage());
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * Merges two Cinejoy::Progress JSON blobs keeping newest updatedAt per item & episode.
     */
    public static String mergeProgressJson(String localJson, String remoteJson) {
        try {
            JSONObject base = (localJson != null && localJson.trim().startsWith("{"))
                    ? new JSONObject(localJson) : new JSONObject();
            JSONObject other = (remoteJson != null && remoteJson.trim().startsWith("{"))
                    ? new JSONObject(remoteJson) : new JSONObject();

            JSONObject baseState = base.optJSONObject("state");
            if (baseState == null) {
                baseState = new JSONObject();
                base.put("state", baseState);
            }
            JSONObject baseItems = baseState.optJSONObject("items");
            if (baseItems == null) {
                baseItems = new JSONObject();
                baseState.put("items", baseItems);
            }

            JSONObject otherState = other.optJSONObject("state");
            JSONObject otherItems = (otherState != null) ? otherState.optJSONObject("items") : null;
            if (otherItems != null) {
                Iterator<String> keys = otherItems.keys();
                while (keys.hasNext()) {
                    String id = keys.next();
                    JSONObject otherItem = otherItems.optJSONObject(id);
                    if (otherItem == null) continue;
                    JSONObject baseItem = baseItems.optJSONObject(id);
                    if (baseItem == null) {
                        baseItems.put(id, otherItem);
                    } else {
                        long baseTs = baseItem.optLong("updatedAt", 0L);
                        long otherTs = otherItem.optLong("updatedAt", 0L);
                        if (otherTs > baseTs) {
                            // Preserve episodes from base that aren't in other
                            JSONObject baseEps = baseItem.optJSONObject("episodes");
                            JSONObject otherEps = otherItem.optJSONObject("episodes");
                            if (baseEps != null && otherEps != null) {
                                Iterator<String> eKeys = baseEps.keys();
                                while (eKeys.hasNext()) {
                                    String ek = eKeys.next();
                                    JSONObject be = baseEps.optJSONObject(ek);
                                    JSONObject oe = otherEps.optJSONObject(ek);
                                    if (be != null && (oe == null || be.optLong("updatedAt", 0L) > oe.optLong("updatedAt", 0L))) {
                                        otherEps.put(ek, be);
                                    }
                                }
                            }
                            baseItems.put(id, otherItem);
                        } else {
                            // Keep baseItem but pull any newer episodes from otherItem
                            JSONObject baseEps = baseItem.optJSONObject("episodes");
                            JSONObject otherEps = otherItem.optJSONObject("episodes");
                            if (baseEps != null && otherEps != null) {
                                Iterator<String> eKeys = otherEps.keys();
                                while (eKeys.hasNext()) {
                                    String ek = eKeys.next();
                                    JSONObject oe = otherEps.optJSONObject(ek);
                                    JSONObject be = baseEps.optJSONObject(ek);
                                    if (oe != null && (be == null || oe.optLong("updatedAt", 0L) > be.optLong("updatedAt", 0L))) {
                                        baseEps.put(ek, oe);
                                    }
                                }
                            }
                        }
                    }
                }
            }
            return base.toString();
        } catch (Exception e) {
            return (localJson != null && localJson.trim().startsWith("{")) ? localJson : "{}";
        }
    }
}
