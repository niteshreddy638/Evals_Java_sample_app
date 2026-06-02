package com.browserstack.sample;

import com.browserstack.aisdk.TestOps;
import com.browserstack.aisdk.tracing.*;
import com.browserstack.aisdk.tracing.model.*;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.ChatModel;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.embeddings.CreateEmbeddingResponse;
import com.openai.models.embeddings.Embedding;
import com.openai.models.embeddings.EmbeddingCreateParams;
import com.openai.models.embeddings.EmbeddingModel;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/rag")
public class RagController {

    private final TestOps sdk;

    private final Map<String, List<VectorChunk>> vectorStore = new ConcurrentHashMap<>();
    private final Map<String, List<String>> ingestedUrls = new ConcurrentHashMap<>();

    public RagController(TestOps sdk) {
        this.sdk = sdk;
    }

    // ── Ingest URL ─────────────────────────────────────────────────────────

    @PostMapping("/ingest")
    public Map<String, Object> ingest(@RequestBody Map<String, String> body) {
        String url = body.get("url");
        String sessionId = body.getOrDefault("sessionId", "default");

        if (url == null || url.isBlank()) {
            return Map.of("error", "url is required");
        }

        String apiKey = SampleApp.env("OPENAI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Map.of("error", "OPENAI_API_KEY not set");
        }

        TraceManager tm = sdk.traceManager();
        Trace trace = tm.trace(TraceBody.builder()
            .name("rag-ingest")
            .input(url)
            .sessionId(sessionId)
            .userId("rag-user")
            .metadata(Map.of("url", url))
            .build());

        try {
            OpenAIClient client = OpenAIOkHttpClient.builder().apiKey(apiKey).build();

            // Step 1: Fetch & parse URL
            long fetchStart = System.currentTimeMillis();
            Span fetchSpan = trace.span(SpanBody.builder()
                .name("fetch-url")
                .startTime(fetchStart)
                .input(url)
                .build());

            Document doc = Jsoup.connect(url)
                .userAgent("Mozilla/5.0 (compatible; RAGBot/1.0)")
                .timeout(15_000)
                .get();
            String title = doc.title();
            String text = doc.body().text();

            fetchSpan.end(SpanBody.builder()
                .output(String.format("Fetched %d chars from '%s'", text.length(), title))
                .endTime(System.currentTimeMillis())
                .build());

            // Log an event for the fetch
            trace.event(EventBody.builder()
                .name("url-fetched")
                .input(url)
                .output(Map.of("title", title, "chars", text.length()))
                .build());

            // Step 2: Chunk text
            Span chunkSpan = trace.span(SpanBody.builder()
                .name("chunk-text")
                .startTime(System.currentTimeMillis())
                .input(String.format("%d chars, chunkSize=500, overlap=50", text.length()))
                .build());

            List<String> chunks = chunkText(text, 500, 50);

            chunkSpan.end(SpanBody.builder()
                .output(String.format("%d chunks created", chunks.size()))
                .endTime(System.currentTimeMillis())
                .build());

            // Step 3: Embed chunks — manual generation + auto-traced OpenAI call
            long embedStart = System.currentTimeMillis();
            Span embedSpan = trace.span(SpanBody.builder()
                .name("embed-chunks")
                .startTime(embedStart)
                .input(String.format("%d chunks to embed", chunks.size()))
                .build());

            // Manual generation for the embedding call
            Generation embedGen = embedSpan.generation(GenerationBody.builder()
                .name("openai-embedding")
                .model("text-embedding-3-small")
                .startTime(embedStart)
                .input(String.format("%d text chunks", chunks.size()))
                .build());

            CreateEmbeddingResponse embResponse = client.embeddings().create(
                EmbeddingCreateParams.builder()
                    .model(EmbeddingModel.TEXT_EMBEDDING_3_SMALL)
                    .input(EmbeddingCreateParams.Input.ofArrayOfStrings(chunks))
                    .build()
            );

            List<double[]> embeddings = extractEmbeddings(embResponse);
            long embedEnd = System.currentTimeMillis();

            int totalTokens = (int) embResponse.usage().totalTokens();
            embedGen.end(GenerationBody.builder()
                .output(String.format("%d embeddings (dim=%d)", embeddings.size(),
                    embeddings.isEmpty() ? 0 : embeddings.get(0).length))
                .endTime(embedEnd)
                .usage(Usage.builder()
                    .input((int) embResponse.usage().promptTokens())
                    .total(totalTokens)
                    .build())
                .build());

            embedSpan.end(SpanBody.builder()
                .output(String.format("%d embeddings created", embeddings.size()))
                .endTime(embedEnd)
                .build());

            // Step 4: Store vectors
            List<VectorChunk> vectorChunks = new ArrayList<>();
            for (int i = 0; i < chunks.size(); i++) {
                vectorChunks.add(new VectorChunk(chunks.get(i), embeddings.get(i), url, title));
            }
            vectorStore.computeIfAbsent(sessionId, k -> new ArrayList<>()).addAll(vectorChunks);
            ingestedUrls.computeIfAbsent(sessionId, k -> new ArrayList<>()).add(url);

            trace.update(TraceBody.builder()
                .output(String.format("Ingested %d chunks from %s", chunks.size(), url))
                .build());

            tm.flush();

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("status", "ingested");
            result.put("url", url);
            result.put("title", title);
            result.put("chunks", chunks.size());
            result.put("totalCharsProcessed", text.length());
            result.put("embeddingTokens", totalTokens);
            result.put("sessionId", sessionId);
            result.put("traceUrl", trace.getTraceUrl());
            return result;

        } catch (Exception e) {
            trace.update(TraceBody.builder()
                .metadata(Map.of("error", e.getMessage()))
                .build());
            tm.flush();
            return Map.of("error", "Failed to ingest URL: " + e.getMessage());
        }
    }

    // ── Ask Question ───────────────────────────────────────────────────────

    @PostMapping("/ask")
    public Map<String, Object> ask(@RequestBody Map<String, String> body) {
        String question = body.get("question");
        String sessionId = body.getOrDefault("sessionId", "default");

        if (question == null || question.isBlank()) {
            return Map.of("error", "question is required");
        }

        List<VectorChunk> chunks = vectorStore.get(sessionId);
        if (chunks == null || chunks.isEmpty()) {
            return Map.of("error", "No documents ingested yet. Please ingest a URL first.");
        }

        String apiKey = SampleApp.env("OPENAI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return Map.of("error", "OPENAI_API_KEY not set");
        }

        TraceManager tm = sdk.traceManager();
        Trace trace = tm.trace(TraceBody.builder()
            .name("rag-query")
            .input(question)
            .sessionId(sessionId)
            .userId("rag-user")
            .metadata(Map.of("question", question, "totalChunks", chunks.size()))
            .build());

        try {
            OpenAIClient client = OpenAIOkHttpClient.builder().apiKey(apiKey).build();

            // Step 1: Embed the question — manual generation + auto-traced
            long embedStart = System.currentTimeMillis();
            Span embedSpan = trace.span(SpanBody.builder()
                .name("embed-question")
                .startTime(embedStart)
                .input(question)
                .build());

            Generation embedGen = embedSpan.generation(GenerationBody.builder()
                .name("openai-embedding")
                .model("text-embedding-3-small")
                .startTime(embedStart)
                .input(question)
                .build());

            CreateEmbeddingResponse embResponse = client.embeddings().create(
                EmbeddingCreateParams.builder()
                    .model(EmbeddingModel.TEXT_EMBEDDING_3_SMALL)
                    .input(EmbeddingCreateParams.Input.ofArrayOfStrings(List.of(question)))
                    .build()
            );

            double[] questionEmbedding = extractEmbeddings(embResponse).get(0);
            long embedEnd = System.currentTimeMillis();

            embedGen.end(GenerationBody.builder()
                .output(String.format("Embedded (dim=%d)", questionEmbedding.length))
                .endTime(embedEnd)
                .usage(Usage.builder()
                    .input((int) embResponse.usage().promptTokens())
                    .total((int) embResponse.usage().totalTokens())
                    .build())
                .build());

            embedSpan.end(SpanBody.builder()
                .output(String.format("Embedded question (dim=%d)", questionEmbedding.length))
                .endTime(embedEnd)
                .build());

            // Step 2: Retrieve top-k relevant chunks
            long retrieveStart = System.currentTimeMillis();
            Span retrieveSpan = trace.span(SpanBody.builder()
                .name("retrieve-context")
                .startTime(retrieveStart)
                .input(String.format("Search %d chunks, top_k=5", chunks.size()))
                .build());

            int topK = 5;
            List<ScoredChunk> topChunks = chunks.stream()
                .map(c -> new ScoredChunk(c, cosineSimilarity(questionEmbedding, c.embedding)))
                .sorted((a, b) -> Double.compare(b.score, a.score))
                .limit(topK)
                .collect(Collectors.toList());

            String context = topChunks.stream()
                .map(sc -> sc.chunk.text)
                .collect(Collectors.joining("\n\n---\n\n"));

            List<Map<String, Object>> retrievedInfo = topChunks.stream()
                .map(sc -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("score", Math.round(sc.score * 1000.0) / 1000.0);
                    m.put("source", sc.chunk.sourceUrl);
                    m.put("preview", sc.chunk.text.substring(0, Math.min(100, sc.chunk.text.length())) + "...");
                    return m;
                })
                .collect(Collectors.toList());

            retrieveSpan.end(SpanBody.builder()
                .output(retrievedInfo)
                .endTime(System.currentTimeMillis())
                .build());

            // Log retrieval event
            trace.event(EventBody.builder()
                .name("chunks-retrieved")
                .input(question)
                .output(Map.of("topK", topK, "topScore", topChunks.get(0).score))
                .build());

            // Step 3: Generate answer — manual generation + auto-traced
            long genStart = System.currentTimeMillis();
            Span generateSpan = trace.span(SpanBody.builder()
                .name("generate-answer")
                .startTime(genStart)
                .input(Map.of("question", question, "contextChunks", topChunks.size()))
                .build());

            // Include ingested source URLs as part of the context
            List<String> urls = ingestedUrls.getOrDefault(sessionId, List.of());
            String sourcesContext = urls.isEmpty() ? "" :
                "Source URLs that were ingested: " +
                String.join(", ", urls) + "\n\n";

            String systemPrompt = "You are a helpful RAG assistant. The user has ingested web pages and is asking questions about them. " +
                "Answer based on the context below. Be concise and accurate.\n\n" +
                sourcesContext +
                "Extracted content from the web pages:\n" + context;

            Generation chatGen = generateSpan.generation(GenerationBody.builder()
                .name("openai-chat-completion")
                .model("gpt-4o-mini")
                .startTime(genStart)
                .input(List.of(
                    Map.of("role", "system", "content", systemPrompt),
                    Map.of("role", "user", "content", question)
                ))
                .modelParameters(Map.of("max_tokens", 500, "model", "gpt-4o-mini"))
                .build());

            ChatCompletion completion = client.chat().completions().create(
                ChatCompletionCreateParams.builder()
                    .model(ChatModel.GPT_4O_MINI)
                    .addSystemMessage(systemPrompt)
                    .addUserMessage(question)
                    .maxCompletionTokens(500L)
                    .build()
            );

            String answer = completion.choices().get(0).message().content().orElse("(no answer)");
            long genEnd = System.currentTimeMillis();

            var completionUsage = completion.usage();
            Usage.Builder usageBuilder = Usage.builder();
            if (completionUsage.isPresent()) {
                var u = completionUsage.get();
                usageBuilder.input((int) u.promptTokens())
                    .output((int) u.completionTokens())
                    .total((int) u.totalTokens());
            }

            chatGen.end(GenerationBody.builder()
                .output(answer)
                .endTime(genEnd)
                .usage(usageBuilder.build())
                .build());

            generateSpan.end(SpanBody.builder()
                .output(answer)
                .endTime(genEnd)
                .build());

            trace.update(TraceBody.builder()
                .output(answer)
                .build());

            tm.flush();

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("answer", answer);
            result.put("question", question);
            result.put("sourcesUsed", retrievedInfo);
            result.put("traceUrl", trace.getTraceUrl());
            return result;

        } catch (Exception e) {
            trace.update(TraceBody.builder()
                .metadata(Map.of("error", e.getMessage()))
                .build());
            tm.flush();
            return Map.of("error", "Failed to answer: " + e.getMessage());
        }
    }

    // ── Session Info ───────────────────────────────────────────────────────

    @GetMapping("/session-info")
    public Map<String, Object> sessionInfo(@RequestParam(defaultValue = "default") String sessionId) {
        List<VectorChunk> chunks = vectorStore.getOrDefault(sessionId, List.of());
        List<String> urls = ingestedUrls.getOrDefault(sessionId, List.of());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sessionId", sessionId);
        result.put("ingestedUrls", urls);
        result.put("totalChunks", chunks.size());
        return result;
    }

    @PostMapping("/clear")
    public Map<String, Object> clearSession(@RequestBody Map<String, String> body) {
        String sessionId = body.getOrDefault("sessionId", "default");
        vectorStore.remove(sessionId);
        ingestedUrls.remove(sessionId);
        return Map.of("status", "cleared", "sessionId", sessionId);
    }

    // ── Helpers ────────────────────────────────────────────────────────────

    private List<String> chunkText(String text, int chunkSize, int overlap) {
        List<String> chunks = new ArrayList<>();
        if (text.length() <= chunkSize) {
            chunks.add(text);
            return chunks;
        }
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + chunkSize, text.length());
            chunks.add(text.substring(start, end));
            start += chunkSize - overlap;
        }
        return chunks;
    }

    private List<double[]> extractEmbeddings(CreateEmbeddingResponse response) {
        List<double[]> result = new ArrayList<>();
        for (Embedding e : response.data()) {
            var emb = e.embedding();
            double[] arr = new double[emb.size()];
            for (int i = 0; i < emb.size(); i++) arr[i] = emb.get(i).doubleValue();
            result.add(arr);
        }
        return result;
    }

    private double cosineSimilarity(double[] a, double[] b) {
        double dot = 0, normA = 0, normB = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    private static class VectorChunk {
        final String text;
        final double[] embedding;
        final String sourceUrl;
        final String title;

        VectorChunk(String text, double[] embedding, String sourceUrl, String title) {
            this.text = text;
            this.embedding = embedding;
            this.sourceUrl = sourceUrl;
            this.title = title;
        }
    }

    private static class ScoredChunk {
        final VectorChunk chunk;
        final double score;

        ScoredChunk(VectorChunk chunk, double score) {
            this.chunk = chunk;
            this.score = score;
        }
    }
}
