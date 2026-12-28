package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.release;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.BaseDO;
import lombok.Getter;
import lombok.Setter;

/**
 * 发布版本表,(site_id, number) 不重复。
 */
@Getter
@Setter
@TableName("releases")
public class ReleaseDO extends BaseDO {

    @TableField("site_id")
    private Long siteId;
    @TableField("number")
    private Integer number;
    @TableField("size")
    private Long size;
    @TableField("file_count")
    private Integer fileCount;
    @TableField("sha256")
    private String sha256;
}
