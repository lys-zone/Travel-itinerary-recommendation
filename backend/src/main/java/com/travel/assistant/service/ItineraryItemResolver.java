package com.travel.assistant.service;

import com.travel.itinerary.dto.ItineraryDayVO;
import com.travel.itinerary.dto.ItineraryDetailVO;
import com.travel.itinerary.dto.ItineraryItemVO;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 在行程内按名称定位条目，供对话指令把「西湖」解析成条目 ID。
 * 匹配顺序：先精确同名，再双向包含；有多条命中时交给上层让用户选序号。
 */
@Component
public class ItineraryItemResolver {

    /** 一个可定位条目；dayIndex 从 1 开始 */
    public record Match(Long itemId, Long poiId, Integer dayIndex, String poiName, String itemType,
                        String arriveTime, boolean mustVisit) {

        public String label() {
            String time = arriveTime == null ? "时间待定" : arriveTime;
            return String.format("第%d天 %s · %s（%s）", dayIndex, time, poiName, typeLabel());
        }

        /** 位置描述，不含名称，便于和名称组合成「名称（位置）」 */
        public String position() {
            String time = arriveTime == null ? "时间待定" : arriveTime;
            return String.format("第%d天 %s · %s", dayIndex, time, typeLabel());
        }

        public String typeLabel() {
            return switch (itemType == null ? "" : itemType) {
                case "meal" -> "餐饮";
                case "lodging" -> "住宿";
                default -> "景点";
            };
        }
    }

    /** 全部行程（dayIndex 为 null）或指定天内查找，返回精确命中；无精确命中时返回包含命中。 */
    public List<Match> find(ItineraryDetailVO detail, Integer dayIndex, String keyword) {
        List<String> keywords = PoiAliasTable.keywords(keyword);
        if (detail == null || detail.getDays() == null || keywords.isEmpty()) {
            return List.of();
        }
        // 原词精确 > 别名精确
        for (String term : keywords) {
            List<Match> exact = collect(detail, dayIndex, term, true);
            if (!exact.isEmpty()) return exact;
        }
        // 别名包含 > 原词包含，避免「河坊街」漏掉「清河坊步行街」
        for (int i = keywords.size() - 1; i >= 0; i--) {
            List<Match> fuzzy = collect(detail, dayIndex, keywords.get(i), false);
            if (!fuzzy.isEmpty()) return fuzzy;
        }
        return List.of();
    }

    /** exact=true 时要求同名；否则按双向包含匹配 */
    private List<Match> collect(ItineraryDetailVO detail, Integer dayIndex, String keyword, boolean exact) {
        String query = normalize(keyword);
        List<Match> matches = new ArrayList<>();
        for (ItineraryDayVO day : detail.getDays()) {
            if (day == null || day.getItems() == null) continue;
            if (dayIndex != null && !dayIndex.equals(day.getDayIndex())) continue;
            for (ItineraryItemVO item : day.getItems()) {
                String name = normalize(item.getPoiName());
                if (name.isEmpty()) continue;
                boolean hit = exact
                        ? name.equals(query)
                        : name.contains(query) || (query.length() >= 3 && query.contains(name));
                if (!hit) continue;
                matches.add(new Match(item.getId(), item.getPoiId(), day.getDayIndex(), item.getPoiName(),
                        item.getItemType(), item.getArriveTime() == null ? null : item.getArriveTime().toString(),
                        Boolean.TRUE.equals(item.getMustVisit())));
            }
        }
        return matches;
    }

    /** 指定天内所有条目，用于「第2天有哪些点」这类列表查询。 */
    public List<Match> list(ItineraryDetailVO detail, Integer dayIndex) {
        if (detail == null || detail.getDays() == null) return List.of();
        List<Match> matches = new ArrayList<>();
        for (ItineraryDayVO day : detail.getDays()) {
            if (day == null || day.getItems() == null) continue;
            if (dayIndex != null && !dayIndex.equals(day.getDayIndex())) continue;
            for (ItineraryItemVO item : day.getItems()) {
                matches.add(new Match(item.getId(), item.getPoiId(), day.getDayIndex(), item.getPoiName(),
                        item.getItemType(), item.getArriveTime() == null ? null : item.getArriveTime().toString(),
                        Boolean.TRUE.equals(item.getMustVisit())));
            }
        }
        return matches;
    }

    /**
     * 按顺序位置定位非住宿条目：position 从 1 开始，-1 表示最后一个。
     * 传 dayIndex 时在该天内计数，否则按整份行程的先后顺序。
     */
    public List<Match> findByPosition(ItineraryDetailVO detail, Integer dayIndex, int position) {
        return findByPosition(detail, dayIndex, position, null);
    }

    /** 位置 + 类型过滤；itemType 为空时等价于「景点或餐饮」 */
    public List<Match> findByPosition(ItineraryDetailVO detail, Integer dayIndex, int position,
                                      String itemType) {
        List<Match> candidates = new ArrayList<>();
        for (Match match : list(detail, dayIndex)) {
            if ("lodging".equals(match.itemType())) continue;
            if (itemType != null && !itemType.equals(match.itemType())) continue;
            candidates.add(match);
        }
        if (candidates.isEmpty()) return List.of();
        int index = position < 0 ? candidates.size() - 1 : position - 1;
        if (index < 0 || index >= candidates.size()) return List.of();
        return List.of(candidates.get(index));
    }

    /** 按条目 ID 回查，用于用户回复序号后的二次确认 */
    public Match findById(ItineraryDetailVO detail, Long itemId) {
        if (detail == null || detail.getDays() == null || itemId == null) return null;
        for (ItineraryDayVO day : detail.getDays()) {
            if (day == null || day.getItems() == null) continue;
            for (ItineraryItemVO item : day.getItems()) {
                if (itemId.equals(item.getId())) {
                    return new Match(item.getId(), item.getPoiId(), day.getDayIndex(), item.getPoiName(),
                            item.getItemType(), item.getArriveTime() == null ? null : item.getArriveTime().toString(),
                            Boolean.TRUE.equals(item.getMustVisit()));
                }
            }
        }
        return null;
    }

    public static String normalize(String text) {
        if (text == null) return "";
        return text.replaceAll("\\s+", "")
                .replace("（", "(").replace("）", ")")
                .trim();
    }
}
