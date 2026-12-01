package com.mygateapp.onboarding.service;

import com.mygateapp.common.Strings;
import com.mygateapp.common.dto.Refs;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.onboarding.dto.OnboardingDtos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The lists behind "Add Home": countries, cities, societies, buildings and flats of active societies. Any signed-in
 * user may read them, including someone who is not a resident yet, so nothing here names a resident or gives a
 * society's contact details.
 */
@Service
public class OnboardingDirectoryService {

    /** Societies without a country are Indian (the app's only market so far). */
    static final String DEFAULT_COUNTRY = "India";
    static final int POPULAR_CITIES = 9;
    static final int MAX_SOCIETIES = 50;

    private static final String COUNTRY = "COALESCE(NULLIF(TRIM(s.country), ''), '" + DEFAULT_COUNTRY + "')";

    private final NamedParameterJdbcTemplate jdbc;

    public OnboardingDirectoryService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public List<OnboardingDtos.CountryOption> countries() {
        return jdbc.query("SELECT " + COUNTRY + " AS name, COUNT(*) AS n FROM societies s WHERE s.status = 'ACTIVE' "
                        + "GROUP BY 1 ORDER BY n DESC, name",
                (rs, i) -> new OnboardingDtos.CountryOption(rs.getString("name"), rs.getLong("n")));
    }

    /** Cities A-Z; the {@value #POPULAR_CITIES} with the most societies are flagged popular. */
    @Transactional(readOnly = true)
    public List<OnboardingDtos.CityOption> cities(String country, String search) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        StringBuilder sql = new StringBuilder("""
                SELECT MIN(TRIM(s.city)) AS name, MIN(s.state) AS state, COUNT(*) AS n
                FROM societies s
                WHERE s.status = 'ACTIVE' AND NULLIF(TRIM(s.city), '') IS NOT NULL
                """);
        countryFilter(country, sql, params);
        String like = Strings.likePattern(search);
        if (like != null) {
            sql.append(" AND LOWER(s.city) LIKE :q ESCAPE '\\'");
            params.addValue("q", like);
        }
        sql.append(" GROUP BY LOWER(TRIM(s.city))");
        List<OnboardingDtos.CityOption> rows = jdbc.query(sql.toString(), params,
                (rs, i) -> new OnboardingDtos.CityOption(rs.getString("name"), rs.getString("state"), rs.getLong("n"), false));

        Set<String> popular = rows.stream()
                .sorted(Comparator.comparingLong(OnboardingDtos.CityOption::societies).reversed()
                        .thenComparing(OnboardingDtos.CityOption::name, String.CASE_INSENSITIVE_ORDER))
                .limit(POPULAR_CITIES)
                .map(OnboardingDtos.CityOption::name)
                .collect(Collectors.toSet());
        List<OnboardingDtos.CityOption> result = new ArrayList<>();
        for (OnboardingDtos.CityOption city : rows) {
            result.add(new OnboardingDtos.CityOption(city.name(), city.state(), city.societies(),
                    like == null && popular.contains(city.name())));
        }
        result.sort(Comparator.comparing(OnboardingDtos.CityOption::name, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    /** Active societies, by name; at most {@value #MAX_SOCIETIES}, so narrow it down with a city or a search. */
    @Transactional(readOnly = true)
    public List<OnboardingDtos.SocietyOption> societies(String country, String city, String search) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        StringBuilder sql = new StringBuilder("""
                SELECT s.id, s.name, s.address_line1, s.address_line2, s.city, s.state, s.pin_code
                FROM societies s
                WHERE s.status = 'ACTIVE'
                """);
        countryFilter(country, sql, params);
        String cityName = Strings.trimToNull(city);
        if (cityName != null) {
            sql.append(" AND LOWER(TRIM(s.city)) = LOWER(:city)");
            params.addValue("city", cityName);
        }
        String like = Strings.likePattern(search);
        if (like != null) {
            sql.append(" AND (LOWER(s.name) LIKE :q ESCAPE '\\' OR LOWER(COALESCE(s.address_line1, '')) LIKE :q ESCAPE '\\'"
                    + " OR LOWER(COALESCE(s.address_line2, '')) LIKE :q ESCAPE '\\')");
            params.addValue("q", like);
        }
        sql.append(" ORDER BY LOWER(s.name), s.id LIMIT ").append(MAX_SOCIETIES);
        return jdbc.query(sql.toString(), params, (rs, i) -> new OnboardingDtos.SocietyOption(
                rs.getObject("id", UUID.class), rs.getString("name"),
                joinAddress(rs.getString("address_line1"), rs.getString("address_line2")),
                rs.getString("city"), rs.getString("state"), rs.getString("pin_code")));
    }

    @Transactional(readOnly = true)
    public List<OnboardingDtos.BuildingOption> buildings(UUID societyId) {
        requireActiveSociety(societyId);
        return jdbc.query("""
                        SELECT t.id, t.code, t.name FROM towers t
                        WHERE t.society_id = :societyId AND t.status = 'ACTIVE'
                        ORDER BY t.code
                        """, new MapSqlParameterSource("societyId", societyId),
                (rs, i) -> new OnboardingDtos.BuildingOption(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getString("name")));
    }

    /** Active flats of an active building, in wing, floor and number order. */
    @Transactional(readOnly = true)
    public List<OnboardingDtos.FlatOption> flats(UUID buildingId, String search) {
        List<String> codes = jdbc.queryForList("""
                SELECT t.code FROM towers t JOIN societies s ON s.id = t.society_id
                WHERE t.id = :id AND t.status = 'ACTIVE' AND s.status = 'ACTIVE'
                """, new MapSqlParameterSource("id", buildingId), String.class);
        if (codes.isEmpty()) {
            throw new ApiException(ErrorCode.TOWER_NOT_FOUND);
        }
        String towerCode = codes.getFirst();
        MapSqlParameterSource params = new MapSqlParameterSource("towerId", buildingId);
        StringBuilder sql = new StringBuilder("""
                SELECT f.id, f.flat_number, f.floor_number, w.name AS wing
                FROM flats f LEFT JOIN wings w ON w.id = f.wing_id
                WHERE f.tower_id = :towerId AND f.status = 'ACTIVE'
                """);
        String like = Strings.likePattern(search);
        if (like != null) {
            sql.append(" AND (LOWER(f.flat_number) LIKE :q ESCAPE '\\' OR LOWER(COALESCE(w.name, '')) LIKE :q ESCAPE '\\')");
            params.addValue("q", like);
        }
        sql.append(" ORDER BY w.name NULLS FIRST, f.floor_number, LENGTH(f.flat_number), f.flat_number");
        return jdbc.query(sql.toString(), params, (rs, i) -> {
            UUID id = rs.getObject("id", UUID.class);
            String number = rs.getString("flat_number");
            String wing = rs.getString("wing");
            return new OnboardingDtos.FlatOption(id, number, wing, rs.getInt("floor_number"),
                    Refs.FlatRef.of(id, towerCode, wing, number).label());
        });
    }

    private void requireActiveSociety(UUID societyId) {
        Boolean active = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM societies WHERE id = :id AND status = 'ACTIVE')",
                new MapSqlParameterSource("id", societyId), Boolean.class);
        if (!Boolean.TRUE.equals(active)) {
            throw new ApiException(ErrorCode.SOCIETY_NOT_FOUND);
        }
    }

    private static void countryFilter(String country, StringBuilder sql, MapSqlParameterSource params) {
        String name = Strings.trimToNull(country);
        if (name != null) {
            sql.append(" AND LOWER(").append(COUNTRY).append(") = LOWER(:country)");
            params.addValue("country", name);
        }
    }

    private static String joinAddress(String line1, String line2) {
        String first = Strings.trimToNull(line1);
        String second = Strings.trimToNull(line2);
        if (first == null) {
            return second;
        }
        return second == null ? first : first + ", " + second;
    }
}
