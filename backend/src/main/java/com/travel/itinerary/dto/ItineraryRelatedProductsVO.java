package com.travel.itinerary.dto;

import com.travel.trade.product.dto.PoiTicketGroupVO;
import com.travel.trade.product.dto.ProductSummaryVO;
import lombok.Data;

import java.util.List;

/**
 * 行程关联商品：行程内各景点的在售门票 + 全站在售行程套餐。
 */
@Data
public class ItineraryRelatedProductsVO {

    private List<PoiTicketGroupVO> poiGroups;
    private List<ProductSummaryVO> packages;
}
