package com.mcc.webagent.model.po;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.mcc.webagent.config.PgJsonbTypeHandler;
import com.mcc.webagent.model.dto.ProviderModelItemDTO;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 用户自定义模型供应商表 {@code user_model_provider} 持久化对象。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@TableName(value = "user_model_provider", autoResultMap = true)
public class UserModelProviderPO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String providerCode;

    private String displayName;

    private String protocol;

    private String baseUrl;

    private String apiKeyCiphertext;

    private String apiKeyIv;

    private String apiKeyMasked;

    @TableField(typeHandler = PgJsonbTypeHandler.class)
    private List<ProviderModelItemDTO> models;

    private Boolean enabled;

    @TableLogic(value = "0", delval = "1")
    private Short deleteFlag;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
