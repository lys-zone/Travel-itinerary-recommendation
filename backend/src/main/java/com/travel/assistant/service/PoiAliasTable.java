package com.travel.assistant.service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 人工维护的景点别名/简称表：只做精确别名替换，不做编辑距离纠错。
 * 新增别名时以「口语说法 → 库里真实名称片段」维护，两个方向都能被检索到。
 */
public final class PoiAliasTable {

    private static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("河坊街", "清河坊步行街"),
            Map.entry("城隍阁", "吴山景区-城隍阁景区"),
            Map.entry("断桥", "断桥残雪"),
            Map.entry("灵隐", "灵隐寺"),
            Map.entry("雷峰塔", "雷峰塔景区"),
            Map.entry("九溪", "九溪风景区")
    );

    private PoiAliasTable() {
    }

    /**
     * 检索词列表：原词在前、别名在后。
     * 精确匹配按此顺序尝试；包含匹配由调用方从后往前试，让别名优先于原词的模糊结果。
     */
    static List<String> keywords(String name) {
        String keyword = name == null ? "" : name.trim();
        if (keyword.isEmpty()) {
            return List.of();
        }
        String canonical = ALIASES.get(keyword);
        if (canonical == null || canonical.equals(keyword)) {
            return List.of(keyword);
        }
        return List.of(keyword, canonical);
    }

    /** 别名对应的标准检索词；不是别名时返回原词 */
    static String canonicalOf(String name) {
        String keyword = name == null ? "" : name.trim();
        return ALIASES.getOrDefault(keyword, keyword);
    }

    /** 供维护检查与测试使用 */
    static Set<String> aliases() {
        return new LinkedHashSet<>(ALIASES.keySet());
    }
}
