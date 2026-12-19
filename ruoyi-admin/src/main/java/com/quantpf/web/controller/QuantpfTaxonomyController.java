package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.hutool.core.util.IdUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.R;
import org.dromara.common.core.utils.StringUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 行业与概念分类控制器（Step 2A / REQ-04，同表分型：INDUSTRY / CONCEPT）。
 */
@Slf4j
@Tag(name = "行业与概念分类", description = "行业与概念同表分型维护及标的绑定（单主行业唯一约束）")
@RestController
@RequestMapping("/api/quant/taxonomy")
@RequiredArgsConstructor
public class QuantpfTaxonomyController {

    private static final Set<String> VALID_TYPES = Set.of("INDUSTRY", "CONCEPT");

    private final JdbcTemplate jdbcTemplate;

    @SaCheckPermission("quant:taxonomy:list")
    @Operation(summary = "行业/概念分类列表")
    @GetMapping("/list")
    public R<List<Map<String, Object>>> list(@RequestParam(required = false) String taxonomyType,
                                             @RequestParam(required = false) String keyword,
                                             @RequestParam(required = false) String status) {
        StringBuilder sql = new StringBuilder(
            "SELECT pk_id AS pkId, taxonomy_type AS taxonomyType, code, name, parent_code AS parentCode, " +
            "level, source, status, remark, update_time AS updateTime FROM quantpf_taxonomy WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (StringUtils.isNotBlank(taxonomyType)) {
            sql.append(" AND taxonomy_type = ?");
            args.add(taxonomyType.trim().toUpperCase());
        }
        if (StringUtils.isNotBlank(keyword)) {
            sql.append(" AND (code LIKE ? OR name LIKE ?)");
            String like = "%" + keyword.trim() + "%";
            args.add(like);
            args.add(like);
        }
        if (StringUtils.isNotBlank(status)) {
            sql.append(" AND status = ?");
            args.add(status.trim());
        }
        sql.append(" ORDER BY taxonomy_type ASC, level ASC, code ASC");
        return R.ok(jdbcTemplate.queryForList(sql.toString(), args.toArray()));
    }

    @SaCheckPermission("quant:taxonomy:edit")
    @Operation(summary = "新增行业/概念分类")
    @PostMapping
    public R<Long> add(@RequestBody Map<String, Object> body) {
        String type = str(body.get("taxonomyType")).toUpperCase();
        String code = str(body.get("code"));
        String name = str(body.get("name"));
        if (!VALID_TYPES.contains(type)) {
            return R.fail(400, "taxonomyType 仅支持 INDUSTRY 或 CONCEPT");
        }
        if (code.isEmpty() || name.isEmpty()) {
            return R.fail(400, "编码与名称不能为空");
        }
        Integer exists = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM quantpf_taxonomy WHERE taxonomy_type = ? AND code = ?",
            Integer.class, type, code);
        if (exists != null && exists > 0) {
            return R.fail(400, "同体系下分类编码已存在：" + code);
        }
        long pkId = IdUtil.getSnowflakeNextId();
        int level = body.get("level") instanceof Number n ? n.intValue() : 1;
        String parentCode = emptyToNull(str(body.get("parentCode")));
        String source = str(body.get("source")).isEmpty() ? "MANUAL" : str(body.get("source"));
        String status = str(body.get("status")).isEmpty() ? "0" : str(body.get("status"));
        String remark = emptyToNull(str(body.get("remark")));

        jdbcTemplate.update(
            "INSERT INTO quantpf_taxonomy (pk_id, taxonomy_type, code, name, parent_code, level, source, status, remark, create_time, update_time) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))",
            pkId, type, code, name, parentCode, level, source, status, remark);
        log.info("taxonomy created pkId={} type={} code={}", pkId, type, code);
        return R.ok(pkId);
    }

    @SaCheckPermission("quant:taxonomy:edit")
    @Operation(summary = "修改行业/概念分类")
    @PutMapping
    public R<Void> update(@RequestBody Map<String, Object> body) {
        if (body.get("pkId") == null) {
            return R.fail(400, "pkId 不能为空");
        }
        long pkId = Long.parseLong(String.valueOf(body.get("pkId")));
        String name = str(body.get("name"));
        if (name.isEmpty()) {
            return R.fail(400, "名称不能为空");
        }
        int level = body.get("level") instanceof Number n ? n.intValue() : 1;
        String parentCode = emptyToNull(str(body.get("parentCode")));
        String status = str(body.get("status")).isEmpty() ? "0" : str(body.get("status"));
        String remark = emptyToNull(str(body.get("remark")));

        int updated = jdbcTemplate.update(
            "UPDATE quantpf_taxonomy SET name = ?, parent_code = ?, level = ?, status = ?, remark = ?, update_time = UTC_TIMESTAMP(3) WHERE pk_id = ?",
            name, parentCode, level, status, remark, pkId);
        return updated == 0 ? R.fail(404, "分类不存在") : R.ok();
    }

    @SaCheckPermission("quant:taxonomy:edit")
    @Operation(summary = "删除行业/概念分类")
    @DeleteMapping("/{pkId}")
    public R<Void> remove(@PathVariable Long pkId) {
        Integer refCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM quantpf_instrument_taxonomy WHERE taxonomy_id = ?", Integer.class, pkId);
        if (refCount != null && refCount > 0) {
            return R.fail(400, "该分类已绑定 " + refCount + " 个标的，请先解绑后再删除");
        }
        jdbcTemplate.update("DELETE FROM quantpf_taxonomy WHERE pk_id = ?", pkId);
        return R.ok();
    }

    @SaCheckPermission("quant:taxonomy:list")
    @Operation(summary = "查询标的已绑定的行业与概念")
    @GetMapping("/instrument/{instrumentId}")
    public R<List<Map<String, Object>>> listByInstrument(@PathVariable Long instrumentId) {
        return R.ok(jdbcTemplate.queryForList(
            "SELECT it.pk_id AS pkId, it.instrument_id AS instrumentId, it.taxonomy_id AS taxonomyId, " +
            "it.taxonomy_type AS taxonomyType, it.is_primary AS isPrimary, t.code, t.name " +
            "FROM quantpf_instrument_taxonomy it JOIN quantpf_taxonomy t ON t.pk_id = it.taxonomy_id " +
            "WHERE it.instrument_id = ? ORDER BY it.taxonomy_type ASC, it.is_primary DESC, t.code ASC",
            instrumentId));
    }

    /**
     * 绑定标的与行业/概念（严格执行单主行业唯一约束，支持 replacePrimary=true 原子替换）。
     */
    @SaCheckPermission("quant:taxonomy:edit")
    @Operation(summary = "绑定标的与行业/概念")
    @PostMapping("/bind")
    @Transactional(rollbackFor = Exception.class)
    public R<Void> bind(@RequestBody Map<String, Object> body) {
        if (body.get("instrumentId") == null || body.get("taxonomyId") == null) {
            return R.fail(400, "instrumentId 与 taxonomyId 不能为空");
        }
        long instrumentId = Long.parseLong(String.valueOf(body.get("instrumentId")));
        long taxonomyId = Long.parseLong(String.valueOf(body.get("taxonomyId")));
        boolean isPrimary = Boolean.TRUE.equals(body.get("isPrimary")) || "1".equals(String.valueOf(body.get("isPrimary")));
        boolean replacePrimary = Boolean.TRUE.equals(body.get("replacePrimary"));

        List<Map<String, Object>> taxRows = jdbcTemplate.queryForList(
            "SELECT taxonomy_type FROM quantpf_taxonomy WHERE pk_id = ? AND status = '0'", taxonomyId);
        if (taxRows.isEmpty()) {
            return R.fail(404, "目标分类不存在或已停用");
        }
        String taxType = String.valueOf(taxRows.get(0).get("taxonomy_type"));
        if ("CONCEPT".equals(taxType) && isPrimary) {
            return R.fail(400, "概念分类不可设为主行业");
        }

        if ("INDUSTRY".equals(taxType) && isPrimary) {
            Integer otherPrimary = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM quantpf_instrument_taxonomy " +
                "WHERE instrument_id = ? AND taxonomy_type = 'INDUSTRY' AND is_primary = 1 AND taxonomy_id <> ?",
                Integer.class, instrumentId, taxonomyId);
            if (otherPrimary != null && otherPrimary > 0) {
                if (!replacePrimary) {
                    return R.fail(400, "该标的已存在主行业，请先取消原主行业或开启替换模式");
                }
                jdbcTemplate.update(
                    "UPDATE quantpf_instrument_taxonomy SET is_primary = 0 " +
                    "WHERE instrument_id = ? AND taxonomy_type = 'INDUSTRY' AND is_primary = 1",
                    instrumentId);
            }
        }

        int updated = jdbcTemplate.update(
            "UPDATE quantpf_instrument_taxonomy SET is_primary = ? WHERE instrument_id = ? AND taxonomy_id = ?",
            isPrimary ? 1 : 0, instrumentId, taxonomyId);
        if (updated == 0) {
            jdbcTemplate.update(
                "INSERT INTO quantpf_instrument_taxonomy (pk_id, instrument_id, taxonomy_id, taxonomy_type, is_primary, create_time) " +
                "VALUES (?, ?, ?, ?, ?, UTC_TIMESTAMP(3))",
                IdUtil.getSnowflakeNextId(), instrumentId, taxonomyId, taxType, isPrimary ? 1 : 0);
        }
        log.info("taxonomy bound instrumentId={} taxonomyId={} type={} isPrimary={}", instrumentId, taxonomyId, taxType, isPrimary);
        return R.ok();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String emptyToNull(String s) {
        return s.isEmpty() ? null : s;
    }
}
