package com.mutidataagent.rag.query;

import java.util.List;

/**
 * 逐事实核验结果：每个原子事实是否在引用片段中有原文支撑。
 */
public record GroundingReport(
        List<AtomicClaim> claims,
        boolean fullySupported
) {

    public static GroundingReport empty() {
        return new GroundingReport(List.of(), true);
    }
}