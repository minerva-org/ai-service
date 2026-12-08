package com.minerva.aiservice.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.minerva.aiservice.dto.MetricsAssistantRequest;
import com.minerva.aiservice.service.PromptScopeGuard.Enfoque;

import tools.jackson.databind.ObjectMapper;

class MetricsAssistantEnfoqueTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void screenSetsDefaultAndMessageOverrides() {
        assertEquals(Enfoque.ANALISIS, MetricsAssistantService.resolveEnfoque(null, Enfoque.NINGUNO));
        assertEquals(Enfoque.PLANEACION, MetricsAssistantService.resolveEnfoque("PLANEACION", Enfoque.NINGUNO));
        assertEquals(Enfoque.PLANEACION, MetricsAssistantService.resolveEnfoque("ANALISIS", Enfoque.PLANEACION));
        assertEquals(Enfoque.ANALISIS, MetricsAssistantService.resolveEnfoque("PLANEACION", Enfoque.ANALISIS));
        assertEquals(Enfoque.ANALISIS, MetricsAssistantService.resolveEnfoque("otro", null));
    }

    @Test
    void promptsDifferByFocus() {
        assertTrue(MetricsAssistantService.systemPrompt(Enfoque.PLANEACION).contains("PLANEACIÓN"));
        assertTrue(MetricsAssistantService.systemPrompt(Enfoque.ANALISIS).contains("ANÁLISIS"));
        // Las reglas de no inventar datos aplican a ambos.
        assertTrue(MetricsAssistantService.systemPrompt(Enfoque.PLANEACION).contains("No inventes"));
    }

    @Test
    void planningScreenUsesPlanningPrompt() {
        AiModelClient client = mock(AiModelClient.class);
        when(client.generateStructured(contains("filtro de entrada"), anyString(), any()))
                .thenReturn("{\"enAlcance\":true,\"motivo\":\"SOLICITUD_VALIDA\",\"explicacion\":\"\",\"enfoque\":\"NINGUNO\"}");
        when(client.generateStructured(contains("Eres Minerva"), anyString(), any()))
                .thenReturn("{\"answer\":\"Refuerza el tema 2.\"}");
        when(client.model()).thenReturn("m");

        new MetricsAssistantService(client, MAPPER).consult(request("¿Cómo va el grupo?", "PLANEACION"));

        verify(client).generateStructured(contains("PLANEACIÓN"), anyString(), any());
        verify(client, never()).generateStructured(contains("Enfoque de esta respuesta: ANÁLISIS"), anyString(), any());
    }

    @Test
    void messageAskingForPlanSwitchesFocusOnAnalysisScreen() {
        AiModelClient client = mock(AiModelClient.class);
        when(client.generateStructured(contains("filtro de entrada"), anyString(), any()))
                .thenReturn("{\"enAlcance\":true,\"motivo\":\"SOLICITUD_VALIDA\",\"explicacion\":\"\",\"enfoque\":\"PLANEACION\"}");
        when(client.generateStructured(contains("Eres Minerva"), anyString(), any()))
                .thenReturn("{\"answer\":\"Actividad sugerida.\"}");
        when(client.model()).thenReturn("m");

        new MetricsAssistantService(client, MAPPER)
                .consult(request("¿Qué actividad hago con este grupo?", "ANALISIS"));

        verify(client).generateStructured(contains("Enfoque de esta respuesta: PLANEACIÓN"), anyString(), any());
    }

    private static MetricsAssistantRequest request(String message, String enfoque) {
        return new MetricsAssistantRequest(
                "GRUPO", "Grupo A",
                MAPPER.readTree("{\"promedioGeneral\":80}"),
                List.of(new MetricsAssistantRequest.Message("user", message)),
                enfoque);
    }
}
