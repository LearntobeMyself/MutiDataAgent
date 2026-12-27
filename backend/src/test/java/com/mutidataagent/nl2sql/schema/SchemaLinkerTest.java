package com.mutidataagent.nl2sql.schema;

import com.mutidataagent.nl2sql.QuestionRewrite;
import com.mutidataagent.nl2sql.QuestionRewriter;
import com.mutidataagent.nl2sql.SqlGuard;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class SchemaLinkerTest {

    private final SchemaLinker linker = new SchemaLinker(new SchemaCatalog());

    @Test
    void artistQuestionStaysOnArtist() {
        SchemaLink link = linker.link("有多少位艺术家？");
        assertThat(link.tables()).containsExactly("Artist");
        assertThat(link.schemaText()).contains("ArtistId").contains("Name");
        assertThat(link.schemaText()).doesNotContain("Album");
    }

    @Test
    void genreCountLinksGenreAndTrackOnly() {
        SchemaLink link = linker.link("统计每种音乐类型有多少首歌曲");
        assertThat(link.tables()).containsExactlyInAnyOrder("Genre", "Track");
        assertThat(link.schemaText()).contains("Track.GenreId = Genre.GenreId");
        assertThat(link.tables()).doesNotContain("Artist", "Album");
    }

    @Test
    void rockMusiciansLinkTheJoinPath() {
        SchemaLink link = linker.link("有哪些摇滚音乐家？");
        assertThat(link.tables()).containsExactlyInAnyOrder("Artist", "Album", "Track", "Genre");
        assertThat(link.reasons()).anyMatch(reason -> reason.contains("摇滚") && reason.contains("Genre"));
        assertThat(link.reasons()).anyMatch(reason -> reason.contains("音乐家") && reason.contains("Artist"));
        assertThat(link.schemaText()).contains("摇滚对应 Rock");
    }

    @Test
    void unknownQuestionLinksNothing() {
        SchemaLink link = linker.link("今天天气怎么样");
        assertThat(link.tables()).isEmpty();
    }

    @Test
    void bluetoothQuestionLinksNothing() {
        SchemaLink link = linker.link("蓝牙音箱怎么配对");
        assertThat(link.tables()).isEmpty();
    }

    @Test
    void invoiceCountForANamedPersonDoesNotRecallEmployee() {
        SchemaLink link = linker.link("Richard Cunningham 在2024年的发票张数是多少？按 Invoice 表计数。");
        assertThat(link.tables()).contains("Invoice");
        assertThat(link.tables()).doesNotContain("Employee");
    }

    @Test
    void salesAmountLinksTheInvoiceMeasure() {
        SchemaLink link = linker.link("销售额最高的国家是哪个？");
        assertThat(link.tables()).containsExactly("Invoice");
        assertThat(link.reasons()).anyMatch(reason -> reason.contains("销售额") && reason.contains("Invoice.Total"));
        assertThat(link.tables()).doesNotContain("Customer", "Employee");
    }

    @Test
    void customerSpendLinksCustomerAndInvoice() {
        SchemaLink link = linker.link("消费金额最高的客户叫什么名字？");
        assertThat(link.tables()).containsExactlyInAnyOrder("Customer", "Invoice");
        assertThat(link.reasons()).anyMatch(reason -> reason.contains("客户") && reason.contains("Customer"));
        assertThat(link.reasons()).anyMatch(reason -> reason.contains("消费金额") && reason.contains("Invoice.Total"));
        assertThat(link.tables()).doesNotContain("Employee", "InvoiceLine");
    }

    @Test
    void ordinaryCustomerQuestionDoesNotRecallInvoice() {
        SchemaLink link = linker.link("有多少位客户？");
        assertThat(link.tables()).containsExactly("Customer");
        assertThat(link.tables()).doesNotContain("Invoice", "Employee");
    }

    @Test
    void traditionalAlbumWordRewritesBeforeLinking() {
        String rewritten = new QuestionRewriter().rewrite("一共有多少张專輯？").rewritten();
        SchemaLink link = linker.link(rewritten);
        assertThat(rewritten).isEqualTo("一共有多少张专辑？");
        assertThat(link.tables()).containsExactly("Album");
    }

    @Test
    void orderWordLinksTheSalesHeaderWithoutPullingPurchaseOrders() {
        SchemaCatalog adventure = SchemaCatalog.fromClasspath("/schema/adventureworks-schema.json");
        SchemaLinker adventureLinker = new SchemaLinker(adventure);
        assertThat(adventureLinker.link("每个客户有多少张订单？").tables())
                .contains("Sales.Customer", "Sales.SalesOrderHeader");
        assertThat(adventureLinker.link("采购订单有多少？").tables())
                .contains("Purchasing.PurchaseOrderHeader")
                .doesNotContain("Sales.SalesOrderHeader");
        assertThat(adventureLinker.link("每个客户买了多少产品？").tables())
                .contains("Sales.Customer", "Sales.SalesOrderHeader", "Sales.SalesOrderDetail", "Production.Product");
    }

    @Test
    void productModelDoesNotAlsoSelectProduct() {
        SchemaCatalog adventure = SchemaCatalog.fromClasspath("/schema/adventureworks-schema.json");
        SchemaLinker adventureLinker = new SchemaLinker(adventure);
        assertThat(adventureLinker.link("产品型号一共有多少个？").tables())
                .contains("Production.ProductModel")
                .doesNotContain("Production.Product");
        assertThat(adventureLinker.link("产品类别一共有多少个？").tables())
                .contains("Production.ProductCategory")
                .doesNotContain("Production.Product");
        assertThat(adventureLinker.link("每个产品类别有多少个产品？").tables())
                .contains("Production.ProductCategory", "Production.Product");
    }

    @Test
    void employeeSurnameLinksThePersonLastName() {
        SchemaCatalog adventure = SchemaCatalog.fromClasspath("/schema/adventureworks-schema.json");
        SchemaLink link = new SchemaLinker(adventure).link("姓氏是 Duffy 的员工有多少位？");
        assertThat(link.tables()).contains("HumanResources.Employee", "Person.Person");
        assertThat(link.columns()).contains("Person.Person.LastName");
        assertThat(link.schemaText()).contains("HumanResources.Employee.BusinessEntityID = Person.Person.BusinessEntityID");
    }

    @Test
    void quotedHeaderNextToACustomerIsStillAForeignKeyNeighbor() {
        SchemaCatalog adventure = SchemaCatalog.fromClasspath("/schema/adventureworks-schema.json");
        String sql = """
                SELECT COUNT(*) FROM "Sales"."Customer" c
                JOIN "Sales"."SalesOrderHeader" h ON c.CustomerID = h.CustomerID
                """;
        List<String> referenced = new SqlGuard(50).baseTables(sql);
        assertThat(DirectRelationExpander.expandableTables(
                adventure, Set.of("Sales.Customer"), referenced))
                .contains("Sales.SalesOrderHeader");
    }

    @Test
    void invoiceLineQuantityKeepsTheInvoiceHeader() {
        SchemaLink link = linker.link("发票明细里的歌曲购买数量是多少？");
        assertThat(link.tables()).contains("Invoice", "InvoiceLine", "Track");
    }

    @Test
    void englishTitleAliasLinksToTrackEvenWhenValueIsASqlKeyword() {
        SchemaLink link = linker.link("找 title 里有 insert 的歌");
        assertThat(link.tables()).contains("Track");
        assertThat(link.columns()).contains("Track.Name");
    }

    @Test
    void supportRepQuestionKeepsTheEmployee() {
        SchemaLink link = linker.link("负责客户的员工是谁？");
        assertThat(link.tables()).contains("Customer", "Employee");
    }

    @Test
    void deleteOperationCountHasNoTableButNamesTheMissingConcept() {
        assertThat(linker.link("统计删除操作的次数").tables()).isEmpty();
        assertThat(new UnknownFieldChecker().missingUnlinkedConcept("统计删除操作的次数"))
                .contains("删除操作");
    }

    @Test
    void directForeignKeyCanAddOnlyTheNamedNeighbor() {
        SchemaCatalog catalog = new SchemaCatalog();
        List<String> added = DirectRelationExpander.expandableTables(
                catalog,
                Set.of("Invoice", "InvoiceLine"),
                List.of("Invoice", "Customer"));
        assertThat(added).containsExactly("Customer");
        assertThat(DirectRelationExpander.expandableTables(
                catalog,
                Set.of("Invoice", "InvoiceLine"),
                List.of("Invoice", "Employee"))).isEmpty();
        assertThat(DirectRelationExpander.expandableTables(
                catalog,
                Set.of("Track"),
                List.of("Track", "Album", "Artist"))).containsExactly("Album", "Artist");
        assertThat(DirectRelationExpander.outsideCatalogTable(
                catalog,
                Set.of("Invoice"),
                List.of("Invoice", "mysql.user"))).isEqualTo("mysql.user");
    }

    @Test
    void growthRateArtistLinksInvoiceMeasurePath() {
        SchemaLink link = linker.link("2024年艺术家的增长率是多少？");
        assertThat(link.tables()).contains("Artist", "Invoice");
        assertThat(link.tables()).contains("Album", "Track", "InvoiceLine");
        assertThat(link.reasons()).anyMatch(reason -> reason.contains("增长率") && reason.contains("Invoice"));
        assertThat(link.schemaText()).contains("InvoiceDate").contains("Total");
    }

    @Test
    void ordinaryArtistCountStillDoesNotPullInvoice() {
        SchemaLink link = linker.link("有多少位艺术家？");
        assertThat(link.tables()).containsExactly("Artist");
        assertThat(link.tables()).doesNotContain("Invoice");
    }


    @Test
    void artStudentNearHomophoneDoesNotSilentLink() {
        QuestionRewriter rewriter = new QuestionRewriter();
        // Near-homophone must NOT silently rewrite or link — AskService asks to confirm.
        assertThat(rewriter.rewrite("有多少个艺术生").rewritten()).isEqualTo("有多少个艺术生");
        assertThat(linker.link("有多少个艺术生").tables()).isEmpty();
        assertThat(linker.fuzzyCandidates("有多少个艺术生"))
                .isNotEmpty()
                .anyMatch(c -> "Artist".equals(c.table()));
        assertThat(rewriter.confirmHits("有多少个艺术生"))
                .anyMatch(h -> "艺术生".equals(h.from()) && "艺术家".equals(h.to()));
    }

    @Test
    void curatedAliasAndExactNamesStillLink() {
        QuestionRewriter rewriter = new QuestionRewriter();
        // 唱片 is curated 别名 → 专辑 (auto)
        assertThat(linker.link(rewriter.rewrite("有多少张唱片").rewritten()).tables()).contains("Album");
        // 顾客 is an exact Customer alias (auto)
        assertThat(linker.link(rewriter.rewrite("顾客数量").rewritten()).tables()).contains("Customer");
        // 账单 may fuzzy or alias — invoice aliases include 账单 in schema?
        assertThat(linker.link(rewriter.rewrite("有多少位艺术家").rewritten()).tables()).contains("Artist");
        assertThat(linker.link("有多少个歌手").tables()).contains("Artist");
    }

    @Test
    void unrelatedWeatherStillLinksNothing() {
        SchemaLink link = linker.link("今天天气怎么样");
        assertThat(link.tables()).isEmpty();
    }

}
