package com.mygateapp.community.service;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** User ids of a society's active residents, for "tell the whole society" notifications (polls, events). */
@Component
public class SocietyResidents {

    private final JdbcTemplate jdbc;

    public SocietyResidents(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<UUID> activeUserIdsExcept(UUID societyId, UUID excludedUserId) {
        return jdbc.queryForList("""
                SELECT DISTINCT sm.user_id FROM society_memberships sm JOIN users u ON u.id = sm.user_id
                WHERE sm.society_id = ? AND sm.role_code = 'RESIDENT' AND sm.status = 'ACTIVE' AND u.status = 'ACTIVE'
                  AND sm.user_id <> ?
                """, UUID.class, societyId, excludedUserId);
    }
}
