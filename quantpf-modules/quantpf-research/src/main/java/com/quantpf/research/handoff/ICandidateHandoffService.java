package com.quantpf.research.handoff;

import com.quantpf.domain.entity.CandidateHandoff;
import com.quantpf.domain.vo.CandidateHandoffVo;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.mybatis.core.page.PageQuery;

/**
 * 候选交接服务（《详设_2 落地指导》§2.3 CandidateHandoffService，详设2 §18.3/18.4，模块二→模块三）。
 *
 * <p>边界：幂等交接（同幂等键返回原回执）、payload 只传引用不复制内容、
 * 创建成功后发布 ResearchCandidateReadyEvent；不写模块三状态。</p>
 *
 * @author QuantPF
 */
public interface ICandidateHandoffService {

    /**
     * 幂等创建候选交接。
     *
     * <p>幂等键 = {@code handoff:card:{cardId}:v{cardVersion}}：先查后插 + 唯一键
     * （uk_handoff_idem）DuplicateKeyException 兜底返回原记录。卡片过期（valid_until &lt; now）
     * 或关联事实 INVALIDATED 时置 HANDOFF_INVALIDATED（QPF-RESEARCH-007 语义，reject_reason 留痕），
     * 无下游副作用（不发布事件）。v1 无模块三回执接口：成功只置 HANDOFF_PENDING，receipt_at 为 NULL，
     * 事件发布后回写 event_published=1，但不等同于对方已接收。</p>
     *
     * @param cardId        研究卡主键（必填）
     * @param cardVersion   研究卡版本（必填）
     * @param candidateId   候选评估主键（null 时回落 card.assessment_id）
     * @param correlationId 关联ID（可空，链路追踪）
     * @return 已创建或既有（幂等命中）的交接记录，永不为 null
     */
    /** 确认卡片前重检基础研究；失败抛异常，禁止人工确认绕过基础失效。 */
    void assertReviewable(com.quantpf.domain.entity.ResearchCard card);

    CandidateHandoff createHandoff(Long cardId, Integer cardVersion, Long candidateId, String correlationId);

    /**
     * 分页查询交接记录（按创建时间倒序）。
     *
     * @param status    交接状态过滤（可空）
     * @param cardId    研究卡过滤（可空）
     * @param pageQuery 分页参数
     */
    PageResult<CandidateHandoffVo> queryPage(String status, Long cardId, PageQuery pageQuery);

    /**
     * 查询交接详情。
     *
     * @param pkId 交接主键
     * @return 交接视图；不存在返回 null
     */
    CandidateHandoffVo queryById(Long pkId);
}
