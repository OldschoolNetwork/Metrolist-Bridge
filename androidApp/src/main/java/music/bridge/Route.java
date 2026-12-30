package music.bridge;

import static music.bridge.BridgeUi.tr;
import com.metrolist.android.ui.screens.WaveNetwork;
import music.bridge.tunnel.TunnelConfig;
import music.bridge.tunnel.TunnelEngine;
import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import org.torproject.jni.TorService;

public class Route extends ContentProvider {
    public static final int MODE_DIRECT = 0;
    public static final int MODE_TOR = 1;
    public static final int MODE_PROXY = 2;

    private static final String PREFS = "music-bridge";
    private static final String AUTHORITY_SUFFIX = ".bridge.bootstrap";
    private static final String READ_ROUTE = "readRoute";
    private static final String ROUTE_PORT = "port";
    private static final int DIRECT = -1;
    private static final String REMIX_VERSION = "1.20260707.12.00";
    private static final String FIREFOX_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0";

    static volatile int routeMode = MODE_TOR;
    private static volatile boolean internalProxy;
    private static int previousMode;

    // A temporary tunnel must never overwrite the saved external proxy or its credentials.
    public static synchronized void useInternalProxy(boolean enabledNow) {
        if (internalProxy == enabledNow) return;
        if (enabledNow) previousMode = routeMode;
        internalProxy = enabledNow;
        routeMode = enabledNow ? MODE_PROXY : previousMode;
        enabled = routeMode != MODE_DIRECT;
        evictConnections();
        invalidate(false);
    }

    static volatile int port, torPort, gatewayPort, progress;
    static volatile String error = "";
    static volatile boolean running, enabled;
    static volatile boolean directAudio;
    static volatile boolean anonymizeCatalog = true;
    static volatile boolean reachable;
    static volatile String diagnosis = "";
    static volatile String catalog = "";

    static volatile String proxyType = "SOCKS5";
    static volatile String proxyHost = "127.0.0.1";
    static volatile int proxyPort = 10808;
    static volatile String proxyUser = "";
    static volatile String proxyPass = "";

    private static final ScheduledThreadPoolExecutor CHECKS = new ScheduledThreadPoolExecutor(2);
    // Never reuse an earlier network's socket or the app's cookie jar for a connectivity check.
    private static final OkHttpClient MUSIC_PROBE = new OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectionPool(new ConnectionPool(0, 1, TimeUnit.SECONDS))
            .followRedirects(false)
            .callTimeout(8, TimeUnit.SECONDS)
            .build();
    private static final Pattern BOOTSTRAP = Pattern.compile("Bootstrapped (\\d+)%");
    private static final AtomicInteger SLOT_COUNTER = new AtomicInteger(1);
    private static volatile String currentTorSlot = "s1";
    private static final Set<Socket> ACTIVE_TUNNELS = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final Map<String, String> CONTINUATION_OWNERS = Collections.synchronizedMap(
            new LinkedHashMap<String, String>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > 128;
                }
            }
    );

    private static Object currentCatalog;
    private static volatile Network network;
    private static volatile boolean seenNetwork;
    private static boolean vpn;
    private static volatile int generation;
    private static volatile int resetGeneration;
    static Context app;
    static File dir;

    private static void announceRoute(boolean failed) {
        WaveNetwork.bridge(reachable, failed);
    }

    public static synchronized void catalogStart(Object call, Object id) {
        if ("FEmusic_home".equals(id)) {
            currentCatalog = call;
            catalog = tr("Loading home…", "Загружаем главную…");
        }
    }

    public static synchronized void catalogEnd(Object call, List<?> sections) {
        if (call != currentCatalog) return;
        currentCatalog = null;
        if (!sections.isEmpty() && (!seenNetwork || network != null)) {
            // Real catalog data supersedes an in-flight check or a queued retry for this route.
            generation++;
            reachable = true;
            diagnosis = "";
            announceRoute(false);
        }
        catalog = sections.isEmpty() ? tr("Home returned no sections", "Главная вернула пустой список")
                : tr("Home loaded · sections: ", "Главная загружена · разделов: ") + sections.size();
        android.util.Log.i("MusicBridge", "YouTube Music home sections: " + sections.size());
    }

    public static synchronized void catalogError(Object call, Exception error) {
        if (call != currentCatalog) return;
        currentCatalog = null;
        if (error instanceof java.util.concurrent.CancellationException) { catalog = ""; return; }
        String reason = error.getClass().getSimpleName();
        for (Throwable t = error; t != null; t = t.getCause()) {
            Matcher http = Pattern.compile("Home browse failed with HTTP ([0-9]{3})").matcher(String.valueOf(t.getMessage()));
            if (http.find()) { reason = "HTTP " + http.group(1); break; }
            if (t instanceof IOException) reason = t.getClass().getSimpleName();
        }
        if (reachable && error instanceof IOException) {
            final int attempt = ++generation;
            CHECKS.execute(() -> validate(attempt));
        }
        catalog = tr("Home request failed · ", "Ошибка загрузки главной · ") + reason;
        android.util.Log.i("MusicBridge", "YouTube Music home request: " + reason);
    }

    static boolean isActive() {
        return routeMode != MODE_DIRECT;
    }

    static Proxy activeProxyOrDirect() {
        if (!isActive() || gatewayPort == 0) return Proxy.NO_PROXY;
        return tunnel();
    }

    static Proxy tunnel() {
        int active = gatewayPort != 0 ? gatewayPort : port;
        return tunnel(active);
    }

    private static Proxy tunnel(int proxyPort) {
        return new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", Math.max(1, proxyPort)));
    }

    private static void startGateway() {
        if (gatewayPort != 0) return;
        try {
            ServerSocket server = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
            gatewayPort = server.getLocalPort();
            port = gatewayPort;
            Thread accept = new Thread(() -> {
                while (!server.isClosed()) {
                    try {
                        Socket client = server.accept();
                        Thread worker = new Thread(() -> handleTunnel(client), "BridgeTunnel");
                        worker.setDaemon(true);
                        worker.start();
                    } catch (IOException e) {
                        if (!server.isClosed()) android.util.Log.w("MusicBridge", "Gateway accept", e);
                    }
                }
            }, "BridgeGateway");
            accept.setDaemon(true);
            accept.start();
        } catch (IOException e) {
            error = tr("Unable to start local gateway: ", "Не удалось запустить локальный шлюз: ") + e.getMessage();
            android.util.Log.e("MusicBridge", "Gateway", e);
        }
    }

    private static void handleTunnel(Socket client) {
        Socket upstream = null;
        ACTIVE_TUNNELS.add(client);
        try {
            client.setSoTimeout(10000);
            client.setTcpNoDelay(true);
            InputStream clientIn = client.getInputStream();
            OutputStream clientOut = client.getOutputStream();
            String requestHeader = readHttpHeader(clientIn);
            if (requestHeader.isEmpty()) return;
            String firstLine = requestHeader.split("\r?\n", 2)[0];
            String[] parts = firstLine.split(" ");
            if (parts.length < 2 || !"CONNECT".equalsIgnoreCase(parts[0])) {
                clientOut.write("HTTP/1.1 405 Method Not Allowed\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                return;
            }
            String authority = parts[1];
            int colon = authority.lastIndexOf(':');
            if (colon <= 0 || colon >= authority.length() - 1) {
                clientOut.write("HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                return;
            }
            String targetHost = authority.substring(0, colon);
            if (targetHost.startsWith("[") && targetHost.endsWith("]") && targetHost.length() > 2) {
                targetHost = targetHost.substring(1, targetHost.length() - 1);
            }
            int targetPort = Integer.parseInt(authority.substring(colon + 1));
            int mode = routeMode;
            if (mode == MODE_PROXY) {
                upstream = openCustomProxyTunnel(targetHost, targetPort);
            } else if (mode == MODE_TOR) {
                awaitTorReady();
                int activeTor = torPort;
                if (activeTor <= 0) throw new IOException("Tor tunnel unavailable");
                upstream = openSocks5Tunnel("127.0.0.1", activeTor, targetHost, targetPort, "tor", currentTorSlot);
            } else {
                upstream = new Socket();
                upstream.connect(new InetSocketAddress(targetHost, targetPort), 8000);
                upstream.setTcpNoDelay(true);
            }
            ACTIVE_TUNNELS.add(upstream);
            clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            clientOut.flush();
            client.setSoTimeout(0);
            upstream.setSoTimeout(0);
            final Socket upRef = upstream;
            Thread down = new Thread(() -> pipe(upRef, client), "BridgePipe");
            down.setDaemon(true);
            down.start();
            pipe(client, upRef);
            try { down.join(200); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        } catch (IOException | RuntimeException e) {
            try {
                client.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            } catch (IOException ignored) {}
        } finally {
            ACTIVE_TUNNELS.remove(client);
            closeQuietly(client);
            if (upstream != null) {
                ACTIVE_TUNNELS.remove(upstream);
                closeQuietly(upstream);
            }
        }
    }

    private static Socket openCustomProxyTunnel(String targetHost, int targetPort) throws IOException {
        if (internalProxy) return openSocks5Tunnel("127.0.0.1", 11808, targetHost, targetPort, "bridge", TunnelEngine.getProxyPassword());
        String type = proxyType;
        String host = proxyHost;
        int pPort = proxyPort;
        String user = proxyUser;
        String pass = proxyPass;
        if ("HTTP".equalsIgnoreCase(type)) {
            return openHttpConnectTunnel(host, pPort, targetHost, targetPort, user, pass);
        }
        return openSocks5Tunnel(host, pPort, targetHost, targetPort, user, pass);
    }

    private static Socket openHttpConnectTunnel(String pHost, int pPort, String targetHost, int targetPort,
                                                String user, String pass) throws IOException {
        Socket upstream = new Socket();
        boolean ok = false;
        try {
            upstream.connect(new InetSocketAddress(pHost, pPort), 8000);
            upstream.setSoTimeout(15000);
            upstream.setTcpNoDelay(true);
            StringBuilder req = new StringBuilder();
            String bracketHost = targetHost.contains(":") ? "[" + targetHost + "]" : targetHost;
            req.append("CONNECT ").append(bracketHost).append(':').append(targetPort).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(bracketHost).append(':').append(targetPort).append("\r\n");
            if ((user != null && !user.isEmpty()) || (pass != null && !pass.isEmpty())) {
                String creds = (user == null ? "" : user) + ":" + (pass == null ? "" : pass);
                String encoded = Base64.encodeToString(creds.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                req.append("Proxy-Authorization: Basic ").append(encoded).append("\r\n");
            }
            req.append("\r\n");
            OutputStream out = upstream.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            out.flush();
            String resp = readHttpHeader(upstream.getInputStream());
            String statusLine = resp.split("\r?\n", 2)[0];
            if (!statusLine.contains(" 200")) {
                throw new IOException("Upstream proxy refused CONNECT: " + statusLine);
            }
            ok = true;
            return upstream;
        } finally {
            if (!ok) closeQuietly(upstream);
        }
    }

    private static Socket openSocks5Tunnel(String pHost, int pPort, String targetHost, int targetPort,
                                           String user, String pass) throws IOException {
        byte[] hostBytes = targetHost.getBytes(StandardCharsets.UTF_8);
        if (hostBytes.length == 0 || hostBytes.length > 255) {
            throw new IOException("Invalid target hostname");
        }
        Socket upstream = new Socket();
        boolean ok = false;
        try {
            upstream.connect(new InetSocketAddress(pHost, pPort), 8000);
            upstream.setSoTimeout(15000);
            upstream.setTcpNoDelay(true);
            OutputStream out = upstream.getOutputStream();
            DataInputStream in = new DataInputStream(new BufferedInputStream(upstream.getInputStream(), 256));
            boolean hasAuth = (user != null && !user.isEmpty()) || (pass != null && !pass.isEmpty());
            out.write(new byte[]{0x05, 0x01, (byte) (hasAuth ? 0x02 : 0x00)});
            out.flush();
            int ver = in.readUnsignedByte();
            int method = in.readUnsignedByte();
            if (ver != 0x05) throw new IOException("Invalid SOCKS5 version: " + ver);
            if (method == 0x02) {
                byte[] u = (user == null ? "" : user).getBytes(StandardCharsets.UTF_8);
                byte[] p = (pass == null ? "" : pass).getBytes(StandardCharsets.UTF_8);
                if (u.length > 255 || p.length > 255) throw new IOException("SOCKS5 credentials too long");
                byte[] auth = new byte[3 + u.length + p.length];
                auth[0] = 0x01;
                auth[1] = (byte) u.length;
                System.arraycopy(u, 0, auth, 2, u.length);
                auth[2 + u.length] = (byte) p.length;
                System.arraycopy(p, 0, auth, 3 + u.length, p.length);
                out.write(auth);
                out.flush();
                int authVer = in.readUnsignedByte();
                int status = in.readUnsignedByte();
                if (authVer != 0x01 || status != 0x00) throw new IOException("SOCKS5 auth failed (" + status + ")");
            } else if (method != 0x00) {
                throw new IOException("SOCKS5 unsupported auth method: " + method);
            }
            byte[] req = new byte[7 + hostBytes.length];
            req[0] = 0x05;
            req[1] = 0x01; // CONNECT
            req[2] = 0x00;
            req[3] = 0x03; // DOMAINNAME (remote DNS resolution inside proxy)
            req[4] = (byte) hostBytes.length;
            System.arraycopy(hostBytes, 0, req, 5, hostBytes.length);
            req[5 + hostBytes.length] = (byte) ((targetPort >> 8) & 0xff);
            req[6 + hostBytes.length] = (byte) (targetPort & 0xff);
            out.write(req);
            out.flush();

            int rVer = in.readUnsignedByte();
            int rep = in.readUnsignedByte();
            in.readUnsignedByte(); // RSV
            int atyp = in.readUnsignedByte();
            if (rVer != 0x05 || rep != 0x00) {
                throw new IOException("SOCKS5 connect failed (rep=" + rep + ")");
            }
            int skip = atyp == 0x01 ? 4 : atyp == 0x03 ? in.readUnsignedByte() : atyp == 0x04 ? 16 : -1;
            if (skip < 0) throw new IOException("SOCKS5 unknown ATYP: " + atyp);
            in.readFully(new byte[skip + 2]);
            ok = true;
            return upstream;
        } finally {
            if (!ok) closeQuietly(upstream);
        }
    }

    private static void pipe(Socket src, Socket dst) {
        byte[] buf = new byte[32768];
        try {
            InputStream in = src.getInputStream();
            OutputStream out = dst.getOutputStream();
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                out.flush();
            }
            try { dst.shutdownOutput(); } catch (IOException ignored) {}
        } catch (IOException ignored) {
            closeQuietly(dst);
        }
    }

    private static String readHttpHeader(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(256);
        int state = 0;
        int b;
        while (buf.size() < 8192 && (b = in.read()) != -1) {
            buf.write(b);
            if (b == '\r') {
                if (state == 0 || state == 2) state++;
            } else if (b == '\n') {
                if (state == 1) state = 2;
                else if (state == 3 || state == 2) break;
                else if (state == 0) state = 2;
            } else {
                state = 0;
            }
        }
        return new String(buf.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static void closeQuietly(Socket socket) {
        if (socket == null) return;
        try { socket.close(); } catch (IOException ignored) {}
    }

    private static void evictConnections() {

        List<Socket> tunnels = new ArrayList<>(ACTIVE_TUNNELS);
        ACTIVE_TUNNELS.clear();
        Thread worker = new Thread(() -> {
            for (Socket s : tunnels) {
                closeQuietly(s);
            }
            try {
                com.metrolist.shared.network.SharedHttpKt.getSharedOkHttpClient().connectionPool().evictAll();
            } catch (RuntimeException e) {
                android.util.Log.w("MusicBridge", "Connection pool eviction skipped", e);
            }
        }, "BridgeEvict");
        worker.setDaemon(true);
        worker.start();
    }

    static synchronized void start() {
        if (running) return;
        torPort = 0; progress = 0; error = ""; reachable = false; diagnosis = ""; running = true;
        new Thread(() -> {
            try {
                File log = new File(dir, "bootstrap.log");
                new FileOutputStream(log).close();
                new File(dir, "control").delete();
                new File(dir, "control_auth_cookie").delete();
                for (String name : new String[]{"geoip", "geoip6"}) {
                    File target = new File(dir, name);
                    if (target.length() == 0) {
                        try (InputStream in = app.getAssets().open("musicbridge/" + name);
                             OutputStream out = new FileOutputStream(target)) {
                            byte[] b = new byte[65536]; int n;
                            while ((n = in.read(b)) != -1) out.write(b, 0, n);
                        } catch (IOException e) { target.delete(); throw e; }
                    }
                }
                int reserved;
                try (ServerSocket reserve = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                    reserved = reserve.getLocalPort();
                }
                torPort = reserved;
                String[] args = {
                    "tor", "--ignore-missing-torrc",
                    "--DataDirectory", dir.getPath(),
                    "--ControlPort", "auto",
                    "--ControlPortWriteToFile", new File(dir, "control").getPath(),
                    "--CookieAuthentication", "1",
                    "--SocksPort", "127.0.0.1:" + reserved,
                    "--HTTPTunnelPort", "0",
                    "--ClientOnly", "1",
                    "--GeoIPFile", new File(dir, "geoip").getPath(),
                    "--GeoIPv6File", new File(dir, "geoip6").getPath(),
                    "--ExitNodes", "{ro},{pl},{at},{cz},{hu},{bg},{ch},{se},{it},{es}",
                    "--ExcludeExitNodes", "185.220.100.0/22,192.42.116.0/24,185.100.87.0/24,45.154.255.0/24,54.36.108.162,159.195.137.114",
                    "--StrictNodes", "1",
                    "--MaxCircuitDirtiness", "3600",
                    "--SafeLogging", "1",
                    "--Log", "notice file " + log.getPath()
                };
                int code = new TorService().run(args);
                error = tr("Tor stopped (code ", "Маршрутизатор остановлен (код ") + code + ").";
            } catch (Throwable e) {
                error = tr("Unable to start Tor: ", "Ошибка запуска: ") + e.toString();
                android.util.Log.e("MusicBridge", "Tor", e);
            } finally {
                torPort = 0; reachable = false; running = false;
            }
        }, "MusicBridge").start();
    }

    static synchronized int boot() {
        if (progress >= 100 || !running || torPort == 0) return progress;
        int latest = progress;
        try (RandomAccessFile f = new RandomAccessFile(new File(dir, "bootstrap.log"), "r")) {
            f.seek(Math.max(0, f.length() - 8192));
            for (String line; (line = f.readLine()) != null;) {
                Matcher m = BOOTSTRAP.matcher(line);
                if (m.find()) latest = Math.max(latest, Integer.parseInt(m.group(1)));
            }
        } catch (IOException ignored) {}
        if (latest != progress) android.util.Log.i("MusicBridge", "Tor bootstrap: " + latest + "%");
        progress = latest;
        return progress;
    }

    private static void control(String... commands) throws IOException {
        String endpoint;
        try (BufferedReader r = new BufferedReader(new FileReader(new File(dir, "control")))) { endpoint = r.readLine(); }
        if (endpoint == null || !endpoint.startsWith("PORT=127.0.0.1:")) {
            throw new IOException(tr("Tor control port is unavailable", "Локальный порт управления Tor недоступен"));
        }
        int controlPort = Integer.parseInt(endpoint.substring(endpoint.lastIndexOf(':') + 1).trim());
        byte[] cookie = new byte[32];
        try (DataInputStream in = new DataInputStream(new FileInputStream(new File(dir, "control_auth_cookie")))) { in.readFully(cookie); }
        StringBuilder token = new StringBuilder();
        for (byte b : cookie) token.append(String.format(Locale.ROOT, "%02x", b & 255));
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", controlPort), 3000);
            socket.setSoTimeout(5000);
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), "US-ASCII"));
            OutputStream out = socket.getOutputStream();
            List<String> lines = new ArrayList<>();
            lines.add("AUTHENTICATE " + token);
            Collections.addAll(lines, commands);
            for (String command : lines) {
                out.write((command + "\r\n").getBytes("US-ASCII")); out.flush();
                if (!"250 OK".equals(in.readLine())) throw new IOException(tr("Tor rejected a control command", "Tor отклонил команду управления"));
            }
        }
    }

    private static final class CatalogUnavailableException extends IOException {
        CatalogUnavailableException(String message) { super(message); }
    }

    private static void checkMusicCatalog(int mode, String torSlot) throws IOException {
        Socket raw = null;
        SSLSocket ssl = null;
        try {
            if (mode == MODE_PROXY) {
                raw = openCustomProxyTunnel("music.youtube.com", 443);
            } else if (mode == MODE_TOR) {
                int activeTor = torPort;
                if (activeTor <= 0) throw new ConnectException("Tor tunnel unavailable");
                raw = openSocks5Tunnel("127.0.0.1", activeTor, "music.youtube.com", 443, "tor", torSlot);
            } else {
                raw = new Socket();
                raw.connect(new InetSocketAddress("music.youtube.com", 443), 8000);
            }
            raw.setSoTimeout(10000);
            ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(raw, "music.youtube.com", 443, true);
            ssl.setSoTimeout(10000);
            ssl.startHandshake();

            byte[] payload = ("{\"context\":{\"client\":{\"clientName\":\"WEB_REMIX\",\"clientVersion\":\""
                    + REMIX_VERSION + "\",\"hl\":\"en\",\"gl\":\"US\"}},\"query\":\"Ed Sheeran\",\"params\":\"EgWKAQIIAWoKEAkQBRAKEAMQBA==\"}")
                    .getBytes(StandardCharsets.UTF_8);
            StringBuilder req = new StringBuilder();
            req.append("POST /youtubei/v1/search?prettyPrint=false HTTP/1.1\r\n");
            req.append("Host: music.youtube.com\r\n");
            req.append("Content-Type: application/json\r\n");
            req.append("Origin: https://music.youtube.com\r\n");
            req.append("X-YouTube-Client-Name: 67\r\n");
            req.append("X-YouTube-Client-Version: ").append(REMIX_VERSION).append("\r\n");
            req.append("User-Agent: ").append(FIREFOX_UA).append("\r\n");
            req.append("Content-Length: ").append(payload.length).append("\r\n");
            req.append("Connection: close\r\n\r\n");

            OutputStream out = ssl.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            out.write(payload);
            out.flush();

            InputStream in = new BufferedInputStream(ssl.getInputStream(), 16384);
            String respHeaders = readHttpHeader(in);
            String[] lines = respHeaders.split("\r?\n");
            if (lines.length == 0 || !lines[0].contains(" 200")) {
                throw new IOException("YouTube Music " + (lines.length > 0 ? lines[0] : "empty response"));
            }
            boolean chunked = respHeaders.toLowerCase(Locale.ROOT).contains("transfer-encoding: chunked");
            byte[] bodyBytes = readHttpBody(in, chunked, 512 * 1024);
            String body = new String(bodyBytes, StandardCharsets.UTF_8);
            if (!body.contains("musicResponsiveListItemRenderer")) {
                throw new CatalogUnavailableException(mode == MODE_PROXY
                        ? tr("Proxy region has no YouTube Music catalog", "Регион прокси не поддерживает каталог YouTube Music")
                        : tr("Tor exit has no YouTube Music catalog", "Выходной узел Tor не открывает каталог YouTube Music"));
            }
        } finally {
            try { if (ssl != null) ssl.close(); } catch (IOException ignored) {}
            closeQuietly(raw);
        }
    }

    private static byte[] readHttpBody(InputStream in, boolean chunked, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        if (!chunked) {
            byte[] buf = new byte[8192];
            int n;
            while (out.size() < maxBytes && (n = in.read(buf)) != -1) {
                out.write(buf, 0, Math.min(n, maxBytes - out.size()));
            }
            return out.toByteArray();
        }
        while (out.size() < maxBytes) {
            String sizeLine = readAsciiLine(in);
            if (sizeLine == null) break;
            int semi = sizeLine.indexOf(';');
            if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
            sizeLine = sizeLine.trim();
            if (sizeLine.isEmpty()) continue;
            int chunkLen = Integer.parseInt(sizeLine, 16);
            if (chunkLen == 0) break;
            int remaining = chunkLen;
            byte[] buf = new byte[8192];
            while (remaining > 0) {
                int r = in.read(buf, 0, Math.min(buf.length, remaining));
                if (r == -1) throw new EOFException("Truncated chunk");
                int keep = Math.min(r, maxBytes - out.size());
                if (keep > 0) out.write(buf, 0, keep);
                remaining -= r;
            }
            readAsciiLine(in); // CRLF after chunk
        }
        return out.toByteArray();
    }

    private static String readAsciiLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(64);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') line.write(b);
            if (line.size() > 1024) break;
        }
        if (b == -1 && line.size() == 0) return null;
        return new String(line.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static synchronized void networkChanged(Network next, boolean throughVpn) {
        if (seenNetwork && Objects.equals(network, next) && vpn == throughVpn) return;
        boolean reset = seenNetwork && routeMode == MODE_TOR && running;
        seenNetwork = true;
        network = next;
        vpn = throughVpn;
        invalidate(reset);
    }

    private static synchronized void invalidate(boolean reset) {
        int next = ++generation;
        reachable = false;
        WaveNetwork.checking();
        diagnosis = network == null && seenNetwork
                ? tr("Waiting for Android network", "Ожидание сети Android")
                : routeMode != MODE_TOR ? tr("Checking YouTube Music…", "Проверяем доступ к YouTube Music…")
                : tr("Checking YouTube Music catalog…", "Проверяем каталог YouTube Music…");
        currentCatalog = null; catalog = "";
        if (reset) resetGeneration = next;
        if (network != null || !seenNetwork) {
            CHECKS.schedule(() -> validate(next), 350, TimeUnit.MILLISECONDS);
        }
    }

    static void reconnect() {
        if (routeMode == MODE_TOR) {
            if (!running) start();
            invalidate(true);
        } else {
            evictConnections();
            invalidate(false);
        }
    }

    private static void checkMusicAccess(int mode) throws IOException {
        OkHttpClient client = MUSIC_PROBE;
        if (mode == MODE_PROXY) {
            if (gatewayPort == 0) throw new ConnectException();
            // The local CONNECT gateway applies SOCKS/HTTP auth and sends DNS through the chosen proxy.
            client = client.newBuilder().proxy(tunnel(gatewayPort)).build();
        }
        Request request = new Request.Builder().url(TunnelConfig.PROBE_URL).build();
        try (Response response = client.newCall(request).execute()) {
            if (response.code() != 204) throw new IOException("YouTube Music HTTP " + response.code());
        }
    }

    private static void validate(int attempt) {
        validate(attempt, 0);
    }

    private static void validate(int attempt, int failures) {
        int mode = routeMode;
        if (attempt != generation || (seenNetwork && network == null)) return;
        if (mode != MODE_TOR) {
            try {
                checkMusicAccess(mode);
                synchronized (Route.class) {
                    if (attempt != generation || routeMode != mode) return;
                    reachable = true; announceRoute(false);
                    diagnosis = "";
                }
            } catch (IOException | RuntimeException e) {
                synchronized (Route.class) {
                    if (attempt != generation || routeMode != mode) return;
                    if (failures > 0) {
                        reachable = false;
                        announceRoute(true);
                        diagnosis = mode == MODE_PROXY ? formatProxyError(e)
                                : tr("YouTube Music is unreachable", "Не удалось подключиться к YouTube Music");
                    }
                }
                int delay = failures == 0 ? 1 : Math.min(60, 3 << Math.min(failures - 1, 5));
                CHECKS.schedule(() -> validate(attempt, failures + 1), delay, TimeUnit.SECONDS);
            }
            return;
        }

        if (!running) return;
        try {
            int pendingReset = resetGeneration;
            if (pendingReset != 0 && pendingReset <= attempt) {
                control("SETCONF DisableNetwork=1", "SETCONF DisableNetwork=0", "SIGNAL NEWNYM");
                synchronized (Route.class) {
                    if (resetGeneration == pendingReset) resetGeneration = 0;
                }
            }
            if (boot() < 100) {
                CHECKS.schedule(() -> validate(attempt), 2, TimeUnit.SECONDS);
                return;
            }
            String[] slots = new String[6];
            for (int i = 0; i < slots.length; i++) {
                slots[i] = "s" + SLOT_COUNTER.incrementAndGet();
            }
            AtomicReference<String> winner = new AtomicReference<>();
            AtomicReference<Exception> lastFailure = new AtomicReference<>();
            CountDownLatch done = new CountDownLatch(slots.length);
            AtomicBoolean finished = new AtomicBoolean(false);
            for (String candidate : slots) {
                Thread t = new Thread(() -> {
                    try {
                        if (finished.get() || attempt != generation || routeMode != MODE_TOR) return;
                        checkMusicCatalog(MODE_TOR, candidate);
                        if (winner.compareAndSet(null, candidate)) {
                            finished.set(true);
                            while (done.getCount() > 0) done.countDown();
                        }
                    } catch (IOException | RuntimeException e) {
                        lastFailure.compareAndSet(null, e);
                    } finally {
                        done.countDown();
                    }
                }, "BridgeProbe-" + candidate);
                t.setDaemon(true);
                t.start();
            }
            done.await(15, TimeUnit.SECONDS);
            String wonSlot = winner.get();
            if (wonSlot != null) {
                synchronized (Route.class) {
                    if (attempt != generation || routeMode != MODE_TOR) return;
                    currentTorSlot = wonSlot;
                    reachable = true; announceRoute(false);
                    diagnosis = "";
                }
                evictConnections();
                android.util.Log.i("MusicBridge", "YouTube Music catalog reachable via Tor slot " + wonSlot);
                return;
            }
            Exception failure = lastFailure.get();
            if (failure instanceof IOException) throw (IOException) failure;
            if (failure instanceof RuntimeException) throw (RuntimeException) failure;
            throw failure != null ? new IOException(failure) : new SocketTimeoutException("All Tor circuit probes timed out");
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            synchronized (Route.class) {
                if (attempt != generation || routeMode != MODE_TOR) return;
                reachable = false;
                announceRoute(true);
                diagnosis = formatTorError(e);
            }
            android.util.Log.i("MusicBridge", "Tor catalog check: " + diagnosis);
            CHECKS.schedule(() -> validate(attempt), 4, TimeUnit.SECONDS);
        }
    }

    private static String formatProxyError(Exception e) {
        if (e instanceof CatalogUnavailableException) return e.getMessage();
        if (e instanceof ConnectException) {
            return tr("Proxy port unavailable (start v2rayNG)", "Порт прокси недоступен (запусти v2rayNG)");
        }
        if (e instanceof SocketTimeoutException) {
            return tr("Proxy request timed out", "Прокси не ответил вовремя");
        }
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }

    private static String formatTorError(Exception e) {
        if (e instanceof CatalogUnavailableException) return e.getMessage();
        if (e instanceof SocketTimeoutException) return tr("Request through Tor timed out", "Запрос через Tor не ответил вовремя");
        if (e instanceof ConnectException) return tr("Local Tor proxy is unavailable", "Локальный прокси Tor ещё недоступен");
        if (e instanceof FileNotFoundException) return tr("Tor is starting its control port", "Tor запускает порт управления");
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }

    static boolean autoConnect() {
        return app.getSharedPreferences(PREFS, 0).getBoolean("auto_connect", true);
    }

    static void setAutoConnect(boolean auto) {
        app.getSharedPreferences(PREFS, 0).edit().putBoolean("auto_connect", auto).apply();
    }

    static String statusText(int progress, boolean connected) {
        if (routeMode == MODE_DIRECT) {
            return connected || diagnosis.isEmpty() ? tr("Direct connection", "Прямое подключение") : diagnosis;
        }
        if (routeMode == MODE_PROXY) {
            if (connected) {
                return tr("Proxy connected · YouTube Music reachable", "Прокси подключён · YouTube Music доступен");
            }
            return diagnosis.isEmpty() ? tr("Checking proxy…", "Проверяем прокси…") : diagnosis;
        }
        if (!error.isEmpty()) return error;
        if (connected) return tr("Tor connected · catalog OK", "Tor подключён · каталог доступен");
        if (progress < 100) return tr("Connecting to Tor", "Подключение к Tor") + " · " + progress + "%";
        return diagnosis;
    }

    static String proxySummary() {
        if (internalProxy) return "Metrolist · SOCKS5 127.0.0.1:11808";
        return proxyType + " " + proxyHost + ":" + proxyPort;
    }

    static String parseAndSaveProxy(String type, String endpointOrUrl, String user, String pass) {
        String raw = endpointOrUrl == null ? "" : endpointOrUrl.trim();
        if (raw.isEmpty()) return tr("Enter proxy address:port", "Введи адрес:порт прокси");
        String resolvedType = "HTTP".equalsIgnoreCase(type) ? "HTTP" : "SOCKS5";
        String resolvedUser = user == null ? "" : user.trim();
        String resolvedPass = pass == null ? "" : pass;

        if (raw.contains("://")) {
            try {
                URI uri = URI.create(raw);
                String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
                if (scheme.startsWith("http")) resolvedType = "HTTP";
                else if (scheme.startsWith("socks")) resolvedType = "SOCKS5";
                else return tr("Unsupported scheme (use socks5:// or http://)", "Неподдерживаемый протокол (нужен socks5:// или http://)");
                String uInfo = uri.getUserInfo();
                if (uInfo != null && !uInfo.isEmpty() && resolvedUser.isEmpty()) {
                    int sep = uInfo.indexOf(':');
                    resolvedUser = sep >= 0 ? uInfo.substring(0, sep) : uInfo;
                    resolvedPass = sep >= 0 ? uInfo.substring(sep + 1) : "";
                }
                String h = uri.getHost();
                int p = uri.getPort();
                if (h == null || h.isEmpty() || p < 1 || p > 65535) {
                    return tr("Invalid proxy URL (expected host:port)", "Некорректная ссылка прокси (нужен host:port)");
                }
                saveProxy(resolvedType, h, p, resolvedUser, resolvedPass);
                return null;
            } catch (IllegalArgumentException e) {
                return tr("Invalid proxy URL", "Некорректный адрес прокси");
            }
        }

        int colon = raw.lastIndexOf(':');
        if (colon <= 0 || colon >= raw.length() - 1) {
            return tr("Expected host:port (e.g. 127.0.0.1:10808)", "Укажи host:port (например 127.0.0.1:10808)");
        }
        String host = raw.substring(0, colon).trim();
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            host = host.substring(1, host.length() - 1);
        }
        int parsedPort;
        try {
            parsedPort = Integer.parseInt(raw.substring(colon + 1).trim());
        } catch (NumberFormatException e) {
            return tr("Port must be a number (1-65535)", "Порт должен быть числом (1-65535)");
        }
        if (host.isEmpty() || parsedPort < 1 || parsedPort > 65535) {
            return tr("Port must be between 1 and 65535", "Порт должен быть от 1 до 65535");
        }
        saveProxy(resolvedType, host, parsedPort, resolvedUser, resolvedPass);
        return null;
    }

    private static void saveProxy(String type, String host, int portNum, String user, String pass) {
        proxyType = type;
        proxyHost = host;
        proxyPort = portNum;
        proxyUser = user;
        proxyPass = pass;
        app.getSharedPreferences(PREFS, 0).edit()
                .putString("proxy_type", type)
                .putString("proxy_host", host)
                .putInt("proxy_port", portNum)
                .putString("proxy_user", user)
                .putString("proxy_pass", pass)
                .apply();
        setMode(MODE_PROXY);
    }

    static void setMode(int newMode) {
        routeMode = newMode;
        enabled = newMode != MODE_DIRECT;
        SharedPreferences.Editor ed = app.getSharedPreferences(PREFS, 0).edit().putInt("route_mode", newMode);
        if (newMode == MODE_TOR || newMode == MODE_PROXY) {
            ed.putInt("preferred_mode", newMode);
        }
        ed.apply();
        if (newMode == MODE_TOR) start();
        evictConnections();
        invalidate(false);
    }

    static void mode(boolean use) {
        if (!use) {
            setMode(MODE_DIRECT);
        } else {
            int pref = app.getSharedPreferences(PREFS, 0).getInt("preferred_mode", MODE_TOR);
            setMode(pref == MODE_PROXY ? MODE_PROXY : MODE_TOR);
        }
    }

    static void setDirectAudio(boolean direct) {
        directAudio = direct;
        app.getSharedPreferences(PREFS, 0).edit().putBoolean("direct_audio", direct).apply();
        evictConnections();
    }

    static void setAnonymizeCatalog(boolean value) {
        anonymizeCatalog = value;
        app.getSharedPreferences(PREFS, 0).edit().putBoolean("anonymize_catalog", value).apply();
        evictConnections();
    }

    public static void registerBrowseContinuation(String browseId, String continuation) {
        if (browseId != null && continuation != null) {
            CONTINUATION_OWNERS.put(continuation, browseId);
        }
    }

    public static boolean isAccountOnlyBrowse(String browseId) {
        return browseId != null && (browseId.startsWith("FEmusic_library")
                || browseId.startsWith("FEmusic_liked")
                || "FEmusic_history".equals(browseId)
                || browseId.startsWith("FEaccount")
                || "VLLM".equals(browseId)
                || "VLSE".equals(browseId)
                || "VLRDPN".equals(browseId));
    }

    public static boolean shouldUseLoginForBrowse(String browseId, String continuation, boolean requested) {
        if (!anonymizeCatalog || !requested) return requested;
        if (browseId != null) return isAccountOnlyBrowse(browseId);
        if (continuation != null) {
            String owner = CONTINUATION_OWNERS.get(continuation);
            return owner != null && isAccountOnlyBrowse(owner);
        }
        return false;
    }

    public static boolean publicArtistOrAlbumLogin(String browseId, boolean requested) {
        if (routeMode != MODE_TOR || !anonymizeCatalog || browseId == null) return requested;
        return requested && !browseId.startsWith("UC") && !browseId.startsWith("MPREb")
                && !browseId.startsWith("FEmusic_release_detail");
    }

    public static boolean shouldLoginPlaylistContinuation() {
        return !anonymizeCatalog;
    }

    public static boolean shouldUseLoginForSearch(boolean requested) {
        return !anonymizeCatalog && requested;
    }

    public static boolean shouldUseLoginForNext(String playlistId, boolean requested) {
        return !anonymizeCatalog ? requested : ("LM".equals(playlistId) && requested);
    }

    public static boolean shouldInvalidateLoggedOutBrowse(String endpoint) {
        return !anonymizeCatalog || isAccountOnlyBrowse(endpoint);
    }

    static boolean isMediaHost(String host) {
        return host != null && (host.equalsIgnoreCase("googlevideo.com") ||
                host.toLowerCase(Locale.ROOT).endsWith(".googlevideo.com"));
    }

    static boolean musicHost(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        for (String base : new String[]{
                "youtube.com", "youtubei.googleapis.com", "googlevideo.com",
                "ytimg.com", "ggpht.com", "googleusercontent.com",
                "youtu.be", "youtube-nocookie.com", "jnn-pa.googleapis.com", "gstatic.com"
        }) {
            if (h.equals(base) || h.endsWith("." + base)) return true;
        }
        return false;
    }

    private static void awaitTorReady() {
        if (running && Looper.myLooper() != Looper.getMainLooper()) {
            long until = SystemClock.elapsedRealtime() + 15000;
            while (routeMode == MODE_TOR && running && (torPort == 0 || boot() < 100 || !reachable)
                    && SystemClock.elapsedRealtime() < until) {
                try { Thread.sleep(150); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); break; }
            }
        }
    }

    private static int awaitPort() {
        int mode = routeMode;
        if (mode == MODE_DIRECT) return DIRECT;
        if (mode == MODE_TOR) awaitTorReady();
        return gatewayPort != 0 ? gatewayPort : DIRECT;
    }

    private static void installProxySelector(IntSupplier routePort, boolean hasDirectAudioOption) {
        ProxySelector old = ProxySelector.getDefault();
        ProxySelector.setDefault(new ProxySelector() {
            public List<Proxy> select(URI uri) {
                if (musicHost(uri.getHost()) && "https".equalsIgnoreCase(uri.getScheme())) {
                    if (hasDirectAudioOption && isActive() && !internalProxy && directAudio && isMediaHost(uri.getHost())) {
                        return Collections.singletonList(Proxy.NO_PROXY);
                    }
                    int activePort = routePort.getAsInt();
                    if (activePort != DIRECT) return Collections.singletonList(tunnel(activePort));
                }
                return old == null ? Collections.singletonList(Proxy.NO_PROXY) : old.select(uri);
            }

            public void connectFailed(URI uri, SocketAddress a, IOException e) {
                if (old != null && !musicHost(uri.getHost())) old.connectFailed(uri, a, e);
            }
        });
    }

    public static final class TokenRoute extends Route {
        @Override public boolean onCreate() {
            Context context = getContext();
            Uri mainProvider = Uri.parse("content://" + context.getPackageName() + AUTHORITY_SUFFIX);
            installProxySelector(() -> {
                try {
                    Bundle route = context.getContentResolver().call(mainProvider, READ_ROUTE, null, null);
                    return route == null ? DIRECT : route.getInt(ROUTE_PORT, DIRECT);
                } catch (RuntimeException e) {
                    android.util.Log.w("MusicBridge", "Bridge route unavailable in playback token service", e);
                    return DIRECT;
                }
            }, false);
            return true;
        }
    }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        if (!READ_ROUTE.equals(method)) return super.call(method, arg, extras);
        Bundle result = new Bundle();
        result.putInt(ROUTE_PORT, awaitPort());
        return result;
    }

    public boolean onCreate() {
        app = getContext().getApplicationContext();
        dir = app.getDir("musicbridge", 0);
        SharedPreferences prefs = app.getSharedPreferences(PREFS, 0);
        proxyType = prefs.getString("proxy_type", "SOCKS5");
        proxyHost = prefs.getString("proxy_host", "127.0.0.1");
        proxyPort = prefs.getInt("proxy_port", 10808);
        proxyUser = prefs.getString("proxy_user", "");
        proxyPass = prefs.getString("proxy_pass", "");
        directAudio = prefs.getBoolean("direct_audio", false);
        anonymizeCatalog = prefs.getBoolean("anonymize_catalog", true);

        boolean auto = prefs.getBoolean("auto_connect", true);
        int savedMode = prefs.getInt("route_mode", -1);
        int prefMode = prefs.getInt("preferred_mode", MODE_TOR);
        // Direct is an explicit choice (e.g. an external VPN). Only migrate a missing mode.
        if (!auto) {
            routeMode = MODE_DIRECT;
        } else if (savedMode == MODE_DIRECT || savedMode == MODE_PROXY || savedMode == MODE_TOR) {
            routeMode = savedMode;
        } else {
            routeMode = prefMode == MODE_PROXY ? MODE_PROXY : MODE_TOR;
        }
        enabled = routeMode != MODE_DIRECT;

        startGateway();
        installProxySelector(Route::awaitPort, true);
        if (routeMode == MODE_TOR) start();
        ConnectivityManager manager = app.getSystemService(ConnectivityManager.class);
        try {
            manager.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network next) {
                    NetworkCapabilities caps = manager.getNetworkCapabilities(next);
                    networkChanged(next, caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN));
                }

                @Override public void onCapabilitiesChanged(Network next, NetworkCapabilities caps) {
                    networkChanged(next, caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN));
                }

                @Override public void onLost(Network lost) {
                    synchronized (Route.class) {
                        if (lost.equals(network)) networkChanged(null, false);
                    }
                }
            });
        } catch (RuntimeException e) {
            android.util.Log.w("MusicBridge", "Network callback", e);
            invalidate(false);
        }
        return true;
    }

    public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    public String getType(Uri u) { return null; }
    public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
    public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
