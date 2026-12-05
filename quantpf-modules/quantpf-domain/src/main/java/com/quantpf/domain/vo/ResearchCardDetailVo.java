package com.quantpf.domain.vo;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * 研究决策卡详情聚合视图对象（《详设_2 落地指导》§2.1.3 详情页一次返回 / V5 §15.3 驾驶舱）。
 * <p>card + claims + counterEvidences + reviews + handoff 一个 Vo 返回，
 * 避免前端串行请求打爆后端；子对象批量取回内存组装。</p>
 */
@Data
public class ResearchCardDetailVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 研究决策卡 */
    private ResearchCardVo card;

    /** 关联事实主张（含证据关联） */
    private List<ResearchClaimVo> claims;

    /** 反方研究列表 */
    private List<ResearchCounterEvidenceVo> counterEvidences;

    /** 人工审核/覆盖记录（按审核时间排列） */
    private List<ResearchReviewVo> reviews;

    /** 候选交接（权威状态；未交接为 null） */
    private CandidateHandoffVo handoff;
}
