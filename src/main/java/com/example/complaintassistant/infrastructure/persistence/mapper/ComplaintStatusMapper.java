package com.example.complaintassistant.infrastructure.persistence.mapper;

import com.example.complaintassistant.domain.model.ComplaintStatus;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ComplaintStatusMapper {
    String OWNED_COMPLAINT =
            """
        SELECT complaint_id, status, department, last_update_time
        FROM complaint_ticket_snapshot
        WHERE complaint_id = #{complaintId} AND user_id = #{userId}
        """;

    /** 按工单号和用户查询。工单不存在或不属于该用户时返回 null。 */
    @Select(OWNED_COMPLAINT)
    ComplaintStatus findOwned(
            @Param("userId") String userId, @Param("complaintId") String complaintId);

    /** 确认催办时读取工单，校验到提交期间保持归属和状态一致。 */
    @Select(OWNED_COMPLAINT + " FOR SHARE")
    ComplaintStatus findOwnedForShare(
            @Param("userId") String userId, @Param("complaintId") String complaintId);
}
