package com.minerva.aiservice.service;

import java.util.List;

public interface EmbeddingClient {
    String model();

    List<List<Double>> embed(List<String> texts);
}
