package com.browserstack.sample;

import com.browserstack.aisdk.TestOps;
import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.anthropic.api.AnthropicApi;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.util.*;

/**
 * Comprehensive Spring AI demo controller exercising all major Spring AI patterns.
 * Every call goes through our SDK's auto-tracing (ByteBuddy instrumentation) so
 * traces appear in the BrowserStack dashboard automatically.
 *
 * Endpoints:
 *   POST /spring-ai/chat/openai          — Basic ChatModel.call() with OpenAI
 *   POST /spring-ai/chat/anthropic       — Basic ChatModel.call() with Anthropic
 *   POST /spring-ai/chatclient/openai    — ChatClient fluent API with advisors
 *   POST /spring-ai/chatclient/anthropic — ChatClient fluent API with Anthropic
 *   POST /spring-ai/structured           — Structured output (entity mapping)
 *   POST /spring-ai/template             — Prompt template with variables
 *   POST /spring-ai/tools                — Tool calling via ChatClient
 *   GET  /spring-ai/stream/openai        — Streaming SSE response (OpenAI)
 *   GET  /spring-ai/stream/anthropic     — Streaming SSE response (Anthropic)
 *   POST /spring-ai/multi-turn           — Multi-turn conversation
 */
@RestController
@RequestMapping("/spring-ai")
public class SpringAIController {

    private final TestOps sdk;

    public SpringAIController(TestOps sdk) {
        this.sdk = sdk;
    }

    // ── ChatModel.call() — low-level, auto-traced ───────────────────────────

    @PostMapping("/chat/openai")
    public Map<String, Object> chatOpenAI(@RequestBody Map<String, String> body) {
        String prompt = body.getOrDefault("prompt", "Hello!");
        String apiKey = SampleApp.env("OPENAI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Map.of("error", "OPENAI_API_KEY not set");
        }

        try {
            OpenAiChatModel chatModel = buildOpenAiModel(apiKey, "gpt-4o-mini", 200);
            ChatResponse resp = chatModel.call(new Prompt(prompt));
            String answer = resp.getResult().getOutput().getText();
            sdk.flush();

            return resultMap("Spring AI OpenAI", "gpt-4o-mini", prompt, answer, resp);
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    @PostMapping("/chat/anthropic")
    public Map<String, Object> chatAnthropic(@RequestBody Map<String, String> body) {
        String prompt = body.getOrDefault("prompt", "Hello!");
        String apiKey = SampleApp.env("ANTHROPIC_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Map.of("error", "ANTHROPIC_API_KEY not set");
        }

        try {
            AnthropicChatModel chatModel = buildAnthropicModel(apiKey, "claude-haiku-4-5-20251001", 200);
            ChatResponse resp = chatModel.call(new Prompt(prompt));
            String answer = resp.getResult().getOutput().getText();
            sdk.flush();

            return resultMap("Spring AI Anthropic", "claude-haiku-4.5", prompt, answer, resp);
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    // ── ChatClient fluent API — with SimpleLoggerAdvisor ────────────────────

    @PostMapping("/chatclient/openai")
    public Map<String, Object> chatClientOpenAI(@RequestBody Map<String, String> body) {
        String userMsg = body.getOrDefault("prompt", "Explain quantum computing in 2 sentences.");
        String systemMsg = body.getOrDefault("system", "You are a concise, helpful assistant.");
        String apiKey = SampleApp.env("OPENAI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Map.of("error", "OPENAI_API_KEY not set");
        }

        try {
            OpenAiChatModel chatModel = buildOpenAiModel(apiKey, "gpt-4o-mini", 300);

            // ChatClient.builder() with default system prompt + advisor
            ChatClient client = ChatClient.builder(chatModel)
                .defaultSystem(systemMsg)
                .defaultAdvisors(new SimpleLoggerAdvisor())
                .build();

            ChatResponse resp = client.prompt()
                .user(userMsg)
                .call()
                .chatResponse();

            String answer = resp.getResult().getOutput().getText();
            sdk.flush();

            Map<String, Object> result = resultMap("ChatClient + OpenAI", "gpt-4o-mini", userMsg, answer, resp);
            result.put("systemPrompt", systemMsg);
            result.put("advisor", "SimpleLoggerAdvisor");
            return result;
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    @PostMapping("/chatclient/anthropic")
    public Map<String, Object> chatClientAnthropic(@RequestBody Map<String, String> body) {
        String userMsg = body.getOrDefault("prompt", "Explain quantum computing in 2 sentences.");
        String systemMsg = body.getOrDefault("system", "You are a concise, helpful assistant.");
        String apiKey = SampleApp.env("ANTHROPIC_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Map.of("error", "ANTHROPIC_API_KEY not set");
        }

        try {
            AnthropicChatModel chatModel = buildAnthropicModel(apiKey, "claude-haiku-4-5-20251001", 300);

            ChatClient client = ChatClient.builder(chatModel)
                .defaultSystem(systemMsg)
                .defaultAdvisors(new SimpleLoggerAdvisor())
                .build();

            ChatResponse resp = client.prompt()
                .user(userMsg)
                .call()
                .chatResponse();

            String answer = resp.getResult().getOutput().getText();
            sdk.flush();

            Map<String, Object> result = resultMap("ChatClient + Anthropic", "claude-haiku-4.5", userMsg, answer, resp);
            result.put("systemPrompt", systemMsg);
            result.put("advisor", "SimpleLoggerAdvisor");
            return result;
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    // ── Structured Output — entity mapping ──────────────────────────────────

    record MovieRecommendation(String title, int year, String genre, String reason) {}

    @PostMapping("/structured")
    public Map<String, Object> structuredOutput(@RequestBody Map<String, String> body) {
        String genre = body.getOrDefault("genre", "sci-fi");
        String apiKey = SampleApp.env("OPENAI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Map.of("error", "OPENAI_API_KEY not set");
        }

        try {
            OpenAiChatModel chatModel = buildOpenAiModel(apiKey, "gpt-4o-mini", 500);
            ChatClient client = ChatClient.create(chatModel);

            MovieRecommendation movie = client.prompt()
                .user("Recommend one " + genre + " movie. Respond with JSON: {title, year, genre, reason}.")
                .call()
                .entity(MovieRecommendation.class);

            sdk.flush();

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("provider", "Spring AI Structured Output");
            result.put("requestedGenre", genre);
            result.put("movie", movie);
            result.put("status", "auto-traced");
            return result;
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    // ── Prompt Template with Variables ───────────────────────────────────────

    @PostMapping("/template")
    public Map<String, Object> promptTemplate(@RequestBody Map<String, String> body) {
        String topic = body.getOrDefault("topic", "Java");
        String level = body.getOrDefault("level", "beginner");
        String apiKey = SampleApp.env("OPENAI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Map.of("error", "OPENAI_API_KEY not set");
        }

        try {
            OpenAiChatModel chatModel = buildOpenAiModel(apiKey, "gpt-4o-mini", 300);
            ChatClient client = ChatClient.create(chatModel);

            String answer = client.prompt()
                .user(u -> u.text("Explain {topic} at a {level} level in 3 sentences.")
                    .param("topic", topic)
                    .param("level", level))
                .call()
                .content();

            sdk.flush();

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("provider", "Spring AI Template");
            result.put("topic", topic);
            result.put("level", level);
            result.put("answer", answer);
            result.put("status", "auto-traced");
            return result;
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    // ── Tool Calling via ChatClient ─────────────────────────────────────────

    @PostMapping("/tools")
    public Map<String, Object> toolCalling(@RequestBody Map<String, String> body) {
        String question = body.getOrDefault("question", "What's the weather in London and what time is it?");
        String apiKey = SampleApp.env("OPENAI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Map.of("error", "OPENAI_API_KEY not set");
        }

        try {
            OpenAiChatModel chatModel = buildOpenAiModel(apiKey, "gpt-4o-mini", 500);

            // Pass tool instances — Spring AI handles the tool-calling loop.
            // Auto-tracing captures: parent agent trace → LLM calls → tool spans
            ChatResponse resp = ChatClient.create(chatModel)
                .prompt(question)
                .tools(new AgentTools())
                .call()
                .chatResponse();

            String answer = resp.getResult().getOutput().getText();
            sdk.flush();

            Map<String, Object> result = resultMap("Spring AI Tools", "gpt-4o-mini", question, answer, resp);
            result.put("toolsAvailable", List.of(
                "getCurrentDateTime", "getWeather", "calculate", "searchWeb", "convertUnits"));
            return result;
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    // ── Streaming via SSE ───────────────────────────────────────────────────

    @GetMapping(value = "/stream/openai", produces = "text/event-stream")
    public Flux<String> streamOpenAI(@RequestParam(defaultValue = "Tell me a short joke") String prompt) {
        String apiKey = SampleApp.env("OPENAI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Flux.just("error: OPENAI_API_KEY not set");
        }

        OpenAiChatModel chatModel = buildOpenAiModel(apiKey, "gpt-4o-mini", 300);

        return ChatClient.create(chatModel)
            .prompt(prompt)
            .stream()
            .content()
            .doOnComplete(() -> sdk.flush());
    }

    @GetMapping(value = "/stream/anthropic", produces = "text/event-stream")
    public Flux<String> streamAnthropic(@RequestParam(defaultValue = "Tell me a short joke") String prompt) {
        String apiKey = SampleApp.env("ANTHROPIC_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Flux.just("error: ANTHROPIC_API_KEY not set");
        }

        AnthropicChatModel chatModel = buildAnthropicModel(apiKey, "claude-haiku-4-5-20251001", 300);

        return ChatClient.create(chatModel)
            .prompt(prompt)
            .stream()
            .content()
            .doOnComplete(() -> sdk.flush());
    }

    // ── Multi-Turn Conversation ─────────────────────────────────────────────

    @PostMapping("/multi-turn")
    public Map<String, Object> multiTurn(@RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        List<Map<String, String>> messages = (List<Map<String, String>>) body.get("messages");
        String provider = (String) body.getOrDefault("provider", "openai");

        if (messages == null || messages.isEmpty()) {
            return Map.of("error", "messages array is required");
        }

        try {
            org.springframework.ai.chat.model.ChatModel chatModel;
            String modelName;

            if ("anthropic".equalsIgnoreCase(provider)) {
                String apiKey = SampleApp.env("ANTHROPIC_API_KEY");
                if (apiKey == null || apiKey.isBlank()) return Map.of("error", "ANTHROPIC_API_KEY not set");
                chatModel = buildAnthropicModel(apiKey, "claude-haiku-4-5-20251001", 500);
                modelName = "claude-haiku-4.5";
            } else {
                String apiKey = SampleApp.env("OPENAI_API_KEY");
                if (apiKey == null || apiKey.isBlank()) return Map.of("error", "OPENAI_API_KEY not set");
                chatModel = buildOpenAiModel(apiKey, "gpt-4o-mini", 500);
                modelName = "gpt-4o-mini";
            }

            // Build message list for the prompt
            List<org.springframework.ai.chat.messages.Message> aiMessages = new ArrayList<>();
            for (Map<String, String> msg : messages) {
                String role = msg.getOrDefault("role", "user");
                String content = msg.getOrDefault("content", "");
                switch (role) {
                    case "system" -> aiMessages.add(new org.springframework.ai.chat.messages.SystemMessage(content));
                    case "assistant" -> aiMessages.add(new org.springframework.ai.chat.messages.AssistantMessage(content));
                    default -> aiMessages.add(new org.springframework.ai.chat.messages.UserMessage(content));
                }
            }

            ChatResponse resp = chatModel.call(new Prompt(aiMessages));
            String answer = resp.getResult().getOutput().getText();
            sdk.flush();

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("provider", "Spring AI Multi-Turn (" + provider + ")");
            result.put("model", modelName);
            result.put("messageCount", messages.size());
            result.put("response", answer);
            result.put("status", "auto-traced");
            return result;
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    // ── Helper Methods ──────────────────────────────────────────────────────

    private OpenAiChatModel buildOpenAiModel(String apiKey, String model, int maxTokens) {
        OpenAiApi api = new OpenAiApi.Builder().apiKey(apiKey).build();
        return OpenAiChatModel.builder()
            .openAiApi(api)
            .defaultOptions(OpenAiChatOptions.builder()
                .model(model)
                .maxTokens(maxTokens)
                .build())
            .build();
    }

    private AnthropicChatModel buildAnthropicModel(String apiKey, String model, int maxTokens) {
        AnthropicApi api = new AnthropicApi.Builder().apiKey(apiKey).build();
        return AnthropicChatModel.builder()
            .anthropicApi(api)
            .defaultOptions(AnthropicChatOptions.builder()
                .model(model)
                .maxTokens(maxTokens)
                .build())
            .build();
    }

    private Map<String, Object> resultMap(String provider, String model, String prompt, String answer, ChatResponse resp) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("provider", provider);
        result.put("model", model);
        result.put("prompt", prompt);
        result.put("response", answer);
        if (resp.getMetadata() != null && resp.getMetadata().getUsage() != null) {
            var usage = resp.getMetadata().getUsage();
            result.put("tokens", Map.of(
                "input", usage.getPromptTokens(),
                "output", usage.getCompletionTokens(),
                "total", usage.getTotalTokens()
            ));
        }
        result.put("status", "auto-traced");
        return result;
    }
}
