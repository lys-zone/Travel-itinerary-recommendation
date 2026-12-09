package com.travel.assistant.service;

import com.travel.assistant.dto.AssistantDraftResult;
import com.travel.assistant.dto.IntentParseRequest;
import com.travel.assistant.dto.IntentResult;
import com.travel.assistant.dto.IntentSlots;
import com.travel.itinerary.dto.ItineraryPlanRequest;
import com.travel.itinerary.dto.ItineraryVO;
import com.travel.itinerary.service.ItineraryService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AssistantDraftServiceTest {

    @Mock
    private IntentParser intentParser;

    @Mock
    private ItineraryService itineraryService;

    @InjectMocks
    private AssistantDraftService service;

    @Test
    void fillsDefaultsAndKeepsPerPersonBudgetOutOfTotal() {
        IntentResult intent = new IntentResult();
        IntentSlots slots = new IntentSlots();
        slots.setBudgetAmount(new BigDecimal("500"));
        slots.setBudgetScope("per_person");
        slots.setAvoidTags(new ArrayList<>(List.of("名山丘陵")));
        intent.setSlots(slots);
        intent.setWarnings(new ArrayList<>());
        when(intentParser.parse(any())).thenReturn(intent);
        when(itineraryService.plan(eq(7L), any())).thenReturn(new ItineraryVO());

        IntentParseRequest request = new IntentParseRequest();
        request.setText("预算人均500，别爬山");
        AssistantDraftResult result = service.draft(7L, request);

        ArgumentCaptor<ItineraryPlanRequest> captor = ArgumentCaptor.forClass(ItineraryPlanRequest.class);
        verify(itineraryService).plan(eq(7L), captor.capture());
        ItineraryPlanRequest plan = captor.getValue();
        assertEquals(2, plan.getDays());
        assertEquals(Boolean.TRUE, plan.getUseAlns());
        assertEquals(Boolean.FALSE, plan.getPreview());
        assertNull(plan.getBudgetAmount());
        assertEquals(List.of("名山丘陵"), plan.getAvoidTags());
        assertNotNull(plan.getStartDate());
        assertTrue(result.getAssumptions().stream().anyMatch(a -> a.contains("2 天")));
        assertTrue(result.getAssumptions().stream().anyMatch(a -> a.contains("人均预算")));
        assertTrue(result.getAssumptions().stream().anyMatch(a -> a.contains("明天")));
    }

    @Test
    void skipsDraftWhenDestinationOutOfScope() {
        IntentResult intent = new IntentResult();
        intent.setSlots(new IntentSlots());
        intent.setWarnings(new ArrayList<>(List.of("暂不支持杭州以外的目的地，当前仅支持杭州")));
        when(intentParser.parse(any())).thenReturn(intent);

        IntentParseRequest request = new IntentParseRequest();
        request.setText("去北京玩三天");
        AssistantDraftResult result = service.draft(7L, request);

        assertNull(result.getDraft());
        verifyNoInteractions(itineraryService);
    }
}
