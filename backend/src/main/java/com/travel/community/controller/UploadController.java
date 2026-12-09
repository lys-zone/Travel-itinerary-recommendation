package com.travel.community.controller;

import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.common.Result;
import com.travel.config.UploadProperties;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * 社区图片上传。
 * <p>
 * 只处理图片落盘与 URL 生成，不校验业务归属：发帖时由帖子接口保存图片顺序。
 * 文件名统一 UUID，不使用原始文件名，避免路径穿越与重名覆盖。
 */
@Tag(name = "社区图片")
@RestController
@RequestMapping("/api/community")
@RequiredArgsConstructor
public class UploadController {

    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("jpg", "jpeg", "png", "webp");
    private static final Set<String> ALLOWED_CONTENT_TYPES =
            Set.of("image/jpeg", "image/png", "image/webp");
    private static final DateTimeFormatter MONTH_PATH = DateTimeFormatter.ofPattern("yyyy/MM");

    private final UploadProperties properties;

    @Operation(summary = "上传社区图片（单次最多 9 张，单张不超过 5MB）")
    @PostMapping(value = "/images", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<List<String>> upload(@RequestParam("files") List<MultipartFile> files) {
        if (files == null || files.isEmpty()) {
            throw new BizException(ErrorCode.MISSING_PARAM, "请选择要上传的图片");
        }
        if (files.size() > properties.getMaxCount()) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    "单次最多上传 " + properties.getMaxCount() + " 张图片");
        }
        List<String> extensions = new ArrayList<>(files.size());
        for (MultipartFile file : files) {
            extensions.add(validate(file));
        }

        String monthPath = MONTH_PATH.format(LocalDate.now());
        Path root = Paths.get(properties.getDir()).toAbsolutePath().normalize();
        Path targetDir = root.resolve(monthPath).normalize();
        if (!targetDir.startsWith(root)) {
            throw new BizException(ErrorCode.INVALID_PARAM, "上传目录非法");
        }
        try {
            Files.createDirectories(targetDir);
            List<String> urls = new ArrayList<>(files.size());
            for (int i = 0; i < files.size(); i++) {
                String name = UUID.randomUUID().toString().replace("-", "")
                        + "." + extensions.get(i);
                files.get(i).transferTo(targetDir.resolve(name).toFile());
                urls.add(properties.getUrlPrefix() + "/" + monthPath + "/" + name);
            }
            return Result.ok(urls);
        } catch (IOException e) {
            throw new BizException(ErrorCode.IMAGE_UPLOAD_FAILED, "图片保存失败，请重试");
        }
    }

    /** 校验通过返回规范化后的扩展名，任一文件不合法直接拒绝整批 */
    private String validate(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "图片不能为空");
        }
        if (file.getSize() > properties.getMaxFileSize().toBytes()) {
            throw new BizException(ErrorCode.IMAGE_TOO_LARGE,
                    "单张图片不能超过 " + properties.getMaxFileSize().toMegabytes() + "MB");
        }
        String ext = StringUtils.getFilenameExtension(file.getOriginalFilename());
        ext = ext == null ? "" : ext.toLowerCase(Locale.ROOT);
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw new BizException(ErrorCode.IMAGE_TYPE_NOT_ALLOWED, "仅支持 jpg/jpeg/png/webp 格式");
        }
        String contentType = file.getContentType();
        if (contentType == null || !ALLOWED_CONTENT_TYPES.contains(contentType.toLowerCase(Locale.ROOT))) {
            throw new BizException(ErrorCode.IMAGE_TYPE_NOT_ALLOWED, "仅支持 jpg/jpeg/png/webp 格式");
        }
        return ext;
    }
}
