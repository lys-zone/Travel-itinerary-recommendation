package com.travel.search;

import com.travel.common.PageData;
import com.travel.poi.dto.PoiSearchQuery;
import com.travel.poi.dto.PoiVO;
import com.travel.poi.mapper.PoiMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 原有 MySQL 检索实现，作为 ES 不可用时的降级路径。
 * <p>
 * 复用 PoiMapper.search / countSearch，保持旧接口语义完全一致。
 */
@Service
@RequiredArgsConstructor
public class MysqlPoiSearchService implements PoiSearchService {

    private final PoiMapper poiMapper;

    @Override
    public PageData<PoiVO> search(PoiSearchQuery query) {
        int offset = (query.getPage() - 1) * query.getSize();
        long total = poiMapper.countSearch(query, null);
        List<PoiVO> list = total == 0
                ? List.of()
                : poiMapper.search(query, null, offset, query.getSize());
        return new PageData<>(total, query.getPage(), query.getSize(), list);
    }

    @Override
    public List<PoiVO> nearby(Long excludeId, PoiSearchQuery query, int limit) {
        return poiMapper.search(query, excludeId, 0, limit);
    }
}
