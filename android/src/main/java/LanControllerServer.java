// SPDX-License-Identifier: GPL-3.0-or-later
package org.stk.controller;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Serves one shared 1P controller on the selected LAN interface. */
public final class LanControllerServer implements Closeable {
    private static final int MAX_PEERS = 8;
    private static final int MAX_HTTP = 8192;
    private static final int MAX_MESSAGE = 1024;
    private static final int READ_TIMEOUT_MS = 1000;
    private static final int STATE_POLL_MS = 80;
    private static final long PING_INTERVAL = TimeUnit.SECONDS.toNanos(2);
    private static final long PEER_TIMEOUT = TimeUnit.SECONDS.toNanos(7);
    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final String BASE64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    private static final Pattern HEADER_NAME = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");
    private static final Pattern WS_KEY = Pattern.compile("[A-Za-z0-9+/]{21}[AQgw]==");
    private static final Pattern INPUT_FIELD = Pattern.compile(
            "\\s*\"(v|cmd|down)\"\\s*:\\s*(1|\"[a-z_]+\"|true|false)\\s*([,\\}])");
    private static final Pattern APP_PING = Pattern.compile("\\{\\s*\"ping\"\\s*:\\s*(0|[1-9][0-9]{0,15})\\s*\\}");
    private static final Pattern RELEASE = Pattern.compile("\\{\\s*\"release\"\\s*:\\s*true\\s*\\}");

    private final ServerSocket listener;
    private final ExecutorService workers = Executors.newFixedThreadPool(MAX_PEERS);
    private final Set<Peer> peers = new HashSet<>();
    private final LanInputBridge bridge;
    private final byte[] approvedPage;
    private final byte[] playPage;
    private volatile boolean closed;
    private volatile boolean racing;

    public static byte[] makePlayPage(byte[] approvedPage, byte[] transport) {
        String html = new String(approvedPage, StandardCharsets.UTF_8);
        int start = html.indexOf("<script>");
        int end = html.indexOf("</script>", start);
        if (start < 0 || end <= start || html.indexOf("<script>", start + 1) >= 0) {
            throw new IllegalArgumentException("Expected one inline controller script");
        }
        return (html.substring(0, start + "<script>".length()) + "\n" +
                new String(transport, StandardCharsets.UTF_8) + html.substring(end))
                .getBytes(StandardCharsets.UTF_8);
    }

    public static Inet4Address findLanAddress() throws SocketException {
        Inet4Address best = null;
        int bestRank = 0;
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        while (interfaces != null && interfaces.hasMoreElements()) {
            NetworkInterface network = interfaces.nextElement();
            String name = network.getName().toLowerCase(Locale.ROOT);
            if (network.isLoopback() || !network.isUp() || network.isVirtual() ||
                    name.matches("(docker|tun|tap|dummy|veth|virbr|utun|wg|tailscale|p2p).*")) {
                continue;
            }
            Enumeration<InetAddress> addresses = network.getInetAddresses();
            while (addresses.hasMoreElements()) {
                InetAddress address = addresses.nextElement();
                if (!(address instanceof Inet4Address)) continue;
                byte[] octets = address.getAddress();
                int first = octets[0] & 255, second = octets[1] & 255;
                int rank = first == 192 && second == 168 ? 3 : first == 10 ? 2 :
                        first == 172 && second >= 16 && second <= 31 ? 1 : 0;
                if (rank > bestRank) {
                    best = (Inet4Address) address;
                    bestRank = rank;
                }
            }
        }
        return best;
    }

    public LanControllerServer(InetAddress address, byte[] approvedPage, byte[] playPage,
                               LanInputBridge.Listener inputListener) throws IOException {
        this(address, 8765, 8775, approvedPage, playPage, inputListener);
    }

    public LanControllerServer(InetAddress address, byte[] approvedPage, byte[] playPage,
                               LanInputBridge.Listener inputListener, boolean racing) throws IOException {
        this(bind(address, 8765, 8775), approvedPage, playPage, inputListener, racing);
    }

    LanControllerServer(InetAddress address, int firstPort, int lastPort, byte[] approvedPage,
                        byte[] playPage, LanInputBridge.Listener inputListener) throws IOException {
        this(bind(address, firstPort, lastPort), approvedPage, playPage, inputListener);
    }

    LanControllerServer(ServerSocket listener, byte[] approvedPage, byte[] playPage,
                        LanInputBridge.Listener inputListener) {
        this(listener, approvedPage, playPage, inputListener, false);
    }

    private LanControllerServer(ServerSocket listener, byte[] approvedPage, byte[] playPage,
                                LanInputBridge.Listener inputListener, boolean racing) {
        this.listener = listener;
        this.approvedPage = approvedPage.clone();
        this.playPage = playPage.clone();
        this.racing = racing;
        bridge = new LanInputBridge(inputListener);
        new Thread(this::accept, "LAN controller listener").start();
    }

    private static ServerSocket bind(InetAddress address, int first, int last) throws IOException {
        for (int port = first; ; port++) {
            ServerSocket socket = new ServerSocket();
            try {
                socket.setReuseAddress(true);
                socket.bind(new InetSocketAddress(address, port), MAX_PEERS);
                socket.setSoTimeout(READ_TIMEOUT_MS);
                return socket;
            } catch (BindException e) {
                quietClose(socket);
                if (port >= last) throw e;
            } catch (IOException e) {
                quietClose(socket);
                throw e;
            }
        }
    }

    public InetAddress address() { return listener.getInetAddress(); }
    public int port() { return listener.getLocalPort(); }
    public int connectionCount() { return bridge.connectionCount(); }
    public boolean isClosed() { return closed; }
    public void setRacing(boolean racing) { this.racing = racing; }

    public void addConnectionListener(LanInputBridge.ConnectionListener listener) {
        bridge.addConnectionListener(listener);
    }

    public void removeConnectionListener(LanInputBridge.ConnectionListener listener) {
        bridge.removeConnectionListener(listener);
    }

    private void accept() {
        try {
            while (!closed) {
                try {
                    Socket socket = listener.accept();
                    synchronized (peers) {
                        if (closed || peers.size() >= MAX_PEERS) {
                            quietClose(socket);
                        } else {
                            Peer peer = new Peer(socket);
                            peers.add(peer);
                            try {
                                workers.execute(peer);
                            } catch (RejectedExecutionException e) {
                                peers.remove(peer);
                                quietClose(socket);
                            }
                        }
                    }
                } catch (SocketTimeoutException ignored) {
                    // Also expire half-open sockets when there are no new connections.
                }
                ArrayList<Peer> expired = new ArrayList<>();
                synchronized (peers) {
                    long now = System.nanoTime();
                    for (Peer peer : peers) {
                        long lastAppPing = peer.lastAppPing;
                        if (now - peer.deadline >= 0 ||
                                (lastAppPing != 0 && now - lastAppPing >= PEER_TIMEOUT)) {
                            expired.add(peer);
                        }
                    }
                }
                for (Peer peer : expired) {
                    quietClose(peer.socket);
                    bridge.disconnect(peer);
                }
            }
        } catch (IOException ignored) {
            // A closed listener throws from accept().
        } finally {
            close();
        }
    }

    @Override public void close() {
        synchronized (peers) {
            if (closed) return;
            closed = true;
            bridge.close();
            quietClose(listener);
            for (Peer peer : peers) quietClose(peer.socket);
            workers.shutdownNow();
        }
    }

    private static void quietClose(Closeable resource) {
        try { resource.close(); } catch (IOException ignored) {}
    }

    private final class Peer implements Runnable {
        private final Socket socket;
        private volatile long deadline = System.nanoTime() + PEER_TIMEOUT;
        private volatile long lastAppPing;

        Peer(Socket socket) { this.socket = socket; }

        @Override public void run() {
            try {
                socket.setSoTimeout(READ_TIMEOUT_MS);
                socket.setTcpNoDelay(true);
                InputStream in = new BufferedInputStream(socket.getInputStream());
                OutputStream out = socket.getOutputStream();
                route(in, out);
            } catch (IOException ignored) {
                // EOF, reset and timeouts share the same release path.
            } finally {
                bridge.disconnect(this);
                quietClose(socket);
                synchronized (peers) { peers.remove(this); }
            }
        }

        private void route(InputStream in, OutputStream out) throws IOException {
            String request = readRequest(in);
            String[] lines = request.split("\r\n");
            String[] start = lines.length == 0 ? new String[0] : lines[0].split(" ", -1);
            if (start.length != 3 || !"HTTP/1.1".equals(start[2])) {
                respond(out, "400 Bad Request", "");
                return;
            }
            Map<String, String> headers = new HashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon < 1 || !HEADER_NAME.matcher(lines[i].substring(0, colon)).matches()) {
                    respond(out, "400 Bad Request", "");
                    return;
                }
                String name = lines[i].substring(0, colon).toLowerCase(Locale.ROOT);
                String value = lines[i].substring(colon + 1).trim();
                String previous = headers.put(name, value);
                if (previous != null) headers.put(name, previous + "," + value);
            }
            String host = address().getHostAddress() + ":" + port();
            if (!host.equals(headers.get("host"))) {
                respond(out, "403 Forbidden", "");
                return;
            }
            if (!"GET".equals(start[0])) {
                respond(out, "405 Method Not Allowed", "Allow: GET\r\n");
                return;
            }
            String route = start[1];
            int query = route.indexOf('?');
            if (query >= 0) {
                String page = route.substring(0, query);
                if ("/".equals(page) || "/index.html".equals(page) || "/play".equals(page))
                    route = page;
            }
            switch (route) {
                case "/":
                case "/index.html":
                    respond(out, "200 OK", "", "text/html; charset=utf-8", approvedPage);
                    break;
                case "/play":
                    respond(out, "200 OK", "", "text/html; charset=utf-8", playPage);
                    break;
                case "/health":
                    String status = "{\"status\":\"ok\",\"connections\":" + connectionCount() + "}";
                    respond(out, "200 OK", "", "application/json; charset=utf-8",
                            status.getBytes(StandardCharsets.UTF_8));
                    break;
                case "/ws":
                    upgrade(in, out, headers, host);
                    break;
                default:
                    respond(out, "404 Not Found", "");
            }
        }

        private void upgrade(InputStream in, OutputStream out, Map<String, String> headers,
                             String host) throws IOException {
            String origin = headers.get("origin");
            if (origin != null && !("http://" + host).equals(origin)) {
                respond(out, "403 Forbidden", "");
                return;
            }
            String key = headers.get("sec-websocket-key");
            if (!hasToken(headers.get("connection"), "upgrade") ||
                    !hasToken(headers.get("upgrade"), "websocket") ||
                    key == null || !WS_KEY.matcher(key).matches()) {
                respond(out, "400 Bad Request", "");
                return;
            }
            if (!"13".equals(headers.get("sec-websocket-version"))) {
                respond(out, "426 Upgrade Required", "Sec-WebSocket-Version: 13\r\n");
                return;
            }
            if (!socket.isClosed() && bridge.connect(this)) {
                writeAscii(out, "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n" +
                        "Connection: Upgrade\r\nSec-WebSocket-Accept: " + acceptKey(key) + "\r\n\r\n");
                out.flush();
                deadline = System.nanoTime() + PEER_TIMEOUT;
                frames(in, out);
            }
        }

        private void frames(InputStream in, OutputStream out) throws IOException {
            long sentAt = System.nanoTime();
            int pingId = 0;
            boolean awaitingPong = false;
            Boolean sentRaceMode = null;
            ByteArrayOutputStream fragments = null;
            try {
                while (!closed) {
                    boolean currentMode = racing;
                    if (sentRaceMode == null || sentRaceMode != currentMode) {
                        String state = "{\"type\":\"state\",\"mode\":\"" + (currentMode ? "race" : "menu") + "\"}";
                        writeFrame(out, 1, state.getBytes(StandardCharsets.UTF_8));
                        sentRaceMode = currentMode;
                    }
                    long elapsed = System.nanoTime() - sentAt;
                    if (awaitingPong && elapsed >= PEER_TIMEOUT) throw new CloseFrame(1001);
                    if (!awaitingPong && elapsed >= PING_INTERVAL) {
                        writeFrame(out, 9, new byte[]{(byte) ++pingId});
                        awaitingPong = true;
                        sentAt = System.nanoTime();
                    }
                    int first;
                    try {
                        // The peer worker is the sole writer, including broadcasts.
                        socket.setSoTimeout(STATE_POLL_MS);
                        first = readByte(in);
                    } catch (SocketTimeoutException ignored) {
                        continue;
                    }
                    socket.setSoTimeout(READ_TIMEOUT_MS);
                    Frame frame = readFrame(in, first);
                    switch (frame.opcode) {
                        case 0:
                            if (fragments == null) throw new CloseFrame(1002);
                            if (fragments.size() + frame.data.length > MAX_MESSAGE) throw new CloseFrame(1009);
                            fragments.write(frame.data);
                            if (frame.fin) {
                                text(out, fragments.toByteArray());
                                fragments = null;
                            }
                            break;
                        case 1:
                            if (fragments != null) throw new CloseFrame(1002);
                            if (frame.fin) {
                                text(out, frame.data);
                            } else {
                                fragments = new ByteArrayOutputStream();
                                fragments.write(frame.data);
                            }
                            break;
                        case 2:
                            throw new CloseFrame(fragments == null ? 1003 : 1002);
                        case 8:
                            validateClose(frame.data);
                            bridge.disconnect(this);
                            writeFrame(out, 8, frame.data);
                            return;
                        case 9:
                            writeFrame(out, 10, frame.data);
                            break;
                        case 10:
                            if (awaitingPong && frame.data.length == 1 &&
                                    frame.data[0] == (byte) pingId) {
                                awaitingPong = false;
                                sentAt = System.nanoTime();
                            }
                            break;
                        default:
                            throw new CloseFrame(1002);
                    }
                    deadline = System.nanoTime() + PEER_TIMEOUT;
                }
            } catch (CloseFrame e) {
                bridge.disconnect(this);
                writeFrame(out, 8, new byte[]{(byte) (e.code >> 8), (byte) e.code});
            }
        }

        private void text(OutputStream out, byte[] data) throws IOException {
            String json = utf8(data).trim();
            Matcher ping = APP_PING.matcher(json);
            if (ping.matches()) {
                lastAppPing = System.nanoTime();
                writeFrame(out, 1, ("{\"pong\":" + ping.group(1) + "}").getBytes(StandardCharsets.UTF_8));
            } else if (RELEASE.matcher(json).matches()) {
                bridge.release(this);
            } else {
                dispatch(json);
            }
        }

        private void dispatch(String json) {
            if (!json.startsWith("{")) return;
            Matcher fields = INPUT_FIELD.matcher(json);
            Map<String, String> values = new HashMap<>();
            int pos = 1;
            while (fields.region(pos, json.length()).lookingAt()) {
                if (values.put(fields.group(1), fields.group(2)) != null) return;
                pos = fields.end();
                if ("}".equals(fields.group(3))) {
                    String command = values.get("cmd"), down = values.get("down");
                    if (pos != json.length() || !"1".equals(values.get("v")) ||
                            command == null || !command.startsWith("\"") ||
                            (!"true".equals(down) && !"false".equals(down))) return;
                    LanInputBridge.Command key = LanInputBridge.Command.fromWire(
                            command.substring(1, command.length() - 1));
                    if (key != null) bridge.input(this, key, "true".equals(down));
                    return;
                }
            }
        }
    }

    private static String readRequest(InputStream in) throws IOException {
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        int ending = 0;
        while (header.size() < MAX_HTTP) {
            int value = readByte(in);
            header.write(value);
            ending = (ending << 8) | value;
            if (ending == 0x0d0a0d0a) return header.toString("ISO-8859-1");
        }
        throw new IOException("HTTP headers too large");
    }

    private static boolean hasToken(String list, String token) {
        if (list == null) return false;
        for (String value : list.split(",")) if (token.equalsIgnoreCase(value.trim())) return true;
        return false;
    }

    // android.util.Base64 is Android-only; java.util.Base64 requires API 26.
    private static String acceptKey(String key) {
        byte[] digest;
        try {
            digest = MessageDigest.getInstance("SHA-1").digest(
                    (key + WS_GUID).getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
        StringBuilder result = new StringBuilder(28);
        int bits = 0, word = 0;
        for (byte value : digest) {
            word = (word << 8) | (value & 255);
            bits += 8;
            while (bits >= 6) {
                bits -= 6;
                result.append(BASE64.charAt((word >>> bits) & 63));
            }
        }
        if (bits != 0) result.append(BASE64.charAt((word << (6 - bits)) & 63));
        while (result.length() % 4 != 0) result.append('=');
        return result.toString();
    }

    private static final class Frame {
        final boolean fin;
        final int opcode;
        final byte[] data;

        Frame(boolean fin, int opcode, byte[] data) {
            this.fin = fin;
            this.opcode = opcode;
            this.data = data;
        }
    }

    private static final class CloseFrame extends IOException {
        final int code;
        CloseFrame(int code) { this.code = code; }
    }

    private static Frame readFrame(InputStream in, int first) throws IOException {
        int second = readByte(in);
        boolean fin = (first & 128) != 0;
        int opcode = first & 15;
        int length = second & 127;
        if ((first & 112) != 0 || (second & 128) == 0 ||
                (opcode >= 8 && (!fin || length > 125))) throw new CloseFrame(1002);
        if (length == 126) {
            length = (readByte(in) << 8) | readByte(in);
            if (length < 126) throw new CloseFrame(1002);
        } else if (length == 127) {
            long extended = 0;
            for (int i = 0; i < 8; i++) extended = (extended << 8) | readByte(in);
            throw new CloseFrame(extended < 65536 ? 1002 : 1009);
        }
        if (length > MAX_MESSAGE) throw new CloseFrame(1009);
        int[] mask = {readByte(in), readByte(in), readByte(in), readByte(in)};
        byte[] data = new byte[length];
        for (int i = 0; i < length; i++) data[i] = (byte) (readByte(in) ^ mask[i & 3]);
        return new Frame(fin, opcode, data);
    }

    private static void validateClose(byte[] data) throws CloseFrame {
        if (data.length == 0) return;
        if (data.length == 1) throw new CloseFrame(1002);
        int code = ((data[0] & 255) << 8) | (data[1] & 255);
        if (code < 1000 || code == 1004 || code == 1005 || code == 1006 ||
                (code >= 1015 && code < 3000) || code >= 5000) throw new CloseFrame(1002);
        utf8(java.util.Arrays.copyOfRange(data, 2, data.length));
    }

    private static String utf8(byte[] data) throws CloseFrame {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
        } catch (CharacterCodingException e) {
            throw new CloseFrame(1007);
        }
    }

    private static int readByte(InputStream in) throws IOException {
        int value = in.read();
        if (value == -1) throw new EOFException();
        return value;
    }

    private static void writeFrame(OutputStream out, int opcode, byte[] data) throws IOException {
        // All server control frames and application heartbeat replies are <=125 bytes.
        ByteArrayOutputStream frame = new ByteArrayOutputStream(2 + data.length);
        frame.write(128 | opcode);
        frame.write(data.length);
        frame.write(data);
        frame.writeTo(out);
        out.flush();
    }

    private static void respond(OutputStream out, String status, String headers) throws IOException {
        respond(out, status, headers, "text/plain; charset=utf-8", new byte[0]);
    }

    private static void respond(OutputStream out, String status, String headers,
                                String contentType, byte[] body) throws IOException {
        writeAscii(out, "HTTP/1.1 " + status + "\r\nConnection: close\r\nCache-Control: no-store\r\n" +
                "Content-Type: " + contentType + "\r\nContent-Length: " + body.length +
                "\r\n" + headers + "\r\n");
        out.write(body);
        out.flush();
    }

    private static void writeAscii(OutputStream out, String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.US_ASCII));
    }
}
