package com.quantpf.research.dify;

import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import com.quantpf.common.dify.DifyAppClient;
import com.quantpf.common.dify.DifyAppType;
import com.quantpf.common.dify.DifyRequest;
import com.quantpf.common.dify.DifyResult;
import com.quantpf.research.config.ResearchProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Dify Workflow 调用客户端（《详设_2 代码落地指导文档》§2.3/§2.4）。
 *
 * <p>包装 quantpf-common 的 {@link DifyAppClient}（调用 Dify 的唯一合法通道），职责：</p>
 * <ol>
 *     <li>任务类型 → Workflow 名称映射（quantpf.research.dify.workflow-mapping 配置驱动），
 *         <strong>未登记类型抛 ServiceException（QPF-DIFY-001）拒绝提交，防误路由</strong>；</li>
 *     <li>inputs 统一放入 requestId / idempotencyKey / researchTaskId / taskType / workflowName / structuredContext；</li>
 *     <li>同步 invoke（调用方已在异步线程），超时翻译为 QPF-DIFY-002、其余异常翻译为 QPF-DIFY-003。</li>
 * </ol>
 *
 * <p>安全：api-key 仅在 DifyAppClient 内部由环境变量注入；日志只打 requestId/taskType/workflow，
 * 不打 api-key 与完整 envelope（以 invocation 的 inputs_hash 对账）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DifyWorkflowClient {

    private final ResearchProperties researchProperties;
    /** DifyAppClient 为条件装配 Bean（quantpf.dify.enabled），用 ObjectProvider 防启动失败 */
    private final ObjectProvider<DifyAppClient> difyAppClientProvider;

    /**
     * 解析任务类型对应的 Workflow 名称。
     *
     * @param taskType 任务类型（ResearchTaskType 枚举名）
     * @return Workflow 名称
     * @throws ServiceException 未登记类型（QPF-DIFY-001）
     */
    public String resolveWorkflowName(String taskType) {
        if (StrUtil.isBlank(taskType)) {
            throw new ServiceException("任务类型为空，无法路由 Dify Workflow（QPF-DIFY-001）");
        }
        Map<String, String> mapping = researchProperties.getDify().getWorkflowMapping();
        String workflowName = mapping == null ? null : mapping.get(taskType);
        if (StrUtil.isBlank(workflowName)) {
            // 未登记类型拒绝提交（详设_2 §2.4：配置驱动，防误路由）
            throw new ServiceException(StrUtil.format(
                "任务类型 [{}] 未登记 Dify Workflow 映射，拒绝提交（QPF-DIFY-001），请联系管理员在 quantpf.research.dify.workflow-mapping 配置",
                taskType));
        }
        return workflowName;
    }

    /**
     * 同步运行 Workflow（调用方必须已处于异步/队列消费线程，且调用点必须在事务外）。
     *
     * @param taskType   任务类型（决定 Workflow 路由）
     * @param inputs     业务输入（须含 researchTaskId/idempotencyKey/structuredContext 等；requestId 缺省时自动生成）
     * @param maskedUser 脱敏用户标识（{@code AuditUsers.currentUserIdMasked()}）
     * @return Dify 聚合输出（outputs 非 null 时以 workflow_finished 为准）
     * @throws ServiceException QPF-DIFY-001 未登记 / QPF-DIFY-002 超时 / QPF-DIFY-003 调用异常
     */
    public DifyResult runWorkflow(String taskType, Map<String, Object> inputs, String maskedUser) {
        if (!researchProperties.getDify().isDispatcherEnabled()) {
            throw new ServiceException("研究Workflow分发器尚未登记发布，请配置dispatcher-enabled后重试（QPF-DIFY-001）");
        }
        String workflowName = resolveWorkflowName(taskType);
        DifyAppClient client = difyAppClientProvider.getIfAvailable();
        if (client == null) {
            log.error("Dify 客户端未装配（quantpf.dify.enabled=false），taskType={}，workflow={}", taskType, workflowName);
            throw new ServiceException("Dify 客户端未启用，无法执行 AI 研究（QPF-DIFY-003）");
        }

        Map<String, Object> finalInputs = new LinkedHashMap<>();
        if (inputs != null) {
            finalInputs.putAll(inputs);
        }
        // 全链路关联字段（详设_2 §1.6 关联链）：requestId ↔ researchTaskId ↔ invocationId ↔ difyRunId
        String requestId = strOf(finalInputs.get("requestId"));
        if (StrUtil.isBlank(requestId)) {
            requestId = IdUtil.fastSimpleUUID();
            finalInputs.put("requestId", requestId);
        }
        Object idem = finalInputs.get("idempotencyKey");
        if (idem == null || StrUtil.isBlank(String.valueOf(idem))) {
            // 未显式提供幂等键时以 requestId 兜底（本次尝试内唯一）
            finalInputs.put("idempotencyKey", requestId);
        }
        finalInputs.put("taskType", taskType);
        finalInputs.put("workflowName", workflowName);

        log.info("发起 Dify Workflow 调用：taskType={}，workflow={}，requestId={}", taskType, workflowName, requestId);
        try {
            DifyResult result = client.invoke(DifyAppType.WORKFLOW,
                DifyRequest.ofInputs(finalInputs, StrUtil.blankToDefault(maskedUser, "qpf-system")));
            if (result == null) {
                throw new ServiceException("Dify Workflow 返回空结果（QPF-DIFY-003）");
            }
            log.info("Dify Workflow 调用完成：taskType={}，requestId={}，difyTaskId={}",
                taskType, requestId, result.getTaskId());
            return result;
        } catch (ServiceException e) {
            throw e;
        } catch (Exception e) {
            if (isTimeout(e)) {
                log.error("Dify Workflow 调用超时：taskType={}，workflow={}，requestId={}", taskType, workflowName, requestId, e);
                throw new ServiceException(StrUtil.format("Dify 调用超时，任务将按有界重试处理（QPF-DIFY-002）：{}", e.getMessage()), e);
            }
            log.error("Dify Workflow 调用异常：taskType={}，workflow={}，requestId={}", taskType, workflowName, requestId, e);
            throw new ServiceException(StrUtil.format("Dify 调用失败（QPF-DIFY-003）：{}", e.getMessage()), e);
        }
    }

    /**
     * 超时判定：遍历 cause 链匹配 TimeoutException / 类名或消息含 timeout。
     */
    private boolean isTimeout(Throwable e) {
        Throwable cur = e;
        int depth = 0;
        while (cur != null && depth < 10) {
            if (cur instanceof java.util.concurrent.TimeoutException
                || cur.getClass().getName().toLowerCase().contains("timeout")
                || (cur.getMessage() != null && cur.getMessage().toLowerCase().contains("timeout"))) {
                return true;
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }

    private String strOf(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
