package com.mutidataagent.ask;

/** 按名字在业务库里核对实体是否存在；只读，不改数据。 */
public interface EntityProfileLookup {

    /**
     * @param catalog 业务库（chinook / adventureworks）
     * @param name    问题里点名的实体名
     * @return 命中的实体与库内事实；查不到或该库暂不支持时返回 null
     */
    EntityProfile.Hit find(String catalog, String name);
}
