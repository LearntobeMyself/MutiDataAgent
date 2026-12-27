package com.mutidataagent.nl2sql;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SqlAnswerShapeTest {

    @Test
    void mediaTypeFilterNamesTheTypeTable() {
        String sql = SqlAnswerShape.align(
                "Protected AAC audio file 类型有多少首曲目？",
                "SELECT COUNT(*) FROM Track WHERE MediaTypeId = 2 LIMIT 100");
        assertThat(sql).contains("JOIN MediaType");
        assertThat(sql).contains("Track.MediaTypeId = 2");
    }

    @Test
    void accentedCustomerLiteralMatchesTheStoredSpelling() {
        String sql = SqlAnswerShape.align(
                "客户 Luís Gonçalves 有多少张发票？",
                "SELECT COUNT(*) FROM Customer WHERE FirstName = 'Luís' AND LastName = 'Gonçalves'");
        assertThat(sql).contains("'Lu?s'");
        assertThat(sql).contains("'Gon?alves'");
    }

    @Test
    void supportRepFilterNamesTheEmployeeTable() {
        String sql = SqlAnswerShape.align(
                "他们里面有多少位由 Jane Peacock 支持？",
                "SELECT COUNT(*) FROM Customer WHERE Country = 'Canada' AND SupportRepId = 3 LIMIT 100");
        assertThat(sql).contains("JOIN Employee");
        assertThat(sql).contains("Customer.Country");
        assertThat(sql).contains("Customer.SupportRepId");
    }

    @Test
    void supportRepFilterBesideAnotherJoinNamesTheEmployeeTable() {
        String sql = SqlAnswerShape.align(
                "账单国家为加拿大且 Jane 支持的客户名单。",
                "SELECT DISTINCT c.FirstName, c.LastName FROM Customer c "
                        + "JOIN Invoice i ON i.CustomerId = c.CustomerId "
                        + "WHERE i.BillingCountry = 'Canada' AND c.SupportRepId = 3 LIMIT 100");
        assertThat(sql).contains("JOIN Employee ON c.SupportRepId = Employee.EmployeeId");
        assertThat(sql).contains("JOIN Invoice");
    }

    @Test
    void countryComparisonSortsByTheBillingCountryName() {
        String sql = SqlAnswerShape.align(
                "比较德国和法国的发票总销售额，按账单国家名称排序。",
                "SELECT BillingCountry, SUM(Total) AS TotalSales FROM Invoice "
                        + "WHERE BillingCountry IN ('Germany', 'France') GROUP BY BillingCountry LIMIT 1000");
        assertThat(sql).contains("ORDER BY BillingCountry");
        assertThat(sql.indexOf("ORDER BY")).isLessThan(sql.indexOf("LIMIT"));
    }

    @Test
    void nameListKeepsOnlyThePersonName() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("FirstName", "Robert");
        row.put("LastName", "Brown");
        row.put("Address", "796 Dundas Street West");
        row.put("Email", "robbrown@shaw.ca");
        row.put("SupportRepId", 3);
        List<Map<String, Object>> rows = SqlAnswerShape.project(
                "账单国家为加拿大的客户名单，按姓氏排序？", List.of(row));
        assertThat(rows.get(0)).containsOnlyKeys("FirstName", "LastName");
    }

    @Test
    void lastNameListDropsTheCustomerId() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("CustomerId", 3);
        row.put("FirstName", "Robert");
        row.put("LastName", "Brown");
        List<Map<String, Object>> rows = SqlAnswerShape.project("再去掉 Jane 条件，按姓氏排序。", List.of(row));
        assertThat(rows.get(0)).doesNotContainKey("CustomerId");
        assertThat(rows.get(0)).containsEntry("LastName", "Brown");
    }

    @Test
    void thresholdFollowUpKeepsOnlyTheFilteredCount() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("total_invoices", 28);
        row.put("invoices_over_10", 5);
        List<Map<String, Object>> rows = SqlAnswerShape.project("其中总额超过 10 的有几张？", List.of(row));
        assertThat(rows.get(0)).containsOnlyKeys("invoices_over_10");
        assertThat(rows.get(0)).containsEntry("invoices_over_10", 5);
    }

    @Test
    void personAndAmountSplitIntoTwoNameColumns() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("CustomerName", "Helena Holý");
        row.put("TotalSpent", 49.62);
        List<Map<String, Object>> rows = SqlAnswerShape.project("累计消费最高的三位客户是谁？给出姓名和金额。", List.of(row));
        assertThat(rows.get(0)).containsEntry("FirstName", "Helena");
        assertThat(rows.get(0)).containsEntry("LastName", "Holý");
        assertThat(rows.get(0)).containsEntry("TotalSpent", 49.62);
    }
}
