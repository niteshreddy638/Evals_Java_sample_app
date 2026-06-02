package com.browserstack.sample;

import com.browserstack.aisdk.TestOps;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/agent")
public class AgentController {

    private final TestOps sdk;

    public AgentController(TestOps sdk) {
        this.sdk = sdk;
    }

    @PostMapping("/chat")
    public Map<String, Object> chat(@RequestBody Map<String, String> body) {
        String question = body.getOrDefault("question", "Hello!");

        String apiKey = SampleApp.env("OPENAI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Map.of("error", "OPENAI_API_KEY not set");
        }

        try {
            // Build Spring AI OpenAI chat model
            OpenAiApi openAiApi = new OpenAiApi.Builder().apiKey(apiKey).build();
            OpenAiChatModel chatModel = OpenAiChatModel.builder()
                .openAiApi(openAiApi)
                .defaultOptions(OpenAiChatOptions.builder()
                    .model("gpt-4o-mini")
                    .maxTokens(1000)
                    .build())
                .build();

            // Create tools
            AgentTools tools = new AgentTools();

            // Call ChatClient with tools — Spring AI handles the tool-calling loop.
            // Auto-tracing via sdk.observe().init() handles ALL trace hierarchy:
            //   agent-chat (trace)
            //     ├── LLM generation (initial call)
            //     ├── tool-call: toolName (span per tool)
            //     ├── LLM generation (synthesis)
            //     └── ...
            ChatResponse chatResponse = ChatClient.create(chatModel)
                .prompt(question)
                .tools(tools)
                .call()
                .chatResponse();

            String answer = chatResponse.getResult().getOutput().getText();

            // Extract tool call info for the UI response
            List<Map<String, Object>> toolCallsInfo = extractToolCallInfo(chatResponse);

            sdk.traceManager().flush();

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("answer", answer);
            result.put("question", question);
            result.put("toolCalls", toolCallsInfo);
            return result;

        } catch (Exception e) {
            return Map.of("error", "Agent failed: " + e.getMessage());
        }
    }

    @GetMapping("/tools")
    public Map<String, Object> listTools() {
        List<Map<String, String>> tools = List.of(
            Map.of("name", "getCurrentDateTime",
                   "description", "Get the current date and time"),
            Map.of("name", "getWeather",
                   "description", "Get weather for a city (mock data)"),
            Map.of("name", "calculate",
                   "description", "Evaluate math expressions"),
            Map.of("name", "searchWeb",
                   "description", "Search the web for information (mock data)"),
            Map.of("name", "convertUnits",
                   "description", "Convert between units (length, weight, temperature)")
        );
        return Map.of("tools", tools, "count", tools.size());
    }

    private List<Map<String, Object>> extractToolCallInfo(ChatResponse response) {
        List<Map<String, Object>> toolCalls = new ArrayList<>();
        try {
            var result = response.getResult();
            if (result != null && result.getOutput() != null) {
                var toolCallsList = result.getOutput().getToolCalls();
                if (toolCallsList != null) {
                    for (var tc : toolCallsList) {
                        Map<String, Object> info = new LinkedHashMap<>();
                        info.put("name", tc.name());
                        info.put("arguments", tc.arguments());
                        toolCalls.add(info);
                    }
                }
            }
        } catch (Exception ignored) {
            // Tool calls may have already been resolved by ChatClient
        }
        return toolCalls;
    }
}
