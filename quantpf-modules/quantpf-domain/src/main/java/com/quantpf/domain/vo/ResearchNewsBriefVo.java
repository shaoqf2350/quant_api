package com.quantpf.domain.vo;

import io.github.linpeilie.annotations.AutoMapper;
import com.quantpf.domain.entity.ResearchNewsBrief;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 每日速递视图对象（《详设_2 落地指导》§1.5-⑰，决策 J5）。
 * <p>社区讨论内容强制标注「观点线索（D级）」；参考链接必须来自材料表已采集原文 URL。</p>
 */
@Data
@AutoMapper(target = ResearchNewsBrief.class)
public class ResearchNewsBriefVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    private Long pkId;

    /** 新闻编码：yyyyMMddHH(10位)+当日序号(9位零填充) */
    private String newsCode;

    /** 速递日期 */
    private LocalDate briefDate;

    /** 分类 MACRO/POLICY/INDUSTRY/COMPANY/COMMODITY/MARKET/OTHER */
    private String category;

    /** 分类中文描述 */
    private String categoryText;

    /** 标题 */
    private String title;

    /** 内容概览 */
    private String summary;

    /** 背景 */
    private String background;

    /** 对使用者的影响 */
    private String userImpact;

    /** 社区讨论（D级来源线索：仅观点/情绪，非事实） */
    private String communityDiscussion;

    /** 启示 */
    private String insight;

    /** 参考链接（JSON 数组：[{title,url,sourceLevel,publishedAt}]） */
    private String referenceLinks;

    /** 标签（逗号分隔） */
    private String tags;

    /** 来源ID（模块一 quantpf_data_source） */
    private Long sourceId;

    /** 来源引用/原文链接 */
    private String sourceRef;

    /** 关联原始材料ID */
    private Long materialId;

    /** 关联研究事件ID（有则挂事件链） */
    private Long researchEventId;

    /** 生成该速递的 AI 草稿ID */
    private Long draftId;

    /** 生成方式 AI/RULE/MANUAL */
    private String generationType;

    /** 生成方式中文描述 */
    private String generationTypeText;

    /** 校验状态 PENDING/PASSED/FAILED（引用/授权/时间校验） */
    private String validationStatus;

    /** 校验状态中文描述 */
    private String validationStatusText;

    /** 发布状态 DRAFT/PUBLISHED/WITHDRAWN */
    private String publishStatus;

    /** 发布状态中文描述 */
    private String publishStatusText;

    /** 发布时间 */
    private LocalDateTime publishedAt;

    /** 创建人ID */
    private Long createBy;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 修改人ID */
    private Long updateBy;

    /** 修改时间 */
    private LocalDateTime updateTime;

    /** 备注 */
    private String remark;
}
