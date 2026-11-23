package com.learningplatform.common.database;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.flywaydb.core.api.MigrationVersion;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * 测试作用域工具：从 classpath 的 {@code db/migration} 动态发现迁移版本。
 *
 * <p>存在意义：迁移数量与目标版本不应硬编码在测试里。每新增一个迁移都要手工改断言的写法
 * 会让"迁移测试"变成"迁移计数器测试"，并且在遗漏更新时给出误导性的失败信息。</p>
 *
 * <p>本类只读 classpath 资源，不连接数据库、不修改任何状态。</p>
 */
public final class MigrationVersions {

    /** Flyway 命名规范：V{version}__{description}.sql。版本允许数字与点、下划线。 */
    private static final Pattern FILE = Pattern.compile("^V([0-9][0-9._]*)__[^/]*\\.sql$");

    private static final String LOCATION = "classpath:db/migration/V*__*.sql";

    private MigrationVersions() {}

    /**
     * 按 Flyway 的版本语义升序返回 classpath 上的全部迁移版本。
     *
     * <p>同时校验：文件名可解析、版本不重复、至少存在一个迁移。任一不满足即抛异常，
     * 避免用"空集合"静默通过。</p>
     */
    public static List<String> onClasspath() {
        Resource[] resources;
        try {
            resources = new PathMatchingResourcePatternResolver().getResources(LOCATION);
        } catch (IOException failure) {
            throw new IllegalStateException("无法枚举 " + LOCATION, failure);
        }
        // TreeMap 按 MigrationVersion 的自然顺序排序（"2" 在 "10" 之前）。
        var ordered = new TreeMap<MigrationVersion, String>();
        for (Resource resource : resources) {
            String name = resource.getFilename();
            Matcher matcher = FILE.matcher(name == null ? "" : name);
            if (!matcher.matches()) {
                throw new IllegalStateException("无法解析迁移文件名：" + name);
            }
            MigrationVersion version = MigrationVersion.fromVersion(matcher.group(1));
            String previous = ordered.put(version, name);
            if (previous != null) {
                throw new IllegalStateException("迁移版本重复：" + previous + " 与 " + name);
            }
        }
        if (ordered.isEmpty()) {
            throw new IllegalStateException(LOCATION + " 下未发现任何迁移文件");
        }
        var versions = new ArrayList<String>(ordered.size());
        ordered.keySet().forEach(version -> versions.add(version.getVersion()));
        return List.copyOf(versions);
    }

    /** 最新版本（最后一个迁移）。 */
    public static String latest() {
        List<String> versions = onClasspath();
        return versions.get(versions.size() - 1);
    }

    /**
     * 倒数第二个版本，用作"升级前"的既有数据库状态。
     *
     * <p>语义：从该版本升级到最新版本，应当只应用剩余迁移。这样断言与具体版本号无关。</p>
     */
    public static String penultimate() {
        List<String> versions = onClasspath();
        if (versions.size() < 2) {
            throw new IllegalStateException("迁移少于两个，无法构造升级场景：" + versions);
        }
        return versions.get(versions.size() - 2);
    }
}
