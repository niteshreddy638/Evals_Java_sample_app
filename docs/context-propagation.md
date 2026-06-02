# Context Propagation — Java SDK

## What It Does

Links traces across multiple services into **one trace** on the dashboard. LLM calls on different services appear together under a single trace, giving you end-to-end visibility.

## What Propagates

When you call `Observe.getBaggage()`, it returns a JSON string:
```json
{
  "traceparent": "00-<traceId>-<spanId>-01",
  "baggage": "AIOPS_INTERNAL.metadata.environment=production,user.id=nitesh,session.id=sess-abc,trace.id=<traceId>"
}
```

- **`traceparent`** — W3C standard. Contains trace ID + span ID. The receiver uses the same trace ID so all spans appear under one trace.
- **`baggage`** — W3C standard. Contains custom attributes set via `setAttribute()`, plus `trace.id`. The receiver gets them in its context.

## API Reference

### `Observe.setAttribute(key, value)`

Sets a custom attribute on the currently active context.

```java
public static void setAttribute(String key, Object value)
```

| Parameter | Type | Description |
|-----------|------|-------------|
| `key` | `String` | Attribute key. `session.id` and `user.id` are stored as-is. All other keys are auto-prefixed with `AIOPS_INTERNAL.metadata.` (matches Node SDK). |
| `value` | `Object` | Attribute value. Strings stored as-is. Maps/Lists are serialized. Other types use `String.valueOf()`. |

**Requires**: An active context (either auto-traced HTTP request or inside `withTrace`).

```java
// Known keys — stored as-is
Observe.setAttribute("user.id", "nitesh");
Observe.setAttribute("session.id", "sess-abc");

// Custom keys — auto-prefixed with AIOPS_INTERNAL.metadata.
Observe.setAttribute("environment", "production");   // stored as AIOPS_INTERNAL.metadata.environment
Observe.setAttribute("feature", "rag-pipeline");      // stored as AIOPS_INTERNAL.metadata.feature
Observe.setAttribute("pipeline", "agent-v3");          // stored as AIOPS_INTERNAL.metadata.pipeline
```

**Where attributes appear:**
- In trace **metadata** on the dashboard (server strips the `AIOPS_INTERNAL.metadata.` prefix)
- In the **baggage** string when calling `getBaggage()` (propagated to downstream services)

---

### `Observe.getBaggage()`

Serializes the active context into a JSON string for cross-service propagation.

```java
public static String getBaggage()
```

**Returns**: JSON string containing `traceparent` and `baggage`, or empty string if no active context.

```java
String baggageJson = Observe.getBaggage();
// {"traceparent":"00-abc123...-def456...-01","baggage":"user.id=nitesh,trace.id=abc123...,..."}
```

**What's included in baggage:**
- All attributes set via `setAttribute()` (both known keys and prefixed custom keys)
- `trace.id` — the effective trace ID (for downstream linking)

**What's excluded from baggage:**
- Internal/OTel attributes with prefixes: `testops.`, `http.`, `net.`, `rpc.`, `url.`, `server.`, `client.`, `otel.`, `gen_ai.`

---

### `Observe.setBaggage(baggageString)`

Parses incoming baggage and links the active context to the remote trace.

```java
public static void setBaggage(String baggageString)
```

| Parameter | Type | Description |
|-----------|------|-------------|
| `baggageString` | `String` | JSON string from `getBaggage()`, or a plain W3C Baggage string. |

**Requires**: An active context (auto-traced HTTP or inside `withTrace`).

```java
// Inside an HTTP handler or withTrace block:
Observe.setBaggage(incomingBaggageJson);
// Now linked to the sender's trace. LLM calls will nest under it.
```

**What it does:**
1. Parses `traceparent` → extracts remote traceId and spanId
2. Parses `baggage` → extracts attributes and copies them to the current context

---

### `Observe.withTrace(name, baggage, fn)`

Creates a new traced scope, optionally linked to a remote trace via baggage.

```java
// Callable version (returns a value)
public static <T> T withTrace(String name, String baggage, Callable<T> fn) throws Exception

// Runnable version (void)
public static void withTrace(String name, String baggage, Runnable fn)
```

| Parameter | Type | Description |
|-----------|------|-------------|
| `name` | `String` | Name for the trace/span (e.g. `"service-a"`, `"background-worker"`) |
| `baggage` | `String` | JSON from upstream `getBaggage()`. Pass `null` to create a new root trace. |
| `fn` | `Callable<T>` or `Runnable` | The code to execute within the traced scope. |

**Behavior based on `baggage` parameter:**

| `baggage` value | What happens |
|----------------|-------------|
| `null` | Creates a **new root trace** with a fresh traceId |
| JSON with `traceparent` | Creates a **child span** under the remote trace (does NOT overwrite the trace name) |
| JSON without `traceparent` | Creates a new root trace, copies baggage attributes |

```java
// New root trace (sender)
Observe.withTrace("my-service", null, () -> {
    Observe.setAttribute("user.id", "nitesh");
    client.chat().completions().create(params);
    String baggage = Observe.getBaggage(); // pass to downstream
});

// Linked trace (receiver)
Observe.withTrace("downstream-service", incomingBaggage, () -> {
    // Linked to sender's trace — same traceId
    client.chat().completions().create(params);
});
```

---

## When to Use What

| Scenario | Sender | Receiver | `withTrace` needed? |
|----------|--------|----------|---------------------|
| **HTTP → HTTP** (headers) | `setAttribute` + `getBaggage` + forward as HTTP headers | Nothing — auto-tracing reads headers | **Neither** |
| **HTTP → HTTP** (body/queue) | `withTrace` + `setAttribute` + `getBaggage` + send in body | `withTrace(name, baggageFromBody, fn)` | **Both** |
| **HTTP → Plain Java** | `setAttribute` + `getBaggage` + pass as argument | `withTrace(name, baggage, fn)` | **Receiver only** |
| **Plain Java → HTTP** | `withTrace` + `setAttribute` + `getBaggage` + forward as HTTP headers | Nothing — auto-tracing reads headers | **Sender only** |
| **Plain Java → Plain Java** | `withTrace` + `setAttribute` + `getBaggage` | `withTrace(name, baggage, fn)` | **Both** |

**Rule**: If HTTP auto-tracing is present → no `withTrace` needed on that side. If no HTTP → `withTrace` is required.

---

## Examples

### Example 1: HTTP → HTTP (headers — simplest case)

Both services are Spring Boot with auto-tracing. Propagation happens via HTTP headers.

**Service A (sender):**
```java
@PostMapping("/service-a")
public Map<String, Object> serviceA(@RequestBody Map<String, String> body) {
    // Auto-traced — no withTrace needed

    Observe.setAttribute("user.id", "nitesh");
    Observe.setAttribute("session.id", "sess-abc");
    Observe.setAttribute("environment", "production");

    // LLM call — auto-traced
    client.chat().completions().create(params);

    // Get baggage and forward as HTTP headers
    String baggageJson = Observe.getBaggage();
    String traceparent = extractField(baggageJson, "traceparent");
    String baggage = extractField(baggageJson, "baggage");

    HttpRequest req = HttpRequest.newBuilder()
        .uri(URI.create("http://service-b:8081/endpoint"))
        .header("traceparent", traceparent)
        .header("baggage", baggage)
        .POST(HttpRequest.BodyPublishers.ofString(reqBody))
        .build();
    httpClient.send(req, HttpResponse.BodyHandlers.ofString());
}
```

**Service B (receiver):**
```java
@PostMapping("/endpoint")
public Map<String, Object> serviceB(@RequestBody Map<String, String> body) {
    // Auto-tracing read traceparent + baggage from HTTP headers
    // Already linked — zero code needed

    // LLM call — under the same trace as Service A
    client.chat().completions().create(params);
}
```

---

### Example 2: HTTP → HTTP (body — simulates Kafka/gRPC/queue)

Baggage travels in the request body, not HTTP headers. Both sides need `withTrace`.

**Service A (sender):**
```java
@PostMapping("/service-a")
public Map<String, Object> serviceA(@RequestBody Map<String, String> body) {
    Observe.withTrace("service-a", null, () -> {
        Observe.setAttribute("user.id", "nitesh");
        Observe.setAttribute("pipeline", "agent-v3");

        client.chat().completions().create(params);

        String baggageJson = Observe.getBaggage();

        // Send baggage in body — NOT as HTTP headers
        String reqBody = "{\"prompt\":\"...\",\"baggage\":\"" + escape(baggageJson) + "\"}";
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create("http://service-b:8081/endpoint"))
            .header("Content-Type", "application/json")
            // NO traceparent or baggage headers
            .POST(HttpRequest.BodyPublishers.ofString(reqBody))
            .build();
        httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    });
}
```

**Service B (receiver):**
```java
@PostMapping("/endpoint")
public Map<String, Object> serviceB(@RequestBody Map<String, String> body) {
    String baggageFromBody = body.get("baggage");

    // withTrace with baggage — links to Service A's trace
    Observe.withTrace("service-b", baggageFromBody, () -> {
        Observe.setAttribute("worker.type", "llm-processor");

        // LLM call — under the same trace as Service A
        client.chat().completions().create(params);
    });
}
```

---

### Example 3: HTTP Server → Plain Java

HTTP server calls a plain Java method. The method needs `withTrace` to link.

**HTTP server (sender):**
```java
@PostMapping("/process")
public Map<String, Object> process(@RequestBody Map<String, String> body) {
    // Auto-traced — no withTrace needed
    Observe.setAttribute("user.id", "nitesh");

    client.chat().completions().create(params);

    // Get baggage and pass to plain Java method
    String baggageJson = Observe.getBaggage();
    backgroundWorker(baggageJson, body.get("prompt"));
}
```

**Plain Java worker (receiver):**
```java
private void backgroundWorker(String baggage, String prompt) {
    // withTrace required — no auto-tracing here
    Observe.withTrace("background-worker", baggage, () -> {
        Observe.setAttribute("worker.type", "processor");

        // LLM call — under the same trace as the HTTP server
        client.chat().completions().create(params);
    });
}
```

---

### Example 4: Plain Java → HTTP Server

Plain Java creates the trace, then calls an HTTP server with headers.

**Plain Java (sender):**
```java
public static void main(String[] args) {
    TestOps sdk = TestOps.fromEnv();
    sdk.observe().init();

    Observe.withTrace("cli-tool", null, () -> {
        Observe.setAttribute("user.id", "nitesh");

        client.chat().completions().create(params);

        // Get baggage and forward as HTTP headers
        String baggageJson = Observe.getBaggage();
        String traceparent = extractField(baggageJson, "traceparent");
        String baggage = extractField(baggageJson, "baggage");

        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create("http://service:8080/endpoint"))
            .header("traceparent", traceparent)
            .header("baggage", baggage)
            .POST(HttpRequest.BodyPublishers.ofString(reqBody))
            .build();
        httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    });

    sdk.traceManager().flush();
}
```

**HTTP server (receiver):**
```java
@PostMapping("/endpoint")
public Map<String, Object> handle(@RequestBody Map<String, String> body) {
    // Auto-tracing reads headers — already linked
    client.chat().completions().create(params);
}
```

---

### Example 5: Plain Java → Plain Java

Both sides are plain Java. Both need `withTrace`.

**Sender:**
```java
Observe.withTrace("sender", null, () -> {
    Observe.setAttribute("user.id", "nitesh");
    Observe.setAttribute("environment", "dev");

    client.chat().completions().create(params);

    String baggage = Observe.getBaggage();
    // Pass baggage to receiver via any transport
    receiver.process(baggage, data);
});
```

**Receiver:**
```java
public void process(String baggage, String data) {
    Observe.withTrace("receiver", baggage, () -> {
        Observe.setAttribute("worker.type", "processor");

        // LLM call — under the same trace as sender
        client.chat().completions().create(params);
    });
}
```

---

## How Auto-Tracing Works (Behind the Scenes)

When an HTTP request arrives at a Spring Boot endpoint:

1. **`beginHttpRequest`** fires (ByteBuddy intercept on `DispatcherServlet`)
   - Creates `HttpContext` with a new traceId + spanId
   - Creates `ObserveContext` (ThreadLocal) bridging to it
   - Reads `traceparent` header → sets `remoteTraceId` if present
   - Reads `baggage` header → copies attributes into context

2. **Your controller code runs**
   - `setAttribute()` stores on the `ObserveContext`
   - LLM calls are intercepted → recorded as generations under this trace
   - `getBaggage()` reads from the `ObserveContext`

3. **`endHttpRequest`** fires
   - If LLM calls happened → creates the trace + span on the dashboard
   - If no LLM calls → no trace created (avoids noise from health checks, static resources)

**Key behavior:** If you use `withTrace` inside an HTTP handler, the auto-tracer does NOT create a duplicate trace. The `withTrace` scope takes ownership.

---

## Attribute Key Prefixing

To match the Node SDK behavior and ensure the server correctly categorizes attributes:

| Key type | Example | Stored as | Dashboard shows |
|----------|---------|-----------|----------------|
| Known keys | `session.id`, `user.id` | `session.id`, `user.id` | First-class fields |
| Custom keys | `environment`, `feature` | `AIOPS_INTERNAL.metadata.environment` | `environment` (prefix stripped) |

The server strips `AIOPS_INTERNAL.metadata.` when displaying in the dashboard, so users see clean key names.

---

## Node SDK Parity

The Java SDK's context propagation API is fully compatible with the Node SDK:

| Feature | Node SDK | Java SDK | Parity |
|---------|---------|----------|--------|
| `setAttribute` | ✓ | ✓ | ✓ |
| `getBaggage` | ✓ | ✓ | ✓ |
| `setBaggage` | ✓ | ✓ | ✓ |
| `withTrace` | ✓ (async + sync) | ✓ (Callable + Runnable) | ✓ |
| Key prefixing | `AIOPS_INTERNAL.metadata.*` | `AIOPS_INTERNAL.metadata.*` | ✓ |
| `trace.id` in baggage | ✓ | ✓ | ✓ |
| W3C traceparent format | ✓ | ✓ | ✓ |
| W3C baggage format | ✓ | ✓ | ✓ |
| JSON carrier format | `{"traceparent":"...","baggage":"..."}` | `{"traceparent":"...","baggage":"..."}` | ✓ |

**Cross-SDK propagation works**: A Node service can send baggage to a Java service (and vice versa) — the format is identical.

---

## How to Run the Test Cases

```bash
# Start Service B (port 8081)
SERVER_PORT=8081 ./gradlew bootRun

# Start Service A (port 8080) — in another terminal
./gradlew bootRun

# Test 1: HTTP → HTTP (headers)
curl -s -X POST http://localhost:8080/test1/service-a \
  -H 'Content-Type: application/json' \
  -d '{"prompt":"What is tracing?","userId":"nitesh","sessionId":"sess-abc"}' | python3 -m json.tool

# Test 2: HTTP → HTTP (body, withTrace)
curl -s -X POST http://localhost:8080/test2/service-a \
  -H 'Content-Type: application/json' \
  -d '{"prompt":"What is tracing?","userId":"nitesh","sessionId":"sess-abc"}' | python3 -m json.tool

# Test 3: HTTP Server → Plain Java
curl -s -X POST http://localhost:8080/test3/service-a \
  -H 'Content-Type: application/json' \
  -d '{"prompt":"What is tracing?","userId":"nitesh","sessionId":"sess-abc"}' | python3 -m json.tool

# Test 4: Plain Java → HTTP Server
curl -s -X POST http://localhost:8080/test4/trigger \
  -H 'Content-Type: application/json' \
  -d '{"prompt":"What is tracing?","userId":"nitesh","sessionId":"sess-abc"}' | python3 -m json.tool

# Test 5: Plain Java → Plain Java
curl -s -X POST http://localhost:8080/test5/trigger \
  -H 'Content-Type: application/json' \
  -d '{"prompt":"What is tracing?","userId":"nitesh","sessionId":"sess-abc"}' | python3 -m json.tool
```
