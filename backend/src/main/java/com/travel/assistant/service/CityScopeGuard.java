package com.travel.assistant.service;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 杭州覆盖范围守卫：只识别明确的城市目的地，出发地不误判为越界 */
@Component
public class CityScopeGuard {

    private static final double HANGZHOU_LNG = 120.1551;
    private static final double HANGZHOU_LAT = 30.2741;
    private static final double MAX_DISTANCE_KM = 150.0;
    private static final List<String> HANGZHOU_NAMES = List.of("杭州", "西湖", "余杭", "临平", "钱塘", "萧山", "富阳", "临安", "桐庐", "淳安", "建德");
    private static final Pattern CITY_PATTERN = Pattern.compile("([\\u4e00-\\u9fa5]{2,8}(?:市|区|县))");
    private static final List<String> OTHER_CITIES = List.of("北京", "上海", "广州", "深圳", "南京", "苏州", "宁波", "无锡", "成都", "武汉", "西安", "重庆", "天津", "厦门", "青岛", "长沙");

    public String warning(String text) {
        for (String city : OTHER_CITIES) {
            int index = text.indexOf(city);
            if (index < 0) continue;
            if (index >= 1 && text.charAt(index - 1) == '从') continue;
            return "目前只覆盖杭州，" + city + "及周边暂不支持";
        }
        Matcher matcher = CITY_PATTERN.matcher(text);
        while (matcher.find()) {
            String name = matcher.group(1);
            if (isHangzhou(name)) {
                return null;
            }
            // 「从上海出发」是交通起点，不是目的地
            int start = matcher.start();
            if (start >= 1 && text.charAt(start - 1) == '从') {
                continue;
            }
            return "目前只覆盖杭州，" + name + "及周边暂不支持";
        }
        return null;
    }

    private boolean isHangzhou(String name) {
        return HANGZHOU_NAMES.stream().anyMatch(name::contains);
    }
}
