package com.travel.itinerary.dto;

import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

/** 调整某天的站点顺序：必须提交当天全部可移动条目（住宿固定末尾，不参与） */
@Data
public class OrderDayRequest {

    @NotEmpty(message = "请提交当天条目顺序")
    private List<Long> itemIds;
}
