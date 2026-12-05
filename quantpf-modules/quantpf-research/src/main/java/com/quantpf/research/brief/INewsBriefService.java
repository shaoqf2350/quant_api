package com.quantpf.research.brief;

import com.quantpf.domain.entity.AiResearchDraft;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.domain.vo.ResearchNewsBriefVo;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.mybatis.core.page.PageQuery;

import java.util.Map;

/**
 * 每日速递服务（《详设_2 代码落地指导文档》§1.5-⑰ / §2.3 NewsBriefService / §2.7 场景 23-25，决策 J5）。
 *
 * <p>职责：速递生成任务产物落库（createFromDraft）、news_code 发号（委托 {@link NewsCodeGenerator}）、
 * 参考链接真实性校验（validate）、发布/撤回（publish/withdraw）、分页/详情查询。</p>
 *
 * <p>边界（不得做）：<strong>AI 不得自创参考链接</strong>——链接必须命中材料表已采集原文 URL，
 * 虚构即校验 FAILED（QPF-RESEARCH-008）不得发布；D 级社区讨论仅观点标注，不产生事实信号；
 * 校验未通过不得发布；普通用户（无 quant:research:brief:publish 权限）仅能看到 PUBLISHED。</p>
 *
 * @author QuantPF
 */
public interface INewsBriefService {

    /**
     * 从校验通过的 BRIEF 草稿创建速递记录（publish_status=DRAFT，validation_status=PENDING）。
     *
     * <p>幂等：同一 draftId 已生成过速递则直接返回既有记录主键（不重复发号）。
     * news_code 由 {@link NewsCodeGenerator} 发放（Redis 发号，DB 降级；uk_news_code 冲突重试一次）。</p>
     *
     * @param task    研究任务（NEWS_BRIEF_GENERATION，非空）
     * @param draft   六重校验通过的 AI 草稿（draft_kind=BRIEF，非空）
     * @param outputs 解析后的 Dify outputs（不可信输入，逐层判空）
     * @return 速递主键；草稿缺失速递主体（标题+概览均为空）时返回 null（不硬造速递）
     */
    Long createFromDraft(ResearchTask task, AiResearchDraft draft, Map<String, Object> outputs);

    /**
     * 参考链接真实性校验（§1.5-⑰：AI 不得自创"参考链接"）。
     *
     * <p>reference_links JSON 数组中每个 url 必须命中材料侧已采集记录：
     * {@code quantpf_data_raw_snapshot.raw_content_reference/external_id/snapshot_id} 或
     * {@code quantpf_event_evidence.source_ref}。全部命中（或无链接）→ PASSED；
     * 任一虚构 → FAILED（QPF-RESEARCH-008，remark 留痕虚构链接清单）。可重复调用（重校验覆盖旧结果）。</p>
     *
     * @param pkId 速递主键
     * @return 校验是否通过
     */
    boolean validate(Long pkId);

    /**
     * 发布速递（DRAFT → PUBLISHED）。
     *
     * <p>前置：validation_status=PASSED（publishRequireValidation 开启时强制，未校验自动触发一次校验）；
     * 发布成功后事务提交发布 {@code BriefPublishedEvent} + BRIEF_PUBLISHED 通知（通知失败不影响发布）。
     * 已 PUBLISHED 幂等返回；WITHDRAWN 不可再发布。</p>
     *
     * @param pkId 速递主键
     */
    void publish(Long pkId);

    /**
     * 撤回速递（PUBLISHED → WITHDRAWN），撤回理由必填并写 ResearchReview（target_type=BRIEF）留痕。
     *
     * @param pkId   速递主键
     * @param reason 撤回理由（必填，≤500 字符）
     */
    void withdraw(Long pkId, String reason);

    /**
     * 分页查询速递（brief_date 倒序 + pk 倒序）。
     *
     * <p>权限过滤：调用方无 {@code quant:research:brief:publish} 权限时强制 publishStatus=PUBLISHED
     * （§2.7 场景 25：普通用户仅看到已发布）。</p>
     *
     * @param briefDate     速递日期过滤（yyyy-MM-dd，可空；非法格式忽略）
     * @param category      分类过滤（可空）
     * @param publishStatus 发布状态过滤（可空；无发布权限时被强制为 PUBLISHED）
     * @param pageQuery     分页参数
     */
    PageResult<ResearchNewsBriefVo> queryPage(String briefDate, String category, String publishStatus, PageQuery pageQuery);

    /**
     * 查询速递详情（含枚举中文文案）。
     *
     * @param pkId 速递主键
     * @return 视图对象；不存在返回 null
     */
    ResearchNewsBriefVo queryById(Long pkId);
}
