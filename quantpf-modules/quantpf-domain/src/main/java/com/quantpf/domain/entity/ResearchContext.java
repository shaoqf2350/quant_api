package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.IdType;
import lombok.Data;
import java.time.LocalDateTime;

/** Immutable task input, separate from model outputs and invocation logs. */
@Data
@TableName("quantpf_research_context")
public class ResearchContext {
    @TableId(value="pk_id", type=IdType.INPUT)
    private Long pkId;
    private Long researchTaskId;
    private LocalDateTime asOfTime;
    private String payload;
    private String contentHash;
    private Long createBy;
    private LocalDateTime createTime;
}
