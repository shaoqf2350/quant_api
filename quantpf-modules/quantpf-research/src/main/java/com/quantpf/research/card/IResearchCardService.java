package com.quantpf.research.card;

import com.quantpf.domain.vo.ResearchCardDetailVo;
import com.quantpf.domain.vo.ResearchCardVo;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.mybatis.core.page.PageQuery;

import java.util.List;

/**
 * 研究决策卡服务（《详设_2 落地指导》§2.3 ResearchCardAppService：版本化生成、三层展示组织、
 * 聚合详情一次返回）。
 *
 * <p>边界：结论数值不由 AI 文本生成（组卡在 {@link ResearchCardBuilder}）；
 * 审核动作统一走 {@link CardReviewService}。</p>
 *
 * @author QuantPF
 */
public interface IResearchCardService {

    /**
     * 分页查询研究卡（仅每个 card_code 的最新版本；两步查询内存过滤，避免复杂 SQL）。
     *
     * @param researchStatus  研究状态过滤（可空）
     * @param opportunityStatus 机会状态过滤（可空）
     * @param assetType       资产类型过滤（可空）
     * @param pageQuery       分页参数
     */
    PageResult<ResearchCardVo> queryPage(String researchStatus, String opportunityStatus,
                                         String assetType, PageQuery pageQuery);

    /**
     * 聚合详情一次返回（card + claims + counterEvidences + reviews + handoff，批量查询防 N+1，
     * 对齐 V5 §15.3 驾驶舱「避免前端串行打爆后端」）。
     *
     * @param pkId 卡片主键
     * @return 聚合详情；卡片不存在返回 null
     */
    ResearchCardDetailVo queryDetail(Long pkId);

    /**
     * 版本链查询（同 card_code 全部版本，按 card_version 升序；只增不改可回放）。
     *
     * @param pkId 任一版本卡片主键
     * @return 版本链视图列表；卡片不存在返回空列表
     */
    List<ResearchCardVo> listVersions(Long pkId);
}
