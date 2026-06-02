package com.browserstack.sample;

import com.browserstack.aisdk.Media;
import com.browserstack.aisdk.TestOps;
import com.browserstack.aisdk.eval.model.*;
import com.browserstack.aisdk.tracing.*;
import com.browserstack.aisdk.tracing.model.*;
import com.google.genai.Client;
import com.google.genai.types.GenerateContentResponse;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.ChatModel;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.nio.file.Files;
import java.util.*;

@Controller
public class DemoController {

    private final TestOps sdk;

    public DemoController(TestOps sdk) {
        this.sdk = sdk;
    }

    @GetMapping("/")
    public String index() {
        return "index";
    }

    // ── F8: LLM Span Filter demo ──────────────────────────────────────────
    // Two endpoints to demonstrate AISDK_FILTER_NON_LLM_HTTP:
    //   GET  /health   — pure HTTP, no LLM call → with filter ON, NO span is exported
    //   POST /f8/chat  — HTTP + OpenAI call    → with filter ON, BOTH HTTP root + generation
    //                                            child ARE exported
    //   POST /f8/chat?disableFilter=true       — bypasses the SDK-level filter so you can
    //                                            visually contrast the two modes
    @GetMapping("/health")
    @ResponseBody
    public Map<String, Object> health() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", "ok");
        m.put("timestamp", System.currentTimeMillis());
        m.put("hint", "This endpoint does NOT call any LLM. " +
            "If AISDK_FILTER_NON_LLM_HTTP=true (default), no trace should land in TestOps for this hit.");
        return m;
    }

    @PostMapping("/f8/chat")
    @ResponseBody
    public Map<String, Object> f8Chat(@RequestBody Map<String, String> body) {
        String prompt = body.getOrDefault("prompt", "Reply with exactly: f8-llm-ok");
        String apiKey = SampleApp.env("OPENAI_API_KEY");
        Map<String, Object> result = new LinkedHashMap<>();
        if (apiKey == null || apiKey.isBlank()) {
            result.put("error", "OPENAI_API_KEY not set. Configure it to exercise the LLM path.");
            return result;
        }
        OpenAIClient client = OpenAIOkHttpClient.builder().apiKey(apiKey).build();
        ChatCompletion completion = client.chat().completions().create(
            ChatCompletionCreateParams.builder()
                .model(ChatModel.GPT_4O_MINI)
                .addUserMessage(prompt)
                .maxCompletionTokens(40L)
                .build());
        result.put("model", completion.model());
        result.put("response", completion.choices().get(0).message().content().orElse(""));
        result.put("hint", "This endpoint DOES call OpenAI. Filter keeps both HTTP root + generation.");
        return result;
    }

    // ── Auto-Tracing ──────────────────────────────────────────────────────

    @PostMapping("/auto-trace/openai")
    @ResponseBody
    public Map<String, Object> autoTraceOpenAI(@RequestBody Map<String, String> body) {
        String prompt = body.getOrDefault("prompt", "Hello!");
        String apiKey = SampleApp.env("OPENAI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Map.of("error", "OPENAI_API_KEY not set");
        }

        try {
            OpenAIClient client = OpenAIOkHttpClient.builder().apiKey(apiKey).build();
            ChatCompletion result = client.chat().completions().create(
                ChatCompletionCreateParams.builder()
                    .model(ChatModel.GPT_4O_MINI)
                    .addUserMessage(prompt)
                    .maxCompletionTokens(200L)
                    .build()
            );

            String response = result.choices().get(0).message().content().orElse("(no content)");
            sdk.flush();

            return Map.of(
                "provider", "OpenAI (Direct)",
                "model", "gpt-4o-mini",
                "prompt", prompt,
                "response", response,
                "status", "auto-traced"
            );
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    @PostMapping("/auto-trace/anthropic")
    @ResponseBody
    public Map<String, Object> autoTraceAnthropic(@RequestBody Map<String, String> body) {
        String prompt = body.getOrDefault("prompt", "Hello!");
        String apiKey = SampleApp.env("ANTHROPIC_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Map.of("error", "ANTHROPIC_API_KEY not set");
        }

        try {
            com.anthropic.client.AnthropicClient client = com.anthropic.client.okhttp.AnthropicOkHttpClient.builder()
                .apiKey(apiKey).build();
            com.anthropic.models.messages.Message result = client.messages().create(
                com.anthropic.models.messages.MessageCreateParams.builder()
                    .model(com.anthropic.models.messages.Model.CLAUDE_HAIKU_4_5)
                    .maxTokens(200L)
                    .addUserMessage(prompt)
                    .build()
            );

            String response = result.content().stream()
                .filter(b -> b.isText())
                .map(b -> b.asText().text())
                .findFirst().orElse("(no content)");
            sdk.flush();

            return Map.of(
                "provider", "Anthropic (Direct)",
                "model", "claude-haiku-4.5",
                "prompt", prompt,
                "response", response,
                "status", "auto-traced"
            );
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    @PostMapping("/auto-trace/langchain4j")
    @ResponseBody
    public Map<String, Object> autoTraceLangChain4j(@RequestBody Map<String, String> body) {
        String prompt = body.getOrDefault("prompt", "Hello!");
        String apiKey = SampleApp.env("OPENAI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Map.of("error", "OPENAI_API_KEY not set");
        }

        try {
            var model = OpenAiChatModel.builder()
                .apiKey(apiKey)
                .modelName("gpt-4o-mini")
                .maxTokens(200)
                .build();

            // LangChain4j 1.x: .chat() replaces .generate()
            var resp = model.chat(List.of(UserMessage.from(prompt)));
            String response = resp.aiMessage().text();
            sdk.flush();

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("provider", "LangChain4j + OpenAI");
            result.put("model", "gpt-4o-mini");
            result.put("prompt", prompt);
            result.put("response", response);
            if (resp.tokenUsage() != null) {
                result.put("tokens", Map.of(
                    "input", resp.tokenUsage().inputTokenCount(),
                    "output", resp.tokenUsage().outputTokenCount()
                ));
            }
            result.put("status", "auto-traced");
            return result;
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    @PostMapping("/auto-trace/langchain4j-anthropic")
    @ResponseBody
    public Map<String, Object> autoTraceLangChain4jAnthropic(@RequestBody Map<String, String> body) {
        String prompt = body.getOrDefault("prompt", "Hello!");
        String apiKey = SampleApp.env("ANTHROPIC_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Map.of("error", "ANTHROPIC_API_KEY not set");
        }

        try {
            var model = AnthropicChatModel.builder()
                .apiKey(apiKey)
                .modelName("claude-haiku-4-5-20251001")
                .maxTokens(200)
                .build();

            // LangChain4j 1.x: .chat() replaces .generate()
            var resp = model.chat(List.of(UserMessage.from(prompt)));
            String response = resp.aiMessage().text();
            sdk.flush();

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("provider", "LangChain4j + Anthropic");
            result.put("model", "claude-haiku-4.5");
            result.put("prompt", prompt);
            result.put("response", response);
            if (resp.tokenUsage() != null) {
                result.put("tokens", Map.of(
                    "input", resp.tokenUsage().inputTokenCount(),
                    "output", resp.tokenUsage().outputTokenCount()
                ));
            }
            result.put("status", "auto-traced");
            return result;
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    @PostMapping("/auto-trace/bedrock")
    @ResponseBody
    public Map<String, Object> autoTraceBedrock(@RequestBody Map<String, String> body) {
        String prompt = body.getOrDefault("prompt", "Hello!");
        String accessKey = SampleApp.env("AWS_ACCESS_KEY_ID");
        String secretKey = SampleApp.env("AWS_SECRET_ACCESS_KEY");
        if (accessKey == null || accessKey.isBlank() || secretKey == null || secretKey.isBlank()) {
            return Map.of("error", "AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY not set");
        }
        String region = SampleApp.env("AWS_REGION");
        if (region == null || region.isBlank()) region = "us-east-1";
        String modelId = body.getOrDefault("model", "anthropic.claude-3-5-haiku-20241022-v1:0");

        try {
            BedrockRuntimeClient client = BedrockRuntimeClient.builder()
                .region(Region.of(region))
                .credentialsProvider(StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(accessKey, secretKey)))
                .build();

            ConverseResponse resp = client.converse(req -> req
                .modelId(modelId)
                .messages(Message.builder()
                    .role(ConversationRole.USER)
                    .content(ContentBlock.fromText(prompt))
                    .build())
                .inferenceConfig(c -> c.maxTokens(200)));

            String response = resp.output().message().content().get(0).text();
            sdk.flush();

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("provider", "AWS Bedrock (Converse)");
            result.put("model", modelId);
            result.put("region", region);
            result.put("prompt", prompt);
            result.put("response", response);
            if (resp.usage() != null) {
                result.put("tokens", Map.of(
                    "input", resp.usage().inputTokens(),
                    "output", resp.usage().outputTokens()
                ));
            }
            result.put("status", "auto-traced");
            return result;
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    @PostMapping("/auto-trace/gemini")
    @ResponseBody
    public Map<String, Object> autoTraceGemini(@RequestBody Map<String, String> body) {
        String prompt = body.getOrDefault("prompt", "Hello!");
        String apiKey = SampleApp.env("GEMINI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) apiKey = SampleApp.env("GOOGLE_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Map.of("error", "GEMINI_API_KEY (or GOOGLE_API_KEY) not set");
        }
        String modelId = body.getOrDefault("model", "gemini-2.0-flash");

        try {
            Client client = Client.builder().apiKey(apiKey).build();
            GenerateContentResponse resp = client.models.generateContent(modelId, prompt, null);
            String response = resp.text();
            sdk.flush();

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("provider", "Google Gemini");
            result.put("model", modelId);
            result.put("prompt", prompt);
            result.put("response", response);
            if (resp.usageMetadata() != null && resp.usageMetadata().isPresent()) {
                var usage = resp.usageMetadata().get();
                Map<String, Object> tokens = new LinkedHashMap<>();
                usage.promptTokenCount().ifPresent(t -> tokens.put("input", t));
                usage.candidatesTokenCount().ifPresent(t -> tokens.put("output", t));
                if (!tokens.isEmpty()) result.put("tokens", tokens);
            }
            result.put("status", "auto-traced");
            return result;
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    @PostMapping("/auto-trace/springai")
    @ResponseBody
    public Map<String, Object> autoTraceSpringAI(@RequestBody Map<String, String> body) {
        String prompt = body.getOrDefault("prompt", "Hello!");
        String apiKey = SampleApp.env("OPENAI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Map.of("error", "OPENAI_API_KEY not set");
        }

        try {
            var openAiApi = new org.springframework.ai.openai.api.OpenAiApi.Builder()
                .apiKey(apiKey).build();
            var chatModel = org.springframework.ai.openai.OpenAiChatModel.builder()
                .openAiApi(openAiApi)
                .defaultOptions(org.springframework.ai.openai.OpenAiChatOptions.builder()
                    .model("gpt-4o-mini")
                    .maxTokens(200)
                    .build())
                .build();

            // Use ChatClient fluent API (recommended Spring AI 1.1+ pattern)
            String response = org.springframework.ai.chat.client.ChatClient.create(chatModel)
                .prompt(prompt)
                .call()
                .content();

            sdk.flush();

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("provider", "Spring AI + OpenAI");
            result.put("model", "gpt-4o-mini");
            result.put("prompt", prompt);
            result.put("response", response);
            result.put("status", "auto-traced");
            return result;
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    // ── Manual Tracing ────────────────────────────────────────────────────

    @PostMapping("/manual-trace")
    @ResponseBody
    public Map<String, Object> manualTrace(@RequestBody Map<String, String> body) {
        String traceName = body.getOrDefault("traceName", "sample-trace");
        String spanName = body.getOrDefault("spanName", "sample-span");
        String input = body.getOrDefault("input", "test input");
        String output = body.getOrDefault("output", "test output");

        TraceManager tm = sdk.traceManager();

        Trace trace = tm.trace(TraceBody.builder()
            .name(traceName)
            .input(input)
            .sessionId("web-session-" + System.currentTimeMillis())
            .userId("demo-user")
            .build());

        Span span = trace.span(SpanBody.builder()
            .name(spanName)
            .input(input)
            .build());

        Generation gen = span.generation(GenerationBody.builder()
            .name("llm-call")
            .model("gpt-4o-mini")
            .input(input)
            .output(output)
            .usage(Usage.builder().input(50).output(80).total(130).build())
            .build());
        gen.end();

        // Event primitive — fire-and-forget marker on the timeline. No update / end.
        span.event(EventBody.builder()
            .name("post-llm-checkpoint")
            .input(Map.of("note", "useful for marking milestones inside a span"))
            .build());

        span.end(SpanBody.builder().output(output).build());

        trace.score(ScoreBody.builder()
            .name("quality")
            .value(0.95)
            .comment("High quality response")
            .build());

        trace.update(TraceBody.builder().output(output).build());

        tm.flush();

        return Map.of(
            "traceId", trace.id,
            "traceUrl", trace.getTraceUrl(),
            "spanId", span.id,
            "generationId", gen.id,
            "status", "created"
        );
    }

    // ── PII Demo ──────────────────────────────────────────────────────────
    // GET /pii-demo serves the demo page; POST /pii-demo creates a trace with
    // PII in the input/output — the SDK's mask() function (configured in
    // SampleApp.testOps()) redacts it before the trace reaches the backend.

    @GetMapping("/pii-demo")
    public String piiDemoPage() {
        return "pii-demo";
    }

    @PostMapping("/pii-demo")
    @ResponseBody
    public Map<String, Object> piiDemo(@RequestBody Map<String, String> body) {
        String input = body.getOrDefault("input",
            "My name is John Doe, email me at john.doe@example.com or call 555-123-4567. " +
            "SSN: 123-45-6789. Card: 4111-1111-1111-1111.");
        String output = body.getOrDefault("output",
            "Reply sent to john.doe@example.com — thank you for your message.");

        TraceManager tm = sdk.traceManager();

        Trace trace = tm.trace(TraceBody.builder()
            .name("pii-demo")
            .input(input)
            .userId("demo-user")
            .sessionId("pii-demo-session")
            .build());

        Span span = trace.span(SpanBody.builder()
            .name("process-customer-message")
            .input(Map.of("rawText", input))
            .build());
        span.end(SpanBody.builder().output(output).build());

        trace.update(TraceBody.builder().output(output).build());
        tm.flush();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("traceId", trace.id);
        result.put("traceUrl", trace.getTraceUrl());
        result.put("originalInput", input);
        result.put("originalOutput", output);
        result.put("note", "PII in the trace will appear as [REDACTED-*] in TestOps UI. " +
            "The mask function is wired in SampleApp.testOps() via TestOps.fromEnv(PII_SCRUBBER).");
        result.put("status", "sent");
        return result;
    }

    // ── Datasets CRUD ─────────────────────────────────────────────────────

    @PostMapping("/datasets/create")
    @ResponseBody
    public Map<String, Object> createDataset(@RequestBody Map<String, String> body) {
        String name = body.getOrDefault("name", "sample-dataset-" + System.currentTimeMillis());
        String description = body.getOrDefault("description", "Created from sample app");

        DatasetResponse ds = sdk.datasets().create(name, description);
        return Map.of("id", ds.getId(), "name", ds.getName(), "status", "created");
    }

    @PostMapping("/datasets/add-items")
    @ResponseBody
    public Map<String, Object> addDatasetItems(@RequestBody Map<String, Object> body) {
        String datasetName = (String) body.get("datasetName");
        @SuppressWarnings("unchecked")
        List<Map<String, String>> items = (List<Map<String, String>>) body.get("items");

        List<CreateDatasetItemRequest> requests = new ArrayList<>();
        for (Map<String, String> item : items) {
            requests.add(CreateDatasetItemRequest.builder()
                .input(item.get("input"))
                .expectedOutput(item.get("expectedOutput"))
                .build());
        }

        CreateDatasetItemsResponse resp = sdk.datasets().createItems(CreateItemsRequest.builder()
            .datasetName(datasetName).items(requests).build());
        return Map.of("itemCount", resp.getItemCount(), "status", "added");
    }

    @PostMapping("/datasets/upload-csv")
    @ResponseBody
    public Map<String, Object> uploadDatasetCsv(
            @RequestParam("datasetName") String datasetName,
            @RequestParam("file") MultipartFile file) {
        try {
            File tempFile = Files.createTempFile("dataset-", ".csv").toFile();
            file.transferTo(tempFile);
            CreateDatasetItemsResponse resp = sdk.datasets().createItems(CreateItemsRequest.builder()
                .datasetName(datasetName).fileUrl(tempFile.getAbsolutePath()).build());
            tempFile.delete();
            return Map.of("itemCount", resp.getItemCount(), "status", "uploaded");
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    @GetMapping("/datasets/list")
    @ResponseBody
    public Map<String, Object> listDatasets() {
        ListDatasetsResponse resp = sdk.datasets().list();
        List<Map<String, Object>> datasets = new ArrayList<>();
        if (resp.getData() != null) {
            for (DatasetResponse ds : resp.getData()) {
                datasets.add(Map.of("id", ds.getId(), "name", ds.getName()));
            }
        }
        return Map.of("datasets", datasets, "count", datasets.size());
    }

    // ── Prompts CRUD ──────────────────────────────────────────────────────

    @PostMapping("/prompts/create-text")
    @ResponseBody
    public Map<String, Object> createTextPrompt(@RequestBody Map<String, Object> body) {
        String name = (String) body.getOrDefault("name", "sample-prompt-" + System.currentTimeMillis());
        String template = (String) body.getOrDefault("template", "Answer: {{input}}");
        @SuppressWarnings("unchecked")
        List<String> labels = (List<String>) body.getOrDefault("labels", List.of("latest"));

        PromptResponse resp = sdk.prompts().create(CreatePromptRequest.builder()
            .name(name).type("text").prompt(template).labels(labels).build());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", resp.getName());
        result.put("version", resp.getVersion());
        result.put("type", "text");
        result.put("labels", resp.getLabels());
        result.put("status", "created");
        return result;
    }

    @PostMapping("/prompts/create-chat")
    @ResponseBody
    public Map<String, Object> createChatPrompt(@RequestBody Map<String, Object> body) {
        String name = (String) body.getOrDefault("name", "sample-chat-prompt-" + System.currentTimeMillis());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> messages = (List<Map<String, Object>>) body.get("messages");
        @SuppressWarnings("unchecked")
        List<String> labels = (List<String>) body.getOrDefault("labels", List.of("latest"));

        if (messages == null || messages.isEmpty()) {
            return Map.of("error", "messages are required");
        }

        PromptResponse resp = sdk.prompts().create(CreatePromptRequest.builder()
            .name(name).type("chat").prompt(messages).labels(labels).build());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", resp.getName());
        result.put("version", resp.getVersion());
        result.put("type", "chat");
        result.put("labels", resp.getLabels());
        result.put("status", "created");
        return result;
    }

    // ── Prompt Compile ─────────────────────────────────────────────────

    @PostMapping("/prompts/compile-text")
    @ResponseBody
    public Map<String, Object> compileTextPrompt(@RequestBody Map<String, Object> body) {
        String name = (String) body.getOrDefault("name", "sample-compile-" + System.currentTimeMillis());
        String template = (String) body.getOrDefault("template", "Hello {{name}}, welcome to {{city}}!");
        @SuppressWarnings("unchecked")
        Map<String, Object> variables = (Map<String, Object>) body.getOrDefault("variables", Map.of());

        // Create prompt, then compile it
        PromptResponse resp = sdk.prompts().create(CreatePromptRequest.builder()
            .name(name).type("text").prompt(template).labels(List.of("latest")).build());
        Object compiled = resp.compile(variables);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", resp.getName());
        result.put("version", resp.getVersion());
        result.put("template", template);
        result.put("variables", variables);
        result.put("compiled", compiled);
        return result;
    }

    @PostMapping("/prompts/compile-chat")
    @ResponseBody
    public Map<String, Object> compileChatPrompt(@RequestBody Map<String, Object> body) {
        String name = (String) body.getOrDefault("name", "sample-chat-compile-" + System.currentTimeMillis());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> messages = (List<Map<String, Object>>) body.get("messages");
        @SuppressWarnings("unchecked")
        Map<String, Object> variables = (Map<String, Object>) body.getOrDefault("variables", Map.of());

        if (messages == null || messages.isEmpty()) {
            return Map.of("error", "messages are required");
        }

        PromptResponse resp = sdk.prompts().create(CreatePromptRequest.builder()
            .name(name).type("chat").prompt(messages).labels(List.of("latest")).build());
        Object compiled = resp.compile(variables);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", resp.getName());
        result.put("version", resp.getVersion());
        result.put("template", messages);
        result.put("variables", variables);
        result.put("compiled", compiled);
        return result;
    }

    @PostMapping("/prompts/get-and-compile")
    @ResponseBody
    public Map<String, Object> getAndCompilePrompt(@RequestBody Map<String, Object> body) {
        String name = (String) body.get("name");
        @SuppressWarnings("unchecked")
        Map<String, Object> variables = (Map<String, Object>) body.getOrDefault("variables", Map.of());

        if (name == null || name.isBlank()) {
            return Map.of("error", "name is required");
        }

        PromptResponse resp = sdk.prompts().get(name);
        Object compiled = resp.compile(variables);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", resp.getName());
        result.put("version", resp.getVersion());
        result.put("type", resp.getType());
        result.put("compiled", compiled);
        return result;
    }

    // ── Media ────────────────────────────────────────────────────────────

    @PostMapping("/media/from-text")
    @ResponseBody
    public Map<String, Object> mediaFromText(@RequestBody Map<String, String> body) {
        String text = body.getOrDefault("text", "Hello from Media class!");
        byte[] bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Media media = Media.fromBytes(bytes, "text/plain");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contentType", media.getContentType());
        result.put("size", media.getContentBytes().length);
        result.put("source", media.getSource());
        result.put("base64", media.toBase64());
        result.put("dataUri", media.toDataUri());
        return result;
    }

    @PostMapping("/media/upload")
    @ResponseBody
    public Map<String, Object> mediaUpload(@RequestParam("file") MultipartFile file) {
        try {
            String contentType = file.getContentType() != null ? file.getContentType() : "application/octet-stream";
            Media media = Media.fromBytes(file.getBytes(), contentType);

            String mediaTag = media.upload(sdk.getConfig());

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("contentType", media.getContentType());
            result.put("size", media.getContentBytes().length);
            result.put("mediaId", media.getMediaId());
            result.put("mediaTag", mediaTag);
            result.put("status", "uploaded");
            return result;
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    @PostMapping("/media/trace-with-media")
    @ResponseBody
    public Map<String, Object> traceWithMedia(@RequestBody Map<String, String> body) {
        String text = body.getOrDefault("text", "Sample media content");
        byte[] bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Media media = Media.fromBytes(bytes, "text/plain");

        TraceManager tm = sdk.traceManager();
        Trace trace = tm.trace(TraceBody.builder()
            .name("media-trace")
            .input(media.toDataUri())
            .metadata(Map.of("hasMedia", true, "mediaContentType", media.getContentType()))
            .build());

        trace.update(TraceBody.builder().output("Processed media of size " + bytes.length).build());
        tm.flush();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("traceId", trace.id);
        result.put("traceUrl", trace.getTraceUrl());
        result.put("mediaContentType", media.getContentType());
        result.put("mediaSize", bytes.length);
        result.put("status", "traced");
        return result;
    }

    // ── Experiments ───────────────────────────────────────────────────────

    @PostMapping("/experiments/create")
    @ResponseBody
    public Map<String, Object> createExperiment(@RequestBody Map<String, String> body) {
        String name = body.getOrDefault("name", "sample-experiment-" + System.currentTimeMillis());
        String description = body.getOrDefault("description", "");
        String evaluatorListId = body.get("evaluatorListId");
        String promptId = body.get("promptId");
        String datasetId = body.get("datasetId");
        String datasetRunTagId = body.get("datasetRunTagId");

        CreateExperimentRequest.Builder builder = CreateExperimentRequest.builder()
            .name(name)
            .description(description)
            .evaluatorListId(evaluatorListId);

        if (datasetRunTagId != null && !datasetRunTagId.isBlank()) {
            builder.datasetRunTagId(datasetRunTagId);
        } else {
            builder.promptId(promptId).datasetId(datasetId);
        }

        ExperimentResponse resp = sdk.experiments().create(builder.build());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", resp.getId());
        result.put("name", resp.getName());
        result.put("status", "created");
        return result;
    }

    @GetMapping("/experiments/list")
    @ResponseBody
    public Map<String, Object> listExperiments() {
        ListExperimentsResponse resp = sdk.experiments().list();
        List<Map<String, Object>> experiments = new ArrayList<>();
        if (resp.getExperiments() != null) {
            for (ExperimentResponse e : resp.getExperiments()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", e.getId());
                m.put("name", e.getName());
                m.put("description", e.getDescription());
                experiments.add(m);
            }
        }
        return Map.of("experiments", experiments, "count", experiments.size());
    }

    @PostMapping("/experiments/run")
    @ResponseBody
    public Map<String, Object> runExperiment(@RequestBody Map<String, String> body) {
        String experimentId = body.get("experimentId");
        if (experimentId == null || experimentId.isBlank()) {
            return Map.of("error", "experimentId is required");
        }

        CreateExperimentRunRequest req = CreateExperimentRunRequest.builder()
            .experimentId(experimentId)
            .build();

        ExperimentRunResponse resp = sdk.experimentRuns().create(req);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", resp.getId());
        result.put("status", resp.getStatus());
        result.put("experimentId", resp.getExperimentId());
        return result;
    }

    // ── Evaluator Lists ───────────────────────────────────────────────────

    @GetMapping("/evaluator-lists/list")
    @ResponseBody
    public Map<String, Object> listEvaluatorLists() {
        ListEvaluatorListsResponse resp = sdk.evaluatorLists().list();
        List<Map<String, Object>> lists = new ArrayList<>();
        if (resp.getEvaluators() != null) {
            for (EvaluatorListResponse el : resp.getEvaluators()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", el.getId());
                m.put("name", el.getName());
                lists.add(m);
            }
        }
        return Map.of("evaluatorLists", lists, "count", lists.size());
    }

    // ── Evaluation Execution ──────────────────────────────────────────────

    @PostMapping("/eval/execute")
    @ResponseBody
    public Map<String, Object> evalExecute(@RequestBody Map<String, String> body) {
        String metric = body.getOrDefault("metric", "answer_relevance");
        String input = body.getOrDefault("input", "What is the capital of France?");
        String output = body.getOrDefault("output", "The capital of France is Paris.");
        String expected = body.getOrDefault("expectedOutput", "Paris");

        EvaluationExecutionResponse resp = sdk.evaluationExecution().evaluate(
            EvaluationExecutionRequest.builder()
                .evaluators(List.of(
                    EvaluationExecutionRequest.EvaluatorSpec.builder()
                        .metricName(metric)
                        .build()
                ))
                .data(EvaluationExecutionRequest.EvaluationData.builder()
                    .input(input)
                    .output(output)
                    .expectedOutput(expected)
                    .build())
                .build()
        );

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", resp.isSuccess());
        result.put("jobId", resp.getJobId());
        if (resp.getResults() != null) {
            List<Map<String, Object>> results = new ArrayList<>();
            for (EvaluationExecutionResponse.EvaluationResult r : resp.getResults()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("evaluator", r.getEvaluator());
                m.put("score", r.getScore());
                m.put("reasoning", r.getReasoning());
                results.add(m);
            }
            result.put("results", results);
        }
        return result;
    }
}
