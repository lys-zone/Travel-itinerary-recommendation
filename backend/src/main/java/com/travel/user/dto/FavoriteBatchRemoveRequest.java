package com.travel.user.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 批量取消收藏。只允许删除当前用户自己的记录，数量上限与列表分页上限一致。
 */
@Data
public class FavoriteBatchRemoveRequest {

    @NotEmpty(message = "请选择要取消收藏的地点")
    @Size(max = 100, message = "一次最多取消 100 条")
    private List<@NotNull(message = "POI ID 不能为空")
                 @Positive(message = "POI ID 必须为正整数") Long> poiIds;
}
