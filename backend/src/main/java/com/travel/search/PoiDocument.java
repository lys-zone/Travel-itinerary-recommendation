package com.travel.search;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.elasticsearch.annotations.Document;
import org.springframework.data.elasticsearch.annotations.Field;
import org.springframework.data.elasticsearch.annotations.FieldType;
import org.springframework.data.elasticsearch.annotations.GeoPointField;
import org.springframework.data.elasticsearch.core.geo.GeoPoint;

import java.util.List;

/**
 * POI 检索文档。
 * <p>
 * 字段命名与 resources/es/poi_v1*.json 的 mapping 保持一致；
 * 索引名以 {@link EsProperties#getPoiIndex()} 为准，保存时显式传 IndexCoordinates。
 */
@Data
@Document(indexName = "poi_v1", createIndex = false)
public class PoiDocument {

    @Id
    private Long id;

    @Field(type = FieldType.Text)
    private String name;

    @Field(type = FieldType.Text)
    private String address;

    @Field(type = FieldType.Text)
    private List<String> tags;

    @Field(name = "category_l1", type = FieldType.Keyword)
    private String categoryL1;

    @Field(name = "category_l2", type = FieldType.Keyword)
    private String categoryL2;

    @Field(name = "category_l3", type = FieldType.Keyword)
    private String categoryL3;

    @Field(type = FieldType.Keyword)
    private String adname;

    @Field(type = FieldType.Keyword)
    private String adcode;

    @Field(name = "business_area", type = FieldType.Keyword)
    private String businessArea;

    @Field(type = FieldType.Keyword, index = false)
    private String geohash;

    @Field(name = "group_key", type = FieldType.Keyword, index = false)
    private String groupKey;

    @Field(name = "fee_type", type = FieldType.Integer)
    private Integer feeType;

    @Field(name = "category_rank", type = FieldType.Integer)
    private Integer categoryRank;

    @Field(type = FieldType.Float)
    private Double rating;

    @Field(name = "avg_cost", type = FieldType.Double)
    private Double avgCost;

    @GeoPointField
    private GeoPoint location;

    @Field(type = FieldType.Integer)
    private Integer plannable;

    @Field(type = FieldType.Integer)
    private Integer status;

    @Field(name = "cover_url", type = FieldType.Keyword, index = false)
    private String coverUrl;

    @Field(name = "updated_at", type = FieldType.Keyword)
    private String updatedAt;
}
