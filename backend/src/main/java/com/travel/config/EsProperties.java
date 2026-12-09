package com.travel.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * ES 相关配置。
 * <p>
 * 索引名、同步批量、查询超时集中在这里，业务代码不重复硬编码。
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.es")
public class EsProperties {

    /** 关闭后检索与索引同步全部跳过，业务回落 MySQL */
    private boolean enabled = true;

    private String poiIndex = "poi_v1";

    private String postIndex = "post_v1";

    private int syncBatchSize = 500;

    private long queryTimeoutMs = 800;
}
