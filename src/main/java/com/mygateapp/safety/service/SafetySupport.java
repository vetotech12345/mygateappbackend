package com.mygateapp.safety.service;

import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.guards.entity.SocietyGate;
import com.mygateapp.guards.repository.GateRepository;
import com.mygateapp.residents.repository.FlatMembershipRepository;
import com.mygateapp.safety.dto.SafetyDtos;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.Permission;
import com.mygateapp.society.repository.SocietyRepository;
import com.mygateapp.users.entity.User;
import com.mygateapp.users.repository.UserRepository;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Lookups shared by the gate pass, kid exit pass and emergency alert services. */
@Component
public class SafetySupport {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("d MMM, h:mm a", Locale.ENGLISH);
    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Kolkata");

    private final UserRepository users;
    private final FlatMembershipRepository flatMemberships;
    private final GateRepository gates;
    private final SocietyRepository societies;
    private final AccessService access;
    private final JdbcTemplate jdbc;

    public SafetySupport(UserRepository users, FlatMembershipRepository flatMemberships, GateRepository gates,
                         SocietyRepository societies, AccessService access, JdbcTemplate jdbc) {
        this.users = users;
        this.flatMemberships = flatMemberships;
        this.gates = gates;
        this.societies = societies;
        this.access = access;
        this.jdbc = jdbc;
    }

    public User currentUser() {
        return users.findById(access.currentUserId()).orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED));
    }

    public SocietyGate gate(UUID gateId) {
        return gates.findById(gateId).orElseThrow(() -> new ApiException(ErrorCode.GUARD_NO_GATE));
    }

    /** Active residents of the flat (owners, tenants and family members with app access). */
    public List<UUID> residentsOf(UUID flatId) {
        return flatMemberships.findActiveResidentUserIds(List.of(flatId));
    }

    public List<UUID> residentsOfExcept(UUID flatId, UUID excludedUserId) {
        return residentsOf(flatId).stream().filter(id -> !id.equals(excludedUserId)).toList();
    }

    /** Every active guard of the society, on or off duty, at any gate. */
    public List<UUID> allGuards(UUID societyId) {
        return jdbc.queryForList("""
                SELECT g.user_id FROM security_guards g JOIN users u ON u.id = g.user_id
                WHERE g.society_id = ? AND g.status = 'ACTIVE' AND u.status = 'ACTIVE'
                """, UUID.class, societyId);
    }

    /**
     * Society-wide readers (guards on the gate log, the office with its log permission) see every item; residents see
     * their own flats only. Returns null for society-wide access, else the caller's flat ids in the society.
     */
    public Collection<UUID> visibleFlats(UUID societyId, Permission own, Permission... societyWide) {
        if (access.hasAnyPermission(societyId, societyWide)) {
            return null;
        }
        if (!access.hasPermission(societyId, own)) {
            throw new ApiException(ErrorCode.ACCESS_DENIED);
        }
        return access.access().flatIdsIn(societyId);
    }

    public static SafetyDtos.PersonRef person(User user) {
        return user == null ? null : new SafetyDtos.PersonRef(user.displayName(), user.getMobile());
    }

    /** "12 Nov, 6:30 PM" in the society's time zone. */
    public String format(Instant instant, UUID societyId) {
        ZoneId zone = societies.findById(societyId).map(s -> s.zoneId()).orElse(DEFAULT_ZONE);
        return TIME.format(instant.atZone(zone));
    }
}
