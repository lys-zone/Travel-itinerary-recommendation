package com.travel.assistant.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.assistant.client.AmapWeatherClient;
import com.travel.assistant.dto.AmapWeatherResponse.Forecast;
import com.travel.assistant.dto.ItineraryWeatherVO;
import com.travel.itinerary.dto.ItineraryDetailVO;
import com.travel.itinerary.service.ItineraryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 行程天气与穿衣提示。
 * <p>
 * 高德只能提供未来 4 天预报，因此只展示与行程日期重叠的部分；
 * 无 Key、无预报或日期不重叠时返回 available=false，前端整块隐藏。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WeatherService {

    private static final String CACHE_KEY = "assistant:weather:330100";
    private static final Duration CACHE_TTL = Duration.ofMinutes(30);
    private static final Pattern WIND_POWER = Pattern.compile("(\\d+)");

    private final AmapWeatherClient weatherClient;
    private final ItineraryService itineraryService;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public ItineraryWeatherVO weather(Long userId, Long itineraryId) {
        // detail 内部校验归属，天气不能绕过行程读取权限
        return weather(itineraryService.detail(userId, itineraryId));
    }

    /** 预览天气：数据来自 Redis 预览快照，日期口径与保存后一致 */
    public ItineraryWeatherVO weatherPreview(Long userId, String previewId) {
        return weather(itineraryService.previewDetail(userId, previewId));
    }

    private ItineraryWeatherVO weather(ItineraryDetailVO detail) {
        ItineraryWeatherVO vo = new ItineraryWeatherVO();
        List<Forecast> forecasts = cachedForecast();
        if (forecasts.isEmpty()) {
            vo.setMessage("暂无可用天气预报");
            return vo;
        }
        LocalDate start = detail.getStartDate();
        int dayCount = detail.getDayCount() == null ? 0 : detail.getDayCount();
        LocalDate end = start == null ? null : start.plusDays(Math.max(0, dayCount - 1));
        for (Forecast forecast : forecasts) {
            LocalDate date = parseDate(forecast.date());
            if (date == null) {
                continue;
            }
            if (start != null && (date.isBefore(start) || date.isAfter(end))) {
                continue;
            }
            vo.getDays().add(toDay(forecast, date));
        }
        vo.setAvailable(!vo.getDays().isEmpty());
        if (!vo.isAvailable()) {
            vo.setMessage("天气预报仅覆盖未来 4 天，与行程日期不重叠");
        }
        return vo;
    }

    private List<Forecast> cachedForecast() {
        try {
            String cached = redisTemplate.opsForValue().get(CACHE_KEY);
            if (cached != null) {
                return objectMapper.readValue(cached, new TypeReference<List<Forecast>>() {
                });
            }
        } catch (Exception e) {
            log.debug("天气缓存读取失败，直接请求高德：{}", e.getMessage());
        }
        List<Forecast> forecasts = weatherClient.forecast();
        if (!forecasts.isEmpty()) {
            try {
                redisTemplate.opsForValue().set(CACHE_KEY,
                        objectMapper.writeValueAsString(forecasts), CACHE_TTL);
            } catch (Exception e) {
                log.debug("天气缓存写入失败：{}", e.getMessage());
            }
        }
        return forecasts;
    }

    private ItineraryWeatherVO.Day toDay(Forecast forecast, LocalDate date) {
        ItineraryWeatherVO.Day day = new ItineraryWeatherVO.Day();
        day.setDate(date);
        day.setWeek(forecast.week());
        day.setDayWeather(forecast.dayweather());
        day.setNightWeather(forecast.nightweather());
        day.setDayTemp(temp(forecast.daytemp()));
        day.setNightTemp(temp(forecast.nighttemp()));
        day.setDayWind(forecast.daywind());
        day.setDayPower(forecast.daypower());
        day.setTip(tip(forecast));
        return day;
    }

    /** 纯规则穿衣提示：温度分档 + 雨雪 + 风力 + 昼夜温差。 */
    static String tip(Forecast forecast) {
        List<String> tips = new ArrayList<>();
        Integer dayTemp = temp(forecast.daytemp());
        Integer nightTemp = temp(forecast.nighttemp());
        int high = dayTemp != null ? dayTemp : nightTemp == null ? 0 : nightTemp;
        if (dayTemp != null || nightTemp != null) {
            tips.add(clothing(high));
        }
        String weather = (forecast.dayweather() == null ? "" : forecast.dayweather())
                + (forecast.nightweather() == null ? "" : forecast.nightweather());
        if (weather.contains("雨") || weather.contains("雪") || weather.contains("雷")) {
            tips.add("有雨雪，记得带伞");
        }
        int wind = windPower(forecast.daypower(), forecast.nightpower());
        if (wind >= 5) {
            tips.add("风力较大，注意防风");
        }
        if (dayTemp != null && nightTemp != null && dayTemp - nightTemp >= 10) {
            tips.add("昼夜温差大，带件外套");
        }
        return tips.isEmpty() ? "天气平稳，按常规着装即可" : String.join("；", tips);
    }

    private static String clothing(int temp) {
        if (temp <= 5) {
            return "羽绒服或厚外套";
        }
        if (temp <= 12) {
            return "厚外套加毛衣";
        }
        if (temp <= 19) {
            return "外套或薄毛衣";
        }
        if (temp <= 26) {
            return "长袖或薄外套";
        }
        return "短袖，注意防晒";
    }

    private static int windPower(String... values) {
        int max = 0;
        for (String value : values) {
            if (value == null) {
                continue;
            }
            Matcher matcher = WIND_POWER.matcher(value);
            while (matcher.find()) {
                max = Math.max(max, Integer.parseInt(matcher.group(1)));
            }
        }
        return max;
    }

    private static Integer temp(String value) {
        try {
            return value == null ? null : Integer.valueOf(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static LocalDate parseDate(String value) {
        try {
            return value == null ? null : LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
