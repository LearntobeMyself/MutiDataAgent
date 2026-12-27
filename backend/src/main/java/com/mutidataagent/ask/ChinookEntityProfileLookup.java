package com.mutidataagent.ask;

import com.mutidataagent.nl2sql.SqlExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 在 Chinook 里核对「这个人/这个乐队」是否存在，并带回可核实的库内事实。
 *
 * <p>只覆盖人/团体实体（艺术家、客户、员工）；AdventureWorks 暂不处理，返回 null 保持原有回答。
 * 查询全部用绑定参数，实体名来自用户输入，不拼进 SQL。
 */
@Component
public class ChinookEntityProfileLookup implements EntityProfileLookup {

    private static final Logger log = LoggerFactory.getLogger(ChinookEntityProfileLookup.class);

    private static final String ARTIST_SQL = """
            SELECT (SELECT COUNT(*) FROM Album al WHERE al.ArtistId = a.ArtistId) AS albumCount,
                   (SELECT COUNT(*) FROM Track t
                      JOIN Album al2 ON al2.AlbumId = t.AlbumId
                     WHERE al2.ArtistId = a.ArtistId) AS trackCount
              FROM Artist a
             WHERE LOWER(TRIM(a.Name)) = LOWER(?)
             LIMIT 1
            """;

    private static final String CUSTOMER_SQL = """
            SELECT c.CustomerId AS customerId,
                   (SELECT COUNT(*) FROM Invoice i WHERE i.CustomerId = c.CustomerId) AS invoiceCount
              FROM Customer c
             WHERE LOWER(TRIM(CONCAT(c.FirstName, ' ', c.LastName))) = LOWER(?)
             LIMIT 1
            """;

    private static final String EMPLOYEE_SQL = """
            SELECT e.EmployeeId AS employeeId
              FROM Employee e
             WHERE LOWER(TRIM(CONCAT(e.FirstName, ' ', e.LastName))) = LOWER(?)
             LIMIT 1
            """;

    private final SqlExecutor sqlExecutor;

    public ChinookEntityProfileLookup(SqlExecutor sqlExecutor) {
        this.sqlExecutor = sqlExecutor;
    }

    @Override
    public EntityProfile.Hit find(String catalog, String name) {
        if (name == null || name.isBlank() || !isChinook(catalog)) {
            return null;
        }
        String trimmed = name.trim();
        EntityProfile.Hit artist = artist(trimmed);
        if (artist != null) {
            return artist;
        }
        EntityProfile.Hit customer = customer(trimmed);
        if (customer != null) {
            return customer;
        }
        return employee(trimmed);
    }

    private static boolean isChinook(String catalog) {
        return catalog == null || catalog.isBlank() || DataCatalog.CHINOOK.equalsIgnoreCase(catalog.trim());
    }

    private EntityProfile.Hit artist(String name) {
        Map<String, Object> row = first(ARTIST_SQL, name);
        if (row == null) {
            return null;
        }
        List<EntityProfile.Fact> facts = new ArrayList<>();
        facts.add(new EntityProfile.Fact("专辑", intOf(row.get("albumCount"))));
        facts.add(new EntityProfile.Fact("曲目", intOf(row.get("trackCount"))));
        return new EntityProfile.Hit(name, "艺术家", "Artist", facts);
    }

    private EntityProfile.Hit customer(String name) {
        Map<String, Object> row = first(CUSTOMER_SQL, name);
        if (row == null) {
            return null;
        }
        List<EntityProfile.Fact> facts = new ArrayList<>();
        facts.add(new EntityProfile.Fact("发票", intOf(row.get("invoiceCount"))));
        return new EntityProfile.Hit(name, "客户", "Customer", facts);
    }

    private EntityProfile.Hit employee(String name) {
        Map<String, Object> row = first(EMPLOYEE_SQL, name);
        if (row == null) {
            return null;
        }
        return new EntityProfile.Hit(name, "员工", "Employee", List.of());
    }

    private Map<String, Object> first(String sql, String name) {
        try {
            SqlExecutor.QueryResult result = sqlExecutor.execute(sql, List.of(name));
            if (result == null || result.rows() == null || result.rows().isEmpty()) {
                return null;
            }
            return result.rows().get(0);
        } catch (Exception ex) {
            // 核对失败只影响措辞，不该打断这一轮回答。
            log.warn("entity profile lookup failed name={}", name, ex);
            return null;
        }
    }

    private static int intOf(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return 0;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }
}
