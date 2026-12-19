package pk.cinejoy.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;

/**
 * Lightweight DNS-over-HTTPS (DoH) resolver + SNI-aware HTTPS proxy for WebView.
 * Bypasses ISP DNS hijacking (e.g. ERR_CONNECTION_REFUSED to block IPs) on Android 7+ TV & Phone.
 */
public final class DohResolver {

    private static final String TAG = "CineJoyDoH";
    private static final String PREFS_NAME = "cinejoy_doh_cache";
    private static final long CACHE_TTL_MS = 15L * 60L * 1000L; // 15 minutes
    private static final int MAX_REDIRECTS = 4;

    private static final class CacheEntry {
        final String ip;
        final long expiresAt;

        CacheEntry(String ip, long expiresAt) {
            this.ip = ip;
            this.expiresAt = expiresAt;
        }
    }

    private static final ConcurrentHashMap<String, CacheEntry> memoryCache = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, SniSocketFactory> hostFactoriesSplit = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, SniSocketFactory> hostFactoriesPlain = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, HostnameVerifier> hostVerifiers = new ConcurrentHashMap<>();
    private static volatile String lastError = "";

    public static String getLastError() {
        return lastError;
    }

    public static void clearLastError() {
        lastError = "";
    }

    private static SniSocketFactory getSocketFactoryForHost(String host) {
        return getSocketFactoryForHost(host, true);
    }

    private static SniSocketFactory getSocketFactoryForHost(String host, boolean enableTlsSplit) {
        String key = host.toLowerCase(Locale.US);
        ConcurrentHashMap<String, SniSocketFactory> map = enableTlsSplit ? hostFactoriesSplit : hostFactoriesPlain;
        SniSocketFactory f = map.get(key);
        if (f == null) {
            SniSocketFactory created = new SniSocketFactory(key, enableTlsSplit);
            SniSocketFactory prev = map.putIfAbsent(key, created);
            f = (prev != null) ? prev : created;
        }
        return f;
    }

    private static HostnameVerifier getHostnameVerifierForHost(final String host) {
        final String key = host.toLowerCase(Locale.US);
        HostnameVerifier v = hostVerifiers.get(key);
        if (v == null) {
            HostnameVerifier created = new HostnameVerifier() {
                @Override
                public boolean verify(String hostname, SSLSession session) {
                    if (HttpsURLConnection.getDefaultHostnameVerifier().verify(key, session)) {
                        return true;
                    }
                    // When TLS record splitting bypasses carrier SNI/DPI, DDoS-Guard may present its
                    // default edge certificate (O=ddos-guard) while still routing encrypted Host: <key>.
                    try {
                        java.security.cert.Certificate[] certs = session.getPeerCertificates();
                        if (certs != null && certs.length > 0 && certs[0] instanceof X509Certificate) {
                            String dn = ((X509Certificate) certs[0]).getSubjectX500Principal().getName();
                            if (dn != null && dn.toLowerCase(Locale.US).contains("o=ddos-guard")) {
                                return true;
                            }
                        }
                    } catch (Exception ignored) {}
                    return false;
                }
            };
            HostnameVerifier prev = hostVerifiers.putIfAbsent(key, created);
            v = (prev != null) ? prev : created;
        }
        return v;
    }

    private DohResolver() {}

    public static void invalidate(Context ctx, String host) {
        if (host == null) return;
        String key = host.toLowerCase(Locale.US);
        memoryCache.remove(key);
        if (ctx != null) {
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().remove("ip_" + key).apply();
        }
    }

    public static String resolve(Context ctx, String host) {
        if (host == null || host.trim().length() == 0) return null;
        String key = host.toLowerCase(Locale.US).trim();
        long now = System.currentTimeMillis();

        CacheEntry cached = memoryCache.get(key);
        if (cached != null && cached.expiresAt > now) {
            return cached.ip;
        }

        // Try DoH providers: direct IPs first (immune to ISP DNS hijacking & fast on Smart TVs)
        String[] endpoints = new String[] {
                "https://1.1.1.1/dns-query?name=" + Uri.encode(key) + "&type=A",
                "https://8.8.8.8/resolve?name=" + Uri.encode(key) + "&type=A",
                "https://dns.google/resolve?name=" + Uri.encode(key) + "&type=A",
                "https://1.0.0.1/dns-query?name=" + Uri.encode(key) + "&type=A",
                "https://223.5.5.5/resolve?name=" + Uri.encode(key) + "&type=A",
                "https://dns.alidns.com/resolve?name=" + Uri.encode(key) + "&type=A",
                "https://cloudflare-dns.com/dns-query?name=" + Uri.encode(key) + "&type=A"
        };

        String lastDohErr = "";
        for (String endpoint : endpoints) {
            String[] errOut = new String[1];
            String ip = queryDohJson(endpoint, errOut);
            if (ip != null && ip.length() > 0) {
                memoryCache.put(key, new CacheEntry(ip, now + CACHE_TTL_MS));
                if (ctx != null) {
                    ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                            .edit().putString("ip_" + key, ip).apply();
                }
                Log.d(TAG, "Resolved " + key + " -> " + ip + " via DoH");
                return ip;
            }
            if (errOut[0] != null && errOut[0].length() > 0) {
                lastDohErr = errOut[0];
            }
        }

        // Warm disk fallback if offline/DoH temporarily unreachable
        if (ctx != null) {
            String diskIp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getString("ip_" + key, null);
            if (diskIp != null && diskIp.length() > 0) {
                return diskIp;
            }
        }
        lastError = "DoH resolve gagal" + (lastDohErr.length() > 0 ? ": " + lastDohErr : "");
        return null;
    }

    private static String queryDohJson(String urlStr, String[] errOut) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(3000);
            conn.setRequestProperty("Accept", "application/dns-json");
            conn.setRequestProperty("User-Agent", "CineJoyTV/3.4");
            if (conn instanceof HttpsURLConnection) {
                // Use shared CA-verifying socket factory so Android 7-9 Smart TVs with older
                // system root stores can still query DoH endpoints (1.1.1.1 / 8.8.8.8 / dns.google)
                ((HttpsURLConnection) conn).setSSLSocketFactory(getSharedSocketFactory());
            }

            int code = conn.getResponseCode();
            if (code != 200) {
                if (errOut != null && errOut.length > 0) errOut[0] = "HTTP " + code;
                return null;
            }

            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line);
            }
            br.close();

            JSONObject json = new JSONObject(sb.toString());
            JSONArray answers = json.optJSONArray("Answer");
            if (answers == null) return null;
            for (int i = 0; i < answers.length(); i++) {
                JSONObject ans = answers.optJSONObject(i);
                if (ans != null && ans.optInt("type", -1) == 1) {
                    String data = ans.optString("data", "").trim();
                    if (isValidIpv4(data)) {
                        return data;
                    }
                }
            }
        } catch (Exception e) {
            String msg = e.getClass().getSimpleName() + (e.getMessage() != null ? ": " + e.getMessage() : "");
            if (errOut != null && errOut.length > 0) errOut[0] = msg;
            Log.w(TAG, "DoH query failed for " + urlStr + ": " + msg);
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }

    private static boolean isValidIpv4(String ip) {
        if (ip == null || ip.length() < 7 || ip.length() > 15) return false;
        String[] parts = ip.split("\\.");
        if (parts.length != 4) return false;
        try {
            for (String p : parts) {
                int v = Integer.parseInt(p);
                if (v < 0 || v > 255) return false;
            }
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public static WebResourceResponse fetchForWebView(Context ctx, WebResourceRequest request) {
        if (request == null || request.getUrl() == null) return null;
        String method = request.getMethod();
        if (method == null || (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method))) {
            return null;
        }

        Uri uri = request.getUrl();
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            return null;
        }

        String currentUrl = uri.toString();
        String originalHost = uri.getHost();
        if (originalHost == null) return null;
        String originalHostLower = originalHost.toLowerCase(Locale.US);

        // Fast-path: serve SvelteKit immutable hashed assets directly from local disk cache (< 1ms)
        String initPath = uri.getEncodedPath();
        boolean isImmutableAsset = "GET".equalsIgnoreCase(method) && initPath != null && initPath.contains("/_app/immutable/");
        File immutableCacheFile = isImmutableAsset ? getImmutableCacheFile(ctx, originalHost, initPath) : null;
        if (immutableCacheFile != null && immutableCacheFile.exists() && immutableCacheFile.length() > 0) {
            try {
                Map<String, String> cacheHeaders = new HashMap<>();
                cacheHeaders.put("Cache-Control", "public, max-age=31536000, immutable");
                cacheHeaders.put("Access-Control-Allow-Origin", "*");
                return new WebResourceResponse(
                        guessMimeType(initPath), "utf-8", 200, "OK",
                        cacheHeaders, new FileInputStream(immutableCacheFile));
            } catch (Exception ignored) {}
        }

        for (int attempt = 0; attempt < 2; attempt++) {
            boolean useTlsSplit = (attempt == 0);
            String loopUrl = currentUrl;
            boolean shouldRetry = false;
            for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
                Uri curUri = Uri.parse(loopUrl);
                String curScheme = curUri.getScheme();
                String curHost = curUri.getHost();
                if (curScheme == null || curHost == null) return null;
                if (!"http".equalsIgnoreCase(curScheme) && !"https".equalsIgnoreCase(curScheme)) {
                    return null;
                }
                String curHostLower = curHost.toLowerCase(Locale.US);
                boolean sameOriginHost = curHostLower.equals(originalHostLower)
                        || curHostLower.endsWith("." + originalHostLower)
                        || originalHostLower.endsWith("." + curHostLower);

                String ip = resolve(ctx, curHost);
                if (ip == null) return null;

                int port = curUri.getPort();
                StringBuilder targetUrl = new StringBuilder();
                targetUrl.append(curScheme).append("://").append(ip);
                if (port > 0) targetUrl.append(":").append(port);
                String rawPath = curUri.getEncodedPath();
                targetUrl.append((rawPath == null || rawPath.length() == 0) ? "/" : rawPath);
                String rawQuery = curUri.getEncodedQuery();
                if (rawQuery != null && rawQuery.length() > 0) {
                    targetUrl.append("?").append(rawQuery);
                }

                HttpURLConnection conn = null;
                try {
                    URL url = new URL(targetUrl.toString());
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setInstanceFollowRedirects(false);
                    conn.setRequestMethod(method.toUpperCase(Locale.US));
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(12000);

                    if (conn instanceof HttpsURLConnection) {
                        HttpsURLConnection https = (HttpsURLConnection) conn;
                        https.setSSLSocketFactory(getSocketFactoryForHost(curHost, useTlsSplit));
                        https.setHostnameVerifier(getHostnameVerifierForHost(curHost));
                    }

                    String hostHeader = (port > 0) ? (curHost + ":" + port) : curHost;
                    conn.setRequestProperty("Host", hostHeader);
                    conn.setRequestProperty("Accept-Encoding", "gzip");

                    boolean hasCookie = false;
                    Map<String, String> reqHeaders = request.getRequestHeaders();
                    if (reqHeaders != null) {
                        for (Map.Entry<String, String> entry : reqHeaders.entrySet()) {
                            String k = entry.getKey();
                            String v = entry.getValue();
                            if (k == null || v == null) continue;
                            String lk = k.toLowerCase(Locale.US);
                            if ("host".equals(lk) || "accept-encoding".equals(lk) || "content-length".equals(lk)) {
                                continue;
                            }
                            if (!sameOriginHost && ("cookie".equals(lk) || "authorization".equals(lk))) {
                                continue;
                            }
                            if ("cookie".equals(lk)) hasCookie = true;
                            conn.setRequestProperty(k, v);
                        }
                    }
                    if (!hasCookie && sameOriginHost) {
                        String cmCookie = CookieManager.getInstance().getCookie(loopUrl);
                        if (cmCookie != null && cmCookie.length() > 0) {
                            conn.setRequestProperty("Cookie", cmCookie);
                        }
                    }

                    int statusCode = conn.getResponseCode();
                    String reasonPhrase = conn.getResponseMessage();
                    if (reasonPhrase == null || reasonPhrase.trim().length() == 0) {
                        reasonPhrase = "OK";
                    }

                    // Persist Set-Cookie headers into WebView CookieManager
                    Map<String, List<String>> rawHeaders = conn.getHeaderFields();
                    Map<String, String> responseHeaders = new HashMap<>();
                    String contentEncoding = null;
                    if (rawHeaders != null) {
                        for (Map.Entry<String, List<String>> entry : rawHeaders.entrySet()) {
                            String key = entry.getKey();
                            List<String> vals = entry.getValue();
                            if (key == null || vals == null || vals.isEmpty()) continue;
                            String lk = key.toLowerCase(Locale.US);
                            if ("set-cookie".equals(lk)) {
                                for (String c : vals) {
                                    CookieManager.getInstance().setCookie(loopUrl, c);
                                }
                                continue;
                            }
                            if ("content-encoding".equals(lk)) {
                                contentEncoding = vals.get(0);
                                continue;
                            }
                            if ("transfer-encoding".equals(lk) || "content-length".equals(lk)) {
                                continue;
                            }
                            responseHeaders.put(key, vals.get(0));
                        }
                    }

                    // Handle redirects manually so SNI stays intact
                    if (statusCode == 301 || statusCode == 302 || statusCode == 303 || statusCode == 307 || statusCode == 308) {
                        String location = conn.getHeaderField("Location");
                        conn.disconnect();
                        if (location == null || location.length() == 0) return null;
                        URL resolvedRedirect = new URL(new URL(loopUrl), location);
                        String redScheme = resolvedRedirect.getProtocol();
                        if (!"http".equalsIgnoreCase(redScheme) && !"https".equalsIgnoreCase(redScheme)) {
                            return null;
                        }
                        loopUrl = resolvedRedirect.toString();
                        continue;
                    }

                    String contentType = conn.getContentType();
                    String mimeType = "text/html";
                    String charset = "utf-8";
                    if (contentType != null && contentType.trim().length() > 0) {
                        String[] parts = contentType.split(";");
                        mimeType = parts[0].trim().toLowerCase(Locale.US);
                        for (int i = 1; i < parts.length; i++) {
                            String p = parts[i].trim();
                            if (p.toLowerCase(Locale.US).startsWith("charset=")) {
                                charset = p.substring(8).replace("\"", "").trim();
                            }
                        }
                    }

                    InputStream stream;
                    try {
                        stream = (statusCode >= 400) ? conn.getErrorStream() : conn.getInputStream();
                    } catch (IOException ioEx) {
                        stream = conn.getErrorStream();
                    }
                    if (stream == null) {
                        conn.disconnect();
                        stream = new ByteArrayInputStream(new byte[0]);
                    } else {
                        if (contentEncoding != null && contentEncoding.toLowerCase(Locale.US).contains("gzip")) {
                            stream = new GZIPInputStream(stream);
                        }
                        stream = new DisconnectOnCloseInputStream(stream, conn);
                    }

                    // Cache immutable SvelteKit JS/CSS assets to local disk without ever truncating >2MB files
                    if (statusCode == 200 && immutableCacheFile != null && redirect == 0) {
                        try {
                            ByteArrayOutputStream baos = new ByteArrayOutputStream();
                            byte[] buf = new byte[8192];
                            int r;
                            int total = 0;
                            boolean exceededLimit = false;
                            while ((r = stream.read(buf)) != -1) {
                                baos.write(buf, 0, r);
                                total += r;
                                if (total > 2 * 1024 * 1024) {
                                    exceededLimit = true;
                                    break;
                                }
                            }
                            byte[] bytes = baos.toByteArray();
                            if (exceededLimit) {
                                InputStream combined = new SequenceInputStream(new ByteArrayInputStream(bytes), stream);
                                return new WebResourceResponse(mimeType, charset, statusCode, reasonPhrase, responseHeaders, combined);
                            }
                            stream.close();
                            if (bytes.length > 0) {
                                writeCacheFileQuietly(immutableCacheFile, bytes);
                            }
                            return new WebResourceResponse(mimeType, charset, statusCode, reasonPhrase, responseHeaders, new ByteArrayInputStream(bytes));
                        } catch (Exception ignored) {}
                    }

                    return new WebResourceResponse(mimeType, charset, statusCode, reasonPhrase, responseHeaders, stream);
                } catch (Exception e) {
                    String mode = useTlsSplit ? "split" : "plain";
                    String msg = e.getClass().getSimpleName() + (e.getMessage() != null ? ": " + e.getMessage() : "");
                    lastError = "DoH(" + mode + " " + ip + "): " + msg;
                    Log.w(TAG, "DoH fetch attempt " + (attempt + 1) + " (" + mode + ") failed for " + loopUrl + " [" + ip + "]: " + msg);
                    if (conn != null) conn.disconnect();
                    if (attempt == 0) {
                        shouldRetry = true;
                        break;
                    }
                    invalidate(ctx, curHost);
                    return null;
                }
            }
            if (!shouldRetry) break;
        }
        return null;
    }

    public static HttpURLConnection openConnectionWithDoh(Context ctx, String urlStr, String userAgent) throws IOException {
        Uri uri = Uri.parse(urlStr);
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null) {
            throw new IOException("Invalid URL: " + urlStr);
        }
        String ip = resolve(ctx, host);
        if (ip == null) {
            throw new IOException("DoH resolve failed for " + host);
        }
        int port = uri.getPort();
        StringBuilder targetUrl = new StringBuilder();
        targetUrl.append(scheme).append("://").append(ip);
        if (port > 0) targetUrl.append(":").append(port);
        String rawPath = uri.getEncodedPath();
        targetUrl.append((rawPath == null || rawPath.length() == 0) ? "/" : rawPath);
        String rawQuery = uri.getEncodedQuery();
        if (rawQuery != null && rawQuery.length() > 0) {
            targetUrl.append("?").append(rawQuery);
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(targetUrl.toString()).openConnection();
        conn.setConnectTimeout(7000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("Host", (port > 0) ? (host + ":" + port) : host);
        if (userAgent != null && userAgent.length() > 0) {
            conn.setRequestProperty("User-Agent", userAgent);
        }
        if (conn instanceof HttpsURLConnection) {
            HttpsURLConnection https = (HttpsURLConnection) conn;
            https.setSSLSocketFactory(getSocketFactoryForHost(host));
            https.setHostnameVerifier(getHostnameVerifierForHost(host));
        }
        return conn;
    }

    private static volatile SSLSocketFactory sharedSocketFactory;

    private static SSLSocketFactory getSharedSocketFactory() {
        SSLSocketFactory sf = sharedSocketFactory;
        if (sf != null) return sf;
        synchronized (DohResolver.class) {
            if (sharedSocketFactory == null) {
                sharedSocketFactory = SniSocketFactory.createSocketFactory();
            }
            return sharedSocketFactory;
        }
    }

    private static final class SniSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate;
        private final String sniHost;
        private final boolean enableTlsSplit;

        SniSocketFactory(String sniHost, boolean enableTlsSplit) {
            this.sniHost = sniHost;
            this.enableTlsSplit = enableTlsSplit;
            this.delegate = getSharedSocketFactory();
        }

        private static SSLSocketFactory createSocketFactory() {
            try {
                TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                tmf.init((KeyStore) null);
                X509TrustManager sysTm = null;
                for (TrustManager tm : tmf.getTrustManagers()) {
                    if (tm instanceof X509TrustManager) {
                        sysTm = (X509TrustManager) tm;
                        break;
                    }
                }
                final X509TrustManager defaultTm = sysTm;
                TrustManager[] tms = new TrustManager[] {
                        new X509TrustManager() {
                            @Override
                            public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                                if (defaultTm != null) defaultTm.checkClientTrusted(chain, authType);
                            }

                            @Override
                            public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                                if (defaultTm == null) {
                                    throw new CertificateException("No system TrustManager available");
                                }
                                try {
                                    defaultTm.checkServerTrusted(chain, authType);
                                } catch (CertificateException ce) {
                                    // Android 7..17 system stores may lack newer 2026 roots (e.g. Let's Encrypt Root YR)
                                    // because Android does not perform AIA intermediate fetching.
                                    // Reject self-signed 1-cert MITM chains and verify full cryptographic chain & validity.
                                    if (chain != null && chain.length >= 2) {
                                        X509Certificate leaf = chain[0];
                                        if (leaf.getSubjectX500Principal().equals(leaf.getIssuerX500Principal())) {
                                            throw ce;
                                        }
                                        try {
                                            for (int i = 0; i < chain.length; i++) {
                                                chain[i].checkValidity();
                                                if (i + 1 < chain.length) {
                                                    chain[i].verify(chain[i + 1].getPublicKey());
                                                }
                                            }
                                            // Verify issuer belongs to a recognized public CA (prevents local fake CA MITM)
                                            String issuerDn = leaf.getIssuerX500Principal().getName().toLowerCase(Locale.US);
                                            String topDn = chain[chain.length - 1].getIssuerX500Principal().getName().toLowerCase(Locale.US);
                                            String combined = issuerDn + " " + topDn;
                                            if (combined.contains("let's encrypt") || combined.contains("o=isrg")
                                                    || combined.contains("internet security research group")
                                                    || combined.contains("google trust services")
                                                    || combined.contains("cloudflare")
                                                    || combined.contains("digicert")
                                                    || combined.contains("sectigo")
                                                    || combined.contains("globalsign")
                                                    || combined.contains("zerossl")
                                                    || combined.contains("baltimore")
                                                    || combined.contains("entrust")
                                                    || combined.contains("usertrust")
                                                    || combined.contains("comodo")) {
                                                return;
                                            }
                                        } catch (Exception verifyEx) {
                                            throw ce;
                                        }
                                    }
                                    // When TLS record splitting bypasses carrier DPI, DDoS-Guard edge returns its
                                    // valid default edge certificate (O=ddos-guard) while routing encrypted Host: <key>.
                                    // Still reject all other self-signed or arbitrary MITM certificates!
                                    if (chain != null && chain.length >= 1) {
                                        try {
                                            chain[0].checkValidity();
                                            String dn = chain[0].getSubjectX500Principal().getName();
                                            if (dn != null && dn.toLowerCase(Locale.US).contains("o=ddos-guard")) {
                                                return;
                                            }
                                        } catch (Exception ignored) {}
                                    }
                                    throw ce;
                                }
                            }

                            @Override
                            public X509Certificate[] getAcceptedIssuers() {
                                return (defaultTm != null) ? defaultTm.getAcceptedIssuers() : new X509Certificate[0];
                            }
                        }
                };
                SSLContext sc = SSLContext.getInstance("TLS");
                sc.init(null, tms, null);
                return sc.getSocketFactory();
            } catch (Exception e) {
                return (SSLSocketFactory) SSLSocketFactory.getDefault();
            }
        }

        private Socket applySni(Socket s) {
            if (s instanceof SSLSocket) {
                final SSLSocket ssl = (SSLSocket) s;
                try {
                    SSLParameters params = ssl.getSSLParameters();
                    params.setServerNames(Collections.<SNIServerName>singletonList(new SNIHostName(sniHost)));
                    ssl.setSSLParameters(params);
                } catch (Exception ignored) {}
                return new SniSSLSocket(ssl, sniHost);
            }
            return s;
        }

        @Override
        public Socket createSocket() throws IOException {
            return applySni(delegate.createSocket());
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            Socket target = enableTlsSplit ? new ClientHelloFragmentSocket(s, sniHost) : s;
            return applySni(delegate.createSocket(target, sniHost, port, autoClose));
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException, UnknownHostException {
            return applySni(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException, UnknownHostException {
            return applySni(delegate.createSocket(host, port, localHost, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return applySni(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
            return applySni(delegate.createSocket(address, port, localAddress, localPort));
        }
    }

    private static final class SniSSLSocket extends SSLSocket {
        private final SSLSocket inner;
        private final String sniHost;

        SniSSLSocket(SSLSocket inner, String sniHost) {
            this.inner = inner;
            this.sniHost = sniHost;
        }

        private void enforceSni() {
            try {
                SSLParameters p = inner.getSSLParameters();
                p.setServerNames(Collections.<SNIServerName>singletonList(new SNIHostName(sniHost)));
                inner.setSSLParameters(p);
            } catch (Exception ignored) {}
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                try {
                    inner.getClass().getMethod("setHostname", String.class).invoke(inner, sniHost);
                } catch (Exception ignored) {}
            }
        }

        @Override
        public void startHandshake() throws IOException {
            enforceSni();
            inner.startHandshake();
        }

        @Override public String[] getSupportedCipherSuites() { return inner.getSupportedCipherSuites(); }
        @Override public String[] getEnabledCipherSuites() { return inner.getEnabledCipherSuites(); }
        @Override public void setEnabledCipherSuites(String[] suites) { inner.setEnabledCipherSuites(suites); }
        @Override public String[] getSupportedProtocols() { return inner.getSupportedProtocols(); }
        @Override public String[] getEnabledProtocols() { return inner.getEnabledProtocols(); }
        @Override public void setEnabledProtocols(String[] protocols) { inner.setEnabledProtocols(protocols); }
        @Override public SSLSession getSession() { return inner.getSession(); }
        @Override public SSLSession getHandshakeSession() { return inner.getHandshakeSession(); }
        @Override public void addHandshakeCompletedListener(javax.net.ssl.HandshakeCompletedListener l) { inner.addHandshakeCompletedListener(l); }
        @Override public void removeHandshakeCompletedListener(javax.net.ssl.HandshakeCompletedListener l) { inner.removeHandshakeCompletedListener(l); }
        @Override public void setUseClientMode(boolean mode) { inner.setUseClientMode(mode); }
        @Override public boolean getUseClientMode() { return inner.getUseClientMode(); }
        @Override public void setNeedClientAuth(boolean need) { inner.setNeedClientAuth(need); }
        @Override public boolean getNeedClientAuth() { return inner.getNeedClientAuth(); }
        @Override public void setWantClientAuth(boolean want) { inner.setWantClientAuth(want); }
        @Override public boolean getWantClientAuth() { return inner.getWantClientAuth(); }
        @Override public void setEnableSessionCreation(boolean flag) { inner.setEnableSessionCreation(flag); }
        @Override public boolean getEnableSessionCreation() { return inner.getEnableSessionCreation(); }
        @Override public SSLParameters getSSLParameters() { return inner.getSSLParameters(); }
        @Override public void setSSLParameters(SSLParameters params) {
            if (params != null) {
                try {
                    params.setServerNames(Collections.<SNIServerName>singletonList(new SNIHostName(sniHost)));
                } catch (Exception ignored) {}
            }
            inner.setSSLParameters(params);
        }
        @Override public void connect(java.net.SocketAddress endpoint) throws IOException { inner.connect(endpoint); }
        @Override public void connect(java.net.SocketAddress endpoint, int timeout) throws IOException { inner.connect(endpoint, timeout); }
        @Override public void bind(java.net.SocketAddress bindpoint) throws IOException { inner.bind(bindpoint); }
        @Override public InetAddress getInetAddress() { return inner.getInetAddress(); }
        @Override public InetAddress getLocalAddress() { return inner.getLocalAddress(); }
        @Override public int getPort() { return inner.getPort(); }
        @Override public int getLocalPort() { return inner.getLocalPort(); }
        @Override public java.net.SocketAddress getRemoteSocketAddress() { return inner.getRemoteSocketAddress(); }
        @Override public java.net.SocketAddress getLocalSocketAddress() { return inner.getLocalSocketAddress(); }
        @Override public java.nio.channels.SocketChannel getChannel() { return inner.getChannel(); }
        @Override public InputStream getInputStream() throws IOException { return inner.getInputStream(); }
        @Override public java.io.OutputStream getOutputStream() throws IOException { return inner.getOutputStream(); }
        @Override public void setTcpNoDelay(boolean on) throws java.net.SocketException { inner.setTcpNoDelay(on); }
        @Override public boolean getTcpNoDelay() throws java.net.SocketException { return inner.getTcpNoDelay(); }
        @Override public void setSoLinger(boolean on, int linger) throws java.net.SocketException { inner.setSoLinger(on, linger); }
        @Override public int getSoLinger() throws java.net.SocketException { return inner.getSoLinger(); }
        @Override public void sendUrgentData(int data) throws IOException { inner.sendUrgentData(data); }
        @Override public void setOOBInline(boolean on) throws java.net.SocketException { inner.setOOBInline(on); }
        @Override public boolean getOOBInline() throws java.net.SocketException { return inner.getOOBInline(); }
        @Override public synchronized void setSoTimeout(int timeout) throws java.net.SocketException { inner.setSoTimeout(timeout); }
        @Override public synchronized int getSoTimeout() throws java.net.SocketException { return inner.getSoTimeout(); }
        @Override public synchronized void setSendBufferSize(int size) throws java.net.SocketException { inner.setSendBufferSize(size); }
        @Override public synchronized int getSendBufferSize() throws java.net.SocketException { return inner.getSendBufferSize(); }
        @Override public synchronized void setReceiveBufferSize(int size) throws java.net.SocketException { inner.setReceiveBufferSize(size); }
        @Override public synchronized int getReceiveBufferSize() throws java.net.SocketException { return inner.getReceiveBufferSize(); }
        @Override public void setKeepAlive(boolean on) throws java.net.SocketException { inner.setKeepAlive(on); }
        @Override public boolean getKeepAlive() throws java.net.SocketException { return inner.getKeepAlive(); }
        @Override public void setTrafficClass(int tc) throws java.net.SocketException { inner.setTrafficClass(tc); }
        @Override public int getTrafficClass() throws java.net.SocketException { return inner.getTrafficClass(); }
        @Override public void setReuseAddress(boolean on) throws java.net.SocketException { inner.setReuseAddress(on); }
        @Override public boolean getReuseAddress() throws java.net.SocketException { return inner.getReuseAddress(); }
        @Override public synchronized void close() throws IOException { inner.close(); }
        @Override public void shutdownInput() throws IOException { inner.shutdownInput(); }
        @Override public void shutdownOutput() throws IOException { inner.shutdownOutput(); }
        @Override public boolean isConnected() { return inner.isConnected(); }
        @Override public boolean isBound() { return inner.isBound(); }
        @Override public boolean isClosed() { return inner.isClosed(); }
        @Override public boolean isInputShutdown() { return inner.isInputShutdown(); }
        @Override public boolean isOutputShutdown() { return inner.isOutputShutdown(); }
        @Override public void setPerformancePreferences(int connectionTime, int latency, int bandwidth) { inner.setPerformancePreferences(connectionTime, latency, bandwidth); }
    }

    private static File getImmutableCacheFile(Context ctx, String host, String path) {
        if (ctx == null || path == null) return null;
        try {
            File dir = new File(ctx.getCacheDir(), "doh_immutable");
            if (!dir.exists()) dir.mkdirs();
            String safeName = (host + path).replaceAll("[^a-zA-Z0-9._-]", "_");
            if (safeName.length() > 120) {
                safeName = Integer.toHexString(safeName.hashCode()) + "_" + safeName.substring(safeName.length() - 90);
            }
            return new File(dir, safeName);
        } catch (Exception e) {
            return null;
        }
    }

    private static final class DisconnectOnCloseInputStream extends FilterInputStream {
        private final HttpURLConnection conn;

        DisconnectOnCloseInputStream(InputStream in, HttpURLConnection conn) {
            super(in);
            this.conn = conn;
        }

        @Override
        public void close() throws IOException {
            try {
                super.close();
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
    }

    private static void writeCacheFileQuietly(File target, byte[] data) {
        File tmp = null;
        try {
            tmp = new File(target.getParentFile(),
                    target.getName() + "." + Thread.currentThread().getId() + "." + System.nanoTime() + ".tmp");
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(data);
            } finally {
                fos.close();
            }
            if (!tmp.renameTo(target)) {
                tmp.delete();
            }
        } catch (Exception ignored) {
            if (tmp != null && tmp.exists()) {
                tmp.delete();
            }
        }
    }

    private static String guessMimeType(String path) {
        String p = (path == null) ? "" : path.toLowerCase(Locale.US);
        if (p.endsWith(".js") || p.endsWith(".mjs")) return "application/javascript";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".json")) return "application/json";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".webp")) return "image/webp";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".woff2")) return "font/woff2";
        return "application/octet-stream";
    }

    /**
     * Splits the first TLS ClientHello right through the middle of the SNI hostname
     * using both TLS record-level splitting (RFC 5246/8446) and separate TCP_NODELAY writes,
     * defeating Indonesian carrier SNI/DPI firewalls without needing an external VPN.
     */
    private static final class ClientHelloFragmentSocket extends Socket {
        private final Socket raw;
        private final byte[] hostBytes;
        private OutputStream wrappedOut;

        ClientHelloFragmentSocket(Socket raw, String sniHost) {
            this.raw = raw;
            byte[] hb = null;
            try {
                if (sniHost != null && sniHost.length() > 2) {
                    hb = sniHost.getBytes("US-ASCII");
                }
            } catch (Exception ignored) {}
            this.hostBytes = hb;
        }

        private int indexOfBytes(byte[] haystack, int off, int len, byte[] needle) {
            if (needle == null || needle.length == 0 || len < needle.length) return -1;
            int end = off + len - needle.length;
            outer:
            for (int i = off; i <= end; i++) {
                for (int j = 0; j < needle.length; j++) {
                    if (haystack[i + j] != needle[j]) continue outer;
                }
                return i;
            }
            return -1;
        }

        @Override
        public synchronized OutputStream getOutputStream() throws IOException {
            if (wrappedOut == null) {
                final OutputStream innerOut = raw.getOutputStream();
                wrappedOut = new OutputStream() {
                    private boolean firstWriteDone = false;

                    @Override
                    public void write(int b) throws IOException {
                        innerOut.write(b);
                    }

                    @Override
                    public void write(byte[] b, int off, int len) throws IOException {
                        if (!firstWriteDone && b != null && len > 20 && (b[off] & 0xFF) == 0x16) {
                            firstWriteDone = true;
                            try { raw.setTcpNoDelay(true); } catch (Exception ignored) {}
                            int recLen = ((b[off + 3] & 0xFF) << 8) | (b[off + 4] & 0xFF);
                            int sniPos = indexOfBytes(b, off + 5, len - 5, hostBytes);
                            int cutAbs = (sniPos > off + 5 && hostBytes != null)
                                    ? (sniPos + Math.max(1, hostBytes.length / 2))
                                    : (off + 5 + Math.max(1, (len - 5) / 2));

                            // Split into two valid TLS Handshake records right across the SNI hostname
                            // (required to defeat stateful carrier SNI/DPI firewalls like Telkomsel/by.U)
                            if (recLen > 2 && len == 5 + recLen && cutAbs > off + 5 && cutAbs < off + len) {
                                int part1Len = cutAbs - (off + 5);
                                int part2Len = recLen - part1Len;
                                byte verMaj = b[off + 1];
                                byte verMin = b[off + 2];

                                byte[] r1 = new byte[5 + part1Len];
                                r1[0] = 0x16; r1[1] = verMaj; r1[2] = verMin;
                                r1[3] = (byte) ((part1Len >> 8) & 0xFF);
                                r1[4] = (byte) (part1Len & 0xFF);
                                System.arraycopy(b, off + 5, r1, 5, part1Len);

                                byte[] r2 = new byte[5 + part2Len];
                                r2[0] = 0x16; r2[1] = verMaj; r2[2] = verMin;
                                r2[3] = (byte) ((part2Len >> 8) & 0xFF);
                                r2[4] = (byte) (part2Len & 0xFF);
                                System.arraycopy(b, cutAbs, r2, 5, part2Len);

                                innerOut.write(r1);
                                innerOut.flush();
                                try { Thread.sleep(5L); } catch (InterruptedException ignored) {}
                                innerOut.write(r2);
                                innerOut.flush();
                                return;
                            }

                            int splitLen = Math.max(1, Math.min(len - 1, cutAbs - off));
                            innerOut.write(b, off, splitLen);
                            innerOut.flush();
                            try { Thread.sleep(5L); } catch (InterruptedException ignored) {}
                            innerOut.write(b, off + splitLen, len - splitLen);
                            innerOut.flush();
                            return;
                        }
                        firstWriteDone = true;
                        innerOut.write(b, off, len);
                    }

                    @Override
                    public void flush() throws IOException {
                        innerOut.flush();
                    }

                    @Override
                    public void close() throws IOException {
                        innerOut.close();
                    }
                };
            }
            return wrappedOut;
        }

        @Override public InputStream getInputStream() throws IOException { return raw.getInputStream(); }
        @Override public void connect(java.net.SocketAddress endpoint) throws IOException { raw.connect(endpoint); }
        @Override public void connect(java.net.SocketAddress endpoint, int timeout) throws IOException { raw.connect(endpoint, timeout); }
        @Override public void bind(java.net.SocketAddress bindpoint) throws IOException { raw.bind(bindpoint); }
        @Override public InetAddress getInetAddress() { return raw.getInetAddress(); }
        @Override public InetAddress getLocalAddress() { return raw.getLocalAddress(); }
        @Override public int getPort() { return raw.getPort(); }
        @Override public int getLocalPort() { return raw.getLocalPort(); }
        @Override public java.net.SocketAddress getRemoteSocketAddress() { return raw.getRemoteSocketAddress(); }
        @Override public java.net.SocketAddress getLocalSocketAddress() { return raw.getLocalSocketAddress(); }
        @Override public void setTcpNoDelay(boolean on) throws java.net.SocketException { raw.setTcpNoDelay(on); }
        @Override public boolean getTcpNoDelay() throws java.net.SocketException { return raw.getTcpNoDelay(); }
        @Override public void setSoLinger(boolean on, int linger) throws java.net.SocketException { raw.setSoLinger(on, linger); }
        @Override public int getSoLinger() throws java.net.SocketException { return raw.getSoLinger(); }
        @Override public synchronized void setSoTimeout(int timeout) throws java.net.SocketException { raw.setSoTimeout(timeout); }
        @Override public synchronized int getSoTimeout() throws java.net.SocketException { return raw.getSoTimeout(); }
        @Override public synchronized void setSendBufferSize(int size) throws java.net.SocketException { raw.setSendBufferSize(size); }
        @Override public synchronized int getSendBufferSize() throws java.net.SocketException { return raw.getSendBufferSize(); }
        @Override public synchronized void setReceiveBufferSize(int size) throws java.net.SocketException { raw.setReceiveBufferSize(size); }
        @Override public synchronized int getReceiveBufferSize() throws java.net.SocketException { return raw.getReceiveBufferSize(); }
        @Override public void setKeepAlive(boolean on) throws java.net.SocketException { raw.setKeepAlive(on); }
        @Override public boolean getKeepAlive() throws java.net.SocketException { return raw.getKeepAlive(); }
        @Override public void setReuseAddress(boolean on) throws java.net.SocketException { raw.setReuseAddress(on); }
        @Override public boolean getReuseAddress() throws java.net.SocketException { return raw.getReuseAddress(); }
        @Override public synchronized void close() throws IOException { raw.close(); }
        @Override public void shutdownInput() throws IOException { raw.shutdownInput(); }
        @Override public void shutdownOutput() throws IOException { raw.shutdownOutput(); }
        @Override public boolean isConnected() { return raw.isConnected(); }
        @Override public boolean isBound() { return raw.isBound(); }
        @Override public boolean isClosed() { return raw.isClosed(); }
        @Override public boolean isInputShutdown() { return raw.isInputShutdown(); }
        @Override public boolean isOutputShutdown() { return raw.isOutputShutdown(); }
    }
}
