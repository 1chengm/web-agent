package com.mcc.webagent.config;

import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.lang.reflect.Field;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;

/**
 * 适配 PostgreSQL {@code jsonb} 字段的 MyBatis-Plus TypeHandler。
 * 通过 {@link Types#OTHER} 绑定序列化后的 JSON 字符串，使 PostgreSQL JDBC 自动完成 jsonb 类型转换。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public class PgJsonbTypeHandler extends JacksonTypeHandler {

    /**
     * 当极少数场景必须通过 {@code Wrapper.set(..., mapping)} 将 JSONB 字段显式置空时使用的类型安全映射串。
     */
    public static final String MAPPING = "typeHandler=" + PgJsonbTypeHandler.class.getName();

    public PgJsonbTypeHandler(Class<?> type) {
        super(type);
    }

    public PgJsonbTypeHandler(Class<?> type, Field field) {
        super(type, field);
    }

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, Object parameter, JdbcType jdbcType)
            throws SQLException {
        ps.setObject(i, toJson(parameter), Types.OTHER);
    }

    @Override
    public void setParameter(PreparedStatement ps, int i, Object parameter, JdbcType jdbcType)
            throws SQLException {
        if (parameter == null) {
            ps.setNull(i, Types.OTHER);
        } else {
            setNonNullParameter(ps, i, parameter, jdbcType);
        }
    }
}
