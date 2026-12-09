package com.travel.user.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.travel.behavior.service.InteractionService;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.common.PageData;
import com.travel.poi.entity.Poi;
import com.travel.poi.mapper.PoiMapper;
import com.travel.user.dto.FavoriteVO;
import com.travel.user.dto.InterestSurveyRequest;
import com.travel.user.dto.RatingVO;
import com.travel.user.dto.UpdateProfileRequest;
import com.travel.user.dto.UpdateStartPointRequest;
import com.travel.user.dto.UserProfileVO;
import com.travel.user.entity.User;
import com.travel.user.entity.UserFavorite;
import com.travel.user.entity.UserInterest;
import com.travel.user.entity.UserProfile;
import com.travel.user.entity.UserRating;
import com.travel.user.mapper.UserFavoriteMapper;
import com.travel.user.mapper.UserInterestMapper;
import com.travel.user.mapper.UserMapper;
import com.travel.user.mapper.UserProfileMapper;
import com.travel.user.mapper.UserRatingMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class UserService {

    /** 与 poi.category_l1 对齐的类别白名单，防止问卷写入脏数据 */
    private static final Set<String> CATEGORY_WHITELIST = Set.of(
            "风景名胜", "科教文化服务", "餐饮服务", "购物服务", "住宿服务");

    private final UserMapper userMapper;
    private final UserProfileMapper userProfileMapper;
    private final UserInterestMapper userInterestMapper;
    private final UserFavoriteMapper userFavoriteMapper;
    private final UserRatingMapper userRatingMapper;
    private final PoiMapper poiMapper;
    private final InteractionService interactionService;

    public UserProfileVO getProfile(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ErrorCode.USER_NOT_FOUND);
        }
        UserProfile profile = userProfileMapper.selectById(userId);
        List<UserInterest> interests = userInterestMapper.selectList(
                new LambdaQueryWrapper<UserInterest>()
                        .eq(UserInterest::getUserId, userId)
                        .orderByDesc(UserInterest::getWeight));

        UserProfileVO vo = new UserProfileVO();
        vo.setId(user.getId());
        vo.setUsername(user.getUsername());
        vo.setNickname(user.getNickname());
        vo.setAvatar(user.getAvatar());
        vo.setEmail(user.getEmail());
        vo.setRole(user.getRole());
        vo.setCreatedAt(user.getCreatedAt());
        if (profile != null) {
            vo.setPace(profile.getPace());
            vo.setBudgetLevel(profile.getBudgetLevel());
            vo.setCompanion(profile.getCompanion());
            vo.setPreferredDays(profile.getPreferredDays());
            vo.setStartSource(profile.getStartSource());
            vo.setStartKey(profile.getStartKey());
            vo.setStartName(profile.getStartName());
            vo.setStartLng(profile.getStartLng());
            vo.setStartLat(profile.getStartLat());
        }
        vo.setCategories(interests.stream().map(UserInterest::getCategory).toList());
        vo.setSurveyDone(!interests.isEmpty());
        return vo;
    }

    /**
     * 保存兴趣画像问卷：标量维度 upsert，类别偏好整体覆盖。
     * 整体覆盖而非增量合并，保证用户取消勾选后能真正生效。
     */
    @Transactional
    public UserProfileVO saveSurvey(Long userId, InterestSurveyRequest request) {
        for (String category : request.getCategories()) {
            if (!CATEGORY_WHITELIST.contains(category)) {
                throw new BizException(ErrorCode.INVALID_PARAM, "不支持的类别：" + category);
            }
        }

        UserProfile profile = userProfileMapper.selectById(userId);
        boolean exists = profile != null;
        if (!exists) {
            profile = new UserProfile();
            profile.setUserId(userId);
        }
        profile.setPace(request.getPace());
        profile.setBudgetLevel(request.getBudgetLevel());
        profile.setCompanion(request.getCompanion());
        profile.setPreferredDays(request.getPreferredDays());
        if (exists) {
            userProfileMapper.updateById(profile);
        } else {
            userProfileMapper.insert(profile);
        }

        userInterestMapper.delete(new LambdaQueryWrapper<UserInterest>()
                .eq(UserInterest::getUserId, userId));
        for (String category : request.getCategories()) {
            UserInterest interest = new UserInterest();
            interest.setUserId(userId);
            interest.setCategory(category);
            interest.setWeight(BigDecimal.ONE);
            interest.setSource("survey");
            userInterestMapper.insert(interest);
        }
        return getProfile(userId);
    }

    /**
     * 更新昵称与头像。头像传空串时清空，回退到「首字母头像」。
     * updateById 默认忽略 null 字段，因此改用 UpdateWrapper 显式 set，保证能清空。
     */
    @Transactional
    public UserProfileVO updateProfile(Long userId, UpdateProfileRequest request) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ErrorCode.USER_NOT_FOUND);
        }
        String nickname = request.getNickname().trim();
        String avatar = StringUtils.hasText(request.getAvatar()) ? request.getAvatar().trim() : null;
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, userId)
                .set(User::getNickname, nickname)
                .set(User::getAvatar, avatar));
        return getProfile(userId);
    }

    /** 保存常用出发点：画像不存在时一并创建，返回最新资料。 */
    @Transactional
    public UserProfileVO saveStartPoint(Long userId, UpdateStartPointRequest request) {
        UserProfile profile = userProfileMapper.selectById(userId);
        boolean exists = profile != null;
        if (!exists) {
            profile = new UserProfile();
            profile.setUserId(userId);
        }
        profile.setStartSource(request.getSource());
        profile.setStartKey(StringUtils.hasText(request.getKey()) ? request.getKey().trim() : null);
        profile.setStartName(request.getName().trim());
        profile.setStartLng(request.getLng());
        profile.setStartLat(request.getLat());
        if (exists) {
            userProfileMapper.updateById(profile);
        } else {
            userProfileMapper.insert(profile);
        }
        return getProfile(userId);
    }

    /**
     * 撤销评分：只删自己的记录，未评过时返回 false（幂等）。
     */
    @Transactional
    public boolean revokeRating(Long userId, Long poiId) {
        int removed = userRatingMapper.delete(new LambdaQueryWrapper<UserRating>()
                .eq(UserRating::getUserId, userId)
                .eq(UserRating::getPoiId, poiId));
        return removed > 0;
    }

    public PageData<FavoriteVO> listFavorites(Long userId, int page, int size,
                                             String keyword, String category) {
        String kw = StringUtils.hasText(keyword) ? escapeLike(keyword.trim()) : null;
        String cat = StringUtils.hasText(category) ? category.trim() : null;
        long total = userFavoriteMapper.countByUser(userId, kw, cat);
        List<FavoriteVO> list = total == 0
                ? List.of()
                : userFavoriteMapper.listByUser(userId, kw, cat, (page - 1) * size, size);
        return new PageData<>(total, page, size, list);
    }

    /**
     * LIKE 模糊查询的转义：用户输入的 % 和 _ 不应被当成通配符。
     * MySQL 的 LIKE 默认以反斜杠为转义符，因此只需给这三个字符加前缀。
     */
    private static String escapeLike(String raw) {
        return raw.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    /**
     * 收藏，幂等：重复收藏不会产生重复记录，也不再重复记埋点。
     */
    @Transactional
    public boolean addFavorite(Long userId, Long poiId) {
        Poi poi = requireOnlinePoi(poiId);
        Long exists = userFavoriteMapper.selectCount(new LambdaQueryWrapper<UserFavorite>()
                .eq(UserFavorite::getUserId, userId)
                .eq(UserFavorite::getPoiId, poiId));
        if (exists != null && exists > 0) {
            return false;
        }
        UserFavorite favorite = new UserFavorite();
        favorite.setUserId(userId);
        favorite.setPoiId(poiId);
        userFavoriteMapper.insert(favorite);
        interactionService.record(userId, poi.getId(), "favorite", null, null,
                Map.of("poiName", poi.getName()));
        return true;
    }

    @Transactional
    public boolean removeFavorite(Long userId, Long poiId) {
        int removed = userFavoriteMapper.delete(new LambdaQueryWrapper<UserFavorite>()
                .eq(UserFavorite::getUserId, userId)
                .eq(UserFavorite::getPoiId, poiId));
        if (removed > 0) {
            interactionService.record(userId, poiId, "unfavorite", null, null, null);
            return true;
        }
        return false;
    }

    /**
     * 批量取消收藏：只删当前用户自己的记录，重复提交幂等（返回实际删除条数）。
     * 埋点按实际删除的 POI 逐条写入，数量受请求上限（100）约束。
     */
    @Transactional
    public int removeFavorites(Long userId, List<Long> poiIds) {
        List<Long> distinctIds = poiIds.stream().distinct().toList();
        List<Long> existed = userFavoriteMapper.selectList(new LambdaQueryWrapper<UserFavorite>()
                        .select(UserFavorite::getPoiId)
                        .eq(UserFavorite::getUserId, userId)
                        .in(UserFavorite::getPoiId, distinctIds))
                .stream().map(UserFavorite::getPoiId).toList();
        if (existed.isEmpty()) {
            return 0;
        }
        int removed = userFavoriteMapper.delete(new LambdaQueryWrapper<UserFavorite>()
                .eq(UserFavorite::getUserId, userId)
                .in(UserFavorite::getPoiId, existed));
        existed.forEach(poiId ->
                interactionService.record(userId, poiId, "unfavorite", null, null, null));
        return removed;
    }

    public PageData<RatingVO> listRatings(Long userId, int page, int size) {
        long total = userRatingMapper.countByUser(userId);
        List<RatingVO> list = total == 0
                ? List.of()
                : userRatingMapper.listByUser(userId, (page - 1) * size, size);
        return new PageData<>(total, page, size, list);
    }

    /**
     * 评分，同一用户对同一 POI 只保留一条状态，重复评分覆盖。
     */
    @Transactional
    public void rate(Long userId, Long poiId, Integer score) {
        Poi poi = requireOnlinePoi(poiId);
        UserRating existing = userRatingMapper.selectOne(new LambdaQueryWrapper<UserRating>()
                .eq(UserRating::getUserId, userId)
                .eq(UserRating::getPoiId, poiId));
        if (existing == null) {
            UserRating rating = new UserRating();
            rating.setUserId(userId);
            rating.setPoiId(poiId);
            rating.setScore(score);
            userRatingMapper.insert(rating);
        } else {
            existing.setScore(score);
            userRatingMapper.updateById(existing);
        }
        interactionService.record(userId, poi.getId(), "rate", BigDecimal.valueOf(score), null, null);
    }

    private Poi requireOnlinePoi(Long poiId) {
        Poi poi = poiMapper.selectById(poiId);
        if (poi == null || poi.getStatus() == null || poi.getStatus() != 1) {
            throw new BizException(ErrorCode.POI_NOT_FOUND);
        }
        return poi;
    }
}
