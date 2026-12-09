package com.travel.itinerary.controller;

import com.travel.assistant.dto.ItineraryWeatherVO;
import com.travel.assistant.service.WeatherService;
import com.travel.common.PageData;
import com.travel.common.Result;
import com.travel.itinerary.dto.ItineraryDetailVO;
import com.travel.itinerary.dto.AddDayRequest;
import com.travel.itinerary.dto.AddItemRequest;
import com.travel.itinerary.dto.LodgingTimeRequest;
import com.travel.itinerary.dto.MoveItemRequest;
import com.travel.itinerary.dto.TravelModeRequest;
import com.travel.itinerary.dto.ItineraryGuideVO;
import com.travel.itinerary.dto.ItineraryListItemVO;
import com.travel.itinerary.dto.ItineraryPlanRequest;
import com.travel.itinerary.dto.ItineraryRelatedProductsVO;
import com.travel.itinerary.dto.ItineraryUndoHistoryVO;
import com.travel.itinerary.dto.ItineraryVO;
import com.travel.itinerary.dto.LockItemRequest;
import com.travel.itinerary.dto.OrderDayRequest;
import com.travel.itinerary.dto.RenameItineraryRequest;
import com.travel.itinerary.dto.ReplaceItemRequest;
import com.travel.itinerary.dto.SavePreviewRequest;
import com.travel.itinerary.dto.ShareVO;
import com.travel.itinerary.dto.UpdateStayRequest;
import com.travel.itinerary.service.ItineraryPdfService;
import com.travel.itinerary.service.ItineraryService;
import com.travel.security.LoginUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;

@Tag(name = "行程规划")
@Validated
@RestController
@RequestMapping("/api/itinerary")
@RequiredArgsConstructor
public class ItineraryController {

    private final ItineraryService itineraryService;
    private final ItineraryPdfService itineraryPdfService;
    private final WeatherService weatherService;

    @Operation(summary = "生成逐日行程并落库（画像可按本次请求临时覆盖）")
    @PostMapping("/plan")
    public Result<ItineraryVO> plan(@AuthenticationPrincipal LoginUser user,
                                    @Valid @RequestBody ItineraryPlanRequest request) {
        return Result.ok(itineraryService.plan(user.id(), request));
    }

    @Operation(summary = "保存预览结果（previewId 由生成接口返回）")
    @PostMapping("/save")
    public Result<ItineraryVO> savePreview(@AuthenticationPrincipal LoginUser user,
                                           @Valid @RequestBody SavePreviewRequest request) {
        return Result.ok(itineraryService.savePreview(user.id(), request));
    }

    @Operation(summary = "重命名行程（只改标题，不重算）")
    @PutMapping("/{id}/title")
    public Result<Void> rename(@AuthenticationPrincipal LoginUser user,
                               @PathVariable Long id,
                               @Valid @RequestBody RenameItineraryRequest request) {
        itineraryService.rename(user.id(), id, request);
        return Result.ok(null);
    }

    @Operation(summary = "替换行程内单个站点（保留停留时长，重算当天交通）")
    @PostMapping("/{id}/items/{itemId}/replace")
    public Result<ItineraryDetailVO> replaceItem(@AuthenticationPrincipal LoginUser user,
                                                 @PathVariable Long id,
                                                 @PathVariable Long itemId,
                                                 @Valid @RequestBody ReplaceItemRequest request) {
        return Result.ok(itineraryService.replaceItem(user.id(), id, itemId, request));
    }

    @Operation(summary = "设置/取消条目为必去点（同步重新规划参数）")
    @PutMapping("/{id}/items/{itemId}/lock")
    public Result<ItineraryDetailVO> lockItem(@AuthenticationPrincipal LoginUser user,
                                              @PathVariable Long id,
                                              @PathVariable Long itemId,
                                              @Valid @RequestBody LockItemRequest request) {
        return Result.ok(itineraryService.lockItem(user.id(), id, itemId, request));
    }

    @Operation(summary = "在指定天之后插入一天（默认末尾追加，可选同时增加一晚住宿）")
    @PostMapping("/{id}/days")
    public Result<ItineraryDetailVO> addDay(@AuthenticationPrincipal LoginUser user,
                                            @PathVariable Long id,
                                            @RequestBody(required = false) AddDayRequest request) {
        boolean withLodging = request == null || !Boolean.FALSE.equals(request.getWithLodging());
        Integer afterDayIndex = request == null ? null : request.getAfterDayIndex();
        Long lodgingPoiId = request == null ? null : request.getLodgingPoiId();
        return Result.ok(itineraryService.addDay(user.id(), id, withLodging, afterDayIndex, lodgingPoiId));
    }

    @Operation(summary = "删除某一天（默认仅空天，force=true 时连同当天全部点位一起删除）")
    @DeleteMapping("/{id}/days/{dayIndex}")
    public Result<ItineraryDetailVO> removeDay(@AuthenticationPrincipal LoginUser user,
                                               @PathVariable Long id,
                                               @PathVariable Integer dayIndex,
                                               @RequestParam(defaultValue = "false") boolean force) {
        return Result.ok(itineraryService.removeDay(user.id(), id, dayIndex, force));
    }

    @Operation(summary = "调整住宿入住时间")
    @PutMapping("/{id}/items/{itemId}/time")
    public Result<ItineraryDetailVO> updateLodgingTime(@AuthenticationPrincipal LoginUser user,
                                                       @PathVariable Long id,
                                                       @PathVariable Long itemId,
                                                       @RequestBody LodgingTimeRequest request) {
        return Result.ok(itineraryService.updateLodgingTime(user.id(), id, itemId, request.getArriveTime()));
    }

    @Operation(summary = "修改某段交通方式并顺延当天时刻")
    @PutMapping("/{id}/items/{itemId}/travel-mode")
    public Result<ItineraryDetailVO> updateTravelMode(@AuthenticationPrincipal LoginUser user,
                                                      @PathVariable Long id,
                                                      @PathVariable Long itemId,
                                                      @RequestBody TravelModeRequest request) {
        return Result.ok(itineraryService.updateTravelMode(user.id(), id, itemId, request.getTravelMode()));
    }

    @Operation(summary = "修改某天全部路段的交通方式并顺延当天时刻")
    @PutMapping("/{id}/days/{dayIndex}/travel-mode")
    public Result<ItineraryDetailVO> updateDayTravelMode(@AuthenticationPrincipal LoginUser user,
                                                         @PathVariable Long id,
                                                         @PathVariable Integer dayIndex,
                                                         @RequestBody TravelModeRequest request) {
        return Result.ok(itineraryService.updateDayTravelMode(user.id(), id, dayIndex, request.getTravelMode()));
    }

    @Operation(summary = "跨天移动点位（景点/餐饮，插到目标天住宿之前）")
    @PostMapping("/{id}/items/{itemId}/move")
    public Result<ItineraryDetailVO> moveItem(@AuthenticationPrincipal LoginUser user,
                                              @PathVariable Long id,
                                              @PathVariable Long itemId,
                                              @RequestBody MoveItemRequest request) {
        return Result.ok(itineraryService.moveItem(user.id(), id, itemId, request.getTargetDayIndex()));
    }

    @Operation(summary = "清空某天的景点与餐饮（保留住宿与必去点）")
    @PostMapping("/{id}/days/{dayIndex}/clear")
    public Result<ItineraryDetailVO> clearDay(@AuthenticationPrincipal LoginUser user,
                                              @PathVariable Long id,
                                              @PathVariable Integer dayIndex) {
        return Result.ok(itineraryService.clearDay(user.id(), id, dayIndex));
    }

    @Operation(summary = "手动添加点位（插到当天住宿之前并重算）")
    @PostMapping("/{id}/items")
    public Result<ItineraryDetailVO> addItem(@AuthenticationPrincipal LoginUser user,
                                             @PathVariable Long id,
                                             @Valid @RequestBody AddItemRequest request) {
        return Result.ok(itineraryService.addItem(user.id(), id, request));
    }

    @Operation(summary = "删除单个站点（住宿不可删，必去点同步参数）")
    @DeleteMapping("/{id}/items/{itemId}")
    public Result<ItineraryDetailVO> deleteItem(@AuthenticationPrincipal LoginUser user,
                                                @PathVariable Long id,
                                                @PathVariable Long itemId) {
        return Result.ok(itineraryService.deleteItem(user.id(), id, itemId));
    }

    @Operation(summary = "调整某天顺序（提交当天全部可移动条目）")
    @PutMapping("/{id}/days/{dayIndex}/order")
    public Result<ItineraryDetailVO> orderDay(@AuthenticationPrincipal LoginUser user,
                                              @PathVariable Long id,
                                              @PathVariable Integer dayIndex,
                                              @Valid @RequestBody OrderDayRequest request) {
        return Result.ok(itineraryService.orderDay(user.id(), id, dayIndex, request));
    }

    @Operation(summary = "撤销最近 N 步手动编辑（默认 1 步，10 分钟内有效）")
    @PostMapping("/{id}/undo")
    public Result<ItineraryDetailVO> undoEdit(@AuthenticationPrincipal LoginUser user,
                                              @PathVariable Long id,
                                              @RequestParam(defaultValue = "1")
                                              @Min(value = 1, message = "至少撤销 1 步")
                                              @Max(value = 8, message = "最多撤销 8 步") Integer steps) {
        return Result.ok(itineraryService.undoEdit(user.id(), id, steps == null ? 1 : steps));
    }

    @Operation(summary = "撤销历史（最近 8 步描述与剩余有效期）")
    @GetMapping("/{id}/undo/history")
    public Result<ItineraryUndoHistoryVO> undoHistory(@AuthenticationPrincipal LoginUser user,
                                                      @PathVariable Long id) {
        return Result.ok(itineraryService.undoHistory(user.id(), id));
    }

    @Operation(summary = "修改站点停留时长（重算当天时刻与交通）")
    @PutMapping("/{id}/items/{itemId}/stay")
    public Result<ItineraryDetailVO> updateStay(@AuthenticationPrincipal LoginUser user,
                                                @PathVariable Long id,
                                                @PathVariable Long itemId,
                                                @Valid @RequestBody UpdateStayRequest request) {
        return Result.ok(itineraryService.updateStay(user.id(), id, itemId, request));
    }

    @Operation(summary = "复制行程（连同明细，返回新行程 ID）")
    @PostMapping("/{id}/copy")
    public Result<Long> copy(@AuthenticationPrincipal LoginUser user,
                             @PathVariable Long id) {
        return Result.ok(itineraryService.copy(user.id(), id));
    }

    @Operation(summary = "我的行程（分页，按生成时间倒序）")
    @GetMapping("/list")
    public Result<PageData<ItineraryListItemVO>> list(
            @AuthenticationPrincipal LoginUser user,
            @RequestParam(defaultValue = "1")
            @Min(value = 1, message = "页码至少为 1") Integer page,
            @RequestParam(defaultValue = "10")
            @Min(value = 1, message = "每页至少 1 条")
            @Max(value = 50, message = "每页最多 50 条") Integer size) {
        return Result.ok(itineraryService.list(user.id(), page, size));
    }

    @Operation(summary = "行程详情（逐日条目 + 画像/参数快照）")
    @GetMapping("/{id}")
    public Result<ItineraryDetailVO> detail(@AuthenticationPrincipal LoginUser user,
                                            @PathVariable Long id) {
        return Result.ok(itineraryService.detail(user.id(), id));
    }

    @Operation(summary = "行程日期内的天气与穿衣提示（无预报时 available=false）")
    @GetMapping("/{id}/weather")
    public Result<ItineraryWeatherVO> weather(@AuthenticationPrincipal LoginUser user,
                                              @PathVariable Long id) {
        return Result.ok(weatherService.weather(user.id(), id));
    }

    @Operation(summary = "预览行程日期内的天气（基于预览快照，不落库）")
    @GetMapping("/weather/preview")
    public Result<ItineraryWeatherVO> weatherPreview(@AuthenticationPrincipal LoginUser user,
                                                     @RequestParam String previewId) {
        return Result.ok(weatherService.weatherPreview(user.id(), previewId));
    }

    @Operation(summary = "行程关联商品（按行程内景点汇总在售门票，附带套餐）")
    @GetMapping("/{id}/related-products")
    public Result<ItineraryRelatedProductsVO> relatedProducts(
            @AuthenticationPrincipal LoginUser user,
            @PathVariable Long id) {
        return Result.ok(itineraryService.relatedProducts(user.id(), id));
    }

    @Operation(summary = "深度攻略（付费行程需已解锁权益）")
    @GetMapping("/{id}/guide")
    public Result<ItineraryGuideVO> guide(@AuthenticationPrincipal LoginUser user,
                                          @PathVariable Long id) {
        return Result.ok(itineraryService.guide(user.id(), id));
    }

    @Operation(summary = "下载行程 PDF（A4 行程单，含站点封面）")
    @GetMapping("/{id}/pdf")
    public ResponseEntity<byte[]> pdf(@AuthenticationPrincipal LoginUser user,
                                      @PathVariable Long id) {
        ItineraryDetailVO detail = itineraryService.detail(user.id(), id);
        ItineraryPdfService.PdfFile pdf = itineraryPdfService.render(detail);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(pdf.filename(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(MediaType.APPLICATION_PDF)
                .contentLength(pdf.bytes().length)
                .body(pdf.bytes());
    }

    @Operation(summary = "删除行程（连同明细）")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@AuthenticationPrincipal LoginUser user,
                               @PathVariable Long id) {
        itineraryService.delete(user.id(), id);
        return Result.ok(null);
    }

    @Operation(summary = "生成只读分享链接（已分享则原样返回，幂等）")
    @PostMapping("/{id}/share")
    public Result<ShareVO> share(@AuthenticationPrincipal LoginUser user,
                                 @PathVariable Long id) {
        return Result.ok(itineraryService.share(user.id(), id));
    }

    @Operation(summary = "取消分享（旧链接立即失效）")
    @DeleteMapping("/{id}/share")
    public Result<Void> revokeShare(@AuthenticationPrincipal LoginUser user,
                                    @PathVariable Long id) {
        itineraryService.revokeShare(user.id(), id);
        return Result.ok(null);
    }
}
