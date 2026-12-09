package com.travel.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

/**
 * 图片上传配置。
 * <p>
 * 存储目录默认给本地开发用相对路径，容器内通过 UPLOAD_DIR 指向挂载卷。
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.upload")
public class UploadProperties {

    private String dir = "./data/uploads";

    /** 对外访问前缀，与 WebMvcConfig 的资源映射、nginx 反代保持一致 */
    private String urlPrefix = "/uploads";

    /** 单次最多上传张数 */
    private int maxCount = 9;

    /** 单张大小上限 */
    private DataSize maxFileSize = DataSize.ofMegabytes(5);
}
