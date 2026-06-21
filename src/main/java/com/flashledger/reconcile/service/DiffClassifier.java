package com.flashledger.reconcile.service;

import com.flashledger.reconcile.domain.DiffType;
import org.springframework.stereotype.Component;

/**
 * 按 §6.5 的差异口径分类。
 */
@Component
public class DiffClassifier {

    /**
     * @param diff           初始库存 - (DB 已售 + Redis 库存 + 扣掉超 60s 待补条目后的在途数)
     * @param staleMissing   台账中超过 60s 且 DB 无单的条目数
     * @param hasInFlight    台账是否仍有条目
     * @return 差异类型；60s 内的正常在途返回 null
     */
    public DiffType classify(int diff, boolean staleMissing, boolean hasInFlight) {
        if (diff == 0) {
            return null;
        }
        if (diff > 0) {
            if (staleMissing) {
                return DiffType.MISSING_ORDER;
            }
            return hasInFlight ? null : DiffType.STOCK_DRIFT;
        }
        return DiffType.EXTRA_ORDER;
    }
}