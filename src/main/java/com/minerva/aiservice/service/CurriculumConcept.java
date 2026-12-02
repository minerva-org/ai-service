package com.minerva.aiservice.service;

import java.util.List;

/** Un concepto del árbol, con el contenido que ya tiene para no repetirlo. */
record CurriculumConcept(
        String id,
        String name,
        String ruta,
        List<String> existingContent) {

    CurriculumConcept(String id, String name, String ruta) {
        this(id, name, ruta, List.of());
    }
}
