package com.paperflow.adapters.persistence;

import com.paperflow.audit.AuditLog;
import com.paperflow.audit.model.AuditFilter;
import com.paperflow.audit.model.AuditOutcome;

import java.util.Map;
import org.apache.ibatis.annotations.Param;

public interface AuditMapper extends AuditLog {
    int insertEvent(String actor, String action, String objectType, String objectId, AuditOutcome outcome,
                    Map<String, Object> summary);

    @Override
    default void record(String actor, String action, String objectType, String objectId, AuditOutcome outcome,
                        Map<String, Object> summary) {
        if (insertEvent(actor, action, objectType, objectId, outcome, summary) != 1) {
            throw new IllegalStateException("审计事件写入不完整");
        }
    }

    @Override
    long count(@Param("filter") AuditFilter filter);
}
