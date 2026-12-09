package com.travel.rec.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("rec_log")
public class RecLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String requestId;
    private Long userId;
    private String scene;
    private String candidatesJson;
    private String chosenJson;
    private String modelVersion;
    private String contextJson;
}
