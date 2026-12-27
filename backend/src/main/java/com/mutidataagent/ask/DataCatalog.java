package com.mutidataagent.ask;

/**
 * The caller chooses the SQL database. The model does not infer it from the question.
 * Omitted or {@code chinook} stays on Chinook. {@code adventureworks} selects that database.
 */
public final class DataCatalog {

    public static final String CHINOOK = "chinook";
    public static final String ADVENTUREWORKS = "adventureworks";

    private DataCatalog() {
    }

    /**
     * @return null for Chinook, which is what {@code Nl2SqlRequest} already treats as the default
     */
    public static String forSql(String raw) {
        if (raw == null || raw.isBlank() || CHINOOK.equalsIgnoreCase(raw.trim())) {
            return null;
        }
        if (ADVENTUREWORKS.equalsIgnoreCase(raw.trim())) {
            return ADVENTUREWORKS;
        }
        throw new IllegalArgumentException("数据源只能是 chinook 或 adventureworks");
    }

    /**
     * Canonical non-null data-source name used to persist a session's catalog.
     */
    public static String storageOf(String raw) {
        if (raw == null || raw.isBlank() || CHINOOK.equalsIgnoreCase(raw.trim())) {
            return CHINOOK;
        }
        if (ADVENTUREWORKS.equalsIgnoreCase(raw.trim())) {
            return ADVENTUREWORKS;
        }
        throw new IllegalArgumentException("数据源只能是 chinook 或 adventureworks");
    }

    /**
     * Resolves the effective data source for one request once the session's last
     * catalog is known. A blank request inherits the session catalog; an explicit
     * request that differs from it marks a switch (caller must start a new session).
     */
    public static CatalogChoice resolve(String raw, String lastStorage) {
        String canonical = storageOf(raw);
        boolean blank = raw == null || raw.isBlank();
        String effective = blank ? (lastStorage != null ? lastStorage : CHINOOK) : canonical;
        boolean switchCatalog = !blank && lastStorage != null && !lastStorage.equals(effective);
        return new CatalogChoice(effective, switchCatalog);
    }

    public record CatalogChoice(String storage, boolean switchCatalog) {
        public String forSql() {
            return CHINOOK.equals(storage) ? null : storage;
        }
    }
}
