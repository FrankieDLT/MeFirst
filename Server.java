import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** MeFirst: serves the page and keeps the shared round state in memory. Run with: java Server.java [port] */
public class Server {
    static final String ADMIN_CODE = "55551";
    static final long COUNTDOWN_MS = 10_000;
    static final long AUTO_RESET_MS = 60_000;
    static final long HEARTBEAT_MS = 5_000;
    static final Path PUBLIC = Path.of("public").toAbsolutePath().normalize();

    /** One open page. Messages are queued so that a slow phone never blocks the others. */
    static final class Client {
        final BlockingQueue<String> outbox = new LinkedBlockingQueue<>();
    }

    // All fields below are guarded by the Server.class lock.
    static final Map<String, Client> clients = new HashMap<>();
    static final Set<String> pressed = new HashSet<>();
    static String adminId;
    static String winnerId;
    static String phase = "idle"; // idle | counting | locked
    static long countdownEndsAt;
    static long resetAt;
    static int round;
    static ScheduledFuture<?> timer;
    static final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

    public static void main(String[] args) throws IOException {
        // Hosting services such as Render pass the port in the PORT environment variable.
        int port = Integer.parseInt(args.length > 0 ? args[0] : System.getenv().getOrDefault("PORT", "8080"));
        if (!Files.isDirectory(PUBLIC)) {
            System.err.println("Folder not found: " + PUBLIC + " (run from the project folder)");
            System.exit(1);
        }
        HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/events", Server::events);
        server.createContext("/press", ex -> post(ex, Server::press));
        server.createContext("/admin", ex -> post(ex, Server::enterAdmin));
        server.createContext("/admin/exit", ex -> post(ex, Server::exitAdmin));
        server.createContext("/reset", ex -> post(ex, Server::adminReset));
        server.createContext("/leave", ex -> post(ex, Server::leave));
        server.createContext("/", Server::staticFile);
        server.start();
        System.out.println("MeFirst running on http://localhost:" + port);
    }

    // ---- actions: each returns an HTTP status ----

    interface Action {
        int run(String id, String body);
    }

    static synchronized int press(String id, String body) {
        if (!clients.containsKey(id) || id.equals(adminId) || phase.equals("locked")) return 409;
        if (!pressed.add(id)) return 204;
        if (phase.equals("idle")) {
            winnerId = id;
            phase = "counting";
            countdownEndsAt = System.currentTimeMillis() + COUNTDOWN_MS;
            int current = round;
            timer = scheduler.schedule(() -> lockRound(current), COUNTDOWN_MS, TimeUnit.MILLISECONDS);
        }
        broadcast();
        return 204;
    }

    static synchronized int enterAdmin(String id, String code) {
        if (!ADMIN_CODE.equals(code)) return 403;
        if (!clients.containsKey(id)) return 409;
        // Only one admin may exist: the newest one wins, the previous one is booted.
        if (adminId != null && !adminId.equals(id)) {
            Client previous = clients.get(adminId);
            if (previous != null) previous.outbox.add("event: kicked\ndata: {}\n\n");
        }
        adminId = id;
        broadcast();
        return 204;
    }

    static synchronized int exitAdmin(String id, String body) {
        if (id.equals(adminId)) {
            adminId = null;
            broadcast();
        }
        return 204;
    }

    static synchronized int adminReset(String id, String code) {
        if (!ADMIN_CODE.equals(code) || !id.equals(adminId)) return 403;
        resetRound();
        return 204;
    }

    static synchronized int leave(String id, String body) {
        Client client = clients.get(id);
        if (client != null) disconnect(id, client);
        return 204;
    }

    // ---- round state ----

    static synchronized void lockRound(int expectedRound) {
        if (expectedRound != round) return; // the admin reset while this timer was firing
        phase = "locked";
        resetAt = System.currentTimeMillis() + AUTO_RESET_MS;
        timer = scheduler.schedule(() -> autoReset(expectedRound), AUTO_RESET_MS, TimeUnit.MILLISECONDS);
        broadcast();
    }

    static synchronized void autoReset(int expectedRound) {
        if (expectedRound == round) resetRound();
    }

    static synchronized void resetRound() {
        if (timer != null) timer.cancel(false);
        round++;
        pressed.clear();
        winnerId = null;
        phase = "idle";
        countdownEndsAt = 0;
        resetAt = 0;
        broadcast();
    }

    static synchronized void connect(String id, Client client) {
        clients.put(id, client);
        broadcast();
    }

    static synchronized void disconnect(String id, Client client) {
        if (!clients.remove(id, client)) return; // already gone or replaced by a reconnect
        if (id.equals(adminId)) adminId = null;
        client.outbox.add(""); // wakes the stream thread so it can finish
        broadcast();
    }

    static synchronized void broadcast() {
        int players = clients.size() - (adminId != null && clients.containsKey(adminId) ? 1 : 0);
        long pressedPlayers = pressed.stream().filter(clients::containsKey).count();
        long now = System.currentTimeMillis();
        clients.forEach((id, client) -> client.outbox.add("data: {"
                + "\"players\":" + players
                + ",\"pressed\":" + pressedPlayers
                + ",\"phase\":\"" + phase + "\""
                + ",\"hasWinner\":" + (winnerId != null)
                + ",\"youWon\":" + id.equals(winnerId)
                + ",\"youPressed\":" + pressed.contains(id)
                + ",\"admin\":" + id.equals(adminId)
                + ",\"round\":" + round
                + ",\"countdownEndsAt\":" + countdownEndsAt
                + ",\"resetAt\":" + resetAt
                + ",\"serverNow\":" + now
                + "}\n\n"));
    }

    // ---- HTTP ----

    static void events(HttpExchange ex) throws IOException {
        String id = clientId(ex);
        if (id == null) {
            send(ex, 400);
            return;
        }
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no"); // stops proxies from holding back events
        ex.sendResponseHeaders(200, 0);
        Client client = new Client();
        try (OutputStream out = ex.getResponseBody()) {
            connect(id, client);
            while (true) {
                String message = client.outbox.poll(HEARTBEAT_MS, TimeUnit.MILLISECONDS);
                if (message != null && message.isEmpty()) break;
                // The heartbeat makes a write fail when a phone has silently disappeared.
                out.write((message == null ? ": ping\n\n" : message).getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        } catch (IOException | InterruptedException gone) {
            // Normal when a page is closed.
        } finally {
            disconnect(id, client);
            ex.close();
        }
    }

    static void post(HttpExchange ex, Action action) throws IOException {
        String id = clientId(ex);
        if (!ex.getRequestMethod().equals("POST") || id == null
                || !ex.getRequestURI().getPath().equals(ex.getHttpContext().getPath())) {
            send(ex, 400);
            return;
        }
        String body = new String(ex.getRequestBody().readNBytes(32), StandardCharsets.UTF_8).trim();
        send(ex, action.run(id, body));
    }

    static String clientId(HttpExchange ex) {
        String query = ex.getRequestURI().getQuery();
        return query != null && query.matches("id=[a-z0-9]{8,40}") ? query.substring(3) : null;
    }

    static void send(HttpExchange ex, int status) throws IOException {
        ex.sendResponseHeaders(status, -1);
        ex.close();
    }

    static void staticFile(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String name = path.equals("/") ? "index.html" : path.substring(1);
        String type = name.endsWith(".html") ? "text/html"
                : name.endsWith(".css") ? "text/css"
                : name.endsWith(".js") ? "text/javascript"
                : null;
        // Only plain file names directly inside public/ are served.
        if (type == null || !name.matches("[a-zA-Z0-9_-]+\\.[a-z]+") || !Files.isRegularFile(PUBLIC.resolve(name))) {
            send(ex, 404);
            return;
        }
        byte[] bytes = Files.readAllBytes(PUBLIC.resolve(name));
        ex.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
