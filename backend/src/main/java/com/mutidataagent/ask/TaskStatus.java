package com.mutidataagent.ask;

/** 幂等任务状态（整改方案 §6.3）。 */
public enum TaskStatus {
    /** 已受理，正在执行。 */
    RUNNING,
    /** 已执行完成，结果可复用。 */
    DONE
}