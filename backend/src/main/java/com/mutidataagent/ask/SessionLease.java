package com.mutidataagent.ask;

/**
 * Sessions live in this process only. Redis is not a session store.
 */
public record SessionLease(
        boolean persistedAcrossRestart,
        String storage,
        int idleMinutes,
        int maxTurns,
        String note
) {
    public static SessionLease processLocal() {
        return new SessionLease(
                false,
                "memory",
                ConversationMemory.IDLE_MINUTES,
                ConversationMemory.MAX_TURNS,
                "会话只保存在当前服务进程中，重启后清空，空闲 "
                        + ConversationMemory.IDLE_MINUTES
                        + " 分钟后过期。不使用 Redis 保存会话。");
    }
}
