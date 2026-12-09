package com.travel.assistant.service;

import com.travel.assistant.dto.ExplainRequest;
import com.travel.assistant.dto.ExplainResult;
import com.travel.itinerary.dto.ItineraryDayVO;
import com.travel.itinerary.dto.ItineraryDetailVO;
import com.travel.itinerary.dto.ItineraryItemVO;
import com.travel.itinerary.service.ItineraryService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

class ExplainServiceTest {

    @Test
    void reasonsUseActualScheduleNumbers() {
        ItineraryService itineraries = Mockito.mock(ItineraryService.class);
        ItineraryItemVO item = new ItineraryItemVO();
        item.setPoiName("灵隐寺");
        item.setItemType("visit");
        item.setArriveTime(LocalTime.of(9, 0));
        item.setMustVisit(true);
        ItineraryDayVO day = new ItineraryDayVO();
        day.setDayIndex(2);
        day.setItems(List.of(item));
        day.setTravelMinutes(18);
        day.setDistanceM(2300);
        day.setCost(new BigDecimal("260"));
        ItineraryDetailVO detail = new ItineraryDetailVO();
        detail.setDayCount(3);
        detail.setTotalCost(new BigDecimal("880"));
        detail.setTotalTravelMinutes(88);
        detail.setTotalDistanceM(8000);
        detail.setDays(List.of(day));
        detail.setParams(Map.of("lodgingPoiIds", List.of(9, 9)));
        when(itineraries.detail(1L, 12L)).thenReturn(detail);
        ExplainRequest request = new ExplainRequest();
        request.setItineraryId(12L);

        ExplainResult result = new ExplainService(itineraries).explain(1L, request);
        assertEquals(1, result.getDays().size());
        assertEquals("template", result.getSource());
        assertTrue(result.getDays().get(0).getReasons().get(0).contains("18 分钟"));
        assertTrue(result.getDays().get(0).getReasons().get(0).contains("260 元"));
        assertTrue(result.getDays().get(0).getReasons().get(0).contains("2.3 km"));
        assertTrue(result.getTradeoffs().get(0).contains("同一家住宿"));
    }

    @Test
    void filtersRequestedDay() {
        ItineraryService itineraries = Mockito.mock(ItineraryService.class);
        ItineraryDayVO day = new ItineraryDayVO();
        day.setDayIndex(1);
        day.setItems(List.of());
        ItineraryDetailVO detail = new ItineraryDetailVO();
        detail.setDays(List.of(day));
        when(itineraries.detail(1L, 12L)).thenReturn(detail);
        ExplainRequest request = new ExplainRequest();
        request.setItineraryId(12L);
        request.setDay(2);
        assertTrue(new ExplainService(itineraries).explain(1L, request).getDays().isEmpty());
    }
}
