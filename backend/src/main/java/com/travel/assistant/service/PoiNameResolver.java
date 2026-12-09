package com.travel.assistant.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.travel.poi.entity.Poi;
import com.travel.poi.mapper.PoiMapper;
import org.springframework.stereotype.Component;

import java.util.List;

/** 把对话里的目标名称解析成 POI：先精确同名，再按名称包含兜底，优先可规划、评分高的结果。 */
@Component
public class PoiNameResolver {

    private final PoiMapper poiMapper;

    public PoiNameResolver(PoiMapper poiMapper) {
        this.poiMapper = poiMapper;
    }

    public Poi resolve(String name) {
        List<Poi> candidates = resolveCandidates(name);
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    /**
     * 目标名称可能对应多个地点：先取精确同名（可能多家分店），没有再按名称包含。
     * 返回 1 条时调用方可直接使用，多条时交给用户按序号选择。
     */
    public List<Poi> resolveCandidates(String name) {
        return resolveCandidates(name, null);
    }

    /**
     * lodging 为 null 时不限类型；true 只要住宿，false 排除住宿。
     * 先取精确同名（可能多家分店），没有再按名称包含；别名优先于原词的模糊结果。
     */
    public List<Poi> resolveCandidates(String name, Boolean lodging) {
        List<String> keywords = PoiAliasTable.keywords(name);
        if (keywords.isEmpty()) return List.of();
        // 原词精确 > 别名精确
        for (String keyword : keywords) {
            List<Poi> exact = query(keyword, true, lodging);
            if (!exact.isEmpty()) return exact;
        }
        // 别名包含 > 原词包含（如「河坊街」优先命中「清河坊步行街」）
        for (int i = keywords.size() - 1; i >= 0; i--) {
            List<Poi> fuzzy = query(keywords.get(i), false, lodging);
            if (!fuzzy.isEmpty()) return fuzzy;
        }
        return List.of();
    }

    private List<Poi> query(String keyword, boolean exact, Boolean lodging) {
        LambdaQueryWrapper<Poi> wrapper = new LambdaQueryWrapper<Poi>()
                .eq(Poi::getStatus, 1)
                .orderByDesc(Poi::getPlannable)
                .orderByDesc(Poi::getRating)
                .last("limit 8");
        if (lodging != null) {
            if (lodging) {
                wrapper.eq(Poi::getCategoryL1, "住宿服务");
            } else {
                // category_l1 为空的 POI 也按非住宿处理
                wrapper.and(w -> w.isNull(Poi::getCategoryL1).or().ne(Poi::getCategoryL1, "住宿服务"));
            }
        }
        if (exact) {
            wrapper.eq(Poi::getName, keyword);
        } else {
            wrapper.like(Poi::getName, keyword);
        }
        return poiMapper.selectList(wrapper);
    }
}
