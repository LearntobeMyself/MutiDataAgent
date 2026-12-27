package com.mutidataagent.ask;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DataCatalogTest {

    @Test
    void omittedOrChinookStaysOnTheDefaultDatabase() {
        assertThat(DataCatalog.forSql(null)).isNull();
        assertThat(DataCatalog.forSql("  ")).isNull();
        assertThat(DataCatalog.forSql("Chinook")).isNull();
    }

    @Test
    void adventureWorksIsExplicit() {
        assertThat(DataCatalog.forSql(" AdventureWorks ")).isEqualTo("adventureworks");
    }

    @Test
    void unknownCatalogIsRejected() {
        assertThatThrownBy(() -> DataCatalog.forSql("mysql"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("数据源只能是 chinook 或 adventureworks");
    }

    @Test
    void storageOfReturnsCanonicalNonBlankValues() {
        assertThat(DataCatalog.storageOf(null)).isEqualTo("chinook");
        assertThat(DataCatalog.storageOf("  ")).isEqualTo("chinook");
        assertThat(DataCatalog.storageOf("Chinook")).isEqualTo("chinook");
        assertThat(DataCatalog.storageOf(" AdventureWorks ")).isEqualTo("adventureworks");
        assertThatThrownBy(() -> DataCatalog.storageOf("postgres"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void blankRequestInheritsTheSessionCatalog() {
        assertThat(DataCatalog.resolve(null, null).storage()).isEqualTo("chinook");
        assertThat(DataCatalog.resolve("  ", null).storage()).isEqualTo("chinook");
        assertThat(DataCatalog.resolve(null, "adventureworks").storage()).isEqualTo("adventureworks");
        assertThat(DataCatalog.resolve("", "adventureworks").storage()).isEqualTo("adventureworks");
    }

    @Test
    void noCatalogSpecifiedNeverFallsBackToChinookAfterAdventureWorks() {
        // 5.7：首轮切到 AdventureWorks 后，不带 catalog 的后续请求仍沿用 AdventureWorks。
        DataCatalog.CatalogChoice choice = DataCatalog.resolve(null, "adventureworks");
        assertThat(choice.storage()).isEqualTo("adventureworks");
        assertThat(choice.switchCatalog()).isFalse();
        assertThat(choice.forSql()).isEqualTo("adventureworks");
    }

    @Test
    void explicitDifferentCatalogIsASwitch() {
        assertThat(DataCatalog.resolve("adventureworks", "chinook").switchCatalog()).isTrue();
        assertThat(DataCatalog.resolve("chinook", "adventureworks").switchCatalog()).isTrue();
        assertThat(DataCatalog.resolve("adventureworks", "adventureworks").switchCatalog()).isFalse();
        assertThat(DataCatalog.resolve("chinook", "chinook").switchCatalog()).isFalse();
    }

    @Test
    void forSqlKeepsChinookAsNullDefault() {
        assertThat(DataCatalog.resolve("chinook", null).forSql()).isNull();
        assertThat(DataCatalog.resolve("adventureworks", null).forSql()).isEqualTo("adventureworks");
    }
}
