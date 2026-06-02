package com.browserstack.sample;

import io.pinecone.clients.Index;
import io.pinecone.clients.Inference;
import io.pinecone.clients.Pinecone;
import io.pinecone.proto.UpsertResponse;
import io.pinecone.unsigned_indices_model.QueryResponseWithUnsignedIndices;
import io.pinecone.unsigned_indices_model.ScoredVectorWithUnsignedIndices;
import org.openapitools.db_data.client.model.SearchRecordsResponse;
import org.openapitools.inference.client.model.Embedding;
import org.openapitools.inference.client.model.EmbeddingsList;
import org.openapitools.inference.client.model.RerankResult;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class PineconeService {

    private final Pinecone pinecone;
    private final String indexName;

    public PineconeService() {
        String apiKey = SampleApp.env("PINECONE_API_KEY");
        String resolvedIndex = SampleApp.env("PINECONE_INDEX");
        this.indexName = (resolvedIndex == null || resolvedIndex.isBlank()) ? "demo-index" : resolvedIndex;
        this.pinecone = (apiKey == null || apiKey.isBlank())
            ? null
            : new Pinecone.Builder(apiKey).build();
    }

    public boolean isConfigured() {
        return pinecone != null;
    }

    public String getIndexName() {
        return indexName;
    }

    public Map<String, Object> upsert(String id, List<Float> values, String namespace) {
        requireConfigured();
        String ns = (namespace == null || namespace.isBlank()) ? "__default__" : namespace;
        try {
            Index index = pinecone.getIndexConnection(indexName);
            UpsertResponse resp = index.upsert(id, values, null, null, null, ns);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("upsertedCount", resp.getUpsertedCount());
            out.put("indexName", indexName);
            out.put("namespace", ns);
            out.put("vectorId", id);
            out.put("vectorDimensions", values.size());
            return out;
        } catch (Exception e) {
            return Map.of("error", e.getMessage(), "indexName", indexName);
        }
    }

    public Map<String, Object> query(List<Float> vector, int topK, String namespace,
                                     boolean includeMetadata, boolean includeValues) {
        requireConfigured();
        String ns = (namespace == null || namespace.isBlank()) ? "__default__" : namespace;
        try {
            Index index = pinecone.getIndexConnection(indexName);
            QueryResponseWithUnsignedIndices resp = index.query(
                topK, vector, null, null, null, ns, null, includeValues, includeMetadata);

            List<Map<String, Object>> matches = new ArrayList<>();
            if (resp.getMatchesList() != null) {
                for (ScoredVectorWithUnsignedIndices m : resp.getMatchesList()) {
                    Map<String, Object> mm = new LinkedHashMap<>();
                    mm.put("id", m.getId());
                    mm.put("score", m.getScore());
                    if (includeMetadata && m.getMetadata() != null) {
                        mm.put("metadata", m.getMetadata().toString());
                    }
                    matches.add(mm);
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("matches", matches);
            out.put("matchesCount", matches.size());
            out.put("indexName", indexName);
            out.put("namespace", ns);
            return out;
        } catch (Exception e) {
            return Map.of("error", e.getMessage(), "indexName", indexName);
        }
    }

    public Map<String, Object> searchByText(String text, int topK, String namespace) {
        requireConfigured();
        Index index = pinecone.getIndexConnection(indexName);
        String ns = (namespace == null || namespace.isBlank()) ? "__default__" : namespace;
        try {
            SearchRecordsResponse resp = index.searchRecordsByText(
                text, ns, null, topK, null, null);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("resultsCount", resp.getResult() == null || resp.getResult().getHits() == null
                ? 0 : resp.getResult().getHits().size());
            out.put("indexName", indexName);
            out.put("namespace", ns);
            out.put("topK", topK);
            out.put("usage", resp.getUsage() == null ? null : resp.getUsage().toString());
            return out;
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    public Map<String, Object> upsertRecords(String namespace, List<Map<String, String>> records) {
        requireConfigured();
        Index index = pinecone.getIndexConnection(indexName);
        String ns = (namespace == null || namespace.isBlank()) ? "__default__" : namespace;
        try {
            index.upsertRecords(ns, records);
        } catch (Exception e) {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("error", e.getMessage());
            return err;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("recordsCount", records.size());
        out.put("indexName", indexName);
        out.put("namespace", ns);
        out.put("status", "upserted (void return — no server count available)");
        return out;
    }

    public Map<String, Object> embed(String model, List<String> texts, String inputType) {
        requireConfigured();
        Inference inference = pinecone.getInferenceClient();
        Map<String, Object> params = new LinkedHashMap<>();
        if (inputType != null && !inputType.isBlank()) {
            params.put("input_type", inputType);
            params.put("truncate", "END");
        }
        try {
            EmbeddingsList result = inference.embed(model, params, texts);
            int dim = 0;
            if (result.getData() != null && !result.getData().isEmpty()) {
                Embedding first = result.getData().get(0);
                if (first.getDenseEmbedding() != null && first.getDenseEmbedding().getValues() != null) {
                    dim = first.getDenseEmbedding().getValues().size();
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("model", model);
            out.put("inputCount", texts.size());
            out.put("dimensions", dim);
            out.put("usage", result.getUsage() == null ? null : result.getUsage().toString());
            return out;
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    public Map<String, Object> rerank(String model, String query, List<String> documents, int topN) {
        requireConfigured();
        Inference inference = pinecone.getInferenceClient();
        try {
            List<Map<String, Object>> docMaps = new ArrayList<>();
            for (int i = 0; i < documents.size(); i++) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("id", "d" + i);
                d.put("text", documents.get(i));
                docMaps.add(d);
            }
            RerankResult result = inference.rerank(model, query, docMaps, List.of("text"), topN, true, null);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("model", model);
            out.put("documentsCount", documents.size());
            out.put("topN", topN);
            out.put("resultsCount", result.getData() == null ? 0 : result.getData().size());
            out.put("usage", result.getUsage() == null ? null : result.getUsage().toString());
            return out;
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    private void requireConfigured() {
        if (pinecone == null) {
            throw new IllegalStateException(
                "Pinecone not configured. Set PINECONE_API_KEY env var (or pinecone.api-key property).");
        }
    }
}
