package com.browserstack.sample;

import com.browserstack.aisdk.TestOps;
import com.browserstack.aisdk.observe.Observe;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.ChatModel;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;

/**
 * Plain Java tracer — NOT an HTTP server. Runs as a standalone main().
 * Requires Observe.withTrace() since there's no HTTP auto-tracing.
 *
 * Usage:
 *   # Create a new trace (Service A)
 *   ./gradlew runPlain
 *
 *   # Link to an existing trace (Service B) — pass baggage from Service A
 *   ./gradlew runPlain -Pbaggage='{"traceparent":"00-...","baggage":"user.id=nitesh,..."}'
 */
public class PlainJavaTracer {

  public static void main(String[] args) {
    // Parse args: --baggage <string> and --name <string>
    String incomingBaggage = null;
    String traceName = "plain-java-service";
    String prompt = "What is distributed tracing?";

    for (int i = 0; i < args.length; i++) {
      if ("--baggage".equals(args[i]) && i + 1 < args.length) {
        incomingBaggage = args[++i];
      } else if ("--name".equals(args[i]) && i + 1 < args.length) {
        traceName = args[++i];
      } else if ("--prompt".equals(args[i]) && i + 1 < args.length) {
        prompt = args[++i];
      }
    }

    String apiKey = SampleApp.env("OPENAI_API_KEY");
    if (apiKey == null || apiKey.isBlank()) {
      System.err.println("ERROR: OPENAI_API_KEY not set");
      System.exit(1);
    }

    // Initialize SDK
    TestOps sdk = TestOps.fromEnv();
    sdk.observe().init();

    System.out.println("╔═══════════════════════════════════════════════════╗");
    System.out.println("║  Plain Java Tracer (no HTTP server)              ║");
    System.out.println("╚═══════════════════════════════════════════════════╝");
    System.out.println("  Name:     " + traceName);
    System.out.println("  Baggage:  " + (incomingBaggage != null ? "linking to existing trace" : "creating NEW trace"));
    System.out.println();

    final String p = prompt;
    final String finalTraceName = traceName;

    try {
      // withTrace IS required — no HTTP auto-tracing in plain Java
      Observe.withTrace(traceName, incomingBaggage, () -> {
        Observe.setAttribute("user.id", "nitesh");
        Observe.setAttribute("session.id", "sess-plain-" + System.currentTimeMillis());
        Observe.setAttribute("service.name", finalTraceName);

        // Make LLM call
        OpenAIClient client = OpenAIOkHttpClient.builder().apiKey(apiKey).build();
        ChatCompletion completion = client.chat().completions().create(
            ChatCompletionCreateParams.builder()
                .model(ChatModel.GPT_4O_MINI)
                .addUserMessage(p)
                .maxCompletionTokens(100L)
                .build()
        );
        String response = completion.choices().get(0).message().content().orElse("(no content)");
        System.out.println("  LLM response: " + response.substring(0, Math.min(response.length(), 120)) + "...");

        // Output baggage for downstream services
        String baggage = Observe.getBaggage();
        System.out.println();
        System.out.println("  ── Baggage (pass this to downstream service) ──");
        System.out.println("  " + baggage);
        System.out.println();
      });
    } catch (Exception e) {
      System.err.println("ERROR: " + e.getMessage());
    }

    sdk.traceManager().flush();
    sdk.traceManager().shutdown();
    System.out.println("  Done. Check the dashboard for the trace.");
  }
}
