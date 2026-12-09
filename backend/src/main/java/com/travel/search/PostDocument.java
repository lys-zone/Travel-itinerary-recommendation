package com.travel.search;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.elasticsearch.annotations.Document;
import org.springframework.data.elasticsearch.annotations.Field;
import org.springframework.data.elasticsearch.annotations.FieldType;

import java.util.List;

/**
 * 帖子检索文档。
 * <p>
 * 字段命名与 resources/es/post_v1*.json 的 mapping 保持一致；
 * 保存时显式传 IndexCoordinates，索引名以 {@link com.travel.config.EsProperties#getPostIndex()} 为准。
 */
@Data
@Document(indexName = "post_v1", createIndex = false)
public class PostDocument {

    @Id
    private Long id;

    @Field(type = FieldType.Text)
    private String title;

    @Field(type = FieldType.Text)
    private String content;

    @Field(name = "author_id", type = FieldType.Long)
    private Long authorId;

    @Field(name = "author_nickname", type = FieldType.Keyword, index = false)
    private String authorNickname;

    @Field(name = "author_avatar", type = FieldType.Keyword, index = false)
    private String authorAvatar;

    @Field(name = "cover_url", type = FieldType.Keyword, index = false)
    private String coverUrl;

    @Field(name = "poi_ids", type = FieldType.Long)
    private List<Long> poiIds;

    @Field(name = "poi_names", type = FieldType.Keyword, index = false)
    private List<String> poiNames;

    @Field(name = "like_count", type = FieldType.Integer)
    private Integer likeCount;

    @Field(name = "comment_count", type = FieldType.Integer)
    private Integer commentCount;

    @Field(name = "view_count", type = FieldType.Integer)
    private Integer viewCount;

    @Field(name = "created_at", type = FieldType.Keyword)
    private String createdAt;

    @Field(type = FieldType.Integer)
    private Integer status;
}
