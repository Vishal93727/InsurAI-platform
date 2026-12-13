package claimflow.slice;

import com.insurai.platform.core.ai.application.LlmClient;
import com.insurai.platform.core.ai.application.LlmUnavailableException;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;

/**
 * Starts the ClaimFlow slice: {@code java claimflow.slice.Main [port] [webDir]}.
 * Environment: DEMO_PASSWORD (seeded accounts), OLLAMA_URL and OLLAMA_MODEL (optional local model; without them the
 * built-in heuristic reader is used, which needs no model at all).
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        Path web = Path.of(args.length > 1 ? args[1] : "slice/web");
        String pw = System.getenv().getOrDefault("DEMO_PASSWORD", "Demo-pass-2026!");
        String host = System.getenv().getOrDefault("BIND_HOST", "127.0.0.1");
        Service svc = new Service(Clock.systemUTC(), llm(), openRegistration());
        svc.seedDemo(pw);
        Thread retry = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(60_000);
                    svc.retryOutbox();
                    svc.sweepPreauthClocks();
                } catch (InterruptedException e) {
                    return;
                } catch (RuntimeException e) {
                    System.err.println("outbox retry failed: " + e);
                }
            }
        }, "outbox-retry");
        retry.setDaemon(true);
        retry.start();
        Api api = new Api(svc, web);
        int bound = api.start(port, host);
        System.out.println("ClaimFlow slice listening on http://" + host + ":" + bound + "  (demo password: " + pw + ")");
    }

    /** A local Ollama model when configured, otherwise a client that is always "unavailable" so the heuristic reader runs. */
    /** OPEN_REGISTRATION=false closes self-registration so accounts come only from an HR member list. */
    private static Service.Config openRegistration() {
        Service.Config d = Service.Config.defaults();
        boolean open = !"false".equalsIgnoreCase(System.getenv().getOrDefault("OPEN_REGISTRATION", "true"));
        return new Service.Config(d.slaHours(), d.allowPlainText(), d.stpEnabled(), d.assessorMaxMinor(), d.managerMaxMinor(), open);
    }

    static LlmClient llm() {
        String url = System.getenv("OLLAMA_URL");
        if (url == null || url.isBlank()) {
            return (system, user) -> {
                throw new LlmUnavailableException("no model configured; using the built-in reader");
            };
        }
        String model = System.getenv().getOrDefault("OLLAMA_MODEL", "llama3.1");
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        return (system, user) -> {
            try {
                String body = Json.write(Json.of("model", model, "stream", false, "format", "json",
                        "messages", java.util.List.of(Json.of("role", "system", "content", system),
                                Json.of("role", "user", "content", user))));
                HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url + "/api/chat"))
                        .timeout(Duration.ofSeconds(60)).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build(),
                        HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() != 200) {
                    throw new LlmUnavailableException("model answered " + r.statusCode());
                }
                Map<String, Object> o = com.insurai.platform.core.ai.domain.MiniJson.parseObject(r.body());
                if (o.get("message") instanceof Map<?, ?> m && m.get("content") instanceof String s) {
                    return s;
                }
                throw new LlmUnavailableException("unexpected model reply");
            } catch (IOException | RuntimeException e) {
                throw e instanceof LlmUnavailableException l ? l : new LlmUnavailableException(String.valueOf(e.getMessage()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new LlmUnavailableException("interrupted");
            }
        };
    }
}
