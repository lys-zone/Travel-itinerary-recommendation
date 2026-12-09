package com.travel.community.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class LikeStateVO {

    private Boolean liked;
    private Integer likeCount;
}
