package com.fairylandfuture.gateway.infrastructure.persistence.migration;

import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.migration.UniqueConstraintDO;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.ConstraintMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 0.3.0:site_rules 的 (site_id, position) 和 (site_id, path) 改为提交时才检查是否重复。
 * 修改站点时规则原地修改,交换两条规则的顺序或路径时,中途会暂时重复。
 * Postgres 17 不能直接修改唯一约束的检查时机,只能删除后重新添加。已经符合的约束不重建,避免锁表重建索引。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class DeferrableRuleConstraints implements GatewayMigration {

    private static final String TABLE = "site_rules";
    /**
     * 列 → 约束名。按列查找原有的约束,它的名称可能与这里不同。
     */
    private static final Map<String, String> CONSTRAINTS = Map.of(
            "site_id,position", "site_rules_site_id_position_key",
            "site_id,path", "site_rules_site_id_path_key");
    private static final Pattern IDENTIFIER = Pattern.compile("[a-z_][a-z0-9_]*");

    private final ConstraintMapper constraints;

    @Override
    public int version() {
        return 1;
    }

    @Override
    public String description() {
        return "site_rules 的顺序和路径改为提交时检查是否重复";
    }

    @Override
    public void apply() {
        List<UniqueConstraintDO> existing = constraints.selectUnique(TABLE);
        CONSTRAINTS.entrySet().stream().sorted(Map.Entry.comparingByValue()).forEach(target -> {
            String columns = target.getKey();
            String name = target.getValue();
            Optional<UniqueConstraintDO> current = existing.stream()
                    .filter(constraint -> constraint.getColumns().equals(columns)).findFirst();
            if (current.isEmpty()) {
                constraints.addDeferredUnique(TABLE, name, columns);
                log.info("{} 添加唯一约束 {}({}),提交时检查", TABLE, name, columns);
            } else if (!current.get().getDeferrable() || !current.get().getDeferred()) {
                String currentName = current.get().getName();
                if (!IDENTIFIER.matcher(currentName).matches()) {
                    throw new IllegalStateException("无法处理 " + TABLE + " 的约束名:" + currentName);
                }
                constraints.replaceWithDeferredUnique(TABLE, currentName, name, columns);
                log.info("{} 的唯一约束 {}({}) 改为提交时检查", TABLE, currentName, columns);
            }
        });
    }
}
