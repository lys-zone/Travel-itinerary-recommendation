package com.travel.user.controller;

import com.travel.common.PageData;
import com.travel.common.Result;
import com.travel.security.LoginUser;
import com.travel.user.dto.FavoriteBatchRemoveRequest;
import com.travel.user.dto.FavoriteVO;
import com.travel.user.dto.InterestSurveyRequest;
import com.travel.user.dto.RatingVO;
import com.travel.user.dto.UpdateProfileRequest;
import com.travel.user.dto.UpdateStartPointRequest;
import com.travel.user.dto.UserProfileVO;
import com.travel.user.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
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

import java.util.List;

@Tag(name = "用户中心")
@Validated
@RestController
@RequestMapping("/api/user")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;

    @Operation(summary = "获取个人资料与兴趣画像")
    @GetMapping("/profile")
    public Result<UserProfileVO> profile(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(userService.getProfile(user.id()));
    }

    @Operation(summary = "更新昵称与头像")
    @PutMapping("/profile")
    public Result<UserProfileVO> updateProfile(@AuthenticationPrincipal LoginUser user,
                                               @Valid @RequestBody UpdateProfileRequest request) {
        return Result.ok(userService.updateProfile(user.id(), request));
    }

    @Operation(summary = "保存常用出发点（预设/POI/定位/地址）")
    @PutMapping("/start-point")
    public Result<UserProfileVO> saveStartPoint(@AuthenticationPrincipal LoginUser user,
                                                @Valid @RequestBody UpdateStartPointRequest request) {
        return Result.ok(userService.saveStartPoint(user.id(), request));
    }

    @Operation(summary = "提交/更新兴趣画像问卷")
    @PutMapping("/interest")
    public Result<UserProfileVO> saveInterest(@AuthenticationPrincipal LoginUser user,
                                              @Valid @RequestBody InterestSurveyRequest request) {
        return Result.ok(userService.saveSurvey(user.id(), request));
    }

    @Operation(summary = "我的收藏（分页，支持关键词与类别筛选）")
    @GetMapping("/favorites")
    public Result<PageData<FavoriteVO>> favorites(@AuthenticationPrincipal LoginUser user,
                                                  @RequestParam(defaultValue = "1")
                                                  @Min(value = 1, message = "页码从 1 开始") Integer page,
                                                  @RequestParam(defaultValue = "20")
                                                  @Min(value = 1, message = "每页至少 1 条")
                                                  @Max(value = 100, message = "每页最多 100 条") Integer size,
                                                  @RequestParam(required = false)
                                                  @Size(max = 50, message = "关键词最多 50 个字符") String keyword,
                                                  @RequestParam(required = false)
                                                  @Size(max = 20, message = "类别最多 20 个字符") String category) {
        return Result.ok(userService.listFavorites(user.id(), page, size, keyword, category));
    }

    @Operation(summary = "收藏 POI（幂等）")
    @PostMapping("/favorites/{poiId}")
    public Result<Boolean> addFavorite(@AuthenticationPrincipal LoginUser user,
                                       @PathVariable Long poiId) {
        return Result.ok(userService.addFavorite(user.id(), poiId));
    }

    @Operation(summary = "取消收藏")
    @DeleteMapping("/favorites/{poiId}")
    public Result<Boolean> removeFavorite(@AuthenticationPrincipal LoginUser user,
                                          @PathVariable Long poiId) {
        return Result.ok(userService.removeFavorite(user.id(), poiId));
    }

    @Operation(summary = "批量取消收藏（返回实际删除条数）")
    @PostMapping("/favorites/batch-remove")
    public Result<Integer> removeFavorites(@AuthenticationPrincipal LoginUser user,
                                           @Valid @RequestBody FavoriteBatchRemoveRequest request) {
        return Result.ok(userService.removeFavorites(user.id(), request.getPoiIds()));
    }

    @Operation(summary = "我的评分（分页）")
    @GetMapping("/ratings")
    public Result<PageData<RatingVO>> ratings(@AuthenticationPrincipal LoginUser user,
                                              @RequestParam(defaultValue = "1")
                                              @Min(value = 1, message = "页码从 1 开始") Integer page,
                                              @RequestParam(defaultValue = "20")
                                              @Min(value = 1, message = "每页至少 1 条")
                                              @Max(value = 100, message = "每页最多 100 条") Integer size) {
        return Result.ok(userService.listRatings(user.id(), page, size));
    }

    @Operation(summary = "给 POI 评分（1-5，重复评分覆盖）")
    @PostMapping("/ratings/{poiId}")
    public Result<Void> rate(@AuthenticationPrincipal LoginUser user,
                             @PathVariable Long poiId,
                             @RequestParam @Min(1) @Max(5) Integer score) {
        userService.rate(user.id(), poiId, score);
        return Result.ok(null);
    }

    @Operation(summary = "撤销对 POI 的评分（幂等，返回是否真的删除）")
    @DeleteMapping("/ratings/{poiId}")
    public Result<Boolean> revokeRating(@AuthenticationPrincipal LoginUser user,
                                        @PathVariable Long poiId) {
        return Result.ok(userService.revokeRating(user.id(), poiId));
    }
}
