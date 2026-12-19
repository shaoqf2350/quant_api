package com.quantpf.research.context;

import java.time.Instant;

/**
 * 研讨取数凭证签发台账（设计 §6 续签）。
 *
 * <p>用途：① 续签时作废旧 jti；② 统计同一 PCode 24 小时内续签次数（上限 3 次）。</p>
 */
public interface ContextTokenLedger {

    /** jti 是否已作废（被续签替换/主动撤销）。 */
    boolean isRevoked(String jti);

    /** 记录一次签发（ISSUE）或续签（RENEW）。 */
    void record(String pCode, String grantId, String environment, String asOf, String analysisDate,
                String jti, Instant expiresAt, String kind);

    /** 统计该 PCode 自 since 起的续签次数（仅 RENEW）。 */
    int countRenewals(String pCode, Instant since);

    /** 作废该 PCode 下所有历史 jti（续签成功时调用）；返回受影响行数。 */
    int revokeAll(String pCode);
}
