// SPDX-License-Identifier: GPL-3.0-or-later
package org.stk.controller;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class LanControllerServerTest {
    private static final String APPROVED_SHA = "f4b26e19c984327dbeb04f543e16f7b8cc80d91391acf7b160edf7440788dc5a";
    private static final String[] FIRST_KEYS = {"steer_left", "fire", "nitro", "drift", "rescue", "dpad_ok"};
    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();
    // Consume escapes and counted repetitions before inspecting individual delimiters.
    private static final Pattern REGEX_TOKEN = Pattern.compile(
            "\\\\.|\\{[0-9]+(?:,[0-9]*)?\\}|[\\[\\]\\{\\}]", Pattern.DOTALL);

    public static void main(String[] args) throws Exception {
        checkAndroidRegexBraces();
        Path raw = Paths.get(args[0], "android/src/main/res/raw");
        byte[] approved = Files.readAllBytes(raw.resolve("tv_controller.html"));
        byte[] enhanced = LanControllerServer.makePlayPage(approved,
                Files.readAllBytes(raw.resolve("tv_controller_transport.js")));
        String original = new String(approved, StandardCharsets.UTF_8);
        String play = new String(enhanced, StandardCharsets.UTF_8);
        check(withoutScript(original).equals(withoutScript(play)), "Visible HTML and CSS changed");
        for (String key : FIRST_KEYS) check(original.contains("\"" + key + "\"") ||
                original.contains("'" + key + "'"), "Missing approved control " + key);
        Listener listener = new Listener();
        if (args.length == 2 && args[1].equals("--in-memory")) {
            checkStreams(approved, enhanced, listener);
            return;
        }
        try (ServerSocket occupied = new ServerSocket(0, 1, LOOPBACK);
             LanControllerServer server = new LanControllerServer(LOOPBACK, occupied.getLocalPort(),
                     Math.min(65535, occupied.getLocalPort() + 10), approved, enhanced, listener)) {
            int port = server.port();
            check(port > occupied.getLocalPort(), "Port fallback");
            check(Arrays.equals(approved, http(port, "/", "200 OK")), "Approved response differs");
            check(sha(http(port, "/index.html", "200 OK")).equals(APPROVED_SHA), "Approved SHA differs");
            check(Arrays.equals(enhanced, http(port, "/play", "200 OK")), "Enhanced response differs");
            check(Arrays.equals(enhanced, http(port, "/play?lang=en", "200 OK")), "English QR hint");
            check(Arrays.equals(enhanced, http(port, "/play?lang=zh", "200 OK")), "Chinese QR hint");
            check(ascii(http(port, "/health", "200 OK")).contains("\"connections\":0"), "Health");
            check(http(port, "/missing", "404 Not Found").length == 0, "404 body");
            try (Socket otherOrigin = new Socket(LOOPBACK, port)) {
                otherOrigin.setSoTimeout(2500);
                sendUpgrade(otherOrigin, port, "http://example.com");
                check(readHead(otherOrigin.getInputStream()).startsWith("HTTP/1.1 403"), "Origin check");
            }
            try (Client first = new Client(port)) {
                check(ascii(http(port, "/health", "200 OK")).contains("\"connections\":1"), "Live health");
                first.frame(9, true, bytes("ping payload"));
                check(first.expect(10).equals("ping payload"), "Ping/Pong payload");
                first.text("{\"ping\":12345}");
                check(first.expect(1).equals("{\"pong\":12345}"), "Application heartbeat");
                first.frame(1, false, bytes("{\"cmd\":\"steer_left\","));
                first.frame(9, true, bytes("interleaved"));
                check(first.expect(10).equals("interleaved"), "Interleaved control frame");
                first.frame(0, true, bytes("\"down\":true,\"v\":1}"));
                listener.expect("steer_left+");
                first.key("steer_left", true); // Duplicate press.
                for (int i = 1; i < FIRST_KEYS.length; i++) {
                    first.key(FIRST_KEYS[i], true);
                    listener.expect(FIRST_KEYS[i] + "+");
                }
                first.text("{\"v\":1,\"cmd\":\"fire\",\"down\":false,\"down\":true}");
                try (Client second = new Client(port)) {
                    second.key("steer_left", true); // Shared hold must survive either peer disconnecting.
                    second.frame(9, true, bytes("barrier"));
                    second.expect(10);
                    first.reset();
                    listener.expectSet("fire-", "nitro-", "drift-", "rescue-", "dpad_ok-");
                    check(listener.events.poll(150, TimeUnit.MILLISECONDS) == null, "Duplicate or premature release");
                    second.frame(8, true, new byte[]{3, (byte) 232});
                    check(second.expectBytes(8).length == 2, "Close handshake");
                    listener.expect("steer_left-");
                }
            }
            try (Client remaining = new Client(port)) {
                for (LanInputBridge.Command command : LanInputBridge.Command.values()) {
                    String key = command.name().toLowerCase(Locale.ROOT);
                    remaining.key(key, true);
                    listener.expect(key + "+");
                    remaining.key(key, false);
                    listener.expect(key + "-");
                }
                remaining.key("accel", true);
                listener.expect("accel+");
                remaining.text("{\"release\":true}");
                listener.expect("accel-");
                remaining.key("brake", true);
                listener.expect("brake+");
                server.close();
                listener.expect("brake-");
            }
        }
        try (LanControllerServer server = new LanControllerServer(LOOPBACK, 0, 0, approved, enhanced, listener);
             Client malformed = new Client(server.port())) {
            malformed.key("nitro", true);
            listener.expect("nitro+");
            malformed.out.write(new byte[]{(byte) 0x81, 0}); // Client frames require masking.
            check(Arrays.equals(malformed.expectBytes(8), new byte[]{3, (byte) 234}), "Protocol close");
            listener.expect("nitro-");
        }
        try (LanControllerServer server = new LanControllerServer(LOOPBACK, 0, 0, approved, enhanced, listener);
             Client suspended = new Client(server.port())) {
            suspended.text("{\"ping\":123}");
            suspended.expect(1);
            suspended.key("steer_right", true);
            listener.expect("steer_right+");
            // Behave like a frozen page: the browser still answers wire pings but the JS stops.
            suspended.socket.setSoTimeout(10000);
            try {
                suspended.expect(1);
                throw new AssertionError("Application lease did not expire");
            } catch (EOFException expiry) {
                listener.expect("steer_right-");
            }
        }
        System.out.println("HTTP SHA, all 16 inputs, masked/fragmented WebSocket, heartbeat, concurrent holds and release passed");
    }

    private static void checkAndroidRegexBraces() throws IllegalAccessException {
        int checked = 0;
        for (Field field : LanControllerServer.class.getDeclaredFields()) {
            if (field.getType() != Pattern.class || !Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            String regex = ((Pattern) field.get(null)).pattern();
            Matcher tokens = REGEX_TOKEN.matcher(regex);
            int charClassDepth = 0;
            while (tokens.find()) {
                String token = tokens.group();
                char first = token.charAt(0);
                if (first == '[') {
                    charClassDepth++;
                } else if (first == ']') {
                    charClassDepth--;
                } else if (first == '{' || first == '}') {
                    check(first == '{' && token.length() > 1 && charClassDepth == 0,
                            field.getName() + ": unescaped literal brace at " + tokens.start() + " in " + regex);
                }
            }
            checked++;
        }
        check(checked > 0, "No static server patterns checked");
    }

    private static void checkStreams(byte[] approved, byte[] enhanced, Listener listener) throws Exception {
        try (MemoryListener wire = new MemoryListener();
             LanControllerServer server = new LanControllerServer(wire, approved, enhanced, listener)) {
            int port = server.port();
            check(sha(http(wire.dial(), port, "/", "200 OK")).equals(APPROVED_SHA), "Approved SHA differs");
            check(Arrays.equals(enhanced, http(wire.dial(), port, "/play", "200 OK")), "Enhanced body");
            check(Arrays.equals(enhanced, http(wire.dial(), port, "/play?lang=en", "200 OK")), "English QR hint");
            check(Arrays.equals(enhanced, http(wire.dial(), port, "/play?lang=zh", "200 OK")), "Chinese QR hint");
            try (Client first = new Client(wire.dial(), port);
                 Client second = new Client(wire.dial(), port)) {
                check(first.initialMode.equals("menu") && second.initialMode.equals("menu"),
                        "Every new phone gets a mode");
                broadcastMode(server, true, "race", first, second);
                try (Client late = new Client(wire.dial(), port)) {
                    check(late.initialMode.equals("race"), "New phone receives cached race mode");
                    broadcastMode(server, false, "menu", first, second, late);
                }
                first.frame(1, false, bytes("{\"v\":1,"));
                first.frame(9, true, bytes("ping payload"));
                check(first.expect(10).equals("ping payload"), "Interleaved ping/pong");
                first.frame(0, true, bytes("\"cmd\":\"steer_left\",\"down\":true}"));
                listener.expect("steer_left+");
                for (int i = 1; i < FIRST_KEYS.length; i++) {
                    first.key(FIRST_KEYS[i], true);
                    listener.expect(FIRST_KEYS[i] + "+");
                }
                second.key("steer_left", true);
                second.text("{\"ping\":123}");
                check(second.expect(1).equals("{\"pong\":123}"), "Application heartbeat");
                first.key("accel", true);
                listener.expect("accel+");
                first.close(); // In-memory transport EOF without a WebSocket Close frame.
                listener.expectSet("fire-", "nitro-", "drift-", "rescue-", "dpad_ok-", "accel-");
                second.text("{\"release\":true}");
                listener.expect("steer_left-");
                for (LanInputBridge.Command command : LanInputBridge.Command.values()) {
                    String key = command.name().toLowerCase(Locale.ROOT);
                    second.key(key, true);
                    listener.expect(key + "+");
                    second.key(key, false);
                    listener.expect(key + "-");
                }
                second.key("accel", true);
                listener.expect("accel+");
                second.out.write(new byte[]{(byte) 0x81, 0});
                check(Arrays.equals(second.expectBytes(8), new byte[]{3, (byte) 234}), "Mask required");
                listener.expect("accel-");
            }
            try (Client paused = new Client(wire.dial(), port)) {
                paused.key("brake", true);
                listener.expect("brake+");
                server.close();
                listener.expect("brake-");
            }
        }
        try (MemoryListener wire = new MemoryListener();
             LanControllerServer server = new LanControllerServer(wire, approved, enhanced, listener);
             Client suspended = new Client(wire.dial(), server.port())) {
            suspended.text("{\"ping\":123}");
            suspended.expect(1);
            suspended.key("nitro", true);
            listener.expect("nitro+");
            long expiry = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            boolean terminated = false;
            while (System.nanoTime() < expiry) {
                try {
                    // Maintain wire activity while allowing the JS lease to expire.
                    suspended.frame(9, true, bytes("still on the wire"));
                    suspended.expect(10);
                } catch (IOException closed) {
                    terminated = true;
                    break;
                }
                Thread.sleep(200);
            }
            check(terminated, "Frozen JavaScript lease did not expire");
            listener.expect("nitro-");
        }
        System.out.println("HTTP SHA and WebSocket protocol, 16 key edges and disconnect release passed over in-memory streams");
    }

    private static void broadcastMode(LanControllerServer server, boolean racing, String mode,
                                      Client... clients) throws IOException {
        server.setRacing(racing);
        for (Client client : clients) {
            // Paired Java pipes do not implement SO_TIMEOUT. Wake the reader.
            client.frame(9, true, bytes("mode"));
        }
        for (Client client : clients) {
            boolean state = false, pong = false;
            for (int i = 0; i < 2; i++) {
                WireFrame frame = client.nextFrame();
                state |= frame.opcode == 1 && ascii(frame.body).equals(stateJson(mode));
                pong |= frame.opcode == 10 && ascii(frame.body).equals("mode");
            }
            check(state && pong, "State broadcast to each peer");
        }
    }

    private static String stateJson(String mode) {
        return "{\"type\":\"state\",\"mode\":\"" + mode + "\"}";
    }

    private static final class WireFrame {
        final int opcode;
        final byte[] body;
        WireFrame(int opcode, byte[] body) { this.opcode = opcode; this.body = body; }
    }

    /** Allows the protocol suite to run in a sandbox where TCP bind is unavailable. */
    private static final class MemoryListener extends ServerSocket {
        private final BlockingQueue<MemorySocket> pending = new LinkedBlockingQueue<>();
        private volatile boolean closed;

        MemoryListener() throws IOException {}

        Socket dial() throws IOException {
            PipedInputStream clientInput = new PipedInputStream(65536);
            PipedInputStream serverInput = new PipedInputStream(65536);
            MemorySocket client = new MemorySocket(clientInput, new PipedOutputStream(serverInput));
            pending.add(new MemorySocket(serverInput, new PipedOutputStream(clientInput)));
            return client;
        }

        @Override public Socket accept() throws IOException {
            if (closed) throw new SocketException("Closed");
            try {
                MemorySocket accepted = pending.poll(150, TimeUnit.MILLISECONDS);
                if (accepted == null) throw new SocketTimeoutException();
                return accepted;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new SocketException("Interrupted");
            }
        }

        @Override public InetAddress getInetAddress() { return LOOPBACK; }
        @Override public int getLocalPort() { return 8765; }
        @Override public void close() { closed = true; }
    }

    private static final class MemorySocket extends Socket {
        private final InputStream in;
        private final OutputStream out;
        private boolean closed;

        MemorySocket(InputStream in, OutputStream out) {
            this.in = in;
            this.out = out;
        }

        @Override public InputStream getInputStream() { return in; }
        @Override public OutputStream getOutputStream() { return out; }
        @Override public void setSoTimeout(int timeout) {}
        @Override public void setTcpNoDelay(boolean enabled) {}
        @Override public synchronized boolean isClosed() { return closed; }

        @Override public synchronized void close() throws IOException {
            if (closed) return;
            closed = true;
            out.close();
            in.close();
        }
    }

    private static String withoutScript(String content) {
        int start = content.indexOf("<script>") + "<script>".length();
        return content.substring(0, start) + content.substring(content.indexOf("</script>", start));
    }

    private static byte[] http(int port, String path, String status) throws IOException {
        return http(new Socket(LOOPBACK, port), port, path, status);
    }

    private static byte[] http(Socket connection, int port, String path, String status) throws IOException {
        try (Socket socket = connection) {
            socket.setSoTimeout(2500);
            socket.getOutputStream().write(bytes("GET " + path + " HTTP/1.1\r\nHost: " + host(port) + "\r\n\r\n"));
            socket.getOutputStream().flush();
            InputStream in = socket.getInputStream();
            String head = readHead(in);
            check(head.startsWith("HTTP/1.1 " + status) && head.contains("Cache-Control: no-store"), head);
            if (path.equals("/") || path.equals("/index.html") || path.equals("/play")) {
                check(head.contains("Content-Type: text/html; charset=utf-8"), "HTML content type");
            }
            return in.readAllBytes();
        }
    }

    private static void sendUpgrade(Socket socket, int port, String origin) throws IOException {
        socket.getOutputStream().write(bytes("GET /ws HTTP/1.1\r\nHost: " + host(port) + "\r\n" +
                "Upgrade: websocket\r\nConnection: keep-alive, Upgrade\r\nSec-WebSocket-Version: 13\r\n" +
                "Origin: " + origin + "\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n"));
        socket.getOutputStream().flush();
    }

    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int tail = 0;
        while (tail != 0x0d0a0d0a) {
            int next = read(in);
            head.write(next);
            tail = (tail << 8) | next;
        }
        return ascii(head.toByteArray());
    }

    private static final class Client implements AutoCloseable {
        final Socket socket;
        final InputStream in;
        final OutputStream out;
        final String initialMode;

        Client(int port) throws IOException {
            this(new Socket(LOOPBACK, port), port);
        }

        Client(Socket socket, int port) throws IOException {
            this.socket = socket;
            socket.setSoTimeout(2500);
            socket.setTcpNoDelay(true);
            in = socket.getInputStream();
            out = socket.getOutputStream();
            sendUpgrade(socket, port, "http://" + host(port));
            String response = readHead(in);
            check(response.startsWith("HTTP/1.1 101") &&
                    response.contains("Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo="),
                    "RFC 6455 handshake: " + response);
            String state = expect(1);
            check(state.equals(stateJson("menu")) || state.equals(stateJson("race")), "Initial mode frame");
            initialMode = state.equals(stateJson("race")) ? "race" : "menu";
        }

        void key(String cmd, boolean down) throws IOException {
            text("{\"v\":1,\"cmd\":\"" + cmd + "\",\"down\":" + down + "}");
        }

        void text(String message) throws IOException { frame(1, true, bytes(message)); }

        void frame(int opcode, boolean fin, byte[] data) throws IOException {
            byte[] frame = new byte[data.length + 6];
            byte[] mask = {17, 35, 66, 23};
            frame[0] = (byte) ((fin ? 128 : 0) | opcode);
            frame[1] = (byte) (128 | data.length);
            System.arraycopy(mask, 0, frame, 2, 4);
            for (int i = 0; i < data.length; i++) frame[i + 6] = (byte) (data[i] ^ mask[i % 4]);
            out.write(frame);
            out.flush();
        }

        String expect(int opcode) throws IOException { return ascii(expectBytes(opcode)); }

        byte[] expectBytes(int opcode) throws IOException {
            WireFrame frame = nextFrame();
            check(frame.opcode == opcode, "Unexpected opcode " + frame.opcode);
            return frame.body;
        }

        WireFrame nextFrame() throws IOException {
            while (true) {
                int header = read(in);
                int length = read(in);
                check((header & 0xf0) == 128 && length <= 125, "Unmasked final server frame");
                byte[] data = in.readNBytes(length);
                check(data.length == length, "Truncated server frame");
                if ((header & 15) == 9) {
                    frame(10, true, data);
                } else {
                    return new WireFrame(header & 15, data);
                }
            }
        }

        void reset() throws IOException {
            socket.setSoLinger(true, 0);
            close();
        }

        @Override public void close() throws IOException { socket.close(); }
    }

    private static final class Listener implements LanInputBridge.Listener {
        final BlockingQueue<String> events = new LinkedBlockingQueue<>();

        @Override public void onInput(LanInputBridge.Command command, boolean down) {
            events.add(command.name().toLowerCase(Locale.ROOT) + (down ? "+" : "-"));
        }

        @Override public void onConnectionsChanged(int count) {}

        void expect(String expected) throws InterruptedException {
            String actual = events.poll(2500, TimeUnit.MILLISECONDS);
            check(expected.equals(actual), "Expected " + expected + ", received " + actual);
        }

        void expectSet(String... expected) throws InterruptedException {
            Set<String> actual = new HashSet<>();
            for (String ignored : expected) actual.add(events.poll(2500, TimeUnit.MILLISECONDS));
            check(actual.equals(new HashSet<>(Arrays.asList(expected))), "Disconnect release " + actual);
        }
    }

    private static int read(InputStream in) throws IOException {
        int next = in.read();
        if (next == -1) throw new EOFException();
        return next;
    }

    private static String sha(byte[] bytes) throws Exception {
        StringBuilder result = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(bytes)) result.append(String.format("%02x", value));
        return result.toString();
    }

    private static String host(int port) { return LOOPBACK.getHostAddress() + ":" + port; }
    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.US_ASCII); }
    private static String ascii(byte[] value) { return new String(value, StandardCharsets.US_ASCII); }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
