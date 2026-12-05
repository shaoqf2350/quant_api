package com.quantpf.research.qa;

import com.quantpf.common.dify.DifyChatChunk;
import com.quantpf.domain.bo.QaAskBo;
import com.quantpf.domain.vo.ResearchQaLogVo;
import reactor.core.publisher.Flux;

import java.util.List;

/**
 * 研究问答服务（《详设_2 代码落地指导文档》§1.5-⑮ / §2.3 ResearchQaService / §2.7 场景 21-22）。
 *
 * <p>职责链：意图识别（关键词规则）→ 权限过滤结构化查询（只引用 APPROVED 卡片 /
 * PUBLISHED 速递 / VERIFIED 事实主张）→ 组装授权上下文 → 落 qa_log(PENDING) →
 * Dify 流式组织回答 → 回调做引用一致性校验并写 answer_final + citation_check_status。</p>
 *
 * <p>边界（不得做）：<strong>无候选时明确返回"当前没有满足门禁的机会"及原因，不虚构机会</strong>；
 * 答案引用超出授权查询结果 → citation_check_status=FAILED，回答降级"待补充"；
 * 回答只由 Dify 组织语言，结论数值/引用范围由 Spring Boot 授权查询决定。</p>
 *
 * @author QuantPF
 */
public interface IResearchQaService {

    /**
     * 发起流式问答（SSE 分片流，与 DifyAppService.streamChat 分片协议一致）。
     *
     * <p>同步阶段（调用线程，含登录上下文）：生成/复用 conversationId、意图识别、
     * 授权上下文组装、qa_log(PENDING) 落库；异步阶段（流回调）：累计答案、
     * 引用一致性校验、回写 answer_draft/answer_final/citation_check_status/answered_at。
     * done 分片回填本服务的 conversationId（供前端多轮续聊与历史查询）。</p>
     *
     * @param bo 提问参数（question 必填；conversationId 可空 = 新会话）
     * @return SSE 分片流（answer 增量 / done 结束 / error 异常）
     */
    Flux<DifyChatChunk> ask(QaAskBo bo);

    /**
     * 查询会话问答历史（按提问时间正序；FAILED 回答由前端降级"待补充"展示）。
     *
     * @param conversationId 会话ID
     * @return 问答审计列表；无记录返回空列表
     */
    List<ResearchQaLogVo> history(String conversationId);
}
