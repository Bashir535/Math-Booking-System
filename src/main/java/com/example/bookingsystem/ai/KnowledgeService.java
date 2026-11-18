package com.example.bookingsystem.ai;

import com.example.bookingsystem.ai.ConversationRepository.Source;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.*;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.*;

@Service
public class KnowledgeService {
    private final AiModels models;
    private volatile SimpleVectorStore store;

    public KnowledgeService(AiModels models) {
        this.models = models;
    }

    public List<Source> retrieve(String question) {
        var vectorStore = ready();
        return vectorStore
                .similaritySearch(
                        SearchRequest.builder()
                                .query(question)
                                .topK(3)
                                .similarityThreshold(0.45)
                                .build())
                .stream()
                .map(d -> new Source(String.valueOf(d.getMetadata().get("title")), d.getText()))
                .toList();
    }

    private synchronized SimpleVectorStore ready() {
        if (store != null) return store;
        try {
            String text =
                    new ClassPathResource("knowledge/tutoring-faq.md")
                            .getContentAsString(StandardCharsets.UTF_8);
            List<Document> documents = new ArrayList<>();
            for (String section : text.split("(?m)^## ")) {
                if (section.startsWith("# ") || section.isBlank()) continue;
                String[] parts = section.strip().split("\\R", 2);
                documents.add(
                        new Document(
                                parts[0] + "\n" + parts[1].strip(),
                                Map.of("title", parts[0], "source", "tutoring-faq.md")));
            }
            var delegate = models.embeddings();
            var vectors = delegate.embed(documents.stream().map(Document::getText).toList());
            Map<String, float[]> indexed = new HashMap<>();
            for (int i = 0; i < documents.size(); i++)
                indexed.put(documents.get(i).getId(), vectors.get(i));
            EmbeddingModel cached =
                    new EmbeddingModel() {
                        public float[] embed(Document document) {
                            return indexed.get(document.getId());
                        }

                        public int dimensions() {
                            return delegate.dimensions();
                        }

                        public EmbeddingResponse call(EmbeddingRequest request) {
                            return delegate.call(request);
                        }
                    };
            var loaded = SimpleVectorStore.builder(cached).build();
            loaded.add(documents);
            store = loaded;
            return loaded;
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Tutoring knowledge file could not be loaded", e);
        }
    }
}
