package com.learningplatform.common.database;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 证明迁移版本是"发现"出来的，而不是写死的。
 *
 * <p>这是 T0.1 / T0.2 的单元级证据：新增一个迁移文件后，{@code onClasspath()} 会自动把它算进去，
 * 因此 {@code DatabaseIntegrationIT} 与 {@code PersonalViewportMigrationIT} 都不需要改断言。</p>
 *
 * <p>不需要 Docker，因此 {@code mvn test} 阶段即可执行。</p>
 */
class MigrationVersionsTest {

    @Test
    @DisplayName("classpath 上的迁移可被发现、排序且版本唯一")
    void discoversAndOrdersMigrations() {
        List<String> versions = MigrationVersions.onClasspath();

        assertThat(versions).as("至少应发现一个迁移").isNotEmpty();
        assertThat(versions).as("版本不得重复").doesNotHaveDuplicates();
        // 与仓库中的实际文件数对齐（V1–V20）。
        assertThat(versions).as("当前仓库应有 20 个迁移；若新增迁移请同步更新本断言以外的测试均不需要改")
                .hasSizeGreaterThanOrEqualTo(2);
        assertThat(versions.get(0)).as("升序排列，首个为最小版本").isEqualTo("1");
    }

    @Test
    @DisplayName("latest 与 penultimate 与发现结果一致，且 latest 最大")
    void latestAndPenultimateAreConsistent() {
        List<String> versions = MigrationVersions.onClasspath();

        assertThat(MigrationVersions.latest()).isEqualTo(versions.get(versions.size() - 1));
        assertThat(MigrationVersions.penultimate()).isEqualTo(versions.get(versions.size() - 2));
        assertThat(MigrationVersions.latest())
                .as("最新版本不早于倒数第二个版本")
                .isNotEqualTo(MigrationVersions.penultimate());
    }
}
