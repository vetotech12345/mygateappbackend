package com.mygateapp.community.service;

import com.mygateapp.common.Pages;
import com.mygateapp.common.Strings;
import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.common.dto.Refs;
import com.mygateapp.community.dto.CommunityDtos;
import com.mygateapp.community.dto.CommunityDtos.ContactCategory;
import com.mygateapp.community.dto.CommunityDtos.ContactResponse;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.Permission;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Resident directory. Contacts come from existing society data (office number, on-duty guards at their gates) plus
 * national emergency numbers. A resident's mobile is shown to neighbours only when they opted in
 * ({@code users.directory_show_mobile}). Residents only.
 */
@Service
public class DirectoryService {

    static final List<ContactResponse> NATIONAL_NUMBERS = List.of(
            new ContactResponse("national-112", "National emergency", "Police, fire and ambulance", "112", ContactCategory.EMERGENCY),
            new ContactResponse("national-100", "Police", "Police control room", "100", ContactCategory.EMERGENCY),
            new ContactResponse("national-101", "Fire brigade", "Fire and rescue", "101", ContactCategory.EMERGENCY),
            new ContactResponse("national-108", "Ambulance", "Medical emergency", "108", ContactCategory.EMERGENCY),
            new ContactResponse("national-1091", "Women helpline", "Women in distress", "1091", ContactCategory.EMERGENCY),
            new ContactResponse("national-1098", "Childline", "Children in need of care and protection", "1098",
                    ContactCategory.EMERGENCY));

    private static final String RESIDENT_FILTER = """
            FROM flat_memberships fm
            JOIN users u ON u.id = fm.user_id
            JOIN flats f ON f.id = fm.flat_id
            JOIN towers t ON t.id = f.tower_id
            LEFT JOIN wings w ON w.id = f.wing_id
            WHERE fm.society_id = ? AND fm.status = 'ACTIVE' AND u.status = 'ACTIVE' AND f.status = 'ACTIVE'
              AND (CAST(? AS varchar) IS NULL OR LOWER(COALESCE(u.name, '')) LIKE ? ESCAPE '\\'
                   OR LOWER(f.flat_number) LIKE ? ESCAPE '\\' OR LOWER(t.code || '-' || f.flat_number) LIKE ? ESCAPE '\\')
            """;

    private final AccessService access;
    private final JdbcTemplate jdbc;

    public DirectoryService(AccessService access, JdbcTemplate jdbc) {
        this.access = access;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public List<ContactResponse> contacts() {
        UUID societyId = requireResident();
        List<ContactResponse> result = new ArrayList<>();
        jdbc.query("SELECT name, contact_phone FROM societies WHERE id = ? AND contact_phone IS NOT NULL", rs -> {
            result.add(new ContactResponse("office", "Society office", rs.getString(1), rs.getString(2), ContactCategory.OFFICE));
        }, societyId);
        jdbc.query("""
                SELECT g.id, sg.name, COALESCE(u.name, 'Security guard'), u.mobile
                FROM security_guards g
                JOIN users u ON u.id = g.user_id
                JOIN guard_assignments a ON a.guard_id = g.id AND a.active
                JOIN society_gates sg ON sg.id = a.gate_id AND sg.status = 'ACTIVE'
                WHERE g.society_id = ? AND g.status = 'ACTIVE' AND g.on_duty AND u.status = 'ACTIVE'
                ORDER BY sg.name, u.name
                """, rs -> {
            result.add(new ContactResponse("guard-" + rs.getObject(1, UUID.class), rs.getString(2),
                    rs.getString(3) + " (on duty)", rs.getString(4), ContactCategory.SECURITY));
        }, societyId);
        result.addAll(NATIONAL_NUMBERS);
        return result;
    }

    /** Residents of the caller's society by tower and flat; {@code q} matches the name or the flat. */
    @Transactional(readOnly = true)
    public PageResponse<CommunityDtos.DirectoryEntry> residents(String q, Integer page, Integer size) {
        UUID societyId = requireResident();
        Pageable pageable = Pages.of(page, size);
        String like = Strings.likePattern(q);
        Object[] filter = {societyId, like, like, like, like};
        Long total = jdbc.queryForObject("SELECT COUNT(*) " + RESIDENT_FILTER, Long.class, filter);
        List<Object> args = new ArrayList<>(Arrays.asList(filter));
        args.add(pageable.getPageSize());
        args.add(pageable.getOffset());
        List<CommunityDtos.DirectoryEntry> items = jdbc.query("""
                SELECT u.id, u.name, u.mobile, u.directory_show_mobile, f.id, t.code, w.name, f.flat_number
                """ + RESIDENT_FILTER + """
                ORDER BY t.code, LENGTH(f.flat_number), f.flat_number, u.name
                LIMIT ? OFFSET ?
                """, (rs, i) -> new CommunityDtos.DirectoryEntry(
                rs.getObject(1, UUID.class),
                rs.getString(2) == null || rs.getString(2).isBlank() ? "Resident" : rs.getString(2),
                Refs.FlatRef.of(rs.getObject(5, UUID.class), rs.getString(6), rs.getString(7), rs.getString(8)),
                rs.getBoolean(4) ? rs.getString(3) : null), args.toArray());
        return PageResponse.of(items, pageable.getPageNumber(), pageable.getPageSize(), total == null ? 0 : total);
    }

    @Transactional(readOnly = true)
    public CommunityDtos.DirectoryListing myListing() {
        requireResident();
        Boolean show = jdbc.queryForObject("SELECT directory_show_mobile FROM users WHERE id = ?", Boolean.class,
                access.currentUserId());
        return new CommunityDtos.DirectoryListing(Boolean.TRUE.equals(show));
    }

    @Transactional
    public CommunityDtos.DirectoryListing updateMyListing(CommunityDtos.DirectoryListing request) {
        requireResident();
        jdbc.update("UPDATE users SET directory_show_mobile = ?, updated_at = now() WHERE id = ?",
                Boolean.TRUE.equals(request.showMobile()), access.currentUserId());
        return myListing();
    }

    private UUID requireResident() {
        UUID societyId = access.currentSocietyId();
        access.require(societyId, Permission.COMMUNITY_PARTICIPATE);
        return societyId;
    }
}
