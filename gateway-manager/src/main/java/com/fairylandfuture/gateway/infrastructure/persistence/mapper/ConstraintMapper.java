package com.fairylandfuture.gateway.infrastructure.persistence.mapper;

import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.migration.UniqueConstraintDO;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 查询和修改约束。表名、约束名和列名直接拼进语句,只能传程序里的常量或从系统表读到的名称。
 */
public interface ConstraintMapper {

    /**
     * 表的全部唯一约束,不包括主键。
     */
    @Select("""
            select c.conname as name, c.condeferrable as deferrable, c.condeferred as deferred,
                   (select string_agg(a.attname, ',' order by k.ord)
                    from unnest(c.conkey) with ordinality k(attnum, ord)
                             join pg_attribute a on a.attrelid = c.conrelid and a.attnum = k.attnum) as columns
            from pg_constraint c
            where c.conrelid = #{table}::regclass and c.contype = 'u'
            order by c.conname""")
    List<UniqueConstraintDO> selectUnique(String table);

    /**
     * 删除原来的约束,在同一列上添加提交时才检查的唯一约束。
     */
    @Update("""
            alter table ${table}
                drop constraint ${current},
                add constraint ${name} unique (${columns}) deferrable initially deferred""")
    void replaceWithDeferredUnique(@Param("table") String table, @Param("current") String current,
                                   @Param("name") String name, @Param("columns") String columns);

    @Update("alter table ${table} add constraint ${name} unique (${columns}) deferrable initially deferred")
    void addDeferredUnique(@Param("table") String table, @Param("name") String name, @Param("columns") String columns);

    @Update("alter table ${table} drop constraint if exists ${name}")
    void dropConstraint(@Param("table") String table, @Param("name") String name);

    /**
     * 立即检查当前事务里延迟的约束,违反时抛出异常。之后的修改也立即检查。
     */
    @Update("set constraints all immediate")
    void checkDeferred();
}
