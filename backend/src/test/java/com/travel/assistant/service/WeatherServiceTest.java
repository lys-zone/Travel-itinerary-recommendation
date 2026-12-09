package com.travel.assistant.service;

import com.travel.assistant.dto.AmapWeatherResponse.Forecast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WeatherServiceTest {

    private static Forecast forecast(String dayWeather, String nightWeather, String dayTemp,
                                     String nightTemp, String dayPower) {
        return new Forecast("2026-12-07", "周一", dayWeather, nightWeather,
                dayTemp, nightTemp, "东北风", dayPower, "东北风", dayPower);
    }

    @Test
    void coldRainyWindyDayAddsAllTips() {
        String tip = WeatherService.tip(forecast("小雨", "阴", "4", "1", "5-6"));
        assertTrue(tip.contains("羽绒服"));
        assertTrue(tip.contains("带伞"));
        assertTrue(tip.contains("防风"));
    }

    @Test
    void mildDayUsesLightClothing() {
        String tip = WeatherService.tip(forecast("晴", "多云", "22", "18", "1-2"));
        assertEquals("长袖或薄外套", tip);
    }

    @Test
    void largeDiurnalRangeRemindsJacket() {
        String tip = WeatherService.tip(forecast("晴", "晴", "24", "12", "2"));
        assertTrue(tip.contains("温差"));
    }

    @Test
    void missingForecastFallsBackToStableWeather() {
        assertEquals("天气平稳，按常规着装即可", WeatherService.tip(forecast(null, null, null, null, null)));
    }
}
