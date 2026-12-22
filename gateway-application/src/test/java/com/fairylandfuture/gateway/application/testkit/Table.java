package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.testkit.Rows.Row;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * 内存里的一张表。行按编号从小到大排列,编号从 1 自增。
 * 与 Postgres 相同:唯一约束冲突抛出 {@link DuplicateKeyException},外键和检查约束抛出
 * {@link DataIntegrityViolationException};失败的插入和回滚的事务用掉的编号不会回收。
 */
public final class Table<R extends Row> {

    private final String name;
    private final Supplier<Instant> clock;
    private final List<Unique<R>> uniques = new ArrayList<>();
    private final List<Check<R>> checks = new ArrayList<>();
    private final List<Consumer<R>> restrictions = new ArrayList<>();
    private final List<Consumer<R>> cascades = new ArrayList<>();
    private final List<R> rows = new ArrayList<>();
    private long sequence;

    Table(String name, Supplier<Instant> clock) {
        this.name = name;
        this.clock = clock;
    }

    /**
     * 多列唯一约束的键。与 SQL 相同,有一列为 null 时不参与比较。
     */
    static Object key(Object... columns) {
        return Arrays.stream(columns).anyMatch(Objects::isNull) ? null : List.of(columns);
    }

    /**
     * key 返回 null 的行不参与比较,用来表示可以为空的列和带条件的唯一索引。
     */
    void unique(String constraint, Function<R, Object> key) {
        uniques.add(new Unique<>(constraint, key));
    }

    /**
     * 检查约束和外键:新增和修改之后都要满足。
     */
    void check(String constraint, Predicate<R> valid) {
        checks.add(new Check<>(constraint, valid));
    }

    /**
     * 没有 on delete cascade 的外键:还被引用时,在 check 里抛出异常阻止删除。
     */
    void restrictDelete(Consumer<R> check) {
        restrictions.add(check);
    }

    /**
     * on delete cascade:删除一行之后,删除引用它的行。
     */
    void cascadeDelete(Consumer<R> cascade) {
        cascades.add(cascade);
    }

    /**
     * 当前全部的行。返回的是副本,遍历时可以增删;行对象本身是表里的那一行。
     */
    public List<R> rows() {
        return List.copyOf(rows);
    }

    public Stream<R> stream() {
        return rows().stream();
    }

    public List<R> where(Predicate<R> condition) {
        return rows.stream().filter(condition).toList();
    }

    /**
     * 编号最小的一行。
     */
    public Optional<R> find(Predicate<R> condition) {
        return rows.stream().filter(condition).findFirst();
    }

    public boolean exists(Predicate<R> condition) {
        return rows.stream().anyMatch(condition);
    }

    public R get(long id) {
        return find(row -> row.id == id).orElseThrow(() -> new AssertionError(name + " 里没有编号 " + id));
    }

    public int size() {
        return rows.size();
    }

    /**
     * 分配编号并保存。createdAt 和 updatedAt 没有赋值时为 {@link MemoryDatabase#now()}。
     */
    public R insert(R row) {
        row.id = nextId();
        Instant now = clock.get();
        if (row.createdAt == null) {
            row.createdAt = now;
        }
        if (row.updatedAt == null) {
            row.updatedAt = now;
        }
        validate(row);
        rows.add(row);
        return row;
    }

    /**
     * 修改一行。违反约束时恢复原来的值再抛出异常,相当于这条 update 语句没有执行。
     * updatedAt 不会自动更新,语句里写了 updated_at = now() 的要在 change 里赋值。
     */
    public void update(R row, Consumer<R> change) {
        R saved = row.copy();
        change.accept(row);
        try {
            validate(row);
        } catch (RuntimeException e) {
            row.restore(saved);
            throw e;
        }
    }

    /**
     * 删除符合条件的行和级联的行,返回本表删除的行数。
     */
    public int delete(Predicate<R> condition) {
        List<R> deleted = where(condition);
        deleted.forEach(row -> restrictions.forEach(restriction -> restriction.accept(row)));
        rows.removeIf(row -> deleted.stream().anyMatch(removed -> removed == row));
        deleted.forEach(row -> cascades.forEach(cascade -> cascade.accept(row)));
        return deleted.size();
    }

    /**
     * 用掉一个编号。insert ... on conflict 遇到已有的行时也会这样。
     */
    long nextId() {
        return ++sequence;
    }

    /**
     * 记下现在的内容,返回的操作把表恢复成现在的样子。编号的计数不恢复。
     */
    Runnable snapshot() {
        List<R> saved = List.copyOf(rows);
        List<R> copies = new ArrayList<>();
        for (R row : saved) {
            R copy = row.copy();
            copies.add(copy);
        }
        return () -> {
            rows.clear();
            for (int i = 0; i < saved.size(); i++) {
                saved.get(i).restore(copies.get(i));
                rows.add(saved.get(i));
            }
        };
    }

    private void validate(R row) {
        for (Unique<R> unique : uniques) {
            Object key = unique.key.apply(row);
            if (key != null && rows.stream().anyMatch(other -> other != row && key.equals(unique.key.apply(other)))) {
                throw new DuplicateKeyException(name + " 违反唯一约束 " + unique.constraint + ":" + key);
            }
        }
        for (Check<R> check : checks) {
            if (!check.valid.test(row)) {
                throw new DataIntegrityViolationException(name + " 违反约束 " + check.constraint + ",编号 " + row.id);
            }
        }
    }

    private static final class Unique<R> {

        private final String constraint;
        private final Function<R, Object> key;

        private Unique(String constraint, Function<R, Object> key) {
            this.constraint = constraint;
            this.key = key;
        }
    }

    private static final class Check<R> {

        private final String constraint;
        private final Predicate<R> valid;

        private Check(String constraint, Predicate<R> valid) {
            this.constraint = constraint;
            this.valid = valid;
        }
    }
}
