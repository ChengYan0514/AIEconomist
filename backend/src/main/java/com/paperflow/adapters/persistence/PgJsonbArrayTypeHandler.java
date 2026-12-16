package com.paperflow.adapters.persistence;

import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

public final class PgJsonbArrayTypeHandler extends BaseTypeHandler<String[]> {
    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, String[] parameter, JdbcType jdbcType)
            throws SQLException {
        statement.setArray(index, statement.getConnection().createArrayOf("jsonb", parameter));
    }

    @Override public String[] getNullableResult(ResultSet rows, String column) { return null; }
    @Override public String[] getNullableResult(ResultSet rows, int column) { return null; }
    @Override public String[] getNullableResult(CallableStatement rows, int column) { return null; }
}
