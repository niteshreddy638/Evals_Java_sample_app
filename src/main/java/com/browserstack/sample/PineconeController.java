package com.browserstack.sample;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

@Controller
public class PineconeController {

    private final PineconeService pinecone;

    public PineconeController(PineconeService pinecone) {
        this.pinecone = pinecone;
    }

    @GetMapping("/pinecone")
    public String page(Model model) {
        model.addAttribute("indexName", pinecone.getIndexName());
        model.addAttribute("configured", pinecone.isConfigured());
        return "pinecone";
    }

    @PostMapping("/pinecone/upsert")
    @ResponseBody
    public Map<String, Object> upsert(@RequestBody Map<String, Object> body) {
        if (!pinecone.isConfigured()) {
            return Map.of("error", "PINECONE_API_KEY not set");
        }
        String id = (String) body.getOrDefault("id", "v-" + System.currentTimeMillis());
        Integer dim = (Integer) body.getOrDefault("dimension", 1536);
        String namespace = (String) body.getOrDefault("namespace", "");
        @SuppressWarnings("unchecked")
        List<Number> rawValues = (List<Number>) body.get("values");

        List<Float> values;
        if (rawValues == null || rawValues.isEmpty()) {
            values = randomVector(dim);
        } else {
            values = new ArrayList<>(rawValues.size());
            for (Number n : rawValues) values.add(n.floatValue());
        }
        return pinecone.upsert(id, values, namespace);
    }

    @PostMapping("/pinecone/query")
    @ResponseBody
    public Map<String, Object> query(@RequestBody Map<String, Object> body) {
        if (!pinecone.isConfigured()) {
            return Map.of("error", "PINECONE_API_KEY not set");
        }
        Integer dim = (Integer) body.getOrDefault("dimension", 1536);
        Integer topK = (Integer) body.getOrDefault("topK", 3);
        String namespace = (String) body.getOrDefault("namespace", "");
        Boolean includeMetadata = (Boolean) body.getOrDefault("includeMetadata", true);
        Boolean includeValues = (Boolean) body.getOrDefault("includeValues", false);
        @SuppressWarnings("unchecked")
        List<Number> rawValues = (List<Number>) body.get("values");

        List<Float> vector;
        if (rawValues == null || rawValues.isEmpty()) {
            vector = randomVector(dim);
        } else {
            vector = new ArrayList<>(rawValues.size());
            for (Number n : rawValues) vector.add(n.floatValue());
        }
        return pinecone.query(vector, topK, namespace, includeMetadata, includeValues);
    }

    @PostMapping("/pinecone/search")
    @ResponseBody
    public Map<String, Object> search(@RequestBody Map<String, Object> body) {
        if (!pinecone.isConfigured()) {
            return Map.of("error", "PINECONE_API_KEY not set");
        }
        String text = (String) body.getOrDefault("text", "hello world");
        Integer topK = (Integer) body.getOrDefault("topK", 3);
        String namespace = (String) body.getOrDefault("namespace", "");
        return pinecone.searchByText(text, topK, namespace);
    }

    @PostMapping("/pinecone/upsertRecords")
    @ResponseBody
    public Map<String, Object> upsertRecords(@RequestBody Map<String, Object> body) {
        if (!pinecone.isConfigured()) {
            return Map.of("error", "PINECONE_API_KEY not set");
        }
        String namespace = (String) body.getOrDefault("namespace", "");
        @SuppressWarnings("unchecked")
        List<Map<String, String>> records = (List<Map<String, String>>) body.get("records");
        if (records == null || records.isEmpty()) {
            Map<String, String> r = new LinkedHashMap<>();
            r.put("_id", "rec-" + System.currentTimeMillis());
            r.put("text", "Sample text record for upsertRecords demo");
            records = List.of(r);
        }
        return pinecone.upsertRecords(namespace, records);
    }

    @PostMapping("/pinecone/embed")
    @ResponseBody
    public Map<String, Object> embed(@RequestBody Map<String, Object> body) {
        if (!pinecone.isConfigured()) {
            return Map.of("error", "PINECONE_API_KEY not set");
        }
        String model = (String) body.getOrDefault("model", "multilingual-e5-large");
        String inputType = (String) body.getOrDefault("inputType", "passage");
        @SuppressWarnings("unchecked")
        List<String> texts = (List<String>) body.get("texts");
        if (texts == null || texts.isEmpty()) {
            texts = List.of("Hello from the Pinecone sample app");
        }
        return pinecone.embed(model, texts, inputType);
    }

    @PostMapping("/pinecone/rerank")
    @ResponseBody
    public Map<String, Object> rerank(@RequestBody Map<String, Object> body) {
        if (!pinecone.isConfigured()) {
            return Map.of("error", "PINECONE_API_KEY not set");
        }
        String model = (String) body.getOrDefault("model", "bge-reranker-v2-m3");
        String query = (String) body.getOrDefault("query", "What is Pinecone?");
        Integer topN = (Integer) body.getOrDefault("topN", 3);
        @SuppressWarnings("unchecked")
        List<String> documents = (List<String>) body.get("documents");
        if (documents == null || documents.isEmpty()) {
            documents = List.of(
                "Pinecone is a managed vector database for AI applications.",
                "Java is a popular programming language.",
                "Vector databases store embeddings for similarity search.");
        }
        return pinecone.rerank(model, query, documents, topN);
    }

    private static List<Float> randomVector(int dim) {
        Random r = new Random();
        List<Float> v = new ArrayList<>(dim);
        for (int i = 0; i < dim; i++) v.add(r.nextFloat() * 2 - 1);
        return v;
    }
}
