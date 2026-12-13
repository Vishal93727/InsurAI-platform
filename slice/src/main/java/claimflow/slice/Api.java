package claimflow.slice;

import com.insurai.platform.core.identity.domain.AppRole;
import claimflow.slice.Model.Doc;
import claimflow.slice.Model.User;
import com.insurai.platform.core.ai.domain.MiniJson;
import com.insurai.platform.core.shared.domain.DomainRuleException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

/** The HTTP surface of the slice: JSON in, JSON out, a bearer token on every call but register, login and health. */
final class Api {
    static {
        // Without this the JDK server may hold back the first segment of a reply and wait ~40 ms for an acknowledgement.
        System.setProperty("sun.net.httpserver.nodelay", "true");
    }


    static final int MAX_BODY = 6 * 1024 * 1024;
    private static final String CSP = "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' blob: data:;"
            + " frame-src 'self' blob:; object-src 'self' blob:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'";

    private final Service svc;
    private final Assistant assistant;
    private final Path webRoot;
    private HttpServer server;

    Api(Service svc, Path webRoot) {
        this.svc = svc;
        this.assistant = new Assistant(svc);
        this.webRoot = webRoot == null ? null : webRoot.toAbsolutePath().normalize();
    }

    int start(int port, String host) throws IOException {
        server = HttpServer.create(new InetSocketAddress(host, port), 128);
        server.createContext("/", this::handle);
        server.setExecutor(Executors.newFixedThreadPool(16));
        server.start();
        return server.getAddress().getPort();
    }

    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    // ----------------------------------------------------------------------------------------- dispatch

    private void handle(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath();
            if (path.startsWith("/api/")) {
                api(ex, path);
            } else {
                staticFile(ex, path);
            }
        } catch (ApiException e) {
            sendJson(ex, e.status, Json.of("error", Json.of("code", e.code, "message", e.getMessage())));
        } catch (MiniJson.JsonException e) {
            sendJson(ex, 400, Json.of("error", Json.of("code", "bad-json", "message", "the request body is not valid JSON")));
        } catch (DomainRuleException | IllegalStateException e) {
            sendJson(ex, 409, Json.of("error", Json.of("code", "not-allowed", "message", e.getMessage())));
        } catch (RuntimeException e) {
            e.printStackTrace();
            sendJson(ex, 500, Json.of("error", Json.of("code", "server-error", "message", "something went wrong on our side")));
        } finally {
            ex.close();
        }
    }

    private void api(HttpExchange ex, String path) throws IOException {
        String method = ex.getRequestMethod();
        String[] p = path.substring(5).split("/");
        if (p.length == 1 && p[0].equals("health") && method.equals("GET")) {
            sendJson(ex, 200, Json.of("status", "ok"));
            return;
        }
        if (p.length == 2 && p[0].equals("auth") && method.equals("POST")) {
            if (p[1].equals("register")) {
                Map<String, Object> b = body(ex);
                User u = svc.register(str(b, "email"), str(b, "password"), str(b, "name"));
                sendJson(ex, 201, Json.of("token", svc.login(u.email, str(b, "password")), "user", svc.userView(u)));
                return;
            }
            if (p[1].equals("activate")) {
                Map<String, Object> b = body(ex);
                User u = svc.activate(str(b, "email"), str(b, "code"), str(b, "password"));
                sendJson(ex, 201, Json.of("token", svc.login(u.email, str(b, "password")), "user", svc.userView(u)));
                return;
            }
            if (p[1].equals("login")) {
                Map<String, Object> b = body(ex);
                String token = svc.login(str(b, "email"), str(b, "password"));
                sendJson(ex, 200, Json.of("token", token, "user", svc.userView(svc.authenticate(token))));
                return;
            }
        }
        String token = bearer(ex);
        User u = svc.authenticate(token);
        if (u == null) {
            throw ApiException.unauthorized("sign in to continue");
        }
        String root = p[0];
        switch (root) {
            case "auth" -> {
                if (p.length == 2 && p[1].equals("logout") && method.equals("POST")) {
                    svc.logout(token);
                    sendJson(ex, 200, Json.of("ok", true));
                    return;
                }
            }
            case "hospital" -> {
                if (p.length >= 2 && p[1].equals("preauth")) {
                    if (p.length == 2 && method.equals("POST")) {
                        Map<String, Object> b = body(ex);
                        sendJson(ex, 201, svc.requestPreauth(u, str(b, "policyNumber"), str(b, "patientName"), str(b, "procedure"), str(b, "estimateRupees"), str(b, "admissionDate")));
                        return;
                    }
                    if (p.length == 2 && method.equals("GET")) {
                        sendJson(ex, 200, svc.deskRequests(u));
                        return;
                    }
                    if (p.length == 3 && method.equals("GET")) {
                        sendJson(ex, 200, svc.deskRequest(u, uuid(p[2], "request")));
                        return;
                    }
                    if (p.length == 4 && p[3].equals("reply") && method.equals("POST")) {
                        sendJson(ex, 200, svc.deskReply(u, uuid(p[2], "request"), str(body(ex), "answer")));
                        return;
                    }
                    if (p.length == 4 && p[3].equals("discharge") && method.equals("POST")) {
                        sendJson(ex, 200, svc.deskDischarge(u, uuid(p[2], "request"), str(body(ex), "finalBillRupees")));
                        return;
                    }
                }
            }
            case "preauth" -> {
                if (p.length == 1 && method.equals("GET")) {
                    sendJson(ex, 200, svc.preauthQueue(u));
                    return;
                }
                if (p.length == 2 && method.equals("GET")) {
                    sendJson(ex, 200, svc.preauthFor(u, uuid(p[1], "request")));
                    return;
                }
                if (p.length == 3 && method.equals("POST")) {
                    svc.preauthQueue(u); // officers and administrators only, before the body is read
                    Map<String, Object> b = body(ex);
                    UUID id = uuid(p[1], "request");
                    switch (p[2]) {
                        case "query" -> {
                            sendJson(ex, 200, svc.preauthAsk(u, id, str(b, "message")));
                            return;
                        }
                        case "approve" -> {
                            sendJson(ex, 200, svc.preauthApprove(u, id, str(b, "amountRupees"), str(b, "remarks")));
                            return;
                        }
                        case "deny" -> {
                            sendJson(ex, 200, svc.preauthDeny(u, id, str(b, "clause"), str(b, "remarks")));
                            return;
                        }
                        case "final" -> {
                            sendJson(ex, 200, svc.preauthFinal(u, id, str(b, "payableRupees"), str(b, "remarks")));
                            return;
                        }
                        default -> {
                        }
                    }
                }
            }
            case "mypreauth" -> {
                if (method.equals("GET")) {
                    sendJson(ex, 200, svc.myPreauths(u));
                    return;
                }
            }
            case "hr" -> {
                if (p.length == 2 && p[1].equals("overview") && method.equals("GET")) {
                    sendJson(ex, 200, svc.hrOverview(u));
                    return;
                }
                if (p.length == 2 && p[1].equals("members") && method.equals("GET")) {
                    sendJson(ex, 200, svc.memberList(u));
                    return;
                }
                if (p.length == 2 && p[1].equals("members") && method.equals("POST")) {
                    svc.requireHrAccess(u);
                    sendJson(ex, 200, svc.importMembers(u, new String(rawBody(ex), java.nio.charset.StandardCharsets.UTF_8)));
                    return;
                }
            }
            case "me" -> {
                if (p.length == 1 && method.equals("GET")) {
                    sendJson(ex, 200, svc.userView(u));
                    return;
                }
                if (p.length == 2 && p[1].equals("preferences") && method.equals("PUT")) {
                    Map<String, Object> b = body(ex);
                    Object ch = b.get("channels");
                    List<String> chosen = new java.util.ArrayList<>();
                    if (ch instanceof List<?> l) {
                        for (Object o : l) {
                            chosen.add(String.valueOf(o));
                        }
                    }
                    sendJson(ex, 200, svc.setPreferences(u, chosen, str(b, "phone"), Boolean.TRUE.equals(b.get("consent"))));
                    return;
                }
            }
            case "notifications" -> {
                if (p.length == 1 && method.equals("GET")) {
                    sendJson(ex, 200, Json.of("items", svc.notificationsFor(u)));
                    return;
                }
                if (p.length == 2 && p[1].equals("read") && method.equals("POST")) {
                    svc.markNotificationsRead(u);
                    sendJson(ex, 200, Json.of("ok", true));
                    return;
                }
            }
            case "chat" -> {
                if (u.role == AppRole.POLICYHOLDER && u.hospitalDesk != null) {
                    throw ApiException.forbidden("the assistant is for policy members");
                }
                if (p.length == 1 && method.equals("POST")) {
                    Map<String, Object> b = body(ex);
                    String event = str(b, "event");
                    List<Assistant.Msg> out = "open".equals(event) ? assistant.open(u)
                            : "poll".equals(event) ? assistant.poll(u) : assistant.message(u, str(b, "message"));
                    sendJson(ex, 200, chatJson(u, out));
                    return;
                }
                if (p.length == 2 && p[1].equals("upload") && method.equals("POST")) {
                    List<Assistant.Msg> out = assistant.attach(u, header(ex, "X-File-Name"), header(ex, "Content-Type"), rawBody(ex));
                    sendJson(ex, 200, chatJson(u, out));
                    return;
                }
            }
            case "dashboard" -> {
                if (method.equals("GET")) {
                    sendJson(ex, 200, svc.dashboard(u));
                    return;
                }
            }
            case "queue" -> {
                if (method.equals("GET")) {
                    sendJson(ex, 200, svc.queue(u, query(ex, "scope")));
                    return;
                }
            }
            case "admin" -> {
                if (admin(ex, u, p, method)) {
                    return;
                }
            }
            case "claims" -> {
                if (claims(ex, u, p, method)) {
                    return;
                }
            }
            default -> {
            }
        }
        throw ApiException.notFound("that endpoint");
    }

    private Object chatJson(User u, List<Assistant.Msg> msgs) {
        List<Object> out = new java.util.ArrayList<>();
        for (Assistant.Msg m : msgs) {
            List<Object> buttons = new java.util.ArrayList<>();
            for (Assistant.Button b : m.buttons()) {
                buttons.add(Json.of("label", b.label(), "send", b.send()));
            }
            out.add(Json.of("text", m.text(), "buttons", buttons, "upload", m.upload()));
        }
        return Json.of("messages", out, "claimId", assistant.claimId(u));
    }

    private boolean claims(HttpExchange ex, User u, String[] p, String method) throws IOException {
        if (p.length == 1) {
            if (method.equals("GET")) {
                sendJson(ex, 200, Json.of("items", svc.myClaims(u)));
                return true;
            }
            if (method.equals("POST")) {
                Map<String, Object> b = body(ex);
                sendJson(ex, 201, svc.createClaim(u, str(b, "hospital"), str(b, "treatmentDate"), str(b, "claimedRupees"),
                        str(b, "description")));
                return true;
            }
            return false;
        }
        UUID id = uuid(p[1], "claim");
        if (p.length == 2 && method.equals("GET")) {
            sendJson(ex, 200, svc.claimFor(u, id));
            return true;
        }
        if (p.length == 3 && p[2].equals("documents") && method.equals("POST")) {
            String name = header(ex, "X-File-Name");
            String type = header(ex, "Content-Type");
            sendJson(ex, 201, svc.upload(u, id, name, type, rawBody(ex)));
            return true;
        }
        if (p.length == 4 && p[2].equals("documents") && method.equals("GET")) {
            Doc d = svc.documentFor(u, id, uuid(p[3], "document"));
            String ct = d.contentType.equals("text/plain") ? "text/plain; charset=utf-8" : d.contentType;
            Map<String, String> h = new LinkedHashMap<>();
            h.put("Content-Type", ct);
            h.put("Content-Disposition", "inline; filename=\"" + d.fileName.replace("\"", "") + "\"");
            h.put("Content-Security-Policy", "sandbox");
            send(ex, 200, d.bytes, h);
            return true;
        }
        if (p.length != 3 || !method.equals("POST")) {
            if (p.length == 3 && p[2].equals("checklist") && method.equals("GET")) {
                sendJson(ex, 200, svc.checklistFor(u, id));
                return true;
            }
            return false;
        }
        Map<String, Object> b = body(ex);
        Object out;
        switch (p[2]) {
            case "submit" -> out = svc.submit(u, id);
            case "info" -> out = svc.provideInfo(u, id, str(b, "answer"));
            case "verify" -> {
                svc.requireOfficer(u);
                Object f = b.get("fields");
                if (!(f instanceof Map<?, ?>)) {
                    throw ApiException.badRequest("invalid-fields", "send the corrected values as fields");
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> fields = (Map<String, Object>) f;
                out = svc.verifyExtraction(u, id, uuid(str(b, "docId"), "document"), fields);
            }
            case "request-info" -> out = svc.requestInfo(u, id, str(b, "message"));
            case "notes" -> out = svc.addNote(u, id, str(b, "text"));
            case "clear" -> out = svc.clearInvestigation(u, id, str(b, "note"));
            case "require-action" -> out = svc.requireAction(u, id, str(b, "note"));
            case "assess" -> out = svc.assess(u, id, str(b, "amount"));
            case "approve" -> out = svc.approve(u, id, str(b, "remarks"));
            case "reject" -> out = svc.reject(u, id, str(b, "clause"), str(b, "remarks"));
            case "settle" -> out = svc.settle(u, id);
            default -> {
                return false;
            }
        }
        sendJson(ex, 200, out);
        return true;
    }

    private boolean admin(HttpExchange ex, User u, String[] p, String method) throws IOException {
        if (p.length == 2 && p[1].equals("outbox") && method.equals("GET")) {
            sendJson(ex, 200, svc.outboxView(u));
            return true;
        }
        if (p.length == 3 && p[1].equals("outbox") && p[2].equals("retry") && method.equals("POST")) {
            svc.outboxView(u); // administrators only
            sendJson(ex, 200, Json.of("tried", svc.retryOutbox()));
            return true;
        }
        if (p.length == 2 && p[1].equals("rules") && method.equals("GET")) {
            sendJson(ex, 200, svc.rules(u));
            return true;
        }
        if (p.length == 3 && p[1].equals("rules") && method.equals("PUT")) {
            Map<String, Object> b = body(ex);
            Integer weight = null;
            if (b.get("weight") != null) {
                if (!(b.get("weight") instanceof BigDecimal w)) {
                    throw ApiException.badRequest("invalid-rule", "weight must be a number from 0 to 100");
                }
                weight = w.intValue();
            }
            Boolean enabled = b.get("enabled") instanceof Boolean e ? e : null;
            Map<String, String> params = null;
            if (b.get("params") instanceof Map<?, ?> m) {
                params = new LinkedHashMap<>();
                for (Map.Entry<?, ?> en : m.entrySet()) {
                    params.put(String.valueOf(en.getKey()), String.valueOf(en.getValue()));
                }
            }
            sendJson(ex, 200, svc.updateRule(u, p[2], weight, enabled, params));
            return true;
        }
        if (p.length == 2 && p[1].equals("straight-through") && method.equals("POST")) {
            Map<String, Object> b = body(ex);
            sendJson(ex, 200, svc.setStraightThrough(u, Boolean.TRUE.equals(b.get("enabled"))));
            return true;
        }
        if (p.length == 2 && p[1].equals("users") && method.equals("GET")) {
            sendJson(ex, 200, Json.of("items", svc.userList(u)));
            return true;
        }
        if (p.length == 2 && p[1].equals("audit") && method.equals("GET")) {
            String limit = query(ex, "limit");
            int n = 100;
            try {
                n = limit == null ? 100 : Integer.parseInt(limit);
            } catch (NumberFormatException e) {
                throw ApiException.badRequest("invalid-limit", "limit must be a number");
            }
            sendJson(ex, 200, svc.auditLog(u, query(ex, "claim"), n));
            return true;
        }
        return false;
    }

    // -------------------------------------------------------------------------------------------- helpers

    private static UUID uuid(String raw, String what) {
        try {
            return UUID.fromString(raw == null ? "" : raw);
        } catch (IllegalArgumentException e) {
            throw ApiException.notFound(what);
        }
    }

    private static String bearer(HttpExchange ex) {
        String h = ex.getRequestHeaders().getFirst("Authorization");
        return h != null && h.regionMatches(true, 0, "Bearer ", 0, 7) ? h.substring(7).strip() : null;
    }

    private static String header(HttpExchange ex, String name) {
        return ex.getRequestHeaders().getFirst(name);
    }

    private static String query(HttpExchange ex, String key) {
        String q = ex.getRequestURI().getRawQuery();
        if (q == null) {
            return null;
        }
        for (String kv : q.split("&")) {
            int eq = kv.indexOf('=');
            String k = eq < 0 ? kv : kv.substring(0, eq);
            if (k.equals(key)) {
                return eq < 0 ? "" : java.net.URLDecoder.decode(kv.substring(eq + 1), StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private static String str(Map<String, Object> b, String key) {
        Object v = b.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static byte[] rawBody(HttpExchange ex) throws IOException {
        String len = ex.getRequestHeaders().getFirst("Content-Length");
        if (len != null) {
            try {
                if (Long.parseLong(len) > MAX_BODY) {
                    throw new ApiException(413, "too-large", "that request is too large");
                }
            } catch (NumberFormatException e) {
                throw ApiException.badRequest("bad-length", "invalid Content-Length");
            }
        }
        try (InputStream in = ex.getRequestBody()) {
            byte[] data = in.readNBytes(MAX_BODY + 1);
            if (data.length > MAX_BODY) {
                throw new ApiException(413, "too-large", "that request is too large");
            }
            return data;
        }
    }

    private static Map<String, Object> body(HttpExchange ex) throws IOException {
        byte[] raw = rawBody(ex);
        if (raw.length == 0) {
            return new LinkedHashMap<>();
        }
        return MiniJson.parseObject(new String(raw, StandardCharsets.UTF_8));
    }

    private static void sendJson(HttpExchange ex, int status, Object value) throws IOException {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "application/json; charset=utf-8");
        send(ex, status, Json.write(value).getBytes(StandardCharsets.UTF_8), h);
    }

    private static void send(HttpExchange ex, int status, byte[] data, Map<String, String> headers) throws IOException {
        headers.forEach((k, v) -> ex.getResponseHeaders().set(k, v));
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        ex.getResponseHeaders().putIfAbsent("Content-Security-Policy", List.of(CSP));
        ex.getResponseHeaders().set("X-Frame-Options", "DENY");
        boolean head = ex.getRequestMethod().equals("HEAD");
        ex.sendResponseHeaders(status, head || data.length == 0 ? -1 : data.length);
        if (!head && data.length > 0) {
            try (OutputStream os = ex.getResponseBody()) {
                os.write(data);
            }
        }
    }

    private void staticFile(HttpExchange ex, String path) throws IOException {
        if (!ex.getRequestMethod().equals("GET") && !ex.getRequestMethod().equals("HEAD")) {
            throw new ApiException(405, "method-not-allowed", "use GET");
        }
        if (webRoot == null) {
            throw ApiException.notFound("page");
        }
        String rel = path.equals("/") ? "index.html" : path.substring(1);
        Path file;
        try {
            file = webRoot.resolve(rel).normalize();
        } catch (java.nio.file.InvalidPathException e) {
            throw ApiException.notFound("page");
        }
        if (!file.startsWith(webRoot) || !Files.isRegularFile(file)) {
            throw ApiException.notFound("page");
        }
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        String type = name.endsWith(".html") ? "text/html; charset=utf-8"
                : name.endsWith(".js") ? "text/javascript; charset=utf-8"
                : name.endsWith(".css") ? "text/css; charset=utf-8"
                : name.endsWith(".svg") ? "image/svg+xml"
                : name.endsWith(".png") ? "image/png" : "application/octet-stream";
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", type);
        send(ex, 200, Files.readAllBytes(file), h);
    }
}
