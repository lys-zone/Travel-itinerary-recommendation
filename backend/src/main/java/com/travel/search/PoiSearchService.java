package com.travel.search;

import com.travel.common.PageData;
import com.travel.poi.dto.PoiSearchQuery;
import com.travel.poi.dto.PoiVO;

import java.util.List;

/**
 * POI 检索统一接口。
 * <p>
 * PoiService 只依赖该接口，ES 与 MySQL 实现可切换；
 * ES 异常或开关关闭时由 EsPoiSearchService 内部回落到 MySQL。
 */
public interface PoiSearchService {

    PageData<PoiVO> search(PoiSearchQuery query);

    List<PoiVO> nearby(Long excludeId, PoiSearchQuery query, int limit);
}
