-- =====================================================================================================================
-- SafeGate demo data: 5 societies, each with 10 towers of 2–3 wings, and data for every dashboard module:
--   SOS alerts, towers & flats, residents (+ family, pets, pending requests), security guards (gates, shifts, duty),
--   visitors, gate & kid exit passes, deliveries, domestic help (+ attendance), complaints, notices,
--   maintenance billing (4 months + payments), amenities & bookings, polls & events, team & access (committee roles,
--   one custom role), audit log, settings, parking (areas, slots, vehicles, allocations, permits, rates, sessions,
--   requests) and notifications.
--
-- Fictional data. Run once on a database migrated to V16 or later:
--   psql "$DB_URL" -v ON_ERROR_STOP=1 -f scripts/seed/seed_demo_societies.sql
-- It runs in one transaction and refuses to run again if any of the five society codes already exists.
--
-- Sign-in (+91, OTP as configured; dev profile uses the fixed OTP). s = society number 1..5:
--   SUNRISE (1) Mumbai · LAKEVIEW (2) Bengaluru · PALMGROVE (3) Gurugram · SKYLINE (4) Hyderabad · RIVERSIDE (5) Pune
--   98760s0100       Society admin (dashboard)
--   98760s0101..0109 President, Secretary, Treasurer, Accountant, Security Manager, Facility Manager,
--                    Helpdesk Manager, Community Admin, Read-Only Admin (dashboard)
--   98760s0110       "Clubhouse Coordinator" (custom role)
--   98760s0201..0206 Guards (0201–0203 on duty; 0206 inactive)
--   7s00000001...    Residents, one per occupied flat, in tower/wing/flat order (e.g. 7100000001)
--   7s8000000k       Residents waiting for approval ("Add Home" requests)
-- =====================================================================================================================

BEGIN;

SELECT setseed(0.20261206);

CREATE FUNCTION pg_temp.rint(lo int, hi int) RETURNS int LANGUAGE sql VOLATILE AS
$$ SELECT lo + floor(random() * (hi - lo + 1))::int $$;

CREATE FUNCTION pg_temp.pick(arr text[]) RETURNS text LANGUAGE sql VOLATILE AS
$$ SELECT arr[1 + floor(random() * array_length(arr, 1))::int] $$;

CREATE FUNCTION pg_temp.new_user(p_mobile text, p_name text, p_email text, p_created timestamptz) RETURNS uuid
LANGUAGE plpgsql AS $$
DECLARE uid uuid := gen_random_uuid();
BEGIN
    INSERT INTO users (id, country_code, mobile, name, email, status, last_login_at, created_at, updated_at,
                       directory_show_mobile)
    VALUES (uid, '+91', p_mobile, p_name, p_email, 'ACTIVE', now() - make_interval(hours => pg_temp.rint(1, 300)),
            p_created, p_created, random() < 0.3);
    RETURN uid;
END $$;

-- Child-table positions are 0-based (JPA @OrderColumn / Poll.addOption).

-- One row in visitor_events / delivery_events / emergency_alert_events / gate_pass_events / kid_pass_events.
CREATE FUNCTION pg_temp.ev(tbl text, fk text, ref uuid, soc uuid, etype text, st text, title text, descr text,
                           actor uuid, actor_name text, gate uuid, at timestamptz) RETURNS void
LANGUAGE plpgsql AS $$
BEGIN
    EXECUTE format('INSERT INTO %I (id, %I, society_id, event_type, status, title, description, actor_user_id, '
                   'actor_name, gate_id, occurred_at) VALUES (gen_random_uuid(), $1, $2, $3, $4, $5, $6, $7, $8, $9, $10)',
                   tbl, fk)
        USING ref, soc, etype, st, title, descr, actor, actor_name, gate, at;
END $$;

CREATE FUNCTION pg_temp.audit(soc uuid, actor uuid, actor_name text, action text, etype text, eid uuid, summary text,
                              details text, at timestamptz) RETURNS void
LANGUAGE sql AS $$
    INSERT INTO audit_logs (id, society_id, actor_user_id, actor_name, action, entity_type, entity_id, summary, details,
                            ip_address, occurred_at)
    VALUES (gen_random_uuid(), soc, actor, actor_name, action, etype, eid, summary, details, '10.0.0.' || pg_temp.rint(2, 250), at)
$$;

DO $seed$
DECLARE
    codes   text[] := ARRAY['SUNRISE', 'LAKEVIEW', 'PALMGROVE', 'SKYLINE', 'RIVERSIDE'];
    snames  text[] := ARRAY['Sunrise Heights', 'Lakeview Residency', 'Palm Grove Enclave', 'Skyline Towers', 'Riverside Gardens'];
    addr1   text[] := ARRAY['Hiranandani Gardens, Powai', 'Outer Ring Road, Bellandur', 'Golf Course Road, Sector 54',
                            'Financial District, Nanakramguda', 'Hinjewadi Phase 2'];
    cities  text[] := ARRAY['Mumbai', 'Bengaluru', 'Gurugram', 'Hyderabad', 'Pune'];
    states  text[] := ARRAY['Maharashtra', 'Karnataka', 'Haryana', 'Telangana', 'Maharashtra'];
    pins    text[] := ARRAY['400076', '560103', '122002', '500032', '411057'];
    phones  text[] := ARRAY['+91 22 4000 1100', '+91 80 4000 2200', '+91 124 400 3300', '+91 40 4000 4400', '+91 20 4000 5500'];
    plates  text[] := ARRAY['MH01', 'KA03', 'HR26', 'TS09', 'MH12'];
    plans   text[] := ARRAY['PREMIUM', 'BASIC', 'PREMIUM', 'TRIAL', 'BASIC'];
    rates   numeric[] := ARRAY[3.00, 2.50, 3.50, 2.75, 2.25];
    tower_names text[] := ARRAY['Aster', 'Begonia', 'Camellia', 'Dahlia', 'Erica', 'Freesia', 'Gardenia', 'Hibiscus',
                                'Iris', 'Jasmine'];
    wing_names  text[] := ARRAY['East', 'West', 'North'];
    m_first text[] := ARRAY['Aarav', 'Vivaan', 'Aditya', 'Arjun', 'Rohan', 'Karan', 'Rahul', 'Vikram', 'Siddharth', 'Ankit',
                            'Nikhil', 'Pranav', 'Harsh', 'Manish', 'Suresh', 'Rajesh', 'Amit', 'Deepak', 'Varun', 'Kunal',
                            'Ishaan', 'Yash', 'Gaurav', 'Sandeep', 'Abhishek', 'Mohit', 'Tarun', 'Naveen', 'Sameer', 'Prakash'];
    f_first text[] := ARRAY['Ananya', 'Priya', 'Neha', 'Pooja', 'Sneha', 'Kavya', 'Riya', 'Shruti', 'Meera', 'Divya',
                            'Isha', 'Nisha', 'Aditi', 'Swati', 'Anjali', 'Tanvi', 'Sakshi', 'Ritu', 'Payal', 'Shreya',
                            'Lakshmi', 'Deepa', 'Rekha', 'Bhavna', 'Komal'];
    kid_m   text[] := ARRAY['Kabir', 'Vihaan', 'Reyansh', 'Ayaan', 'Dhruv', 'Advik', 'Arnav', 'Shaurya'];
    kid_f   text[] := ARRAY['Aanya', 'Myra', 'Sara', 'Kiara', 'Anika', 'Pari', 'Navya', 'Ira'];
    l_names text[] := ARRAY['Sharma', 'Verma', 'Mehta', 'Iyer', 'Nair', 'Reddy', 'Patel', 'Shah', 'Gupta', 'Joshi',
                            'Kulkarni', 'Deshmukh', 'Rao', 'Menon', 'Chopra', 'Malhotra', 'Kapoor', 'Singh', 'Bansal',
                            'Agarwal', 'Pillai', 'Banerjee', 'Mukherjee', 'Das', 'Chatterjee', 'Jain', 'Saxena', 'Bhat',
                            'Hegde', 'Naidu'];
    staff_roles  text[] := ARRAY['PRESIDENT', 'SECRETARY', 'TREASURER', 'ACCOUNTANT', 'SECURITY_MANAGER',
                                 'FACILITY_MANAGER', 'HELPDESK_MANAGER', 'COMMUNITY_ADMIN', 'READ_ONLY_ADMIN'];
    agencies text[] := ARRAY['SecureForce Services', 'Shield Guard Pvt Ltd', 'Vigil Security Solutions'];
    car_models  text[] := ARRAY['Maruti Suzuki|Swift', 'Hyundai|Creta', 'Tata|Nexon', 'Mahindra|XUV700', 'Honda|City',
                                'Toyota|Innova Crysta', 'Kia|Seltos', 'Maruti Suzuki|Baleno', 'Tata|Punch'];
    bike_models text[] := ARRAY['Honda|Activa', 'TVS|Jupiter', 'Royal Enfield|Classic 350', 'Bajaj|Pulsar 150',
                                'Hero|Splendor Plus', 'Ather|450X'];
    colors   text[] := ARRAY['White', 'Silver', 'Grey', 'Black', 'Red', 'Blue', 'Brown'];
    visitor_plates text[] := ARRAY['MH02', 'MH04', 'DL3C', 'KA05', 'HR51', 'TS08', 'GJ01', 'UP16'];

    -- complaints: category, title, description (parallel arrays)
    c_cat   text[] := ARRAY['PLUMBING', 'PLUMBING', 'ELECTRICAL', 'ELECTRICAL', 'LIFT', 'LIFT', 'SECURITY', 'SECURITY',
                            'HOUSEKEEPING', 'HOUSEKEEPING', 'PARKING', 'PARKING', 'AMENITIES', 'AMENITIES', 'OTHER', 'OTHER'];
    c_title text[] := ARRAY['Water leakage in bathroom ceiling', 'Low water pressure in kitchen',
                            'Frequent power trips in the flat', 'Corridor light not working',
                            'Lift stops between floors', 'Lift door closes too fast',
                            'Unknown people loitering near the gate', 'CCTV camera near parking not working',
                            'Garbage not collected for two days', 'Staircase not cleaned',
                            'Someone parks in my allotted slot', 'Basement parking lights are dim',
                            'Gym treadmill is broken', 'Swimming pool water is not clean',
                            'Stray dogs near the play area', 'Noise from construction after 10 PM'];
    c_desc  text[] := ARRAY['Water is dripping from the ceiling of the master bathroom since yesterday.',
                            'Water pressure in the kitchen tap has been very low for a week.',
                            'The main breaker trips whenever the geyser and the AC run together.',
                            'The light outside our flat on this floor has not worked for 3 days.',
                            'The lift stopped between the 4th and 5th floor for a minute this morning.',
                            'The lift door closes before elderly residents can get in.',
                            'Two people were seen near the service gate late at night without any entry.',
                            'The camera covering the B1 parking ramp shows a blank screen.',
                            'Garbage from our floor has not been collected since Monday.',
                            'The staircase between the ground and 3rd floor has not been swept.',
                            'A white hatchback keeps parking in our allotted slot.',
                            'Several tube lights in the basement are flickering or off.',
                            'The second treadmill stops after a few minutes of use.',
                            'The pool water looks green and has leaves floating in it.',
                            'A group of stray dogs has started staying near the children''s play area.',
                            'Drilling work in a nearby flat continues well after 10 PM.'];

    item_shifting text[] := ARRAY['Sofa set', 'Double bed', 'Refrigerator', 'Carton boxes', 'Wardrobe', 'Dining table'];
    item_repair   text[] := ARRAY['Microwave', 'Washing machine', 'Split AC unit', 'Television', 'Mixer grinder'];
    item_sale     text[] := ARRAY['Old sofa', 'Study table', 'Bicycle', 'Office chair'];
    item_donation text[] := ARRAY['Clothes bag', 'Books carton', 'Old toys', 'Blankets'];
    item_other    text[] := ARRAY['Suitcase', 'Tool box', 'Plants'];

    now_ts  timestamptz := now();
    sup     uuid := (SELECT user_id FROM user_roles WHERE role_code = 'SUPER_ADMIN' ORDER BY granted_at LIMIT 1);

    s int; soc uuid; s_code text; zone text := 'Asia/Kolkata';
    admin_id uuid; admin_name text; uid uuid; fm uuid; vid uuid; tw uuid; wg uuid; rid uuid; rid2 uuid;
    staff_ids uuid[]; staff_names text[]; cr text; coord_id uuid;
    president_id uuid; secretary_id uuid; treasurer_id uuid; secmgr_id uuid; facility_id uuid; helpdesk_id uuid;
    community_id uuid;
    t int; w int; floors int; nwings int; g int; i int; j int; k int; n int; idx int; gi int; cnt int;
    gates uuid[]; gate_names text[];
    guard_users uuid[]; guard_names text[]; gid uuid;
    fr record; rec record;
    is_owner boolean; male boolean; fname text; lname text; pname text; label text; start_d date;
    occ_flats uuid[]; occ_users uuid[]; occ_names text[]; occ_labels text[]; occ_fms uuid[];
    vacant_flats uuid[]; nocc int;
    x float8; ts timestamptz; ts2 timestamptz; entry_ts timestamptz; exit_ts timestamptz;
    st text; mv text; vtype text; cat text; purpose text; v_title text; descr text; vname text; plate text; reason text;
    per date; iss timestamptz; rate numeric;
    a_b1 uuid; a_b2 uuid; a_tw uuid; a_vp uuid; plan_vis uuid; plan_res uuid;
    car_slots uuid[]; car_areas uuid[]; bike_slots uuid[]; vp_slots uuid[]; car_n int; bike_n int; permit_n int; req_n int;
    alloc_id uuid; permit_id uuid; sess_id uuid; reg_status text; model text;
    v_poll uuid; opts uuid[]; ev_id uuid; am_id uuid; am record; v_notice uuid;
    parcel_id uuid; parcel_st text; parcel_done timestamptz; pkgs int;
    items text[];
BEGIN
    IF EXISTS (SELECT 1 FROM societies WHERE code = ANY (codes)) THEN
        RAISE EXCEPTION 'Demo societies already exist (one of %). Nothing was changed.', codes;
    END IF;

    FOR s IN 1..5 LOOP
        s_code := codes[s];
        soc := gen_random_uuid();
        rate := rates[s];

        -- ------------------------------------------------------------------------------------ society & settings
        INSERT INTO societies (id, code, name, address_line1, address_line2, city, state, pin_code, country, contact_phone,
                               contact_email, status, subscription_plan, subscription_valid_until, created_by, created_at,
                               updated_at)
        VALUES (soc, s_code, snames[s], addr1[s], NULL, cities[s], states[s], pins[s], 'India', phones[s],
                'office@' || lower(s_code) || '.example.com', 'ACTIVE', plans[s],
                CASE WHEN plans[s] = 'TRIAL' THEN current_date + 30 ELSE current_date + 300 END,
                sup, now_ts - interval '420 days', now_ts - interval '10 days');

        INSERT INTO society_settings (society_id, max_invite_validity_hours, approval_timeout_seconds,
                                      pending_visitor_expiry_minutes, visitor_retention_days, visit_purposes,
                                      delivery_companies, updated_at)
        VALUES (soc, 168, 180, 120, 365,
                E'Personal visit\nDelivery\nRepair / service\nCab pickup\nMeeting\nTuition',
                E'QuickBite\nTiffinBox\nFreshCart\nDailyBasket\nParcelGo\nSwiftShip\nShopKart\nMegaMart Online',
                now_ts - interval '30 days');

        INSERT INTO society_delivery_rules (society_id, category, requires_approval) VALUES
            (soc, 'FOOD', true), (soc, 'GROCERY', s % 2 = 1), (soc, 'COURIER', false), (soc, 'ECOMMERCE', false),
            (soc, 'OTHER', true);

        -- ------------------------------------------------------------------------------------ team & access
        admin_name := snames[s] || ' Office';
        admin_id := pg_temp.new_user('98760' || s || '0100', admin_name, 'office@' || lower(s_code) || '.example.com',
                                     now_ts - interval '420 days');
        INSERT INTO society_memberships (id, society_id, user_id, role_code, status, created_at, updated_at, assigned_by)
        VALUES (gen_random_uuid(), soc, admin_id, 'SOCIETY_ADMIN', 'ACTIVE', now_ts - interval '420 days',
                now_ts - interval '420 days', sup);
        PERFORM pg_temp.audit(soc, sup, 'Platform Admin', 'SOCIETY_CREATED', 'SOCIETY', soc, 'Created society ' || snames[s],
                              json_build_object('code', s_code, 'city', cities[s])::text, now_ts - interval '420 days');
        PERFORM pg_temp.audit(soc, sup, 'Platform Admin', 'SOCIETY_ADMIN_ADDED', 'USER', admin_id,
                              'Added ' || admin_name || ' as society admin', NULL, now_ts - interval '420 days');

        staff_ids := '{}'; staff_names := '{}';
        FOR i IN 1..9 LOOP
            male := random() < 0.6;
            pname := CASE WHEN male THEN pg_temp.pick(m_first) ELSE pg_temp.pick(f_first) END || ' ' || pg_temp.pick(l_names);
            uid := pg_temp.new_user('98760' || s || '01' || lpad(i::text, 2, '0'), pname,
                                    lower(replace(staff_roles[i], '_', '.')) || '@' || lower(s_code) || '.example.com',
                                    now_ts - interval '400 days');
            INSERT INTO society_memberships (id, society_id, user_id, role_code, status, created_at, updated_at, assigned_by)
            VALUES (gen_random_uuid(), soc, uid, staff_roles[i], 'ACTIVE', now_ts - interval '400 days',
                    now_ts - interval '400 days', admin_id);
            PERFORM pg_temp.audit(soc, admin_id, admin_name, 'ROLE_ASSIGNED', 'USER', uid,
                                  'Gave ' || pname || ' the role ' || (SELECT name FROM roles WHERE code = staff_roles[i]),
                                  json_build_object('role', staff_roles[i])::text,
                                  now_ts - interval '400 days' + make_interval(mins => i));
            staff_ids := staff_ids || uid; staff_names := staff_names || pname;
        END LOOP;
        president_id := staff_ids[1]; secretary_id := staff_ids[2]; treasurer_id := staff_ids[3];
        secmgr_id := staff_ids[5]; facility_id := staff_ids[6]; helpdesk_id := staff_ids[7]; community_id := staff_ids[8];

        -- A custom role of this society, with one holder.
        cr := 'CR_' || (SELECT string_agg(substr('ABCDEFGHJKLMNPQRSTUVWXYZ23456789', 1 + floor(random() * 32)::int, 1), '')
                        FROM generate_series(1, 10));
        INSERT INTO roles (code, description, scope, name, category, base_type, society_id, is_system, status, sort_order,
                           created_at, created_by, updated_at, updated_by)
        VALUES (cr, 'Runs clubhouse bookings, polls and community events', 'SOCIETY', 'Clubhouse Coordinator', 'CUSTOM',
                'ADMIN', soc, false, 'ACTIVE', 1000, now_ts - interval '200 days', admin_id, now_ts - interval '200 days',
                admin_id);
        INSERT INTO role_permissions (role_code, permission_code, granted_at, granted_by)
        SELECT cr, p.code, now_ts - interval '200 days', admin_id FROM permissions p
        WHERE p.code IN ('AMENITY_VIEW', 'AMENITY_APPROVE', 'COMMUNITY_VIEW', 'COMMUNITY_MODERATE', 'NOTICE_READ',
                         'NOTICE_CREATE', 'RESIDENT_VIEW');
        pname := pg_temp.pick(f_first) || ' ' || pg_temp.pick(l_names);
        coord_id := pg_temp.new_user('98760' || s || '0110', pname, NULL, now_ts - interval '200 days');
        INSERT INTO society_memberships (id, society_id, user_id, role_code, status, created_at, updated_at, assigned_by)
        VALUES (gen_random_uuid(), soc, coord_id, cr, 'ACTIVE', now_ts - interval '199 days', now_ts - interval '199 days',
                admin_id);
        PERFORM pg_temp.audit(soc, admin_id, admin_name, 'ROLE_CREATED', 'ROLE', NULL, 'Created the role Clubhouse Coordinator',
                              json_build_object('code', cr)::text, now_ts - interval '200 days');
        PERFORM pg_temp.audit(soc, admin_id, admin_name, 'ROLE_ASSIGNED', 'USER', coord_id,
                              'Gave ' || pname || ' the role Clubhouse Coordinator', json_build_object('role', cr)::text,
                              now_ts - interval '199 days');

        -- ------------------------------------------------------------------------------------ towers, wings, flats
        FOR t IN 1..10 LOOP
            tw := gen_random_uuid();
            floors := pg_temp.rint(6, 10);
            nwings := pg_temp.rint(2, 3);
            INSERT INTO towers (id, society_id, code, name, floor_count, status, created_at, updated_at)
            VALUES (tw, soc, chr(64 + t), tower_names[t] || ' Tower', floors, 'ACTIVE', now_ts - interval '415 days',
                    now_ts - interval '415 days');
            PERFORM pg_temp.audit(soc, admin_id, admin_name, 'TOWER_CREATED', 'TOWER', tw,
                                  'Created tower ' || chr(64 + t) || ' (' || tower_names[t] || ' Tower)', NULL,
                                  now_ts - interval '415 days' + make_interval(mins => t));
            FOR w IN 1..nwings LOOP
                wg := gen_random_uuid();
                INSERT INTO wings (id, society_id, tower_id, name, created_at, updated_at)
                VALUES (wg, soc, tw, wing_names[w], now_ts - interval '415 days', now_ts - interval '415 days');
                INSERT INTO flats (id, society_id, tower_id, wing_id, floor_number, flat_number, flat_type, area_sqft,
                                   status, created_at, updated_at)
                SELECT gen_random_uuid(), soc, tw, wg, fl, (fl * 100 + (w - 1) * 2 + u)::text,
                       CASE WHEN fl = floors THEN '4BHK' WHEN u = 1 THEN '3BHK' ELSE '2BHK' END,
                       CASE WHEN fl = floors THEN 2150 WHEN u = 1 THEN 1450 ELSE 1080 END,
                       'ACTIVE', now_ts - interval '415 days', now_ts - interval '415 days'
                FROM generate_series(1, floors) fl, generate_series(1, 2) u;
            END LOOP;
            PERFORM pg_temp.audit(soc, admin_id, admin_name, 'FLATS_BULK_CREATED', 'TOWER', tw,
                                  'Created ' || floors * nwings * 2 || ' flats in tower ' || chr(64 + t), NULL,
                                  now_ts - interval '415 days' + make_interval(mins => t, secs => 30));
        END LOOP;

        -- ------------------------------------------------------------------------------------ gates & guards
        gates := '{}'; gate_names := ARRAY['Main Gate', 'Service Gate', 'Pedestrian Gate'];
        FOR i IN 1..3 LOOP
            gid := gen_random_uuid();
            INSERT INTO society_gates (id, society_id, name, gate_type, status, created_at, updated_at)
            VALUES (gid, soc, gate_names[i], (ARRAY['MAIN', 'SERVICE', 'PEDESTRIAN'])[i], 'ACTIVE',
                    now_ts - interval '410 days', now_ts - interval '410 days');
            gates := gates || gid;
            PERFORM pg_temp.audit(soc, admin_id, admin_name, 'GATE_CREATED', 'GATE', gid, 'Created gate ' || gate_names[i],
                                  NULL, now_ts - interval '410 days');
        END LOOP;
        INSERT INTO society_gates (id, society_id, name, gate_type, status, created_at, updated_at)
        VALUES (gen_random_uuid(), soc, 'Old Back Gate', 'OTHER', 'INACTIVE', now_ts - interval '410 days',
                now_ts - interval '90 days');

        guard_users := '{}'; guard_names := '{}';
        FOR g IN 1..6 LOOP
            pname := pg_temp.pick(m_first) || ' ' || pg_temp.pick(ARRAY['Yadav', 'Patil', 'Singh', 'Kumar', 'Gowda', 'Rawat', 'Thakur', 'Pawar']);
            uid := pg_temp.new_user('98760' || s || '02' || lpad(g::text, 2, '0'), pname, NULL, now_ts - interval '380 days');
            gid := gen_random_uuid();
            INSERT INTO security_guards (id, society_id, user_id, employee_code, agency_name, status, on_duty,
                                         duty_changed_at, created_at, updated_at)
            VALUES (gid, soc, uid, left(s_code, 3) || '-G-' || lpad(g::text, 3, '0'), agencies[1 + (g + s) % 3],
                    CASE WHEN g = 6 THEN 'INACTIVE' ELSE 'ACTIVE' END, g <= 3,
                    now_ts - interval '3 hours', now_ts - interval '380 days', now_ts - interval '3 hours');
            INSERT INTO guard_permissions (guard_id, permission)
            SELECT gid, p FROM unnest(CASE WHEN g = 4 THEN ARRAY['VISITOR_ENTRY', 'DELIVERY_ENTRY']
                                           ELSE ARRAY['VISITOR_ENTRY', 'DELIVERY_ENTRY', 'STAFF_ATTENDANCE', 'VEHICLE_ENTRY'] END) p;
            INSERT INTO society_memberships (id, society_id, user_id, role_code, status, created_at, updated_at, assigned_by)
            VALUES (gen_random_uuid(), soc, uid, 'GUARD', CASE WHEN g = 6 THEN 'INACTIVE' ELSE 'ACTIVE' END,
                    now_ts - interval '380 days', now_ts - interval '380 days', admin_id);
            IF g <= 5 THEN
                INSERT INTO guard_assignments (id, society_id, guard_id, gate_id, shift_name, shift_start, shift_end,
                                               active, assigned_by, valid_from, created_at, updated_at)
                VALUES (gen_random_uuid(), soc, gid, gates[1 + (g - 1) % 3],
                        CASE WHEN g % 2 = 1 THEN 'Day shift' ELSE 'Night shift' END,
                        CASE WHEN g % 2 = 1 THEN time '08:00' ELSE time '20:00' END,
                        CASE WHEN g % 2 = 1 THEN time '20:00' ELSE time '08:00' END,
                        true, admin_id, now_ts - interval '200 days', now_ts - interval '200 days', now_ts - interval '200 days');
                -- the last week of duty
                INSERT INTO guard_duty_logs (id, society_id, guard_id, gate_id, started_at, ended_at)
                SELECT gen_random_uuid(), soc, gid, gates[1 + (g - 1) % 3], b, b + interval '12 hours'
                FROM (SELECT ((current_date - d) + CASE WHEN g % 2 = 1 THEN time '08:00' ELSE time '20:00' END)
                                 AT TIME ZONE zone AS b
                      FROM generate_series(1, 7) d) x
                WHERE b + interval '12 hours' < now_ts - interval '4 hours';
                IF g <= 3 THEN
                    INSERT INTO guard_duty_logs (id, society_id, guard_id, gate_id, started_at, ended_at)
                    VALUES (gen_random_uuid(), soc, gid, gates[1 + (g - 1) % 3], now_ts - interval '3 hours', NULL);
                END IF;
            END IF;
            PERFORM pg_temp.audit(soc, secmgr_id, staff_names[5], 'GUARD_CREATED', 'GUARD', gid, 'Added guard ' || pname,
                                  NULL, now_ts - interval '380 days');
            guard_users := guard_users || uid; guard_names := guard_names || pname;
        END LOOP;

        -- ------------------------------------------------------------------------------------ residents
        occ_flats := '{}'; occ_users := '{}'; occ_names := '{}'; occ_labels := '{}'; occ_fms := '{}'; vacant_flats := '{}';
        n := 0;
        FOR fr IN SELECT f.id, f.flat_number, t2.code AS tcode, w2.name AS wname
                  FROM flats f JOIN towers t2 ON t2.id = f.tower_id JOIN wings w2 ON w2.id = f.wing_id
                  WHERE f.society_id = soc ORDER BY t2.code, w2.name, f.flat_number::int LOOP
            label := fr.tcode || '-' || fr.wname || '-' || fr.flat_number;
            IF random() >= 0.82 THEN
                vacant_flats := vacant_flats || fr.id;
                CONTINUE;
            END IF;
            n := n + 1;
            is_owner := random() < 0.72;
            male := random() < 0.6;
            fname := CASE WHEN male THEN pg_temp.pick(m_first) ELSE pg_temp.pick(f_first) END;
            lname := pg_temp.pick(l_names);
            pname := fname || ' ' || lname;
            start_d := current_date - pg_temp.rint(20, 1400);
            uid := pg_temp.new_user('7' || s || lpad(n::text, 8, '0'), pname,
                                    CASE WHEN random() < 0.5 THEN lower(fname || '.' || lname) || n || '@example.com' END,
                                    start_d::timestamptz);
            fm := gen_random_uuid();
            INSERT INTO flat_memberships (id, society_id, flat_id, user_id, occupancy_type, status, is_primary, requested_by,
                                          approved_by, approved_at, start_date, created_at, updated_at, relation,
                                          occupancy_status, owner_name, owner_mobile, self_requested)
            VALUES (fm, soc, fr.id, uid, CASE WHEN is_owner THEN 'OWNER' ELSE 'TENANT' END, 'ACTIVE', true, NULL, admin_id,
                    start_d::timestamptz + interval '10 hours', start_d, start_d::timestamptz, start_d::timestamptz,
                    CASE WHEN is_owner THEN 'OWNER' ELSE 'TENANT' END, 'RESIDING',
                    CASE WHEN NOT is_owner THEN pg_temp.pick(m_first) || ' ' || pg_temp.pick(l_names) END,
                    CASE WHEN NOT is_owner THEN '9' || lpad(pg_temp.rint(100000000, 999999999)::text, 9, '0') END, false);
            INSERT INTO society_memberships (id, society_id, user_id, role_code, status, created_at, updated_at, assigned_by)
            VALUES (gen_random_uuid(), soc, uid, 'RESIDENT', 'ACTIVE', start_d::timestamptz, start_d::timestamptz, admin_id);

            -- family
            IF random() < 0.7 THEN
                INSERT INTO family_members (id, flat_membership_id, society_id, name, relation, mobile, created_at, updated_at,
                                            flat_id, minor, app_access, created_by)
                VALUES (gen_random_uuid(), fm, soc,
                        CASE WHEN male THEN pg_temp.pick(f_first) ELSE pg_temp.pick(m_first) END || ' ' || lname, 'SPOUSE',
                        CASE WHEN random() < 0.6 THEN '8' || s || lpad(n::text, 8, '0') END,
                        start_d::timestamptz, start_d::timestamptz, fr.id, false, false, uid);
                FOR k IN 1..pg_temp.rint(0, 2) LOOP
                    x := random();
                    INSERT INTO family_members (id, flat_membership_id, society_id, name, relation, mobile, created_at,
                                                updated_at, flat_id, minor, app_access, created_by)
                    VALUES (gen_random_uuid(), fm, soc,
                            CASE WHEN x < 0.5 THEN pg_temp.pick(kid_m) ELSE pg_temp.pick(kid_f) END || ' ' || lname,
                            CASE WHEN x < 0.5 THEN 'SON' ELSE 'DAUGHTER' END, NULL, start_d::timestamptz,
                            start_d::timestamptz, fr.id, true, false, uid);
                END LOOP;
            END IF;
            IF random() < 0.15 THEN
                INSERT INTO family_members (id, flat_membership_id, society_id, name, relation, mobile, created_at, updated_at,
                                            flat_id, minor, app_access, created_by)
                VALUES (gen_random_uuid(), fm, soc,
                        CASE WHEN random() < 0.5 THEN pg_temp.pick(m_first) ELSE pg_temp.pick(f_first) END || ' ' || lname,
                        pg_temp.pick(ARRAY['FATHER', 'MOTHER']), NULL, start_d::timestamptz, start_d::timestamptz, fr.id,
                        false, false, uid);
            END IF;
            IF random() < 0.12 THEN
                INSERT INTO pets (id, society_id, flat_id, name, species, breed, vaccinated_until, notes, created_by,
                                  created_at, updated_at)
                VALUES (gen_random_uuid(), soc, fr.id, pg_temp.pick(ARRAY['Bruno', 'Coco', 'Simba', 'Milo', 'Leo', 'Bella', 'Tiger', 'Mitthu']),
                        pg_temp.pick(ARRAY['DOG', 'DOG', 'DOG', 'CAT', 'BIRD']),
                        pg_temp.pick(ARRAY['Labrador', 'Beagle', 'Indie', 'Persian', 'Shih Tzu', NULL]),
                        current_date + pg_temp.rint(-30, 300), NULL, uid, now_ts - interval '100 days',
                        now_ts - interval '100 days');
            END IF;
            -- a previous tenant who moved out
            IF NOT is_owner AND random() < 0.25 THEN
                rid := pg_temp.new_user('7' || s || '9' || lpad(n::text, 7, '0'),
                                        pg_temp.pick(m_first) || ' ' || pg_temp.pick(l_names), NULL,
                                        (start_d - 800)::timestamptz);
                INSERT INTO flat_memberships (id, society_id, flat_id, user_id, occupancy_type, status, is_primary,
                                              approved_by, approved_at, start_date, end_date, end_reason, created_at,
                                              updated_at, relation, occupancy_status, self_requested)
                VALUES (gen_random_uuid(), soc, fr.id, rid, 'TENANT', 'ENDED', false, admin_id,
                        (start_d - 800)::timestamptz, start_d - 800, start_d - 5, 'Moved out', (start_d - 800)::timestamptz,
                        (start_d - 5)::timestamptz, 'TENANT', 'RESIDING', false);
                INSERT INTO society_memberships (id, society_id, user_id, role_code, status, created_at, updated_at, assigned_by)
                VALUES (gen_random_uuid(), soc, rid, 'RESIDENT', 'INACTIVE', (start_d - 800)::timestamptz,
                        (start_d - 5)::timestamptz, admin_id);
            END IF;
            occ_flats := occ_flats || fr.id; occ_users := occ_users || uid; occ_names := occ_names || pname;
            occ_labels := occ_labels || label; occ_fms := occ_fms || fm;
        END LOOP;
        nocc := n;

        -- "Add Home" requests waiting for the office
        FOR k IN 1..6 LOOP
            idx := 1 + (k * 7) % array_length(vacant_flats, 1);
            male := random() < 0.5;
            pname := CASE WHEN male THEN pg_temp.pick(m_first) ELSE pg_temp.pick(f_first) END || ' ' || pg_temp.pick(l_names);
            uid := pg_temp.new_user('7' || s || '8' || lpad(k::text, 7, '0'), pname, NULL, now_ts - make_interval(days => k));
            is_owner := k % 3 = 0;
            fm := gen_random_uuid();
            INSERT INTO flat_memberships (id, society_id, flat_id, user_id, occupancy_type, status, is_primary, requested_by,
                                          start_date, created_at, updated_at, relation, occupancy_status, owner_name,
                                          owner_mobile, self_requested)
            VALUES (fm, soc, vacant_flats[idx], uid, CASE WHEN is_owner THEN 'OWNER' ELSE 'TENANT' END, 'PENDING', false, uid,
                    current_date - k, now_ts - make_interval(days => k), now_ts - make_interval(days => k),
                    CASE WHEN is_owner THEN 'OWNER' ELSE 'TENANT' END, 'MOVING_IN',
                    CASE WHEN NOT is_owner THEN pg_temp.pick(m_first) || ' ' || pg_temp.pick(l_names) END,
                    CASE WHEN NOT is_owner THEN '9' || lpad(pg_temp.rint(100000000, 999999999)::text, 9, '0') END, true);
            INSERT INTO society_memberships (id, society_id, user_id, role_code, status, created_at, updated_at)
            VALUES (gen_random_uuid(), soc, uid, 'RESIDENT', 'PENDING', now_ts - make_interval(days => k),
                    now_ts - make_interval(days => k));
            PERFORM pg_temp.audit(soc, uid, pname, 'RESIDENT_REQUESTED', 'RESIDENT', fm,
                                  pname || ' asked to join a flat as ' || CASE WHEN is_owner THEN 'Owner' ELSE 'Tenant' END,
                                  json_build_object('relation', CASE WHEN is_owner THEN 'OWNER' ELSE 'TENANT' END,
                                                    'occupancyStatus', 'MOVING_IN', 'documents', 0)::text,
                                  now_ts - make_interval(days => k));
            INSERT INTO notifications (id, user_id, society_id, type, title, body, reference_type, reference_id, read_at,
                                       created_at)
            VALUES (gen_random_uuid(), admin_id, soc, 'GENERAL', 'New resident request',
                    pname || ' asked to join as ' || CASE WHEN is_owner THEN 'Owner' ELSE 'Tenant' END || '.', NULL, NULL,
                    CASE WHEN k > 3 THEN now_ts - make_interval(days => k - 1) END, now_ts - make_interval(days => k));
        END LOOP;

        -- approvals in the audit log
        FOR k IN 1..15 LOOP
            idx := 1 + (k * 13) % nocc;
            PERFORM pg_temp.audit(soc, admin_id, admin_name, 'RESIDENT_APPROVED', 'RESIDENT', occ_fms[idx],
                                  'Approved ' || occ_names[idx] || ' for ' || occ_labels[idx],
                                  json_build_object('flat', occ_labels[idx])::text,
                                  now_ts - make_interval(days => pg_temp.rint(20, 400)));
        END LOOP;

        -- ------------------------------------------------------------------------------------ domestic help
        FOR k IN 1..25 LOOP
            cat := pg_temp.pick(ARRAY['MAID', 'MAID', 'MAID', 'MAID', 'COOK', 'COOK', 'DRIVER', 'DRIVER', 'CLEANER', 'OTHER']);
            male := cat IN ('DRIVER', 'CLEANER') OR (cat = 'OTHER' AND random() < 0.5);
            pname := CASE WHEN male THEN pg_temp.pick(ARRAY['Ramu', 'Shankar', 'Mahesh', 'Raju', 'Ganesh', 'Babu', 'Kishore'])
                          ELSE pg_temp.pick(ARRAY['Sunita', 'Kamla', 'Geeta', 'Lata', 'Savitri', 'Radha', 'Manju', 'Parvati']) END
                     || ' ' || pg_temp.pick(ARRAY['Devi', 'Bai', 'Prasad', 'Kumar', 'Yadav', 'Shinde', 'More']);
            rid := gen_random_uuid();
            INSERT INTO domestic_staff (id, society_id, name, mobile, category, pass_number, status, working_since, inside,
                                        created_by, created_at, updated_at)
            VALUES (rid, soc, pname, '6' || s || lpad(k::text, 8, '0'), cat, left(s_code, 3) || '-S-' || (1000 + k),
                    CASE WHEN k = 25 THEN 'INACTIVE' ELSE 'ACTIVE' END, current_date - pg_temp.rint(60, 1500), false,
                    admin_id, now_ts - interval '300 days', now_ts - interval '300 days');
            FOR j IN 1..pg_temp.rint(1, 3) LOOP
                INSERT INTO domestic_staff_flat_assignments (id, society_id, staff_id, flat_id, active, assigned_at)
                VALUES (gen_random_uuid(), soc, rid, occ_flats[pg_temp.rint(1, nocc)], true, now_ts - interval '300 days')
                ON CONFLICT DO NOTHING;
            END LOOP;
            PERFORM pg_temp.audit(soc, admin_id, admin_name, 'STAFF_CREATED', 'STAFF', rid,
                                  'Registered ' || initcap(lower(cat)) || ' ' || pname, NULL, now_ts - interval '300 days');
            CONTINUE WHEN k = 25;
            -- attendance for the last week, and today
            INSERT INTO domestic_staff_attendance (id, society_id, staff_id, check_in_at, check_in_gate_id, checked_in_by,
                                                   check_out_at, check_out_gate_id, checked_out_by)
            SELECT gen_random_uuid(), soc, rid, b, gates[2], guard_users[1 + d % 3], b + make_interval(mins => 180 + (d * 37) % 240),
                   gates[2], guard_users[1 + (d + 1) % 3]
            FROM (SELECT d, ((current_date - d) + time '07:00') AT TIME ZONE zone + make_interval(mins => (k * 11 + d * 7) % 120) AS b
                  FROM generate_series(1, 7) d) att
            WHERE random() < 0.85;
            IF k % 3 <> 0 THEN
                ts := now_ts - make_interval(mins => pg_temp.rint(30, 300));
                ts2 := CASE WHEN k % 2 = 0 THEN ts + make_interval(mins => pg_temp.rint(10, 25)) END;
                IF ts2 > now_ts THEN ts2 := NULL; END IF;
                INSERT INTO domestic_staff_attendance (id, society_id, staff_id, check_in_at, check_in_gate_id, checked_in_by,
                                                       check_out_at, check_out_gate_id, checked_out_by)
                VALUES (gen_random_uuid(), soc, rid, ts, gates[2], guard_users[2], ts2,
                        CASE WHEN ts2 IS NOT NULL THEN gates[2] END, CASE WHEN ts2 IS NOT NULL THEN guard_users[2] END);
            END IF;
            UPDATE domestic_staff d SET
                inside = EXISTS (SELECT 1 FROM domestic_staff_attendance a WHERE a.staff_id = rid AND a.check_out_at IS NULL),
                last_check_in_at = (SELECT max(check_in_at) FROM domestic_staff_attendance a WHERE a.staff_id = rid),
                last_check_out_at = (SELECT max(check_out_at) FROM domestic_staff_attendance a WHERE a.staff_id = rid)
            WHERE d.id = rid;
        END LOOP;

        -- ------------------------------------------------------------------------------------ visitors (walk-ins)
        FOR i IN 1..250 LOOP
            idx := pg_temp.rint(1, nocc);
            vtype := pg_temp.pick(ARRAY['GUEST', 'GUEST', 'GUEST', 'FAMILY', 'FAMILY', 'SERVICE', 'SERVICE', 'CAB', 'CAB',
                                        'DELIVERY', 'OTHER']);
            purpose := CASE vtype WHEN 'SERVICE' THEN pg_temp.pick(ARRAY['Repair / service', 'AC servicing', 'Plumbing work', 'Internet installation'])
                                  WHEN 'CAB' THEN 'Cab pickup' WHEN 'DELIVERY' THEN 'Delivery' WHEN 'OTHER' THEN 'Meeting'
                                  ELSE 'Personal visit' END;
            vname := CASE vtype WHEN 'CAB' THEN pg_temp.pick(m_first) || ' (Cab)'
                                ELSE CASE WHEN random() < 0.6 THEN pg_temp.pick(m_first) ELSE pg_temp.pick(f_first) END
                                     || ' ' || pg_temp.pick(l_names) END;
            j := CASE WHEN random() < 0.7 THEN 1 ELSE pg_temp.rint(2, 3) END;   -- gate
            gi := pg_temp.rint(1, 3);                                             -- guard
            IF i <= 6 THEN
                st := 'PENDING'; mv := 'NOT_ENTERED'; ts := now_ts - make_interval(mins => i * 3);
            ELSIF i <= 18 THEN
                st := 'APPROVED'; mv := 'INSIDE'; ts := now_ts - make_interval(mins => pg_temp.rint(20, 300));
            ELSE
                ts := now_ts - make_interval(mins => pg_temp.rint(360, 30 * 24 * 60));
                x := random();
                st := CASE WHEN x < 0.76 THEN 'APPROVED' WHEN x < 0.86 THEN 'REJECTED' WHEN x < 0.93 THEN 'EXPIRED' ELSE 'CANCELLED' END;
                mv := CASE WHEN st = 'APPROVED' THEN 'EXITED' ELSE 'NOT_ENTERED' END;
            END IF;
            entry_ts := CASE WHEN mv <> 'NOT_ENTERED' THEN ts + interval '3 minutes' END;
            exit_ts := CASE WHEN mv = 'EXITED' THEN entry_ts + make_interval(mins => pg_temp.rint(15, 240)) END;
            reason := CASE WHEN st = 'REJECTED' THEN pg_temp.pick(ARRAY['Not expecting anyone', 'Not at home', 'Please ask them to call me']) END;
            vid := gen_random_uuid();
            INSERT INTO visitors (id, society_id, flat_id, gate_id, source, name, mobile, visitor_type, purpose, vehicle_number,
                                  guest_count, approval_status, movement_status, created_by, decided_by, decided_at,
                                  rejection_reason, requested_at, entry_at, entry_gate_id, entry_recorded_by, exit_at,
                                  exit_gate_id, exit_recorded_by, created_at, updated_at)
            VALUES (vid, soc, occ_flats[idx], gates[j], 'WALK_IN', vname,
                    '9' || lpad(pg_temp.rint(100000000, 999999999)::text, 9, '0'), vtype, purpose,
                    CASE WHEN random() < 0.3 THEN pg_temp.pick(visitor_plates) || chr(65 + pg_temp.rint(0, 25)) ||
                                                  chr(65 + pg_temp.rint(0, 25)) || lpad(pg_temp.rint(1, 9999)::text, 4, '0') END,
                    CASE WHEN vtype IN ('GUEST', 'FAMILY') THEN pg_temp.rint(1, 4) ELSE 1 END,
                    st, mv, guard_users[gi],
                    CASE WHEN st IN ('APPROVED', 'REJECTED') THEN occ_users[idx] END,
                    CASE WHEN st IN ('APPROVED', 'REJECTED', 'CANCELLED') THEN ts + interval '2 minutes'
                         WHEN st = 'EXPIRED' THEN ts + interval '120 minutes' END,
                    reason, ts, entry_ts, CASE WHEN entry_ts IS NOT NULL THEN gates[j] END,
                    CASE WHEN entry_ts IS NOT NULL THEN guard_users[gi] END, exit_ts,
                    CASE WHEN exit_ts IS NOT NULL THEN gates[j] END, CASE WHEN exit_ts IS NOT NULL THEN guard_users[gi] END,
                    ts, coalesce(exit_ts, entry_ts, ts));
            PERFORM pg_temp.ev('visitor_events', 'visitor_id', vid, soc, 'CREATED', 'PENDING', 'Request created at ' || gate_names[j],
                               NULL, guard_users[gi], guard_names[gi], gates[j], ts);
            IF st = 'APPROVED' THEN
                PERFORM pg_temp.ev('visitor_events', 'visitor_id', vid, soc, 'APPROVED', 'APPROVED', 'Approved by resident',
                                   NULL, occ_users[idx], occ_names[idx], NULL, ts + interval '2 minutes');
            ELSIF st = 'REJECTED' THEN
                PERFORM pg_temp.ev('visitor_events', 'visitor_id', vid, soc, 'REJECTED', 'REJECTED', 'Rejected by resident',
                                   reason, occ_users[idx], occ_names[idx], NULL, ts + interval '2 minutes');
            ELSIF st = 'EXPIRED' THEN
                PERFORM pg_temp.ev('visitor_events', 'visitor_id', vid, soc, 'EXPIRED', 'EXPIRED', 'No response from the flat',
                                   NULL, NULL, NULL, NULL, ts + interval '120 minutes');
            ELSIF st = 'CANCELLED' THEN
                PERFORM pg_temp.ev('visitor_events', 'visitor_id', vid, soc, 'CANCELLED', 'CANCELLED', 'Cancelled',
                                   'Visitor left before approval', guard_users[gi], guard_names[gi], gates[j], ts + interval '2 minutes');
            END IF;
            IF entry_ts IS NOT NULL THEN
                PERFORM pg_temp.ev('visitor_events', 'visitor_id', vid, soc, 'ENTERED', 'CHECKED_IN', 'Entered the premises',
                                   NULL, guard_users[gi], guard_names[gi], gates[j], entry_ts);
            END IF;
            IF exit_ts IS NOT NULL THEN
                PERFORM pg_temp.ev('visitor_events', 'visitor_id', vid, soc, 'EXITED', 'CHECKED_OUT', 'Exited the premises',
                                   NULL, guard_users[gi], guard_names[gi], gates[j], exit_ts);
            END IF;
        END LOOP;

        -- ------------------------------------------------------------------------------------ visitors (invites)
        FOR i IN 1..40 LOOP
            idx := pg_temp.rint(1, nocc);
            vid := gen_random_uuid();
            gi := pg_temp.rint(1, 3);
            vname := CASE WHEN random() < 0.5 THEN pg_temp.pick(m_first) ELSE pg_temp.pick(f_first) END || ' ' || pg_temp.pick(l_names);
            IF i <= 15 THEN       -- upcoming
                ts := date_trunc('hour', now_ts) + make_interval(hours => pg_temp.rint(2, 96)); ts2 := ts + interval '6 hours';
                st := 'APPROVED'; mv := 'NOT_ENTERED';
            ELSIF i <= 20 THEN    -- valid now, not arrived yet
                ts := now_ts - interval '1 hour'; ts2 := now_ts + interval '5 hours'; st := 'APPROVED'; mv := 'NOT_ENTERED';
            ELSIF i <= 35 THEN    -- used
                ts := date_trunc('hour', now_ts) - make_interval(hours => pg_temp.rint(24, 600)); ts2 := ts + interval '8 hours';
                st := 'APPROVED'; mv := 'EXITED';
            ELSE                  -- never came
                ts := date_trunc('hour', now_ts) - make_interval(hours => pg_temp.rint(30, 600)); ts2 := ts + interval '6 hours';
                st := 'EXPIRED'; mv := 'NOT_ENTERED';
            END IF;
            entry_ts := CASE WHEN mv = 'EXITED' THEN ts + make_interval(mins => pg_temp.rint(10, 120)) END;
            exit_ts := CASE WHEN mv = 'EXITED' THEN entry_ts + make_interval(mins => pg_temp.rint(30, 240)) END;
            INSERT INTO visitors (id, society_id, flat_id, gate_id, source, name, mobile, visitor_type, purpose, guest_count,
                                  approval_status, movement_status, created_by, decided_by, decided_at, pass_code,
                                  valid_from, valid_until, requested_at, entry_at, entry_gate_id, entry_recorded_by, exit_at,
                                  exit_gate_id, exit_recorded_by, created_at, updated_at)
            VALUES (vid, soc, occ_flats[idx], CASE WHEN entry_ts IS NOT NULL THEN gates[1] END, 'INVITATION', vname,
                    '9' || lpad(pg_temp.rint(100000000, 999999999)::text, 9, '0'),
                    pg_temp.pick(ARRAY['GUEST', 'GUEST', 'FAMILY', 'SERVICE']), 'Personal visit', pg_temp.rint(1, 3),
                    st, mv, occ_users[idx], occ_users[idx], ts - interval '1 day',
                    lpad((100000 + (abs(hashtext(s_code || i)) % 9000) * 100 + i)::text, 6, '0'),
                    ts, ts2, ts - interval '1 day', entry_ts, CASE WHEN entry_ts IS NOT NULL THEN gates[1] END,
                    CASE WHEN entry_ts IS NOT NULL THEN guard_users[gi] END, exit_ts,
                    CASE WHEN exit_ts IS NOT NULL THEN gates[1] END, CASE WHEN exit_ts IS NOT NULL THEN guard_users[gi] END,
                    ts - interval '1 day', coalesce(exit_ts, ts - interval '1 day'));
            PERFORM pg_temp.ev('visitor_events', 'visitor_id', vid, soc, 'INVITED', 'PRE_APPROVED', 'Invite created', NULL,
                               occ_users[idx], occ_names[idx], NULL, ts - interval '1 day');
            IF entry_ts IS NOT NULL THEN
                PERFORM pg_temp.ev('visitor_events', 'visitor_id', vid, soc, 'ENTERED', 'CHECKED_IN', 'Entered the premises',
                                   NULL, guard_users[gi], guard_names[gi], gates[1], entry_ts);
                PERFORM pg_temp.ev('visitor_events', 'visitor_id', vid, soc, 'EXITED', 'CHECKED_OUT', 'Exited the premises',
                                   NULL, guard_users[gi], guard_names[gi], gates[1], exit_ts);
            ELSIF st = 'EXPIRED' THEN
                PERFORM pg_temp.ev('visitor_events', 'visitor_id', vid, soc, 'EXPIRED', 'EXPIRED', 'Invite expired', NULL,
                                   NULL, NULL, NULL, ts2);
            END IF;
        END LOOP;

        -- ------------------------------------------------------------------------------------ deliveries
        FOR i IN 1..200 LOOP
            idx := pg_temp.rint(1, nocc);
            cat := CASE WHEN i <= 5 THEN 'FOOD'
                        ELSE pg_temp.pick(ARRAY['FOOD', 'FOOD', 'FOOD', 'FOOD', 'GROCERY', 'GROCERY', 'COURIER', 'COURIER',
                                                'ECOMMERCE', 'ECOMMERCE', 'ECOMMERCE', 'OTHER']) END;
            purpose := CASE cat WHEN 'FOOD' THEN pg_temp.pick(ARRAY['QuickBite', 'TiffinBox'])
                                WHEN 'GROCERY' THEN pg_temp.pick(ARRAY['FreshCart', 'DailyBasket'])
                                WHEN 'COURIER' THEN pg_temp.pick(ARRAY['ParcelGo', 'SwiftShip'])
                                WHEN 'ECOMMERCE' THEN pg_temp.pick(ARRAY['ShopKart', 'MegaMart Online'])
                                ELSE 'Local shop' END;     -- company
            is_owner := (SELECT requires_approval FROM society_delivery_rules WHERE society_id = soc AND category = cat);
            j := CASE WHEN random() < 0.6 THEN 1 ELSE 2 END;
            gi := pg_temp.rint(1, 3);
            IF i <= 5 THEN
                st := 'PENDING'; mv := 'NOT_ENTERED'; ts := now_ts - make_interval(mins => i * 2);
            ELSIF i <= 12 THEN
                st := 'APPROVED'; mv := 'INSIDE'; ts := now_ts - make_interval(mins => pg_temp.rint(5, 25));
            ELSE
                ts := now_ts - make_interval(mins => pg_temp.rint(60, 30 * 24 * 60));
                x := random();
                IF NOT is_owner THEN
                    st := 'APPROVED'; mv := CASE WHEN x < 0.9 THEN 'EXITED' ELSE 'NOT_ENTERED' END;
                    IF mv = 'NOT_ENTERED' THEN st := 'CANCELLED'; END IF;
                ELSE
                    st := CASE WHEN x < 0.8 THEN 'APPROVED' WHEN x < 0.9 THEN 'LEFT_AT_GATE' WHEN x < 0.96 THEN 'REJECTED' ELSE 'CANCELLED' END;
                    mv := CASE WHEN st = 'APPROVED' THEN 'EXITED' ELSE 'NOT_ENTERED' END;
                END IF;
            END IF;
            entry_ts := CASE WHEN mv <> 'NOT_ENTERED' THEN ts + interval '2 minutes' END;
            exit_ts := CASE WHEN mv = 'EXITED' THEN entry_ts + make_interval(mins => pg_temp.rint(4, 20)) END;
            vid := gen_random_uuid();
            INSERT INTO deliveries (id, society_id, flat_id, gate_id, category, company, agent_name, agent_mobile, package_count,
                                    requires_approval, approval_status, movement_status, created_by, decided_by, decided_at,
                                    requested_at, entry_at, entry_gate_id, entry_recorded_by, exit_at, exit_gate_id,
                                    exit_recorded_by, created_at, updated_at)
            VALUES (vid, soc, occ_flats[idx], gates[j], cat, purpose, pg_temp.pick(m_first),
                    '9' || lpad(pg_temp.rint(100000000, 999999999)::text, 9, '0'), pg_temp.rint(1, 3), is_owner, st, mv,
                    guard_users[gi], CASE WHEN is_owner AND st IN ('APPROVED', 'REJECTED', 'LEFT_AT_GATE') THEN occ_users[idx] END,
                    CASE WHEN st <> 'PENDING' THEN ts + interval '1 minute' END, ts, entry_ts,
                    CASE WHEN entry_ts IS NOT NULL THEN gates[j] END, CASE WHEN entry_ts IS NOT NULL THEN guard_users[gi] END,
                    exit_ts, CASE WHEN exit_ts IS NOT NULL THEN gates[j] END, CASE WHEN exit_ts IS NOT NULL THEN guard_users[gi] END,
                    ts, coalesce(exit_ts, entry_ts, ts));
            PERFORM pg_temp.ev('delivery_events', 'delivery_id', vid, soc, 'CREATED', 'PENDING', 'Arrived at ' || gate_names[j],
                               NULL, guard_users[gi], guard_names[gi], gates[j], ts);
            IF st = 'APPROVED' AND NOT is_owner THEN
                PERFORM pg_temp.ev('delivery_events', 'delivery_id', vid, soc, 'AUTO_APPROVED', 'APPROVED', 'Allowed by society rules',
                                   NULL, NULL, NULL, gates[j], ts + interval '1 minute');
            ELSIF st = 'APPROVED' THEN
                PERFORM pg_temp.ev('delivery_events', 'delivery_id', vid, soc, 'APPROVE', 'APPROVED', 'Approved by resident',
                                   NULL, occ_users[idx], occ_names[idx], NULL, ts + interval '1 minute');
            ELSIF st = 'LEFT_AT_GATE' THEN
                PERFORM pg_temp.ev('delivery_events', 'delivery_id', vid, soc, 'LEAVE_AT_GATE', 'LEFT_AT_GATE',
                                   'Resident asked to leave it at the gate', NULL, occ_users[idx], occ_names[idx], NULL,
                                   ts + interval '1 minute');
                -- The parcel kept at the desk (V26): the last two days' still wait for the flat, older ones were collected.
                parcel_id := gen_random_uuid();
                parcel_st := CASE WHEN ts > now_ts - interval '2 days' THEN 'RECEIVED' ELSE 'COLLECTED' END;
                parcel_done := CASE WHEN parcel_st = 'COLLECTED' THEN ts + make_interval(hours => pg_temp.rint(1, 10)) END;
                SELECT package_count INTO pkgs FROM deliveries WHERE id = vid;
                INSERT INTO parcels (id, society_id, flat_id, gate_id, delivery_id, courier, package_count, status,
                                     received_at, received_by, closed_at, closed_by, closed_gate_id, created_at, updated_at)
                VALUES (parcel_id, soc, occ_flats[idx], gates[j], vid, purpose, pkgs, parcel_st, ts + interval '1 minute',
                        guard_users[gi], parcel_done, CASE WHEN parcel_done IS NOT NULL THEN guard_users[gi] END,
                        CASE WHEN parcel_done IS NOT NULL THEN gates[j] END, ts + interval '1 minute',
                        coalesce(parcel_done, ts + interval '1 minute'));
                PERFORM pg_temp.ev('parcel_events', 'parcel_id', parcel_id, soc, 'RECEIVED', 'RECEIVED',
                                   'Kept at ' || gate_names[j], 'The resident asked to leave it at the gate.',
                                   guard_users[gi], guard_names[gi], gates[j], ts + interval '1 minute');
                IF parcel_done IS NOT NULL THEN
                    PERFORM pg_temp.ev('parcel_events', 'parcel_id', parcel_id, soc, 'COLLECTED', 'COLLECTED',
                                       'Collected at ' || gate_names[j], NULL, guard_users[gi], guard_names[gi],
                                       gates[j], parcel_done);
                END IF;
            ELSIF st = 'REJECTED' THEN
                PERFORM pg_temp.ev('delivery_events', 'delivery_id', vid, soc, 'REJECT', 'REJECTED', 'Rejected by resident',
                                   NULL, occ_users[idx], occ_names[idx], NULL, ts + interval '1 minute');
            ELSIF st = 'CANCELLED' THEN
                PERFORM pg_temp.ev('delivery_events', 'delivery_id', vid, soc, 'CANCELLED', 'CANCELLED', 'Agent left',
                                   NULL, guard_users[gi], guard_names[gi], gates[j], ts + interval '1 minute');
            END IF;
            IF entry_ts IS NOT NULL THEN
                PERFORM pg_temp.ev('delivery_events', 'delivery_id', vid, soc, 'ENTERED', 'ENTERED', 'Agent entered', NULL,
                                   guard_users[gi], guard_names[gi], gates[j], entry_ts);
            END IF;
            IF exit_ts IS NOT NULL THEN
                PERFORM pg_temp.ev('delivery_events', 'delivery_id', vid, soc, 'EXITED', 'COMPLETED', 'Agent exited', NULL,
                                   guard_users[gi], guard_names[gi], gates[j], exit_ts);
            END IF;
        END LOOP;

        -- ------------------------------------------------------------------------------------ SOS alerts
        FOR i IN 1..12 LOOP
            idx := 1 + (i * 37) % nocc;    -- distinct flats, so at most one open alert per flat
            cat := pg_temp.pick(ARRAY['MEDICAL', 'MEDICAL', 'MEDICAL', 'FIRE', 'SECURITY', 'SECURITY', 'LIFT_STUCK', 'LIFT_STUCK', 'ANIMAL', 'OTHER']);
            v_title := CASE cat WHEN 'MEDICAL' THEN 'Medical emergency' WHEN 'FIRE' THEN 'Fire' WHEN 'SECURITY' THEN 'Security threat'
                              WHEN 'LIFT_STUCK' THEN 'Stuck in lift' WHEN 'ANIMAL' THEN 'Animal threat' ELSE 'Other emergency' END;
            descr := CASE cat WHEN 'MEDICAL' THEN pg_temp.pick(ARRAY['Father fainted, need help', 'Chest pain, please call ambulance', NULL])
                              WHEN 'FIRE' THEN 'Smoke from the kitchen chimney'
                              WHEN 'SECURITY' THEN 'Someone is trying to open our door'
                              WHEN 'LIFT_STUCK' THEN 'Lift stuck between floors with 3 people'
                              WHEN 'ANIMAL' THEN 'Snake seen near the staircase' ELSE NULL END;
            st := CASE WHEN i = 1 THEN 'RAISED' WHEN i = 2 THEN 'ACKNOWLEDGED' WHEN i = 3 THEN 'RESPONDING'
                       WHEN i <= 10 THEN 'RESOLVED' ELSE 'CANCELLED' END;
            ts := CASE WHEN i = 1 THEN now_ts - interval '4 minutes' WHEN i = 2 THEN now_ts - interval '12 minutes'
                       WHEN i = 3 THEN now_ts - interval '25 minutes'
                       ELSE now_ts - make_interval(hours => pg_temp.rint(10, 60 * 24)) END;
            gi := 1 + i % 3;
            is_owner := i IN (5, 8);   -- resolved from the office
            rid := gen_random_uuid();
            INSERT INTO emergency_alerts (id, society_id, flat_id, category, status, note, raised_by, raised_at, acknowledged_by,
                                          acknowledged_at, responding_at, closed_at, closed_by, closing_note, created_at,
                                          updated_at)
            VALUES (rid, soc, occ_flats[idx], cat, st, descr, occ_users[idx], ts,
                    CASE WHEN st IN ('ACKNOWLEDGED', 'RESPONDING', 'RESOLVED') THEN CASE WHEN is_owner THEN admin_id ELSE guard_users[gi] END END,
                    CASE WHEN st IN ('ACKNOWLEDGED', 'RESPONDING', 'RESOLVED') THEN ts + interval '1 minute' END,
                    CASE WHEN st IN ('RESPONDING', 'RESOLVED') AND NOT is_owner THEN ts + interval '2 minutes' END,
                    CASE WHEN st IN ('RESOLVED', 'CANCELLED') THEN ts + make_interval(mins => pg_temp.rint(8, 45)) END,
                    CASE WHEN st = 'RESOLVED' THEN CASE WHEN is_owner THEN admin_id ELSE guard_users[gi] END
                         WHEN st = 'CANCELLED' THEN occ_users[idx] END,
                    CASE WHEN st = 'RESOLVED' THEN pg_temp.pick(ARRAY['Ambulance arrived, resident taken to hospital',
                                                                      'Lift technician rescued everyone',
                                                                      'Situation under control, no injuries',
                                                                      'Checked the area, all clear']) END,
                    ts, ts + interval '45 minutes');
            PERFORM pg_temp.ev('emergency_alert_events', 'alert_id', rid, soc, 'RAISED', 'RAISED', 'SOS raised: ' || v_title,
                               descr, occ_users[idx], occ_names[idx], NULL, ts);
            -- family members told about the SOS (position is 0-based: JPA @OrderColumn)
            INSERT INTO emergency_alert_notified (alert_id, position, name)
            SELECT rid, (row_number() OVER (ORDER BY fam.name)) - 1, fam.name
            FROM family_members fam WHERE fam.flat_id = occ_flats[idx] AND NOT fam.minor;
            IF st IN ('ACKNOWLEDGED', 'RESPONDING', 'RESOLVED') THEN
                PERFORM pg_temp.ev('emergency_alert_events', 'alert_id', rid, soc, 'ACKNOWLEDGED', 'ACKNOWLEDGED',
                                   CASE WHEN is_owner THEN 'Acknowledged by the society office' ELSE 'Acknowledged by ' || guard_names[gi] END,
                                   NULL, CASE WHEN is_owner THEN admin_id ELSE guard_users[gi] END,
                                   CASE WHEN is_owner THEN admin_name ELSE guard_names[gi] END, NULL, ts + interval '1 minute');
            END IF;
            IF st IN ('RESPONDING', 'RESOLVED') AND NOT is_owner THEN
                PERFORM pg_temp.ev('emergency_alert_events', 'alert_id', rid, soc, 'RESPONDING', 'RESPONDING',
                                   'Security on the way', NULL, guard_users[gi], guard_names[gi], NULL, ts + interval '2 minutes');
            END IF;
            IF st = 'RESOLVED' THEN
                PERFORM pg_temp.ev('emergency_alert_events', 'alert_id', rid, soc, 'RESOLVED', 'RESOLVED',
                                   CASE WHEN is_owner THEN 'Resolved by the society office' ELSE 'Resolved' END,
                                   (SELECT closing_note FROM emergency_alerts WHERE id = rid),
                                   CASE WHEN is_owner THEN admin_id ELSE guard_users[gi] END,
                                   CASE WHEN is_owner THEN admin_name ELSE guard_names[gi] END, NULL,
                                   (SELECT closed_at FROM emergency_alerts WHERE id = rid));
                IF is_owner THEN
                    PERFORM pg_temp.audit(soc, admin_id, admin_name, 'EMERGENCY_ALERT_RESOLVED', 'EMERGENCY_ALERT', rid,
                                          'Resolved the SOS from ' || occ_labels[idx],
                                          json_build_object('category', cat)::text, ts + interval '30 minutes');
                END IF;
            ELSIF st = 'CANCELLED' THEN
                PERFORM pg_temp.ev('emergency_alert_events', 'alert_id', rid, soc, 'CANCELLED', 'CANCELLED',
                                   'Cancelled by ' || occ_names[idx], 'Raised by mistake', occ_users[idx], occ_names[idx], NULL,
                                   (SELECT closed_at FROM emergency_alerts WHERE id = rid));
            END IF;
            IF i <= 3 THEN
                INSERT INTO notifications (id, user_id, society_id, type, title, body, reference_type, reference_id, read_at, created_at)
                SELECT gen_random_uuid(), u, soc, 'EMERGENCY_ALERT', 'SOS: ' || v_title, occ_labels[idx] || ' needs help.',
                       'EMERGENCY_ALERT', rid, NULL, ts
                FROM unnest(ARRAY[admin_id, secmgr_id]) u;
            END IF;
        END LOOP;

        -- ------------------------------------------------------------------------------------ gate passes
        FOR i IN 1..20 LOOP
            idx := pg_temp.rint(1, nocc);
            purpose := pg_temp.pick(ARRAY['SHIFTING', 'REPAIR', 'REPAIR', 'SALE', 'DONATION', 'OTHER']);
            items := CASE purpose WHEN 'SHIFTING' THEN item_shifting WHEN 'REPAIR' THEN item_repair WHEN 'SALE' THEN item_sale
                                  WHEN 'DONATION' THEN item_donation ELSE item_other END;
            st := CASE WHEN i <= 6 THEN 'ACTIVE' WHEN i <= 12 THEN 'EXITED' WHEN i <= 14 THEN 'REJECTED'
                       WHEN i <= 17 THEN 'CANCELLED' ELSE 'EXPIRED' END;
            IF st = 'ACTIVE' THEN
                ts := date_trunc('hour', now_ts) + make_interval(hours => pg_temp.rint(-2, 30));
            ELSE
                ts := date_trunc('hour', now_ts) - make_interval(hours => pg_temp.rint(30, 700));
            END IF;
            ts2 := ts + make_interval(hours => CASE WHEN purpose = 'SHIFTING' THEN 10 ELSE 4 END);
            gi := pg_temp.rint(1, 3);
            rid := gen_random_uuid();
            vname := pg_temp.pick(ARRAY['Raju Movers', 'Shree Packers', 'City Repair Centre', 'Sai Transport', 'Om Logistics']);
            INSERT INTO gate_passes (id, society_id, flat_id, code, purpose, carrier_name, carrier_mobile, vehicle_number,
                                     valid_from, valid_until, status, created_by, checked_at, checked_by, checked_by_name,
                                     gate_id, rejection_reason, closed_at, created_at, updated_at)
            VALUES (rid, soc, occ_flats[idx], lpad((100000 + (abs(hashtext(s_code || 'gp' || i)) % 9000) * 100 + 50 + i)::text, 6, '0'),
                    purpose, vname, '9' || lpad(pg_temp.rint(100000000, 999999999)::text, 9, '0'),
                    CASE WHEN purpose = 'SHIFTING' THEN plates[s] || 'T' || chr(65 + i) || lpad((1000 + i * 37)::text, 4, '0') END,
                    ts, ts2, st, occ_users[idx],
                    CASE WHEN st IN ('EXITED', 'REJECTED') THEN ts + interval '1 hour' END,
                    CASE WHEN st IN ('EXITED', 'REJECTED') THEN guard_users[gi] END,
                    CASE WHEN st IN ('EXITED', 'REJECTED') THEN guard_names[gi] END,
                    CASE WHEN st IN ('EXITED', 'REJECTED') THEN gates[2] END,
                    CASE WHEN st = 'REJECTED' THEN 'Items did not match the pass' END,
                    CASE WHEN st IN ('EXITED', 'REJECTED') THEN ts + interval '1 hour' WHEN st = 'CANCELLED' THEN ts - interval '2 hours'
                         WHEN st = 'EXPIRED' THEN ts2 END,
                    ts - interval '1 day', ts - interval '1 day');
            INSERT INTO gate_pass_items (gate_pass_id, position, name, quantity)
            SELECT rid, p - 1, items[1 + (p * 3 + i) % array_length(items, 1)],
                   CASE WHEN items[1 + (p * 3 + i) % array_length(items, 1)] = 'Carton boxes' THEN 12 ELSE 1 END
            FROM generate_series(1, LEAST(pg_temp.rint(1, 3), array_length(items, 1))) p;
            PERFORM pg_temp.ev('gate_pass_events', 'gate_pass_id', rid, soc, 'CREATED', 'ACTIVE', 'Gate pass created', NULL,
                               occ_users[idx], occ_names[idx], NULL, ts - interval '1 day');
            IF st = 'EXITED' THEN
                PERFORM pg_temp.ev('gate_pass_events', 'gate_pass_id', rid, soc, 'EXITED', 'EXITED', 'Items allowed out',
                                   NULL, guard_users[gi], guard_names[gi], gates[2], ts + interval '1 hour');
            ELSIF st = 'REJECTED' THEN
                PERFORM pg_temp.ev('gate_pass_events', 'gate_pass_id', rid, soc, 'REJECTED', 'REJECTED', 'Stopped at the gate',
                                   'Items did not match the pass', guard_users[gi], guard_names[gi], gates[2], ts + interval '1 hour');
            ELSIF st = 'CANCELLED' THEN
                PERFORM pg_temp.ev('gate_pass_events', 'gate_pass_id', rid, soc, 'CANCELLED', 'CANCELLED', 'Cancelled by the resident',
                                   NULL, occ_users[idx], occ_names[idx], NULL, ts - interval '2 hours');
            ELSIF st = 'EXPIRED' THEN
                PERFORM pg_temp.ev('gate_pass_events', 'gate_pass_id', rid, soc, 'EXPIRED', 'EXPIRED', 'Pass expired', NULL,
                                   NULL, NULL, NULL, ts2);
            END IF;
        END LOOP;

        -- ------------------------------------------------------------------------------------ kid exit passes
        i := 0;
        FOR rec IN SELECT fmem.id AS child, fmem.name, fmem.flat_id, fmx.user_id AS parent, u.name AS parent_name
                   FROM family_members fmem
                   JOIN flat_memberships fmx ON fmx.id = fmem.flat_membership_id
                   JOIN users u ON u.id = fmx.user_id
                   WHERE fmem.society_id = soc AND fmem.minor
                   ORDER BY random() LIMIT 12 LOOP
            i := i + 1;
            st := CASE WHEN i <= 3 THEN 'ACTIVE' WHEN i <= 5 THEN 'EXITED' WHEN i <= 9 THEN 'RETURNED'
                       WHEN i = 10 THEN 'CANCELLED' ELSE 'EXPIRED' END;
            ts := CASE WHEN i <= 5 THEN now_ts - interval '1 hour'
                       ELSE date_trunc('hour', now_ts) - make_interval(hours => pg_temp.rint(24, 500)) END;
            ts2 := ts + interval '3 hours';
            entry_ts := CASE WHEN st IN ('EXITED', 'RETURNED') THEN ts + interval '15 minutes' END;   -- exit
            exit_ts := CASE WHEN st = 'RETURNED' THEN entry_ts + make_interval(mins => pg_temp.rint(40, 150)) END; -- return
            gi := pg_temp.rint(1, 3);
            rid := gen_random_uuid();
            INSERT INTO kid_exit_passes (id, society_id, flat_id, child_member_id, child_name, valid_from, valid_until, status,
                                         companion, note, created_by, exit_at, exit_gate_id, exit_recorded_by,
                                         exit_recorded_by_name, return_at, return_gate_id, return_recorded_by,
                                         return_recorded_by_name, closed_at, created_at, updated_at)
            VALUES (rid, soc, rec.flat_id, rec.child, rec.name, ts, ts2, st,
                    pg_temp.pick(ARRAY['With grandmother', 'With elder sister', NULL, NULL]),
                    pg_temp.pick(ARRAY['Going to tuition class', 'Cycling in the park nearby', 'Football practice', 'Going to a friend''s house']),
                    rec.parent, entry_ts, CASE WHEN entry_ts IS NOT NULL THEN gates[3] END,
                    CASE WHEN entry_ts IS NOT NULL THEN guard_users[gi] END, CASE WHEN entry_ts IS NOT NULL THEN guard_names[gi] END,
                    exit_ts, CASE WHEN exit_ts IS NOT NULL THEN gates[3] END, CASE WHEN exit_ts IS NOT NULL THEN guard_users[gi] END,
                    CASE WHEN exit_ts IS NOT NULL THEN guard_names[gi] END,
                    CASE WHEN st = 'RETURNED' THEN exit_ts WHEN st = 'CANCELLED' THEN ts - interval '10 minutes'
                         WHEN st = 'EXPIRED' THEN ts2 END,
                    ts - interval '30 minutes', coalesce(exit_ts, entry_ts, ts - interval '30 minutes'));
            PERFORM pg_temp.ev('kid_pass_events', 'kid_pass_id', rid, soc, 'CREATED', 'ACTIVE', 'Exit pass created for ' || rec.name,
                               NULL, rec.parent, rec.parent_name, NULL, ts - interval '30 minutes');
            IF entry_ts IS NOT NULL THEN
                PERFORM pg_temp.ev('kid_pass_events', 'kid_pass_id', rid, soc, 'EXITED', 'EXITED', 'Left the premises', NULL,
                                   guard_users[gi], guard_names[gi], gates[3], entry_ts);
            END IF;
            IF exit_ts IS NOT NULL THEN
                PERFORM pg_temp.ev('kid_pass_events', 'kid_pass_id', rid, soc, 'RETURNED', 'RETURNED', 'Returned', NULL,
                                   guard_users[gi], guard_names[gi], gates[3], exit_ts);
            ELSIF st = 'CANCELLED' THEN
                PERFORM pg_temp.ev('kid_pass_events', 'kid_pass_id', rid, soc, 'CANCELLED', 'CANCELLED', 'Cancelled by the parent',
                                   NULL, rec.parent, rec.parent_name, NULL, ts - interval '10 minutes');
            ELSIF st = 'EXPIRED' THEN
                PERFORM pg_temp.ev('kid_pass_events', 'kid_pass_id', rid, soc, 'EXPIRED', 'EXPIRED', 'Pass expired', NULL,
                                   NULL, NULL, NULL, ts2);
            END IF;
        END LOOP;

        -- ------------------------------------------------------------------------------------ complaints
        FOR i IN 1..40 LOOP
            idx := pg_temp.rint(1, nocc);
            j := pg_temp.rint(1, array_length(c_cat, 1));
            st := CASE WHEN i <= 10 THEN 'OPEN' WHEN i <= 20 THEN 'IN_PROGRESS' WHEN i <= 32 THEN 'RESOLVED' ELSE 'CLOSED' END;
            ts := now_ts - make_interval(hours => CASE st WHEN 'OPEN' THEN pg_temp.rint(1, 72) WHEN 'IN_PROGRESS' THEN pg_temp.rint(24, 240)
                                                          ELSE pg_temp.rint(150, 1500) END);
            uid := CASE WHEN c_cat[j] IN ('SECURITY', 'PARKING') THEN secmgr_id
                        WHEN c_cat[j] IN ('AMENITIES', 'OTHER') THEN helpdesk_id ELSE facility_id END;
            pname := staff_names[CASE uid WHEN secmgr_id THEN 5 WHEN helpdesk_id THEN 7 ELSE 6 END];
            rid := gen_random_uuid();
            INSERT INTO complaints (id, society_id, flat_id, raised_by, ticket_number, category, title, description, status,
                                    assigned_to, admin_remarks, resolved_at, closed_at, created_at, updated_at)
            VALUES (rid, soc, occ_flats[idx], occ_users[idx], 'CMP-' || (1000 + i), c_cat[j], c_title[j], c_desc[j], st,
                    CASE WHEN st <> 'OPEN' OR i % 3 = 0 THEN uid END,
                    CASE WHEN st IN ('RESOLVED', 'CLOSED') THEN pg_temp.pick(ARRAY['Fixed by the maintenance team.',
                                                                                  'Vendor replaced the faulty part.',
                                                                                  'Checked and resolved. Please reopen if it happens again.']) END,
                    CASE WHEN st IN ('RESOLVED', 'CLOSED') THEN ts + interval '2 days' END,
                    CASE WHEN st = 'CLOSED' THEN ts + interval '4 days' END,
                    ts, ts + CASE st WHEN 'OPEN' THEN interval '0' WHEN 'IN_PROGRESS' THEN interval '1 day'
                                     WHEN 'RESOLVED' THEN interval '2 days' ELSE interval '4 days' END);
            INSERT INTO complaint_status_history (id, complaint_id, from_status, to_status, title, remarks, changed_by,
                                                  changed_by_name, changed_at)
            VALUES (gen_random_uuid(), rid, NULL, 'OPEN', 'Complaint raised', NULL, occ_users[idx], occ_names[idx], ts);
            IF st <> 'OPEN' THEN
                INSERT INTO complaint_status_history (id, complaint_id, from_status, to_status, title, remarks, changed_by,
                                                      changed_by_name, changed_at)
                VALUES (gen_random_uuid(), rid, 'OPEN', 'IN_PROGRESS', 'Work started', 'Assigned to ' || pname, uid, pname,
                        ts + interval '1 day');
                -- Chat (V24): an office reply and an internal note, numbered 1 and 2; the office has read both.
                INSERT INTO complaint_comments (id, complaint_id, message_no, author_id, author_name, author_side, body,
                                                internal, created_at)
                VALUES (gen_random_uuid(), rid, 1, uid, pname, 'OFFICE',
                        pg_temp.pick(ARRAY['Our technician will visit tomorrow between 10 AM and 12 PM.',
                                           'We have informed the vendor. It should be fixed in two days.',
                                           'Team is on it, thank you for reporting.']), false, ts + interval '1 day'),
                       (gen_random_uuid(), rid, 2, uid, pname, 'OFFICE',
                        pg_temp.pick(ARRAY['Vendor quote of Rs 2,500 approved by the treasurer.',
                                           'Same issue was reported last month in this tower.',
                                           'Spare part ordered.']), true, ts + interval '1 day 1 hour');
                INSERT INTO complaint_chat_reads (complaint_id, user_id, side, read_no, read_at)
                VALUES (rid, uid, 'OFFICE', 2, ts + interval '1 day 1 hour');
                -- Half the residents answered (and so read the reply); the others still have it unread.
                IF random() < 0.5 THEN
                    INSERT INTO complaint_comments (id, complaint_id, message_no, author_id, author_name, author_side,
                                                    body, internal, created_at)
                    VALUES (gen_random_uuid(), rid, 3, occ_users[idx], occ_names[idx], 'RESIDENT',
                            'Thanks, please come in the morning.', false, ts + interval '1 day 2 hours');
                    INSERT INTO complaint_chat_reads (complaint_id, user_id, side, read_no, read_at)
                    VALUES (rid, occ_users[idx], 'RESIDENT', 3, ts + interval '1 day 2 hours');
                END IF;
            END IF;
            IF st IN ('RESOLVED', 'CLOSED') THEN
                INSERT INTO complaint_status_history (id, complaint_id, from_status, to_status, title, remarks, changed_by,
                                                      changed_by_name, changed_at)
                VALUES (gen_random_uuid(), rid, 'IN_PROGRESS', 'RESOLVED', 'Resolved',
                        (SELECT admin_remarks FROM complaints WHERE id = rid), uid, pname, ts + interval '2 days');
            END IF;
            IF st = 'CLOSED' THEN
                INSERT INTO complaint_status_history (id, complaint_id, from_status, to_status, title, remarks, changed_by,
                                                      changed_by_name, changed_at)
                VALUES (gen_random_uuid(), rid, 'RESOLVED', 'CLOSED', 'Closed', NULL, occ_users[idx], occ_names[idx],
                        ts + interval '4 days');
            END IF;
            IF st = 'OPEN' AND i <= 5 THEN
                INSERT INTO notifications (id, user_id, society_id, type, title, body, reference_type, reference_id, read_at, created_at)
                VALUES (gen_random_uuid(), admin_id, soc, 'COMPLAINT_UPDATE', 'New complaint CMP-' || (1000 + i),
                        c_title[j] || ' · ' || occ_labels[idx], 'COMPLAINT', rid, NULL, ts);
            END IF;
        END LOOP;
        INSERT INTO society_counters (society_id, counter_name, current_value) VALUES (soc, 'COMPLAINT', 1040);

        -- ------------------------------------------------------------------------------------ notices
        FOR i IN 1..10 LOOP
            v_notice := gen_random_uuid();
            ts := now_ts - make_interval(days => (11 - i) * 4, hours => i);
            INSERT INTO notices (id, society_id, title, body, category, important, audience, status, posted_by_label,
                                 published_at, created_by, created_at, updated_at)
            VALUES (v_notice, soc,
                    (ARRAY['Water supply interruption on Saturday', 'Diwali celebration in the clubhouse',
                           'Maintenance dues for this quarter', 'Fire drill on Sunday morning',
                           'Lift maintenance in towers A and B', 'New visitor entry rules for guards',
                           'Swimming pool timings changed', 'Pest control schedule for towers C, D and E',
                           'Annual General Meeting agenda', 'Revised parking rules'])[i],
                    (ARRAY[E'Dear residents,\n\nDue to cleaning of the overhead water tanks, water supply will be interrupted on Saturday from 10:00 AM to 4:00 PM in all towers.\n\nPlease store sufficient water in advance.',
                           E'Join us for Diwali celebrations in the clubhouse with rangoli, music and dinner. Families are welcome.',
                           E'Maintenance bills for this quarter are now available in the app. Please pay before the 10th to avoid late fees.',
                           E'A fire drill will be held on Sunday at 9:00 AM. When the alarm sounds, please use the staircase and gather at the central lawn.',
                           E'Lifts in towers A and B will be serviced on Wednesday between 11:00 AM and 3:00 PM. One lift per tower will run at all times.',
                           E'From Monday, every visitor must be approved by the flat before entry. Delivery agents must leave their ID at the gate.',
                           E'The swimming pool will now be open from 6:00 AM to 9:00 PM. It stays closed on Mondays for cleaning.',
                           E'Pest control will be done floor by floor in towers C, D and E next week. Please keep food covered.',
                           E'Draft agenda for the AGM: accounts for the year, election of the committee, and repainting of the buildings.',
                           E'Draft: each flat may park only in its allotted slot. Visitor parking is limited to 8 hours.'])[i],
                    (ARRAY['MAINTENANCE', 'EVENT', 'FINANCE', 'SAFETY', 'MAINTENANCE', 'GENERAL', 'GENERAL', 'MAINTENANCE',
                           'GENERAL', 'GENERAL'])[i],
                    i IN (1, 3, 4),
                    (ARRAY['RESIDENTS', 'ALL', 'RESIDENTS', 'ALL', 'TOWERS', 'GUARDS', 'RESIDENTS', 'TOWERS', 'ALL', 'ALL'])[i],
                    CASE WHEN i <= 8 THEN 'PUBLISHED' ELSE 'DRAFT' END,
                    (ARRAY['Managing Committee', 'Cultural Committee', 'Treasurer', 'Security Team', 'Facility Team',
                           'Security Team', 'Society Office', 'Facility Team', 'Secretary', 'Society Office'])[i],
                    CASE WHEN i <= 8 THEN ts END,
                    CASE WHEN i IN (3) THEN treasurer_id WHEN i IN (9) THEN secretary_id ELSE admin_id END, ts, ts);
            IF i = 5 THEN
                INSERT INTO notice_audience_towers (notice_id, tower_id)
                SELECT v_notice, id FROM towers WHERE society_id = soc AND code IN ('A', 'B');
            ELSIF i = 8 THEN
                INSERT INTO notice_audience_towers (notice_id, tower_id)
                SELECT v_notice, id FROM towers WHERE society_id = soc AND code IN ('C', 'D', 'E');
            END IF;
            IF i <= 8 AND i <> 6 THEN
                INSERT INTO notice_read_receipts (notice_id, user_id, read_at)
                SELECT v_notice, u, ts + make_interval(mins => pg_temp.rint(5, 3000))
                FROM unnest(occ_users) u WHERE random() < 0.45;
                PERFORM pg_temp.audit(soc, admin_id, admin_name, 'NOTICE_PUBLISHED', 'NOTICE', v_notice,
                                      'Published notice "' || (SELECT title FROM notices WHERE id = v_notice) || '"', NULL, ts);
            END IF;
        END LOOP;

        -- ------------------------------------------------------------------------------------ maintenance bills
        FOR k IN 0..3 LOOP
            per := (date_trunc('month', current_date) - make_interval(months => k))::date;
            iss := (per + time '09:00') AT TIME ZONE zone;
            INSERT INTO maintenance_bills (id, society_id, flat_id, bill_number, period, issued_at, due_date, total, paid,
                                           currency, status, created_by, created_at, updated_at)
            SELECT gen_random_uuid(), soc, f.id,
                   s_code || '/' || to_char(per, 'YYYY-MM') || '/' || t2.code || '-' || w2.name || '-' || f.flat_number,
                   per, iss, per + 9, round(f.area_sqft * rate) + 850, 0, 'INR', 'UNPAID', treasurer_id, iss, iss
            FROM flats f JOIN towers t2 ON t2.id = f.tower_id JOIN wings w2 ON w2.id = f.wing_id
            WHERE f.society_id = soc;
            INSERT INTO maintenance_bill_lines (bill_id, position, label, amount)
            SELECT b.id, v.pos, v.label, v.amount
            FROM maintenance_bills b JOIN flats f ON f.id = b.flat_id
            CROSS JOIN LATERAL (VALUES (0, 'Maintenance charges', round(f.area_sqft * rate)),
                                       (1, 'Sinking fund', 500::numeric),
                                       (2, 'Water charges', 350::numeric)) v (pos, label, amount)
            WHERE b.society_id = soc AND b.period = per;
            -- older months are mostly paid; the current month is mostly still due
            WITH r AS (SELECT b.id, b.total, random() AS x,
                              CASE k WHEN 0 THEN 0.35 WHEN 1 THEN 0.72 ELSE 0.9 END AS p_paid
                       FROM maintenance_bills b WHERE b.society_id = soc AND b.period = per)
            UPDATE maintenance_bills b SET
                status = CASE WHEN r.x < r.p_paid THEN 'PAID' WHEN r.x < r.p_paid + 0.07 THEN 'PARTIALLY_PAID'
                              WHEN r.x < r.p_paid + 0.09 AND k > 0 THEN 'WAIVED' ELSE 'UNPAID' END,
                paid = CASE WHEN r.x < r.p_paid THEN r.total WHEN r.x < r.p_paid + 0.07 THEN round(r.total / 2) ELSE 0 END,
                note = CASE WHEN r.x >= r.p_paid + 0.07 AND r.x < r.p_paid + 0.09 AND k > 0
                            THEN 'Waived by the committee: flat under repair by the society' END
            FROM r WHERE r.id = b.id;
            INSERT INTO maintenance_bill_payments (id, bill_id, society_id, amount, paid_at, method, reference, recorded_by,
                                                   created_at)
            SELECT gen_random_uuid(), b.id, soc, b.paid, px.paid_at, px.method,
                   CASE px.method WHEN 'UPI' THEN 'UPI/' || to_char(px.paid_at, 'YYMMDD') || '/' || substr(md5(b.id::text), 1, 8)
                                 WHEN 'BANK_TRANSFER' THEN 'NEFT' || upper(substr(md5(b.id::text), 1, 10))
                                 WHEN 'CHEQUE' THEN 'CHQ ' || (100000 + abs(hashtext(b.id::text)) % 900000) END,
                   treasurer_id, px.paid_at
            FROM maintenance_bills b
            CROSS JOIN LATERAL (SELECT LEAST(b.issued_at + make_interval(hours => (abs(hashtext(b.id::text)) % 480)),
                                             now_ts - interval '30 minutes') AS paid_at,
                                       (ARRAY['UPI', 'UPI', 'UPI', 'BANK_TRANSFER', 'CHEQUE', 'CASH', 'ONLINE'])
                                           [1 + abs(hashtext(b.flat_id::text || per)) % 7] AS method) px
            WHERE b.society_id = soc AND b.period = per AND b.paid > 0;
        END LOOP;
        -- Payment receipts (V23), numbered in the order of payment as the application numbers them.
        INSERT INTO maintenance_bill_receipts (id, society_id, payment_id, bill_id, flat_id, receipt_number, issued_at,
                                               society_name, society_address, flat_label, payer_name, bill_number,
                                               bill_period, amount, currency, method, reference, paid_at, bill_total,
                                               balance_after, received_by_name)
        SELECT gen_random_uuid(), p.society_id, p.id, b.id, b.flat_id,
               s_code || '-MR-' || EXTRACT(YEAR FROM p.paid_at AT TIME ZONE zone)::int || '-'
                   || (1000 + ROW_NUMBER() OVER (ORDER BY p.paid_at, p.id)),
               p.created_at, so.name,
               LEFT(concat_ws(', ', so.address_line1, so.address_line2, so.city, so.state || ' ' || so.pin_code), 400),
               LEFT(t3.code || '-' || COALESCE(w3.name || '-', '') || f3.flat_number, 80), NULL,
               b.bill_number, b.period, p.amount, b.currency, p.method, p.reference, p.paid_at, b.total,
               GREATEST(b.total - SUM(p.amount) OVER (PARTITION BY p.bill_id ORDER BY p.paid_at, p.id), 0),
               LEFT(u3.name, 80)
        FROM maintenance_bill_payments p
        JOIN maintenance_bills b ON b.id = p.bill_id
        JOIN societies so ON so.id = p.society_id
        JOIN flats f3 ON f3.id = b.flat_id
        JOIN towers t3 ON t3.id = f3.tower_id
        LEFT JOIN wings w3 ON w3.id = f3.wing_id
        LEFT JOIN users u3 ON u3.id = p.recorded_by
        WHERE p.society_id = soc;
        INSERT INTO society_counters (society_id, counter_name, current_value)
        SELECT soc, 'MAINTENANCE_RECEIPT', 1000 + COUNT(*) FROM maintenance_bill_payments WHERE society_id = soc
        ON CONFLICT (society_id, counter_name) DO UPDATE SET current_value = EXCLUDED.current_value;

        -- ------------------------------------------------------------------------------------ amenities
        INSERT INTO amenities (id, society_id, name, description, location, opens_at, closes_at, slot_minutes, max_guests,
                               max_advance_days, fee, currency, requires_approval, cancel_cutoff_minutes, rules, active,
                               created_at, updated_at)
        VALUES
            (gen_random_uuid(), soc, 'Clubhouse', 'Air-conditioned hall for parties and get-togethers', 'Ground floor, Tower A',
             '09:00', '21:00', 240, 80, 60, 2500, 'INR', true, 1440, E'No loud music after 10 PM.\nClean up after the event.', true,
             now_ts - interval '400 days', now_ts - interval '400 days'),
            (gen_random_uuid(), soc, 'Swimming Pool', 'Temperature-controlled pool with a kids section', 'Podium level',
             '06:00', '21:00', 60, 6, 7, 0, 'INR', false, 120, E'Swimming costume is compulsory.\nChildren under 12 with an adult.', true,
             now_ts - interval '400 days', now_ts - interval '400 days'),
            (gen_random_uuid(), soc, 'Gym', 'Cardio and weights', 'Clubhouse first floor', '05:00', '23:00', 60, 1, 3, 0, 'INR',
             false, 60, 'Carry a towel and wear sports shoes.', true, now_ts - interval '400 days', now_ts - interval '400 days'),
            (gen_random_uuid(), soc, 'Tennis Court', 'Synthetic court with floodlights', 'Behind Tower E', '06:00', '22:00', 60, 4,
             7, 200, 'INR', false, 120, 'Non-marking shoes only.', true, now_ts - interval '400 days', now_ts - interval '400 days'),
            (gen_random_uuid(), soc, 'Party Lawn', 'Open lawn for up to 150 guests', 'Central lawn', '10:00', '22:00', 360, 150,
             90, 5000, 'INR', true, 2880, 'Decorations must be removed by the next morning.', true,
             now_ts - interval '400 days', now_ts - interval '400 days');

        FOR am IN SELECT * FROM amenities WHERE society_id = soc LOOP
            cnt := floor(extract(epoch FROM (am.closes_at - am.opens_at)) / 60 / am.slot_minutes)::int;
            FOR j IN -12..12 LOOP
                CONTINUE WHEN random() < 0.4;
                idx := pg_temp.rint(1, nocc);
                ts := ((current_date + j) + am.opens_at) AT TIME ZONE zone
                      + make_interval(mins => am.slot_minutes * (abs(j) % cnt));
                IF j < 0 THEN
                    st := CASE WHEN random() < 0.85 THEN 'CONFIRMED' ELSE 'CANCELLED' END;
                ELSE
                    x := random();
                    st := CASE WHEN am.requires_approval AND x < 0.45 THEN 'PENDING'
                               WHEN am.requires_approval AND x < 0.55 THEN 'REJECTED'
                               WHEN x < 0.9 THEN 'CONFIRMED' ELSE 'CANCELLED' END;
                END IF;
                INSERT INTO amenity_bookings (id, society_id, amenity_id, flat_id, starts_at, ends_at, guests, status, fee,
                                              currency, cancel_cutoff_minutes, note, rejection_reason, booked_by, decided_by,
                                              decided_at, cancelled_by, cancelled_at, created_at, updated_at)
                VALUES (gen_random_uuid(), soc, am.id, occ_flats[idx], ts, ts + make_interval(mins => am.slot_minutes),
                        LEAST(am.max_guests, pg_temp.rint(1, 40)), st, am.fee, 'INR', am.cancel_cutoff_minutes,
                        CASE WHEN am.requires_approval THEN pg_temp.pick(ARRAY['Birthday party', 'Anniversary dinner', 'Kitty party', 'Family get-together']) END,
                        CASE WHEN st = 'REJECTED' THEN 'Already reserved for a society event' END,
                        occ_users[idx],
                        CASE WHEN am.requires_approval AND st IN ('CONFIRMED', 'REJECTED') THEN coord_id END,
                        CASE WHEN am.requires_approval AND st IN ('CONFIRMED', 'REJECTED') THEN LEAST(ts - interval '2 days', now_ts - interval '1 hour') END,
                        CASE WHEN st = 'CANCELLED' THEN occ_users[idx] END,
                        CASE WHEN st = 'CANCELLED' THEN LEAST(ts - interval '1 day', now_ts - interval '2 hours') END,
                        LEAST(ts - interval '5 days', now_ts - interval '3 hours'), LEAST(ts - interval '2 days', now_ts - interval '1 hour'));
            END LOOP;
        END LOOP;

        -- ------------------------------------------------------------------------------------ polls
        FOR i IN 1..6 LOOP
            v_poll := gen_random_uuid();
            idx := pg_temp.rint(1, nocc);
            ts := now_ts - make_interval(days => CASE WHEN i = 5 THEN 20 ELSE pg_temp.rint(1, 10) END);
            INSERT INTO polls (id, society_id, question, created_by, closes_at, closed_early_at, created_at, updated_at,
                               closed_early_by)
            VALUES (v_poll, soc,
                    (ARRAY['Should we install EV charging points in the basement?',
                           'Preferred time for the monthly residents meeting?',
                           'Which festival should we celebrate in a big way this year?',
                           'Should the gym open at 5 AM instead of 6 AM?',
                           'Should we repaint the building exterior this year?',
                           'Allow food delivery agents up to the flat door?'])[i],
                    occ_users[idx],
                    CASE WHEN i = 5 THEN now_ts - interval '6 days' ELSE now_ts + make_interval(days => pg_temp.rint(2, 12)) END,
                    CASE WHEN i = 6 THEN now_ts - interval '1 day' END, ts, ts,
                    CASE WHEN i = 6 THEN community_id END);
            INSERT INTO poll_options (id, poll_id, position, text)
            SELECT gen_random_uuid(), v_poll, o.ord - 1, o.txt
            FROM unnest((ARRAY[ARRAY['Yes', 'No', 'Need more details', NULL],
                               ARRAY['Saturday 6 PM', 'Sunday 11 AM', 'Sunday 6 PM', NULL],
                               ARRAY['Diwali', 'Holi', 'Ganesh Chaturthi', 'Navratri'],
                               ARRAY['Yes', 'No', NULL, NULL],
                               ARRAY['Yes', 'Next year', 'No', NULL],
                               ARRAY['Yes', 'Only up to the lobby', 'No', NULL]])[i:i]) WITH ORDINALITY o (txt, ord)
            WHERE o.txt IS NOT NULL;
            opts := ARRAY(SELECT id FROM poll_options WHERE poll_id = v_poll ORDER BY position);
            INSERT INTO poll_votes (poll_id, user_id, option_id, voted_at)
            SELECT v_poll, u, opts[1 + floor(power(random(), 1.4) * array_length(opts, 1))::int],
                   ts + (LEAST(now_ts, CASE WHEN i = 5 THEN now_ts - interval '6 days' WHEN i = 6 THEN now_ts - interval '1 day'
                                            ELSE now_ts END) - ts) * random()
            FROM unnest(occ_users) u WHERE random() < 0.35;
            IF i = 6 THEN
                PERFORM pg_temp.audit(soc, community_id, staff_names[8], 'POLL_CLOSED_EARLY', 'POLL', v_poll,
                                      'Closed the poll "Allow food delivery agents up to the flat door?" early', NULL,
                                      now_ts - interval '1 day');
            END IF;
            INSERT INTO notifications (id, user_id, society_id, type, title, body, reference_type, reference_id, read_at, created_at)
            VALUES (gen_random_uuid(), admin_id, soc, 'POLL', 'New poll', (SELECT question FROM polls WHERE id = v_poll),
                    'POLL', v_poll, CASE WHEN i < 5 THEN ts + interval '2 hours' END, ts);
        END LOOP;

        -- ------------------------------------------------------------------------------------ events
        FOR i IN 1..6 LOOP
            ev_id := gen_random_uuid();
            idx := pg_temp.rint(1, nocc);
            ts := ((current_date + (ARRAY[10, 3, 17, -7, -2, 6])[i])
                   + (ARRAY[time '18:00', time '11:00', time '07:00', time '16:00', time '06:30', time '09:00'])[i]) AT TIME ZONE zone;
            INSERT INTO society_events (id, society_id, title, description, category, venue, starts_at, ends_at, organizer_id,
                                        cancelled_at, created_at, updated_at, cancelled_by, cancellation_reason)
            VALUES (ev_id, soc,
                    (ARRAY['Diwali Mela', 'Monthly residents meeting', 'Inter-tower cricket tournament',
                           'Kids drawing competition', 'Sunrise yoga session', 'Blood donation camp'])[i],
                    (ARRAY['Food stalls, games and a rangoli contest. Bring the whole family!',
                           'Agenda: water tank cleaning, security updates and open discussion.',
                           'Teams of 8 from each tower. Register with your tower captain.',
                           'For children aged 4 to 12. Drawing sheets will be provided.',
                           'Free session by a certified instructor. Bring your own mat.',
                           'In association with a city hospital. Donors get a health check-up.'])[i],
                    (ARRAY['FESTIVAL', 'MEETING', 'SPORTS', 'KIDS', 'WORKSHOP', 'OTHER'])[i],
                    (ARRAY['Central lawn', 'Clubhouse', 'Sports ground', 'Clubhouse', 'Party Lawn', 'Clubhouse'])[i],
                    ts, ts + make_interval(hours => (ARRAY[4, 2, 5, 2, 1, 6])[i]), occ_users[idx],
                    CASE WHEN i = 6 THEN now_ts - interval '1 day' END,
                    LEAST(ts - interval '12 days', now_ts - interval '3 days'), LEAST(ts - interval '12 days', now_ts - interval '3 days'),
                    CASE WHEN i = 6 THEN admin_id END,
                    CASE WHEN i = 6 THEN 'The hospital team is not available on this date. A new date will be announced.' END);
            INSERT INTO event_rsvps (event_id, user_id, people, updated_at)
            SELECT ev_id, u, 1 + floor(power(random(), 2) * 4)::int, LEAST(ts - interval '1 day', now_ts - interval '1 hour')
            FROM unnest(occ_users) u WHERE random() < 0.25;
            IF i = 6 THEN
                PERFORM pg_temp.audit(soc, admin_id, admin_name, 'EVENT_CANCELLED', 'EVENT', ev_id,
                                      'Cancelled the event "Blood donation camp"',
                                      json_build_object('reason', 'The hospital team is not available on this date.')::text,
                                      now_ts - interval '1 day');
            END IF;
        END LOOP;

        -- ------------------------------------------------------------------------------------ parking
        INSERT INTO society_parking_settings (society_id, visitor_parking_enabled, visitor_parking_auto_approve,
                                              max_visitor_parking_hours, paid_parking_enabled, external_paid_parking_allowed,
                                              free_grace_minutes, max_vehicles_per_flat, max_temporary_permit_days,
                                              resident_entry_requires_permit, payment_required_before_exit,
                                              emergency_override_allowed, vehicle_number_format, allowed_vehicle_types,
                                              accepted_payment_methods, currency, rules, updated_by, updated_at)
        VALUES (soc, true, s % 2 = 0, 8, s IN (1, 3), false, 15, 4, 30, true, true, true, 'INDIA', E'CAR\nBIKE\nSCOOTER',
                E'CASH\nUPI_AT_GATE', 'INR',
                E'Park only in your allotted slot.\nVisitor vehicles must leave by 11 PM.\nSpeed limit inside the campus is 10 km/h.',
                admin_id, now_ts - interval '60 days');

        a_b1 := gen_random_uuid(); a_b2 := gen_random_uuid(); a_tw := gen_random_uuid(); a_vp := gen_random_uuid();
        INSERT INTO parking_areas (id, society_id, code, name, level, description, usage_type, vehicle_types, status,
                                   created_at, updated_at)
        VALUES (a_b1, soc, 'B1', 'Basement 1', 'B1', 'Covered car parking under towers A–E', 'RESIDENT', 'CAR', 'ACTIVE',
                now_ts - interval '400 days', now_ts - interval '400 days'),
               (a_b2, soc, 'B2', 'Basement 2', 'B2', 'Covered car parking under towers F–J', 'RESIDENT', 'CAR', 'ACTIVE',
                now_ts - interval '400 days', now_ts - interval '400 days'),
               (a_tw, soc, 'TW', 'Two-wheeler bay', 'Ground', 'Two-wheeler parking near the service gate', 'RESIDENT',
                E'BIKE\nSCOOTER', 'ACTIVE', now_ts - interval '400 days', now_ts - interval '400 days'),
               (a_vp, soc, 'VP', 'Visitor parking', 'Ground', 'Next to the main gate', 'VISITOR', E'CAR\nBIKE', 'ACTIVE',
                now_ts - interval '400 days', now_ts - interval '400 days');
        INSERT INTO parking_slots (id, society_id, area_id, slot_number, vehicle_type, usage_type, operational_status,
                                   out_of_service_reason, created_at, updated_at)
        SELECT gen_random_uuid(), soc, a.area, a.prefix || '-' || lpad(sn::text, 3, '0'), a.vtype, a.usage,
               CASE WHEN a.prefix = 'B2' AND sn IN (77, 78) THEN 'OUT_OF_SERVICE' ELSE 'ACTIVE' END,
               CASE WHEN a.prefix = 'B2' AND sn IN (77, 78) THEN 'Water seepage repair' END,
               now_ts - interval '400 days', now_ts - interval '400 days'
        FROM (VALUES (a_b1, 'B1', 'CAR', 'RESIDENT', 150), (a_b2, 'B2', 'CAR', 'RESIDENT', 150),
                     (a_tw, 'TW', 'BIKE', 'RESIDENT', 200), (a_vp, 'VP', 'CAR', 'VISITOR', 25)) a (area, prefix, vtype, usage, cnt),
             generate_series(1, a.cnt) sn;
        PERFORM pg_temp.audit(soc, secmgr_id, staff_names[5], 'PARKING_AREA_CREATED', 'PARKING_AREA', a_b1,
                              'Created parking area Basement 1', NULL, now_ts - interval '400 days');
        PERFORM pg_temp.audit(soc, secmgr_id, staff_names[5], 'PARKING_SLOTS_CREATED', 'PARKING_AREA', a_b1,
                              'Created 150 slots in Basement 1', NULL, now_ts - interval '400 days');

        car_slots := ARRAY(SELECT id FROM parking_slots WHERE area_id IN (a_b1, a_b2) AND operational_status = 'ACTIVE'
                           ORDER BY slot_number);
        car_areas := ARRAY(SELECT area_id FROM parking_slots WHERE area_id IN (a_b1, a_b2) AND operational_status = 'ACTIVE'
                           ORDER BY slot_number);
        bike_slots := ARRAY(SELECT id FROM parking_slots WHERE area_id = a_tw ORDER BY slot_number);
        vp_slots := ARRAY(SELECT id FROM parking_slots WHERE area_id = a_vp ORDER BY slot_number);

        plan_vis := gen_random_uuid(); plan_res := gen_random_uuid();
        INSERT INTO parking_rate_plans (id, society_id, code, name, description, area_id, vehicle_type, applies_to,
                                        billing_unit, base_rate, currency, free_minutes, grace_period_minutes, daily_cap,
                                        overstay_hourly_rate, tax_percent, tax_label, effective_from, active, created_by,
                                        created_at, updated_at)
        VALUES (plan_vis, soc, 'VISITOR_HOURLY', 'Visitor parking (hourly)', 'First hour free', a_vp, NULL, 'VISITOR', 'HOURLY',
                40, 'INR', 60, 10, 300, 60, 0, NULL, now_ts - interval '200 days', true, admin_id,
                now_ts - interval '200 days', now_ts - interval '200 days'),
               (plan_res, soc, 'EXTRA_CAR_MONTHLY', 'Extra resident car (monthly)', 'For a second or third car of a flat', a_b2,
                'CAR', 'RESIDENT', 'MONTHLY', 1500, 'INR', 0, 0, NULL, NULL, 18, 'GST', now_ts - interval '200 days', true,
                admin_id, now_ts - interval '200 days', now_ts - interval '200 days');
        PERFORM pg_temp.audit(soc, admin_id, admin_name, 'PARKING_RATE_CREATED', 'PARKING_RATE_PLAN', plan_vis,
                              'Created rate plan Visitor parking (hourly)', NULL, now_ts - interval '200 days');

        car_n := 0; bike_n := 0; permit_n := 0; n := 0;
        FOR idx IN 1..nocc LOOP
            FOR k IN 1..2 LOOP     -- 1 = car, 2 = two-wheeler
                CONTINUE WHEN (k = 1 AND random() >= 0.75) OR (k = 2 AND random() >= 0.45);
                n := n + 1;
                x := random();
                reg_status := CASE WHEN x < 0.85 THEN 'APPROVED' WHEN x < 0.93 THEN 'PENDING' WHEN x < 0.97 THEN 'REJECTED'
                                   ELSE 'NOT_SUBMITTED' END;
                plate := plates[s] || chr(65 + n % 26) || chr(65 + (n / 26) % 26) || lpad(((n * 7919) % 9000 + 1000)::text, 4, '0');
                model := CASE WHEN k = 1 THEN pg_temp.pick(car_models) ELSE pg_temp.pick(bike_models) END;
                vtype := CASE WHEN k = 1 THEN 'CAR' WHEN model LIKE '%Activa' OR model LIKE '%Jupiter' OR model LIKE 'Ather%' THEN 'SCOOTER' ELSE 'BIKE' END;
                ts := now_ts - make_interval(days => pg_temp.rint(5, 300));
                vid := gen_random_uuid();
                INSERT INTO vehicles (id, society_id, registration_number, vehicle_type, category, make, model, color, flat_id,
                                      owner_user_id, owner_name, registration_status, submitted_at, reviewed_at, reviewed_by,
                                      review_remarks, active, created_by, created_at, updated_at)
                VALUES (vid, soc, plate, vtype, 'RESIDENT', split_part(model, '|', 1), split_part(model, '|', 2),
                        pg_temp.pick(colors), occ_flats[idx], occ_users[idx], occ_names[idx], reg_status,
                        CASE WHEN reg_status <> 'NOT_SUBMITTED' THEN ts END,
                        CASE WHEN reg_status IN ('APPROVED', 'REJECTED') THEN ts + interval '1 day' END,
                        CASE WHEN reg_status IN ('APPROVED', 'REJECTED') THEN secmgr_id END,
                        CASE WHEN reg_status = 'REJECTED' THEN 'RC copy is not readable. Please upload again.' END,
                        true, occ_users[idx], ts, ts + interval '1 day');
                CONTINUE WHEN reg_status <> 'APPROVED';
                IF n % 9 = 0 THEN
                    PERFORM pg_temp.audit(soc, secmgr_id, staff_names[5], 'VEHICLE_APPROVED', 'VEHICLE', vid,
                                          'Approved vehicle ' || plate || ' for ' || occ_labels[idx], NULL, ts + interval '1 day');
                END IF;
                IF k = 1 THEN
                    CONTINUE WHEN car_n >= array_length(car_slots, 1);
                    car_n := car_n + 1;
                    rid := car_slots[car_n]; rid2 := car_areas[car_n];
                ELSE
                    CONTINUE WHEN bike_n >= array_length(bike_slots, 1);
                    bike_n := bike_n + 1;
                    rid := bike_slots[bike_n]; rid2 := a_tw;
                END IF;
                alloc_id := gen_random_uuid();
                INSERT INTO parking_allocations (id, society_id, slot_id, flat_id, vehicle_id, allocation_type, status,
                                                 valid_from, approved_by, approved_at, created_by, created_at, updated_at)
                VALUES (alloc_id, soc, rid, occ_flats[idx], vid, 'PERMANENT', 'ACTIVE', ts + interval '1 day', secmgr_id,
                        ts + interval '1 day', secmgr_id, ts + interval '1 day', ts + interval '1 day');
                permit_n := permit_n + 1;
                permit_id := gen_random_uuid();
                INSERT INTO parking_permits (id, society_id, permit_number, permit_type, status, vehicle_id, vehicle_number,
                                             vehicle_type, holder_name, flat_id, slot_id, area_id, allocation_id, valid_from,
                                             issued_by, issued_by_name, created_at, updated_at)
                VALUES (permit_id, soc, s_code || '-RES-' || (1000 + permit_n), 'RESIDENT', 'ACTIVE', vid, plate, vtype,
                        occ_names[idx], occ_flats[idx], rid, rid2, alloc_id, ts + interval '1 day', secmgr_id, staff_names[5],
                        ts + interval '1 day', ts + interval '1 day');
                -- some resident vehicles are inside right now
                IF random() < 0.4 THEN
                    sess_id := gen_random_uuid();
                    ts2 := now_ts - make_interval(mins => pg_temp.rint(10, 900));
                    INSERT INTO parking_sessions (id, society_id, vehicle_number, vehicle_type, category, vehicle_id, flat_id,
                                                  slot_id, permit_id, allocation_id, currency, status, entry_gate_id, entry_at,
                                                  entry_recorded_by, payment_status, created_at, updated_at)
                    VALUES (sess_id, soc, plate, vtype, 'RESIDENT', vid, occ_flats[idx], rid, permit_id, alloc_id, 'INR',
                            'ACTIVE', gates[1], ts2, guard_users[1], 'NOT_APPLICABLE', ts2, ts2);
                    INSERT INTO parking_movements (id, society_id, session_id, vehicle_number, event_type, gate_id,
                                                   actor_user_id, actor_name, details, occurred_at)
                    VALUES (gen_random_uuid(), soc, sess_id, plate, 'ENTRY', gates[1], guard_users[1], guard_names[1],
                            'Registered resident vehicle · ' || occ_labels[idx], ts2);
                END IF;
            END LOOP;
        END LOOP;
        PERFORM pg_temp.audit(soc, secmgr_id, staff_names[5], 'PARKING_PERMIT_ISSUED', 'PARKING_PERMIT', permit_id,
                              'Issued permit ' || s_code || '-RES-' || (1000 + permit_n), NULL, now_ts - interval '5 days');

        -- visitor vehicles: a few inside now, the rest came and went this week
        FOR i IN 1..18 LOOP
            plate := pg_temp.pick(visitor_plates) || chr(65 + i) || chr(65 + s) || lpad((1000 + i * 131 % 9000)::text, 4, '0');
            sess_id := gen_random_uuid();
            ts := CASE WHEN i <= 3 THEN now_ts - make_interval(mins => 20 * i) ELSE now_ts - make_interval(hours => pg_temp.rint(6, 160)) END;
            ts2 := CASE WHEN i > 3 THEN ts + make_interval(mins => pg_temp.rint(30, 300)) END;
            INSERT INTO parking_sessions (id, society_id, vehicle_number, vehicle_type, category, flat_id, slot_id, currency,
                                          status, entry_gate_id, entry_at, entry_recorded_by, exit_gate_id, exit_at,
                                          exit_recorded_by, valid_until, payment_status, created_at, updated_at)
            VALUES (sess_id, soc, plate, 'CAR', 'VISITOR', occ_flats[pg_temp.rint(1, nocc)], vp_slots[i], 'INR',
                    CASE WHEN i <= 3 THEN 'ACTIVE' ELSE 'COMPLETED' END, gates[1], ts, guard_users[1],
                    CASE WHEN ts2 IS NOT NULL THEN gates[1] END, ts2, CASE WHEN ts2 IS NOT NULL THEN guard_users[1] END,
                    ts + interval '8 hours', 'NOT_APPLICABLE', ts, coalesce(ts2, ts));
            INSERT INTO parking_movements (id, society_id, session_id, vehicle_number, event_type, gate_id, actor_user_id,
                                           actor_name, details, occurred_at)
            VALUES (gen_random_uuid(), soc, sess_id, plate, 'ENTRY', gates[1], guard_users[1], guard_names[1], 'Visitor vehicle', ts);
            IF ts2 IS NOT NULL THEN
                INSERT INTO parking_movements (id, society_id, session_id, vehicle_number, event_type, gate_id, actor_user_id,
                                               actor_name, details, occurred_at)
                VALUES (gen_random_uuid(), soc, sess_id, plate, 'EXIT', gates[1], guard_users[1], guard_names[1], NULL, ts2);
            END IF;
        END LOOP;

        -- parking requests
        req_n := 0;
        FOR i IN 1..6 LOOP
            idx := 1 + (i * 17) % nocc;
            req_n := req_n + 1;
            st := CASE WHEN i <= 4 THEN 'PENDING' WHEN i = 5 THEN 'REJECTED' ELSE 'CANCELLED' END;
            ts := now_ts - make_interval(days => i, hours => i);
            INSERT INTO parking_requests (id, society_id, reference_number, request_type, status, flat_id, requested_by,
                                          vehicle_number, vehicle_type, preferred_area_id, rate_plan_id, reason, decided_by,
                                          decided_by_name, decided_at, decision_remarks, created_at, updated_at)
            VALUES (gen_random_uuid(), soc, 'PR-' || (1000 + req_n), 'ADDITIONAL_SLOT', st, occ_flats[idx], occ_users[idx],
                    plates[s] || 'Z' || chr(65 + i) || lpad((2000 + i * 77)::text, 4, '0'), 'CAR', a_b2, plan_res,
                    pg_temp.pick(ARRAY['Bought a second car', 'Parents visiting for three months', 'Company car for office use']),
                    CASE WHEN st = 'REJECTED' THEN secmgr_id END, CASE WHEN st = 'REJECTED' THEN staff_names[5] END,
                    CASE WHEN st <> 'PENDING' THEN ts + interval '1 day' END,
                    CASE WHEN st = 'REJECTED' THEN 'No car slots free in B2 right now' END, ts,
                    ts + CASE WHEN st <> 'PENDING' THEN interval '1 day' ELSE interval '0' END);
        END LOOP;
        INSERT INTO society_counters (society_id, counter_name, current_value) VALUES
            (soc, 'PARKING_REQUEST', 1000 + req_n), (soc, 'PARKING_PERMIT', 1000 + permit_n);

        -- ------------------------------------------------------------------------------------ settings changes
        PERFORM pg_temp.audit(soc, admin_id, admin_name, 'SOCIETY_SETTINGS_UPDATED', 'SOCIETY', soc,
                              'Updated visitor and delivery settings',
                              json_build_object('pendingVisitorExpiryMinutes', 120, 'maxInviteValidityHours', 168)::text,
                              now_ts - interval '30 days');
        PERFORM pg_temp.audit(soc, admin_id, admin_name, 'PARKING_SETTINGS_UPDATED', 'SOCIETY', soc,
                              'Updated parking settings', NULL, now_ts - interval '60 days');

        RAISE NOTICE '% (%): % flats, % residents, % vehicles. Admin login 98760%0100',
            snames[s], s_code, (SELECT count(*) FROM flats WHERE society_id = soc), nocc, n, s;
    END LOOP;
END
$seed$;

COMMIT;
