package com.browserstack.sample;

import com.browserstack.aisdk.TestOps;
import com.browserstack.aisdk.observe.Observe;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.ChatModel;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Five test cases for context propagation. Matches Node.js SDK behavior:
 * baggage is NEVER auto-extracted from HTTP headers. User must always
 * call setBaggage() or pass baggage to withTrace() explicitly.
 *
 * <h3>How to run:</h3>
 * <pre>
 * # Terminal 1 — Service B (JVM 2)
 * SERVER_PORT=8081 ./gradlew bootRun
 *
 * # Terminal 2 — Service A (JVM 1)
 * ./gradlew bootRun
 *
 * # Test 1: HTTP → HTTP — baggage via headers, receiver uses setBaggage()
 * # Test 2: HTTP → HTTP — baggage via body, receiver uses withTrace()
 * # Test 3: HTTP → Plain Java — baggage via method arg, receiver uses withTrace()
 * # Test 4: Plain Java → HTTP — baggage via headers, receiver uses setBaggage()
 * # Test 5: Plain Java → Plain Java — baggage via method arg, receiver uses withTrace()
 *
 * All senders use: withTrace → setAttribute → getBaggage → send baggage
 * </pre>
 *
 * <h3>Context propagation flow (same as Node.js SDK):</h3>
 * <pre>
 * SENDER:
 *   Observe.setAttribute("user.id", "nitesh")   // set attributes
 *   Observe.setAttribute("session.id", "sess")
 *   String baggage = Observe.getBaggage()        // serialize → JSON with traceparent + baggage
 *   // send baggage string to receiver (HTTP header, body, Kafka, etc.)
 *
 * RECEIVER:
 *   Observe.setBaggage(carrier)                  // parse traceparent + baggage, link trace
 *   // OR
 *   Observe.withTrace("name", carrier, () -> {}) // creates span linked to sender's trace
 * </pre>
 */
@RestController
public class ContextPropagationController {

  private final TestOps sdk;
  private final HttpClient httpClient = HttpClient.newHttpClient();

  public ContextPropagationController(TestOps sdk) {
    this.sdk = sdk;
  }

  // ═══════════════════════════════════════════════════════════════════════
  // TEST 1: HTTP → HTTP (baggage via headers)
  //
  // Sender:   withTrace → setAttribute → getBaggage → send as HTTP headers
  // Receiver: read headers → setBaggage(carrier) → LLM call traces under sender's trace
  // ═══════════════════════════════════════════════════════════════════════

  @PostMapping("/test1/service-a")
  public Map<String, Object> test1ServiceA(@RequestBody Map<String, String> body) {
    String prompt = body.getOrDefault("prompt", "What is tracing?");
    String userId = body.getOrDefault("userId", "demo-user");
    String sessionId = body.getOrDefault("sessionId", "sess-" + System.currentTimeMillis());

    String apiKey = SampleApp.env("OPENAI_API_KEY");
    if (apiKey == null || apiKey.isBlank()) return Map.of("error", "OPENAI_API_KEY not set");

    Map<String, Object> result = new LinkedHashMap<>();
    result.put("test", "test1 — HTTP → HTTP (baggage via headers)");

    try {
      Observe.withTrace("service-a", null, () -> {
        Observe.setAttribute("user.id", userId);
        Observe.setAttribute("session.id", sessionId);
        Observe.setAttribute("environment", "production");
        Observe.setAttribute("feature", "rag-pipeline");

        // LLM call on Service A — auto-traced under this withTrace span
        OpenAIClient client = OpenAIOkHttpClient.builder().apiKey(apiKey).build();
        ChatCompletion c1 = client.chat().completions().create(
            ChatCompletionCreateParams.builder()
                .model(ChatModel.GPT_4O_MINI)
                .addUserMessage("Classify: " + prompt)
                .maxCompletionTokens(20L)
                .build()
        );
        result.put("service_a_llm", c1.choices().get(0).message().content().orElse(""));

        // Get W3C headers and forward to Service B via HTTP
        String baggageJson = Observe.getBaggage();
        result.put("service_a_baggage", baggageJson);

        String traceparent = extractJsonField(baggageJson, "traceparent");
        String baggage = extractJsonField(baggageJson, "baggage");

        try {
          String reqBody = "{\"prompt\":\"" + escapeJson(prompt) + "\"}";
          HttpRequest.Builder rb = HttpRequest.newBuilder()
              .uri(URI.create("http://localhost:8081/test1/service-b"))
              .header("Content-Type", "application/json");
          if (traceparent != null) rb.header("traceparent", traceparent);
          if (baggage != null) rb.header("baggage", baggage);

          HttpResponse<String> resp = httpClient.send(
              rb.POST(HttpRequest.BodyPublishers.ofString(reqBody)).build(),
              HttpResponse.BodyHandlers.ofString());
          result.put("service_b_status", resp.statusCode());
          result.put("service_b_response", resp.body());
        } catch (Exception e) {
          throw new RuntimeException("Failed to call Service B: " + e.getMessage(), e);
        }
      });

      sdk.traceManager().flush();
      result.put("success", true);
    } catch (Exception e) {
      result.put("error", e.getMessage());
    }
    return result;
  }

  @PostMapping("/test1/service-b")
  public Map<String, Object> test1ServiceB(
      @RequestBody Map<String, String> body,
      @RequestHeader(value = "traceparent", required = false) String traceparent,
      @RequestHeader(value = "baggage", required = false) String baggageHeader) {
    String prompt = body.getOrDefault("prompt", "Hello!");
    String apiKey = SampleApp.env("OPENAI_API_KEY");
    if (apiKey == null || apiKey.isBlank()) return Map.of("error", "OPENAI_API_KEY not set");

    Map<String, Object> result = new LinkedHashMap<>();
    result.put("test", "test1 — Service B (withTrace + carrier from HTTP headers)");
    result.put("received_traceparent", traceparent);
    result.put("received_baggage", baggageHeader);

    try {
      // Build carrier JSON from HTTP headers (same format as getBaggage output)
      String carrier = "{\"traceparent\":\"" + (traceparent != null ? traceparent : "")
          + "\",\"baggage\":\"" + (baggageHeader != null ? baggageHeader : "") + "\"}";

      Observe.withTrace("java-withTrace-serviceB-test1", carrier, () -> {
        result.put("service_b_baggage", Observe.getBaggage());

        // LLM call — auto-traced under sender's trace
        OpenAIClient client = OpenAIOkHttpClient.builder().apiKey(apiKey).build();
        ChatCompletion completion = client.chat().completions().create(
            ChatCompletionCreateParams.builder()
                .model(ChatModel.GPT_4O_MINI)
                .addUserMessage(prompt)
                .maxCompletionTokens(100L)
                .build()
        );
        result.put("llm_response", completion.choices().get(0).message().content().orElse(""));
      });

      sdk.traceManager().flush();
      result.put("success", true);
    } catch (Exception e) {
      result.put("error", e.getMessage());
    }
    return result;
  }

  // ═══════════════════════════════════════════════════════════════════════
  // TEST 2: HTTP → HTTP (baggage via body)
  //
  // Service A: withTrace → setAttribute → getBaggage → send baggage in body
  // Service B: withTrace(name, baggage, fn) → LLM call traces under sender's trace
  //
  // Simulates message queue, gRPC, Kafka — baggage travels in payload, not headers.
  // ═══════════════════════════════════════════════════════════════════════

  @PostMapping("/test2/service-a")
  public Map<String, Object> test2ServiceA(@RequestBody Map<String, String> body) {
    String prompt = body.getOrDefault("prompt", "What is tracing?");
    String userId = body.getOrDefault("userId", "demo-user");
    String sessionId = body.getOrDefault("sessionId", "sess-" + System.currentTimeMillis());

    String apiKey = SampleApp.env("OPENAI_API_KEY");
    if (apiKey == null || apiKey.isBlank()) return Map.of("error", "OPENAI_API_KEY not set");

    Map<String, Object> result = new LinkedHashMap<>();
    result.put("test", "test2 — WITHOUT HTTP (withTrace required)");

    try {
      // ── withTrace required: no HTTP auto-trace for cross-service linking ──
      Observe.withTrace("service-a", null, () -> {
        Observe.setAttribute("user.id", userId);
        Observe.setAttribute("session.id", sessionId);
        Observe.setAttribute("environment", "staging");
        Observe.setAttribute("pipeline", "agent-v3");

        // LLM call on Service A
        OpenAIClient client = OpenAIOkHttpClient.builder().apiKey(apiKey).build();
        ChatCompletion c1 = client.chat().completions().create(
            ChatCompletionCreateParams.builder()
                .model(ChatModel.GPT_4O_MINI)
                .addUserMessage("Classify: " + prompt)
                .maxCompletionTokens(20L)
                .build()
        );
        result.put("service_a_llm", c1.choices().get(0).message().content().orElse(""));

        // Get baggage — pass in body, NOT as HTTP headers
        String baggageJson = Observe.getBaggage();
        result.put("service_a_baggage", baggageJson);

        // Send to Service B with baggage in BODY (no traceparent/baggage headers)
        // This simulates passing context via message queue, gRPC, Kafka, etc.
        String reqBody = "{\"prompt\":\"" + escapeJson(prompt)
            + "\",\"baggage\":\"" + escapeJson(baggageJson) + "\"}";

        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:8081/test2/service-b"))
            .header("Content-Type", "application/json")
            // NO traceparent header, NO baggage header
            .POST(HttpRequest.BodyPublishers.ofString(reqBody))
            .build();

        try {
          HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
          result.put("service_b_status", resp.statusCode());
          result.put("service_b_response", resp.body());
        } catch (Exception e) {
          throw new RuntimeException("Failed to call Service B: " + e.getMessage(), e);
        }
      });

      sdk.traceManager().flush();
      result.put("success", true);
    } catch (Exception e) {
      result.put("error", e.getMessage());
    }
    return result;
  }

  @PostMapping("/test2/service-b")
  public Map<String, Object> test2ServiceB(@RequestBody Map<String, String> body) {
    String prompt = body.getOrDefault("prompt", "Hello!");
    String baggageFromBody = body.getOrDefault("baggage", "");
    String apiKey = SampleApp.env("OPENAI_API_KEY");
    if (apiKey == null || apiKey.isBlank()) return Map.of("error", "OPENAI_API_KEY not set");

    Map<String, Object> result = new LinkedHashMap<>();
    result.put("test", "test2 — Service B (withTrace + baggage from body)");
    result.put("received_baggage", baggageFromBody);

    try {
      Observe.withTrace("java-withTrace-serviceB-test2", baggageFromBody, () -> {
        Observe.setAttribute("worker.type", "llm-processor");

        result.put("service_b_context", Observe.getBaggage());

        // LLM call — traced under Service A's trace
        OpenAIClient client = OpenAIOkHttpClient.builder().apiKey(apiKey).build();
        ChatCompletion completion = client.chat().completions().create(
            ChatCompletionCreateParams.builder()
                .model(ChatModel.GPT_4O_MINI)
                .addUserMessage(prompt)
                .maxCompletionTokens(100L)
                .build()
        );
        result.put("llm_response", completion.choices().get(0).message().content().orElse(""));
      });

      sdk.traceManager().flush();
      result.put("success", true);
    } catch (Exception e) {
      result.put("error", e.getMessage());
    }
    return result;
  }

  // ═══════════════════════════════════════════════════════════════════════
  // TEST 3: HTTP Server → Plain Java
  //
  // Service A: HTTP handler → setAttribute → getBaggage → pass to plain Java method
  // Receiver:  withTrace(name, baggage, fn) → LLM call traces under sender's trace
  // ═══════════════════════════════════════════════════════════════════════

  @PostMapping("/test3/service-a")
  public Map<String, Object> test3ServiceA(@RequestBody Map<String, String> body) {
    String prompt = body.getOrDefault("prompt", "What is tracing?");
    String userId = body.getOrDefault("userId", "demo-user");
    String sessionId = body.getOrDefault("sessionId", "sess-" + System.currentTimeMillis());

    String apiKey = SampleApp.env("OPENAI_API_KEY");
    if (apiKey == null || apiKey.isBlank()) return Map.of("error", "OPENAI_API_KEY not set");

    Map<String, Object> result = new LinkedHashMap<>();
    result.put("test", "test3 — HTTP Server → Plain Java");

    try {
      Observe.withTrace("http-server", null, () -> {
        Observe.setAttribute("user.id", userId);
        Observe.setAttribute("session.id", sessionId);
        Observe.setAttribute("environment", "production");

        // LLM call on Service A
        OpenAIClient client = OpenAIOkHttpClient.builder().apiKey(apiKey).build();
        ChatCompletion c1 = client.chat().completions().create(
            ChatCompletionCreateParams.builder()
                .model(ChatModel.GPT_4O_MINI)
                .addUserMessage("Classify: " + prompt)
                .maxCompletionTokens(20L)
                .build()
        );
        result.put("service_a_llm", c1.choices().get(0).message().content().orElse(""));

        // Get baggage and pass to plain Java method
        String baggageJson = Observe.getBaggage();
        result.put("service_a_baggage", baggageJson);

        // Call plain Java "service" — withTrace required on the receiver
        Map<String, Object> plainResult = plainJavaWorker(baggageJson, prompt, apiKey);
        result.put("plain_java_result", plainResult);
      });

      sdk.traceManager().flush();
      result.put("success", true);
    } catch (Exception e) {
      result.put("error", e.getMessage());
    }
    return result;
  }

  // ═══════════════════════════════════════════════════════════════════════
  // TEST 4: Plain Java → HTTP Server
  //
  // Sender:   withTrace → setAttribute → getBaggage → send as HTTP headers
  // Receiver: HTTP handler → setBaggage(carrier) → LLM call traces under sender's trace
  // ═══════════════════════════════════════════════════════════════════════

  @PostMapping("/test4/trigger")
  public Map<String, Object> test4Trigger(@RequestBody Map<String, String> body) {
    String prompt = body.getOrDefault("prompt", "What is tracing?");
    String userId = body.getOrDefault("userId", "demo-user");
    String sessionId = body.getOrDefault("sessionId", "sess-" + System.currentTimeMillis());

    String apiKey = SampleApp.env("OPENAI_API_KEY");
    if (apiKey == null || apiKey.isBlank()) return Map.of("error", "OPENAI_API_KEY not set");

    Map<String, Object> result = new LinkedHashMap<>();
    result.put("test", "test4 — Plain Java → HTTP Server");

    try {
      // ── withTrace required: plain Java creates the trace ──
      Observe.withTrace("plain-java-sender", null, () -> {
        Observe.setAttribute("user.id", userId);
        Observe.setAttribute("session.id", sessionId);
        Observe.setAttribute("environment", "staging");

        // LLM call on plain Java side
        OpenAIClient client = OpenAIOkHttpClient.builder().apiKey(apiKey).build();
        ChatCompletion c1 = client.chat().completions().create(
            ChatCompletionCreateParams.builder()
                .model(ChatModel.GPT_4O_MINI)
                .addUserMessage("Classify: " + prompt)
                .maxCompletionTokens(20L)
                .build()
        );
        result.put("plain_java_llm", c1.choices().get(0).message().content().orElse(""));

        // Get baggage and forward to HTTP server as headers
        String baggageJson = Observe.getBaggage();
        result.put("plain_java_baggage", baggageJson);

        String traceparent = extractJsonField(baggageJson, "traceparent");
        String baggage = extractJsonField(baggageJson, "baggage");

        // Call HTTP server (Service B on 8081) with traceparent+baggage headers
        try {
          String reqBody = "{\"prompt\":\"" + escapeJson(prompt) + "\"}";
          HttpRequest.Builder rb = HttpRequest.newBuilder()
              .uri(URI.create("http://localhost:8081/test4/service-b"))
              .header("Content-Type", "application/json");
          if (traceparent != null) rb.header("traceparent", traceparent);
          if (baggage != null) rb.header("baggage", baggage);

          HttpResponse<String> resp = httpClient.send(
              rb.POST(HttpRequest.BodyPublishers.ofString(reqBody)).build(),
              HttpResponse.BodyHandlers.ofString());
          result.put("service_b_status", resp.statusCode());
          result.put("service_b_response", resp.body());
        } catch (Exception e) {
          throw new RuntimeException("Failed to call Service B: " + e.getMessage(), e);
        }
      });

      sdk.traceManager().flush();
      result.put("success", true);
    } catch (Exception e) {
      result.put("error", e.getMessage());
    }
    return result;
  }

  @PostMapping("/test4/service-b")
  public Map<String, Object> test4ServiceB(
      @RequestBody Map<String, String> body,
      @RequestHeader(value = "traceparent", required = false) String traceparent,
      @RequestHeader(value = "baggage", required = false) String baggageHeader) {
    String prompt = body.getOrDefault("prompt", "Hello!");
    String apiKey = SampleApp.env("OPENAI_API_KEY");
    if (apiKey == null || apiKey.isBlank()) return Map.of("error", "OPENAI_API_KEY not set");

    Map<String, Object> result = new LinkedHashMap<>();
    result.put("test", "test4 — Service B (withTrace + carrier from HTTP headers)");
    result.put("received_traceparent", traceparent);
    result.put("received_baggage", baggageHeader);

    try {
      String carrier = "{\"traceparent\":\"" + (traceparent != null ? traceparent : "")
          + "\",\"baggage\":\"" + (baggageHeader != null ? baggageHeader : "") + "\"}";

      Observe.withTrace("java-withTrace-serviceB-test4", carrier, () -> {
        result.put("service_b_baggage", Observe.getBaggage());

        OpenAIClient client = OpenAIOkHttpClient.builder().apiKey(apiKey).build();
        ChatCompletion completion = client.chat().completions().create(
            ChatCompletionCreateParams.builder()
                .model(ChatModel.GPT_4O_MINI)
                .addUserMessage(prompt)
                .maxCompletionTokens(100L)
                .build()
        );
        result.put("llm_response", completion.choices().get(0).message().content().orElse(""));
      });

      sdk.traceManager().flush();
      result.put("success", true);
    } catch (Exception e) {
      result.put("error", e.getMessage());
    }
    return result;
  }

  // ═══════════════════════════════════════════════════════════════════════
  // TEST 5: Plain Java → Plain Java
  //
  // Sender:   withTrace → setAttribute → getBaggage → pass as method arg
  // Receiver: withTrace(name, baggage, fn) → LLM call traces under sender's trace
  // ═══════════════════════════════════════════════════════════════════════

  @PostMapping("/test5/trigger")
  public Map<String, Object> test5Trigger(@RequestBody Map<String, String> body) {
    String prompt = body.getOrDefault("prompt", "What is tracing?");
    String userId = body.getOrDefault("userId", "demo-user");
    String sessionId = body.getOrDefault("sessionId", "sess-" + System.currentTimeMillis());

    String apiKey = SampleApp.env("OPENAI_API_KEY");
    if (apiKey == null || apiKey.isBlank()) return Map.of("error", "OPENAI_API_KEY not set");

    Map<String, Object> result = new LinkedHashMap<>();
    result.put("test", "test5 — Plain Java → Plain Java");

    try {
      // ── Plain Java sender: withTrace required ──
      Observe.withTrace("plain-sender", null, () -> {
        Observe.setAttribute("user.id", userId);
        Observe.setAttribute("session.id", sessionId);
        Observe.setAttribute("environment", "dev");
        Observe.setAttribute("pipeline", "batch-processor");

        // LLM call on sender side
        OpenAIClient client = OpenAIOkHttpClient.builder().apiKey(apiKey).build();
        ChatCompletion c1 = client.chat().completions().create(
            ChatCompletionCreateParams.builder()
                .model(ChatModel.GPT_4O_MINI)
                .addUserMessage("Classify: " + prompt)
                .maxCompletionTokens(20L)
                .build()
        );
        result.put("sender_llm", c1.choices().get(0).message().content().orElse(""));

        // Get baggage and pass to plain Java receiver
        String baggageJson = Observe.getBaggage();
        result.put("sender_baggage", baggageJson);

        // Call plain Java receiver (simulating queue/in-process handoff)
        Map<String, Object> receiverResult = plainJavaWorker(baggageJson, prompt, apiKey);
        result.put("receiver_result", receiverResult);
      });

      sdk.traceManager().flush();
      result.put("success", true);
    } catch (Exception e) {
      result.put("error", e.getMessage());
    }
    return result;
  }

  // ═══════════════════════════════════════════════════════════════════════
  // Shared plain Java worker (used by test3 and test5)
  // Simulates a non-HTTP Java service — withTrace IS required.
  // ═══════════════════════════════════════════════════════════════════════

  private Map<String, Object> plainJavaWorker(String baggageJson, String prompt, String apiKey) {
    Map<String, Object> result = new LinkedHashMap<>();
    try {
      // ── withTrace required: link to sender's trace via baggage ──
      Observe.withTrace("plain-java-worker", baggageJson, () -> {
        Observe.setAttribute("worker.type", "background-processor");

        result.put("worker_baggage", Observe.getBaggage());

        // LLM call — traced under the sender's trace
        OpenAIClient client = OpenAIOkHttpClient.builder().apiKey(apiKey).build();
        ChatCompletion completion = client.chat().completions().create(
            ChatCompletionCreateParams.builder()
                .model(ChatModel.GPT_4O_MINI)
                .addUserMessage(prompt)
                .maxCompletionTokens(100L)
                .build()
        );
        result.put("worker_llm", completion.choices().get(0).message().content().orElse(""));
      });
    } catch (Exception e) {
      result.put("error", e.getMessage());
    }
    return result;
  }

  // ═══════════════════════════════════════════════════════════════════════
  // Helpers
  // ═══════════════════════════════════════════════════════════════════════

  private static String extractJsonField(String json, String key) {
    if (json == null || json.isEmpty()) return null;
    String search = "\"" + key + "\":\"";
    int start = json.indexOf(search);
    if (start < 0) return null;
    start += search.length();
    int end = json.indexOf("\"", start);
    if (end < 0) return null;
    while (end > 0 && json.charAt(end - 1) == '\\') {
      end = json.indexOf("\"", end + 1);
    }
    return json.substring(start, end);
  }

  private static String escapeJson(String s) {
    return s.replace("\\", "\\\\").replace("\"", "\\\"");
  }
}
