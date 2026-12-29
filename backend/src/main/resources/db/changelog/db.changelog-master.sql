--liquibase formatted sql

--changeset siewer:init_db
-- Create tables
CREATE TABLE users (
                       id serial PRIMARY KEY,
                       password text,
                       username text,
                       api_key text,
                       reset_password boolean
);

CREATE TABLE roles (
                       id serial PRIMARY KEY,
                       name text
);

CREATE TABLE users_roles (
                             user_info_id int REFERENCES users(id),
                             roles_id int REFERENCES roles(id)
);

-- Create roles
INSERT INTO roles (name) VALUES ('USER');
INSERT INTO roles (name) VALUES ('ADMIN');
INSERT INTO roles (name) VALUES ('TEAM_MANAGER');

-- Create user
INSERT INTO users (username, password, api_key, reset_password)
VALUES ('admin', '$2a$12$XJjJYh1oVX33kPiS/JShlebp8WjRSl4.FsW9R5hBWt2IWzAtpCyQi', null, true);

-- Insert into users_roles table to assign all roles to the user
INSERT INTO users_roles (user_info_id, roles_id)
SELECT u.id, r.id
FROM users u, roles r
WHERE u.username = 'admin' AND r.name = 'USER';

INSERT INTO users_roles (user_info_id, roles_id)
SELECT u.id, r.id
FROM users u, roles r
WHERE u.username = 'admin' AND r.name = 'ADMIN';

INSERT INTO users_roles (user_info_id, roles_id)
SELECT u.id, r.id
FROM users u, roles r
WHERE u.username = 'admin' AND r.name = 'TEAM_MANAGER';


--changeset siewer:addteam
create table team (
    id serial primary key,
    name text,
    remote_identifier text
);

CREATE TABLE users_teams (
    user_info_id int REFERENCES users(id),
    team_id int REFERENCES team(id)
);

--changeset siewer:add_active_to_user

alter table users add column active boolean;
update users set active = true;

--changeset siewer:add_coderepo
CREATE TABLE coderepo (
    id SERIAL PRIMARY KEY,
    name VARCHAR(100) NOT NULL CHECK (name ~ '^[a-zA-Z0-9-]+$'),
    repourl VARCHAR(255) NOT NULL CHECK (repourl ~ '^https?://.+$'),
    access_token VARCHAR(255) NOT NULL,
    team_id BIGINT NOT NULL REFERENCES team(ID),
    inserted_date TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    languages JSONB,
    sast_scan VARCHAR(20) NOT NULL DEFAULT 'NOT_PERFORMED',
    sca_scan VARCHAR(20) NOT NULL DEFAULT 'NOT_PERFORMED',
    iac_scan VARCHAR(20) NOT NULL DEFAULT 'NOT_PERFORMED',
    secrets_scan VARCHAR(20) NOT NULL DEFAULT 'NOT_PERFORMED'
);


--changeset siewer:add_code_repo_branch
CREATE TABLE coderepo_branch (
    id SERIAL PRIMARY KEY,
    name VARCHAR(60) NOT NULL
);

ALTER TABLE coderepo
    ADD COLUMN default_branch_id BIGINT NOT NULL, ADD CONSTRAINT fk_default_branch
    FOREIGN KEY (default_branch_id) REFERENCES coderepo_branch(id);

ALTER TABLE coderepo add column remote_id BIGINT NOT NULL;

--changeset siewer:change_branch
ALTER TABLE coderepo_branch
    ADD COLUMN coderepo_id BIGINT NOT NULL;
ALTER TABLE coderepo_branch
    ADD CONSTRAINT fk_coderepo
        FOREIGN KEY (coderepo_id) REFERENCES coderepo(id);


alter table coderepo drop column default_branch_id;
ALTER TABLE coderepo
    ADD COLUMN default_branch_id BIGINT NOT NULL,
ADD CONSTRAINT fk_default_branch FOREIGN KEY (default_branch_id) REFERENCES coderepo_branch(id);

--changeset siewer:fix_branch

alter table coderepo drop column default_branch_id;
ALTER TABLE coderepo
    ADD COLUMN default_branch_id BIGINT,
ADD CONSTRAINT fk_default_branch FOREIGN KEY (default_branch_id) REFERENCES coderepo_branch(id);

--changeset siewer:add_finding_vuln_component
CREATE TABLE component (
                           id SERIAL PRIMARY KEY,
                           groupid VARCHAR(160),
                           name VARCHAR(160) NOT NULL,
                           version VARCHAR(120) NOT NULL,
                           inserted_date TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE vulnerability (
                               id SERIAL PRIMARY KEY,
                               name VARCHAR(60) NOT NULL UNIQUE,
                               description TEXT,
                               ref TEXT,
                               recommendation TEXT,
                               inserted_date TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE finding (
                         id SERIAL PRIMARY KEY,
                         vulnerability_id INTEGER NOT NULL,
                         component_id INTEGER,
                         coderepo_branch_id INTEGER NOT NULL,
                         explanation TEXT,
                         location VARCHAR(200) NOT NULL,
                         severity VARCHAR(20) NOT NULL,
                         status VARCHAR(20) NOT NULL DEFAULT 'NEW',
                         suppressed_reason VARCHAR(20),
                         source VARCHAR(20) NOT NULL,
                         inserted_date TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                         updated_date TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                         FOREIGN KEY (vulnerability_id) REFERENCES vulnerability (id),
                         FOREIGN KEY (component_id) REFERENCES component (id),
                         FOREIGN KEY (coderepo_branch_id) REFERENCES coderepo_branch (id),
                         CHECK (status <> 'SUPRESSED' OR suppressed_reason IS NOT NULL),
                         CHECK (status = 'SUPRESSED' OR suppressed_reason IS NULL)
);

--changeset siewer:add_finding_coderepo_link
ALTER TABLE finding ADD COLUMN coderepo_id BIGINT NOT NULL;

ALTER TABLE finding ADD CONSTRAINT fk_coderepo FOREIGN KEY (coderepo_id) REFERENCES coderepo(id);

--changeset siewer:add_components
ALTER TABLE component ADD COLUMN origin VARCHAR(30);

CREATE TABLE vulnerability_component (
    vulnerability_id BIGINT NOT NULL,
    component_id BIGINT NOT NULL,
    PRIMARY KEY (vulnerability_id, component_id),
    FOREIGN KEY (vulnerability_id) REFERENCES vulnerability(id),
    FOREIGN KEY (component_id) REFERENCES component(id)
);

CREATE TABLE coderepo_component (
    coderepo_id BIGINT NOT NULL,
    component_id BIGINT NOT NULL,
    PRIMARY KEY (coderepo_id, component_id),
    FOREIGN KEY (coderepo_id) REFERENCES coderepo(id),
    FOREIGN KEY (component_id) REFERENCES component(id)
);


--changeset siewer:change_vuln_name
ALTER TABLE vulnerability ALTER COLUMN name TYPE VARCHAR(200);

--changeset siewer:add_app_data_type
CREATE TABLE app_data_type (
    id SERIAL PRIMARY KEY,
    category_name VARCHAR(255) NOT NULL,
    name VARCHAR(255) NOT NULL,
    category_groups JSONB NOT NULL,
    location JSONB NOT NULL,
    coderepo_id INTEGER REFERENCES coderepo(id)
);

CREATE TABLE app_data_type_category_groups (
    app_data_type_id INTEGER REFERENCES app_data_type(id),
    category_group VARCHAR(255),
    PRIMARY KEY (app_data_type_id, category_group)
);

CREATE TABLE app_data_type_location (
    app_data_type_id INTEGER REFERENCES app_data_type(id),
    key VARCHAR(255),
    value VARCHAR(255),
    PRIMARY KEY (app_data_type_id, key)
);

--changeset siewer:fix
drop table app_data_type_category_groups;
drop table app_data_type_location;
drop table app_data_type;

CREATE TABLE app_data_type (
                               id SERIAL PRIMARY KEY,
                               category_name VARCHAR(255) NOT NULL,
                               name VARCHAR(255) NOT NULL,
                               location JSONB NOT NULL,
                               coderepo_id INTEGER REFERENCES coderepo(id)
);

CREATE TABLE app_data_type_category_groups (
                                               app_data_type_id INTEGER REFERENCES app_data_type(id),
                                               category_group VARCHAR(255),
                                               PRIMARY KEY (app_data_type_id, category_group)
);

CREATE TABLE app_data_type_location (
                                        app_data_type_id INTEGER REFERENCES app_data_type(id),
                                        key VARCHAR(255),
                                        value VARCHAR(255),
                                        PRIMARY KEY (app_data_type_id, key)
);

--changeset siewer:fix2
drop table app_data_type_category_groups;
drop table app_data_type_location;
drop table app_data_type;

CREATE TABLE app_data_type (
                               id SERIAL PRIMARY KEY,
                               category_name VARCHAR(255) NOT NULL,
                               name VARCHAR(255) NOT NULL,
                               coderepo_id INTEGER REFERENCES coderepo(id)
);

CREATE TABLE app_data_type_category_groups (
                                               app_data_type_id INTEGER REFERENCES app_data_type(id),
                                               category_group VARCHAR(255),
                                               PRIMARY KEY (app_data_type_id, category_group)
);

CREATE TABLE app_data_type_location (
                                        app_data_type_id INTEGER REFERENCES app_data_type(id),
                                        key VARCHAR(255),
                                        value VARCHAR(255),
                                        PRIMARY KEY (app_data_type_id, key)
);

--changeset siewer:add_finding_stats
CREATE TABLE code_repo_finding_stats (
                                         id SERIAL PRIMARY KEY,
                                         coderepo_id INTEGER NOT NULL,
                                         date_inserted TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                                         sast_critical INTEGER NOT NULL,
                                         sast_high INTEGER NOT NULL,
                                         sast_medium INTEGER NOT NULL,
                                         sast_rest INTEGER NOT NULL,
                                         sca_critical INTEGER NOT NULL,
                                         sca_high INTEGER NOT NULL,
                                         sca_medium INTEGER NOT NULL,
                                         sca_rest INTEGER NOT NULL,
                                         iac_critical INTEGER NOT NULL,
                                         iac_high INTEGER NOT NULL,
                                         iac_medium INTEGER NOT NULL,
                                         iac_rest INTEGER NOT NULL,
                                         secrets_critical INTEGER NOT NULL,
                                         secrets_high INTEGER NOT NULL,
                                         secrets_medium INTEGER NOT NULL,
                                         secrets_rest INTEGER NOT NULL,
                                         opened_findings INTEGER NOT NULL,
                                         removed_findings INTEGER NOT NULL,
                                         reviewed_findings INTEGER NOT NULL,
                                         average_fix_time INTEGER NOT NULL,
                                         FOREIGN KEY (coderepo_id) REFERENCES coderepo(id)
);
--changeset siewer:settings
DROP TABLE IF EXISTS settings;
CREATE TABLE settings (
                          id SERIAL PRIMARY KEY,
                          auth_type_user_pass BOOLEAN NOT NULL DEFAULT FALSE,
                          auth_type_oauth BOOLEAN NOT NULL DEFAULT FALSE,
                          oauth_app_name VARCHAR(255),
                          oauth_secret VARCHAR(255),
                          oauth_issuer_url VARCHAR(255),
                          sca_mode_embeded BOOLEAN NOT NULL DEFAULT FALSE,
                          sca_mode_external BOOLEAN NOT NULL DEFAULT FALSE,
                          sca_api_url VARCHAR(255),
                          sca_api_key VARCHAR(255),
                          smtp_hostname VARCHAR(255),
                          smtp_port INT,
                          smtp_username VARCHAR(255),
                          smtp_password VARCHAR(255),
                          smtp_tls BOOLEAN NOT NULL DEFAULT FALSE,
                          smtp_starttls BOOLEAN NOT NULL DEFAULT FALSE,
                          enable_smtp BOOLEAN NOT NULL DEFAULT FALSE
);
INSERT INTO settings (auth_type_user_pass, auth_type_oauth, sca_mode_embeded, sca_mode_external, smtp_tls, smtp_starttls, enable_smtp)
VALUES (FALSE, FALSE, true, FALSE, FALSE, FALSE, FALSE);
--changeset siewer:fix-settings
update settings set smtp_port=0;
--changeset siewer:add_sca_to_coderepo
alter table coderepo add column sca_uuid text;
--changeset siewer:link_vuln_component
alter table vulnerability add column severity VARCHAR(20);
--changeset siewer:change_component_version
alter table component alter column version TYPE VARCHAR(100);
--changeset siewer:create_scan_info
CREATE TABLE scan_info (
                           id SERIAL PRIMARY KEY,
                           coderepo_id BIGINT NOT NULL,
                           coderepo_branch_id BIGINT NOT NULL,
                           commit_id VARCHAR(40) NOT NULL,
                           inserted_date TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                           sca_scan_status VARCHAR(20) NOT NULL,
                           sast_scan_status VARCHAR(20) NOT NULL,
                           iac_scan_status VARCHAR(20) NOT NULL,
                           secrets_scan_status VARCHAR(20) NOT NULL,
                           sca_high INT NOT NULL,
                           sca_critical INT NOT NULL,
                           sast_high INT NOT NULL,
                           sast_critical INT NOT NULL,
                           iac_high INT NOT NULL,
                           iac_critical INT NOT NULL,
                           secrets_high INT NOT NULL,
                           secrets_critical INT NOT NULL,
                           CONSTRAINT fk_coderepo FOREIGN KEY (coderepo_id) REFERENCES coderepo(id),
                           CONSTRAINT fk_coderepo_branch FOREIGN KEY (coderepo_branch_id) REFERENCES coderepo_branch(id)
);
--changeset siewer:fixes
ALTER TABLE vulnerability ALTER COLUMN name TYPE VARCHAR(200);
alter table coderepo_branch alter column name TYPE VARCHAR(200);

--changeset siewer:constraints
alter table coderepo drop constraint if exists coderepo_name_check;

--changeset siewer:if_not_exists
ALTER TABLE coderepo ADD COLUMN IF NOT EXISTS type text;

--changeset siewer:change_type
ALTER TABLE finding ALTER COLUMN location TYPE TEXT;

--changeset siewer:threat-intel
ALTER TABLE vulnerability
    ADD COLUMN epss DECIMAL(15,10),
    ADD COLUMN epss_percentile DECIMAL(15,10),
    ADD COLUMN vector VARCHAR(255),
    ADD COLUMN updated_date TIMESTAMP;

--changeset siewer:threat-intel2
ALTER TABLE vulnerability ADD COLUMN IF NOT EXISTS exploit_exists BOOLEAN;
update vulnerability set exploit_exists=false;

--changeset siewer:supress-rule
CREATE TABLE suppress_rule (
                               id SERIAL PRIMARY KEY,
                               owner_id BIGINT NOT NULL,
                               scope VARCHAR(10) NOT NULL CHECK (scope IN ('GLOBAL', 'TEAM', 'PROJECT')),
                               vulnerability_id BIGINT NOT NULL,
                               team_id BIGINT,
                               coderepo_id BIGINT,
                               created_date TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
                               FOREIGN KEY (owner_id) REFERENCES users(ID),
                               FOREIGN KEY (vulnerability_id) REFERENCES vulnerability(ID),
                               FOREIGN KEY (team_id) REFERENCES team(ID),
                               FOREIGN KEY (coderepo_id) REFERENCES coderepo(ID)
);

CREATE INDEX idx_suppress_rule_owner ON suppress_rule(owner_id);
CREATE INDEX idx_suppress_rule_vulnerability ON suppress_rule(vulnerability_id);
CREATE INDEX idx_suppress_rule_team ON suppress_rule(team_id);
CREATE INDEX idx_suppress_rule_coderepo ON suppress_rule(coderepo_id);

--changeset siewer:item-view
CREATE VIEW combined_items_view AS
SELECT
    c.id AS coderepo_id,
    v.name AS name,
    CASE
        WHEN
            (v.epss > 0.5)
                OR (v.epss > 0.2 AND v.epss < 0.5 AND COUNT(CASE WHEN adtcg.category_group = 'PII' THEN 1 END) > 0)
                OR (v.epss > 0.1 AND v.exploit_exists = TRUE)
                OR (MAX(CASE WHEN f.source IN ('IAC', 'SAST', 'SECRETS') AND f.severity = 'CRITICAL' THEN 1 ELSE 0 END) = 1)
            THEN 'urgent'
        WHEN
            ((v.epss > 0.1 AND v.epss < 0.5) AND COUNT(CASE WHEN adtcg.category_group = 'PII' THEN 1 END) = 0 AND v.exploit_exists = FALSE)
                OR (v.epss < 0.1 AND v.exploit_exists = TRUE)
                OR (MAX(CASE WHEN f.source IN ('IAC', 'SAST', 'SECRETS') AND f.severity = 'HIGH' THEN 1 ELSE 0 END) = 1)
            THEN 'notable'
        ELSE NULL
        END AS urgency,
    COUNT(DISTINCT c.id) AS count,
    v.epss AS epss,
    CASE WHEN COUNT(CASE WHEN adtcg.category_group = 'PII' THEN 1 END) > 0 THEN TRUE ELSE FALSE END AS pii,
    v.exploit_exists AS exploitAvailable,
    ARRAY_AGG(DISTINCT c.name) AS projectNames,
    ARRAY_AGG(DISTINCT c.id) AS projectIds
FROM finding f
         JOIN vulnerability v ON f.vulnerability_id = v.id
         JOIN coderepo c ON f.coderepo_id = c.id
         LEFT JOIN app_data_type adt ON adt.coderepo_id = c.id
         LEFT JOIN app_data_type_category_groups adtcg ON adtcg.app_data_type_id = adt.id
WHERE f.status IN ('NEW', 'EXISTING')
GROUP BY c.id, v.name, v.epss, v.exploit_exists
HAVING
    (v.epss > 0.5)
    OR (v.epss > 0.2 AND v.epss < 0.5 AND COUNT(CASE WHEN adtcg.category_group = 'PII' THEN 1 END) > 0)
    OR (v.epss > 0.1 AND v.exploit_exists = TRUE)
    OR ((v.epss > 0.1 AND v.epss < 0.5) AND COUNT(CASE WHEN adtcg.category_group = 'PII' THEN 1 END) = 0 AND v.exploit_exists = FALSE)
    OR (v.epss < 0.1 AND v.exploit_exists = TRUE)
    OR (MAX(CASE WHEN f.source IN ('IAC', 'SAST', 'SECRETS') AND f.severity = 'CRITICAL' THEN 1 ELSE 0 END) = 1)
    OR (MAX(CASE WHEN f.source IN ('IAC', 'SAST', 'SECRETS') AND f.severity = 'HIGH' THEN 1 ELSE 0 END) = 1);

--changeset siewer:change_location
ALTER TABLE finding ALTER COLUMN location TYPE VARCHAR(600);

--changeset siewer:indexes-no
CREATE INDEX idx_coderepofindingstats_dateinserted ON code_repo_finding_stats (date_inserted);
CREATE INDEX idx_coderepofindingstats_coderepoid ON code_repo_finding_stats (coderepo_id);

--changeset siewer:change-view
drop view combined_items_view;
CREATE VIEW combined_items_view AS
SELECT
    c.id AS coderepo_id,
    v.name AS name,
    CASE
        WHEN
            v.epss > 0.5
                OR (v.epss BETWEEN 0.2 AND 0.5 AND pii_flag = TRUE)
                OR (v.epss > 0.1 AND v.exploit_exists = TRUE)
                OR has_critical = TRUE
            THEN 'urgent'
        WHEN
            ((v.epss BETWEEN 0.1 AND 0.5) AND pii_flag = FALSE AND v.exploit_exists = FALSE)
                OR (v.epss < 0.1 AND v.exploit_exists = TRUE)
                OR has_high = TRUE
            THEN 'notable'
        ELSE NULL
        END AS urgency,
    COUNT(*) AS count,
    v.epss AS epss,
    pii_flag AS pii,
    v.exploit_exists AS exploitAvailable,
    ARRAY_AGG(DISTINCT c.name) AS projectNames,
    ARRAY_AGG(DISTINCT c.id) AS projectIds
FROM (
         SELECT
             f.coderepo_id,
             f.vulnerability_id,
             MAX(CASE WHEN f.source IN ('IAC', 'SAST', 'SECRETS') AND f.severity = 'CRITICAL' THEN 1 ELSE 0 END) = 1 AS has_critical,
             MAX(CASE WHEN f.source IN ('IAC', 'SAST', 'SECRETS') AND f.severity = 'HIGH' THEN 1 ELSE 0 END) = 1 AS has_high
         FROM finding f
         WHERE f.status IN ('NEW', 'EXISTING')
         GROUP BY f.coderepo_id, f.vulnerability_id
     ) AS sub_f
         JOIN vulnerability v ON sub_f.vulnerability_id = v.id
         JOIN coderepo c ON sub_f.coderepo_id = c.id
         LEFT JOIN LATERAL (
    SELECT EXISTS (
        SELECT 1
        FROM app_data_type adt
                 JOIN app_data_type_category_groups adtcg ON adtcg.app_data_type_id = adt.id
        WHERE adt.coderepo_id = c.id AND adtcg.category_group = 'PII'
    ) AS pii_flag
    ) AS pii_sub ON TRUE
WHERE
    v.epss > 0.1
   OR v.exploit_exists = TRUE
   OR sub_f.has_critical = TRUE
   OR sub_f.has_high = TRUE
GROUP BY
    c.id,
    v.name,
    v.epss,
    v.exploit_exists,
    pii_sub.pii_flag,
    sub_f.has_critical,
    sub_f.has_high
HAVING
    CASE
        WHEN
            v.epss > 0.5
                OR (v.epss BETWEEN 0.2 AND 0.5 AND pii_sub.pii_flag = TRUE)
                OR (v.epss > 0.1 AND v.exploit_exists = TRUE)
                OR sub_f.has_critical = TRUE
            THEN 'urgent'
        WHEN
            ((v.epss BETWEEN 0.1 AND 0.5) AND pii_sub.pii_flag = FALSE AND v.exploit_exists = FALSE)
                OR (v.epss < 0.1 AND v.exploit_exists = TRUE)
                OR sub_f.has_high = TRUE
            THEN 'notable'
        ELSE NULL
        END IS NOT NULL;

--changeset siewer:ddl_remove
CREATE TABLE IF NOT EXISTS public.coderepo_languages (
    coderepo_id     BIGINT                 NOT NULL,
    percent_of_code INTEGER,
    language        VARCHAR(255)           NOT NULL,
    CONSTRAINT coderepo_languages_pkey PRIMARY KEY (coderepo_id, language),
    CONSTRAINT fkssqutspukimdtipic5ne8in6q FOREIGN KEY (coderepo_id)
    REFERENCES public.coderepo(id)
    );

--changeset siewer:change-view-redo
DROP VIEW IF EXISTS combined_items_view;
CREATE VIEW combined_items_view AS
SELECT
    c.id AS coderepo_id,
    v.name AS name,
    CASE
        WHEN
            v.epss > 0.5
                OR (v.epss BETWEEN 0.2 AND 0.5 AND pii_flag = TRUE)
                OR (v.epss > 0.1 AND v.exploit_exists = TRUE)
                OR has_critical = TRUE
            THEN 'urgent'
        WHEN
            ((v.epss BETWEEN 0.1 AND 0.5) AND pii_flag = FALSE AND v.exploit_exists = FALSE)
                OR (v.epss < 0.1 AND v.exploit_exists = TRUE)
                OR has_high = TRUE
            THEN 'notable'
        ELSE NULL
        END AS urgency,
    COUNT(*) AS count,
    v.epss AS epss,
    pii_flag AS pii,
    v.exploit_exists AS exploitAvailable,
    ARRAY_AGG(DISTINCT c.name) AS projectNames,
    ARRAY_AGG(DISTINCT c.id) AS projectIds
FROM (
         SELECT
             f.coderepo_id,
             f.vulnerability_id,
             MAX(CASE WHEN f.source IN ('IAC', 'SAST', 'SECRETS') AND f.severity = 'CRITICAL' THEN 1 ELSE 0 END) = 1 AS has_critical,
             MAX(CASE WHEN f.source IN ('IAC', 'SAST', 'SECRETS') AND f.severity = 'HIGH' THEN 1 ELSE 0 END) = 1 AS has_high
         FROM finding f
         WHERE f.status IN ('NEW', 'EXISTING')
         GROUP BY f.coderepo_id, f.vulnerability_id
     ) AS sub_f
JOIN vulnerability v ON sub_f.vulnerability_id = v.id
JOIN coderepo c ON sub_f.coderepo_id = c.id
LEFT JOIN LATERAL (
    SELECT EXISTS (
        SELECT 1
        FROM app_data_type adt
        JOIN app_data_type_category_groups adtcg ON adtcg.app_data_type_id = adt.id
        WHERE adt.coderepo_id = c.id
          AND adtcg.category_group = 'PII'
    ) AS pii_flag
) AS pii_sub ON TRUE
WHERE
    v.epss > 0.1
    OR v.exploit_exists = TRUE
    OR sub_f.has_critical = TRUE
    OR sub_f.has_high = TRUE
GROUP BY
    c.id,
    v.name,
    v.epss,
    v.exploit_exists,
    pii_sub.pii_flag,
    sub_f.has_critical,
    sub_f.has_high
HAVING
    CASE
        WHEN
            v.epss > 0.5
                OR (v.epss BETWEEN 0.2 AND 0.5 AND pii_sub.pii_flag = TRUE)
                OR (v.epss > 0.1 AND v.exploit_exists = TRUE)
                OR sub_f.has_critical = TRUE
            THEN 'urgent'
        WHEN
            ((v.epss BETWEEN 0.1 AND 0.5) AND pii_sub.pii_flag = FALSE AND v.exploit_exists = FALSE)
                OR (v.epss < 0.1 AND v.exploit_exists = TRUE)
                OR sub_f.has_high = TRUE
            THEN 'notable'
        ELSE NULL
END IS NOT NULL;

-- changeset siewer:add-comment
CREATE TABLE comment (
                         id BIGSERIAL PRIMARY KEY,
                         message TEXT NOT NULL,
                         finding_id BIGINT NOT NULL,
                         user_id BIGINT NOT NULL,
                         created_date TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                         updated_date TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                         FOREIGN KEY (finding_id) REFERENCES finding(id),
                         FOREIGN KEY (user_id) REFERENCES users(id)
);

-- Index for faster lookups
CREATE INDEX idx_comment_finding ON comment(finding_id);
CREATE INDEX idx_comment_user ON comment(user_id);

--changeset siewer:wiz
ALTER TABLE settings
    ADD COLUMN enable_wiz BOOLEAN NOT NULL DEFAULT FALSE,
ADD COLUMN wiz_secret VARCHAR(255),
ADD COLUMN wiz_client_id VARCHAR(255);

--changeset siewer:cloud-subscription
-- SQL to create the cloud_subscription table
CREATE TABLE cloud_subscription (
                                    id SERIAL PRIMARY KEY,
                                    name VARCHAR(255) NOT NULL,
                                    team_id BIGINT NOT NULL,
                                    CONSTRAINT fk_team FOREIGN KEY (team_id) REFERENCES team(id),
                                    CONSTRAINT uk_name_team UNIQUE (name, team_id)
);

--changeset majaberej:add_cloud_subscription_to_finding
ALTER TABLE finding
    ADD COLUMN cloud_subscription_id BIGINT NULL,
    ADD CONSTRAINT fk_cloud_subscription FOREIGN KEY (cloud_subscription_id) REFERENCES cloud_subscription(id);

--changeset majaberej:coderepo_coderepo_branch_null
ALTER TABLE finding
    ALTER COLUMN coderepo_branch_id DROP NOT NULL,
    ALTER COLUMN coderepo_id DROP NOT NULL;

--changeset majaberej:add_external_project_name_to_cloud_subscription
ALTER TABLE cloud_subscription
    ADD COLUMN external_project_name VARCHAR(255) NULL;

--changeset majaberej:add_scan_status_to_cloud_subscription
ALTER TABLE cloud_subscription
    ADD COLUMN scan_status VARCHAR(20) NOT NULL DEFAULT 'NOT_PERFORMED';

--changeset majaberej:add_cloud_scan_info_table
CREATE TABLE cloud_scan_info (
                           id BIGSERIAL PRIMARY KEY,
                           cloud_subscription_id BIGINT NOT NULL,
                           inserted_date TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                           scan_status VARCHAR(20) NOT NULL DEFAULT 'NOT_PERFORMED',
                           high_findings INT NOT NULL DEFAULT 0,
                           critical_findings INT NOT NULL DEFAULT 0,
                           CONSTRAINT fk_scan_info_cloud_subscription FOREIGN KEY (cloud_subscription_id) REFERENCES cloud_subscription(id)
);

--changeset majaberej:add_cloud_finding_stats
CREATE TABLE cloud_subscription_finding_stats (
                                         id SERIAL PRIMARY KEY,
                                         cloud_subscription_id INTEGER NOT NULL,
                                         date_inserted TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                                         critical_findings INTEGER NOT NULL,
                                         high_findings INTEGER NOT NULL,
                                         opened_findings INTEGER NOT NULL,
                                         removed_findings INTEGER NOT NULL,
                                         average_fix_time INTEGER NOT NULL,
                                         FOREIGN KEY (cloud_subscription_id) REFERENCES coderepo(id)
);

--changeset majaberej:update_cloud_finding_stats_fk
ALTER TABLE cloud_subscription_finding_stats
DROP CONSTRAINT cloud_subscription_finding_stats_cloud_subscription_id_fkey;

ALTER TABLE cloud_subscription_finding_stats
    ADD CONSTRAINT cloud_subscription_finding_stats_cloud_subscription_id_fkey
        FOREIGN KEY (cloud_subscription_id) REFERENCES cloud_subscription(id);

--changeset siewer:add_suppress_rule_path
ALTER TABLE suppress_rule ADD COLUMN path_regex VARCHAR(255);

--changeset siewer:add_saas_support
-- Create organization entity
CREATE TABLE organization (
                              id SERIAL PRIMARY KEY,
                              name TEXT NOT NULL,
                              created_date TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                              plan_type VARCHAR(20) NOT NULL CHECK (plan_type IN ('FREE', 'SMALL_COMPANY', 'ENTERPRISE')),
                              active BOOLEAN NOT NULL DEFAULT TRUE
);

-- Create organization_user join table
CREATE TABLE users_organizations (
                                     user_info_id INT REFERENCES users(id),
                                     organization_id INT REFERENCES organization(id),
                                     PRIMARY KEY (user_info_id, organization_id)
);

-- Modify team table to add optional organization reference
ALTER TABLE team ADD COLUMN organization_id INT REFERENCES organization(id);

-- Create table for plan limitations
CREATE TABLE plan_limits (
                             id SERIAL PRIMARY KEY,
                             plan_type VARCHAR(20) NOT NULL UNIQUE,
                             max_teams INT NOT NULL,
                             max_repos_per_team INT NOT NULL,
                             max_users_per_team INT NOT NULL
);

-- Insert plan limits
INSERT INTO plan_limits (plan_type, max_teams, max_repos_per_team, max_users_per_team)
VALUES
    ('FREE', 1, 5, 10),
    ('SMALL_COMPANY', 5, 10, 20),
    ('ENTERPRISE', 999999, 999999, 999999);

-- Application configuration for run mode
CREATE TABLE app_config (
                            id SERIAL PRIMARY KEY,
                            config_key VARCHAR(100) NOT NULL UNIQUE,
                            config_value VARCHAR(100) NOT NULL
);

-- Set default run mode to STANDALONE
INSERT INTO app_config (config_key, config_value)
VALUES ('RUN_MODE', 'STANDALONE');

-- changeset majaberej:add_repository_allowlist
CREATE TABLE repository_allowlist (
                                      id SERIAL PRIMARY KEY,
                                      repository_domain VARCHAR(255) NOT NULL UNIQUE,
                                      description VARCHAR(255),
                                      created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                                      updated_at TIMESTAMP
);

-- changeset majaberej:update_code_repo_finding_stats
ALTER TABLE code_repo_finding_stats
    ADD COLUMN gitlab_critical INT NOT NULL DEFAULT 0,
    ADD COLUMN gitlab_high INT NOT NULL DEFAULT 0,
    ADD COLUMN gitlab_medium INT NOT NULL DEFAULT 0,
    ADD COLUMN gitlab_rest INT NOT NULL DEFAULT 0;

-- changeset majaberej:update_scan_info
ALTER TABLE scan_info
    ADD COLUMN gitlab_scan_status VARCHAR(20) NOT NULL DEFAULT 'NOT_PERFORMED',
    ADD COLUMN gitlab_critical INT NOT NULL DEFAULT 0,
    ADD COLUMN gitlab_high INT NOT NULL DEFAULT 0;

-- changeset majaberej:update_coderepo
ALTER TABLE coderepo
    ADD COLUMN gitlab_scan VARCHAR(20) NOT NULL DEFAULT 'NOT_PERFORMED';

-- changeset siewer:update_coderepo_dast
ALTER TABLE coderepo
    ADD COLUMN dast_scan VARCHAR(20) NOT NULL DEFAULT 'NOT_PERFORMED';

-- changeset siewer:update_scan_info_dast
ALTER TABLE scan_info
    ADD COLUMN dast_scan_status VARCHAR(20) NOT NULL DEFAULT 'NOT_PERFORMED',
    ADD COLUMN dast_critical INT NOT NULL DEFAULT 0,
    ADD COLUMN dast_high INT NOT NULL DEFAULT 0;

-- changeset siewrgrz:update_dast_finding_stats
ALTER TABLE code_repo_finding_stats
    ADD COLUMN dast_critical INT NOT NULL DEFAULT 0,
    ADD COLUMN dast_high INT NOT NULL DEFAULT 0,
    ADD COLUMN dast_medium INT NOT NULL DEFAULT 0,
    ADD COLUMN dast_rest INT NOT NULL DEFAULT 0;

--changeset siewrgrz:add_git_integration
create table repository_providers (
    id SERIAL PRIMARY KEY,
    provider_type text not null,
    api_url text not null,
    encrypted_access_token text not null,
    default_team_id int references team(id)
);

--changeset siewrgrz:modify_repo_providers
alter table repository_providers add column last_sync_date timestamp;
alter table repository_providers add column synced_repo_count int;

--changeset bondtom:create_constraint_table
create table constraint_table (
    id              bigserial primary key,
    text            text not null,
    vulnerability_id bigint not null references vulnerability(id)
);

create index idx_constraint_table_vulnerability_id on constraint_table(vulnerability_id);

--changeset bondtom:add
alter table settings add column gemini_api_key VARCHAR(255);

--changeset siewer:comment
alter table suppress_rule add column if not exists comment text;

--changeset siewer:add_jira_configuration
CREATE TABLE jira_configuration (
    id BIGSERIAL PRIMARY KEY,
    team_id BIGINT NOT NULL REFERENCES team(id) UNIQUE,
    jira_url TEXT NOT NULL,
    jira_token TEXT NOT NULL,
    jira_project_key VARCHAR(50) NOT NULL,
    jira_issue_type VARCHAR(50) NOT NULL DEFAULT 'Bug',
    jira_username TEXT,
    auto_create_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    auto_severity_threshold VARCHAR(20) DEFAULT 'HIGH',
    created_date TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_date TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_jira_configuration_team_id ON jira_configuration(team_id);

--changeset siewer:add_jira_ticket_key_to_finding
ALTER TABLE finding ADD COLUMN jira_ticket_key VARCHAR(50);

--changeset siewer:add_jira_auth_type
ALTER TABLE jira_configuration ADD COLUMN auth_type VARCHAR(20) NOT NULL DEFAULT 'BASIC';

--changeset siewer:add_jira_labels_epic_subtask
ALTER TABLE jira_configuration ADD COLUMN jira_labels TEXT;
ALTER TABLE jira_configuration ADD COLUMN jira_epic_key VARCHAR(50);
ALTER TABLE jira_configuration ADD COLUMN subtask_enabled BOOLEAN NOT NULL DEFAULT FALSE;

--changeset siewer:coderepo-branch-remote-flag
ALTER TABLE coderepo_branch
    ADD COLUMN IF NOT EXISTS exists_on_remote BOOLEAN NOT NULL DEFAULT TRUE;

--changeset siewer:suppress-expiration
ALTER TABLE finding ADD COLUMN IF NOT EXISTS suppressed_until DATE;
ALTER TABLE suppress_rule ADD COLUMN IF NOT EXISTS expiration_date DATE;
ALTER TABLE suppress_rule ADD COLUMN IF NOT EXISTS active BOOLEAN NOT NULL DEFAULT TRUE;
--changeset siewer:sla-configuration
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sla_critical_days INTEGER DEFAULT 14;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sla_high_days INTEGER DEFAULT 30;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sla_medium_days INTEGER;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sla_low_days INTEGER;
UPDATE settings SET sla_critical_days = 14 WHERE sla_critical_days IS NULL;
UPDATE settings SET sla_high_days = 30 WHERE sla_high_days IS NULL;

--changeset majaberej:add-ai-verification-to-finding
ALTER TABLE finding ADD COLUMN ai_verification_grade VARCHAR(20) DEFAULT 'NOT_VERIFIED' NOT NULL;
ALTER TABLE finding ADD COLUMN ai_verification_confidence DOUBLE PRECISION;
ALTER TABLE finding ADD COLUMN ai_verification_reasoning TEXT;

--changeset majaberej:add-ai-verification-recommendation-to-finding
ALTER TABLE finding ADD COLUMN IF NOT EXISTS ai_verification_recommendation TEXT;

--changeset majaberej:settings-llm-per-source
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sast_llm_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sast_llm_api_url VARCHAR(500);
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sast_llm_api_key VARCHAR(500);
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sast_llm_model VARCHAR(200);

ALTER TABLE settings ADD COLUMN IF NOT EXISTS sca_llm_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sca_llm_api_url VARCHAR(500);
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sca_llm_api_key VARCHAR(500);
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sca_llm_model VARCHAR(200);

ALTER TABLE settings ADD COLUMN IF NOT EXISTS iac_llm_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS iac_llm_api_url VARCHAR(500);
ALTER TABLE settings ADD COLUMN IF NOT EXISTS iac_llm_api_key VARCHAR(500);
ALTER TABLE settings ADD COLUMN IF NOT EXISTS iac_llm_model VARCHAR(200);

ALTER TABLE settings ADD COLUMN IF NOT EXISTS secrets_llm_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS secrets_llm_api_url VARCHAR(500);
ALTER TABLE settings ADD COLUMN IF NOT EXISTS secrets_llm_api_key VARCHAR(500);
ALTER TABLE settings ADD COLUMN IF NOT EXISTS secrets_llm_model VARCHAR(200);

ALTER TABLE settings ADD COLUMN IF NOT EXISTS dast_llm_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS dast_llm_api_url VARCHAR(500);
ALTER TABLE settings ADD COLUMN IF NOT EXISTS dast_llm_api_key VARCHAR(500);
ALTER TABLE settings ADD COLUMN IF NOT EXISTS dast_llm_model VARCHAR(200);

--changeset majaberej:settings-llm-context-and-concurrency
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sast_llm_context_window INTEGER NOT NULL DEFAULT 16384;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sast_llm_scan_concurrency INTEGER NOT NULL DEFAULT 2;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sca_llm_context_window INTEGER NOT NULL DEFAULT 8192;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sca_llm_scan_concurrency INTEGER NOT NULL DEFAULT 2;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS iac_llm_context_window INTEGER NOT NULL DEFAULT 8192;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS iac_llm_scan_concurrency INTEGER NOT NULL DEFAULT 2;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS secrets_llm_context_window INTEGER NOT NULL DEFAULT 8192;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS secrets_llm_scan_concurrency INTEGER NOT NULL DEFAULT 2;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS dast_llm_context_window INTEGER NOT NULL DEFAULT 8192;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS dast_llm_scan_concurrency INTEGER NOT NULL DEFAULT 2;

--changeset majaberej:settings-llm-severities
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sast_llm_severities VARCHAR(100) NOT NULL DEFAULT 'CRITICAL,HIGH';
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sca_llm_severities VARCHAR(100) NOT NULL DEFAULT 'CRITICAL,HIGH';
ALTER TABLE settings ADD COLUMN IF NOT EXISTS iac_llm_severities VARCHAR(100) NOT NULL DEFAULT 'CRITICAL,HIGH';
ALTER TABLE settings ADD COLUMN IF NOT EXISTS secrets_llm_severities VARCHAR(100) NOT NULL DEFAULT 'CRITICAL,HIGH';
ALTER TABLE settings ADD COLUMN IF NOT EXISTS dast_llm_severities VARCHAR(100) NOT NULL DEFAULT 'CRITICAL,HIGH';

--changeset majaberej:settings-llm-reasoning-controls
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sast_llm_reasoning_effort VARCHAR(20) DEFAULT 'medium';
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sast_llm_disable_thinking BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sca_llm_reasoning_effort VARCHAR(20) DEFAULT 'medium';
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sca_llm_disable_thinking BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS iac_llm_reasoning_effort VARCHAR(20) DEFAULT 'medium';
ALTER TABLE settings ADD COLUMN IF NOT EXISTS iac_llm_disable_thinking BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS secrets_llm_reasoning_effort VARCHAR(20) DEFAULT 'medium';
ALTER TABLE settings ADD COLUMN IF NOT EXISTS secrets_llm_disable_thinking BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS dast_llm_reasoning_effort VARCHAR(20) DEFAULT 'medium';
ALTER TABLE settings ADD COLUMN IF NOT EXISTS dast_llm_disable_thinking BOOLEAN NOT NULL DEFAULT TRUE;

--changeset majaberej:comment-user-optional
ALTER TABLE comment ALTER COLUMN user_id DROP NOT NULL;

--changeset majaberej:settings-llm-batch-timeout
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sast_llm_batch_timeout_minutes INTEGER NOT NULL DEFAULT 30;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS sca_llm_batch_timeout_minutes INTEGER NOT NULL DEFAULT 30;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS iac_llm_batch_timeout_minutes INTEGER NOT NULL DEFAULT 30;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS secrets_llm_batch_timeout_minutes INTEGER NOT NULL DEFAULT 30;
ALTER TABLE settings ADD COLUMN IF NOT EXISTS dast_llm_batch_timeout_minutes INTEGER NOT NULL DEFAULT 30;
--changeset siewer:finding-fingerprint
ALTER TABLE finding ADD COLUMN IF NOT EXISTS fingerprint VARCHAR(64);

--changeset siewer:finding-lifecycle
-- When a finding was fixed (disappeared from the scans), suppressed and last reported, and how often it came back.
ALTER TABLE finding ADD COLUMN IF NOT EXISTS resolved_at TIMESTAMP;
ALTER TABLE finding ADD COLUMN IF NOT EXISTS suppressed_at TIMESTAMP;
ALTER TABLE finding ADD COLUMN IF NOT EXISTS last_seen_at TIMESTAMP;
ALTER TABLE finding ADD COLUMN IF NOT EXISTS reopen_count INTEGER NOT NULL DEFAULT 0;
-- Before this change the last status change was only visible as updated_date, the best estimate of these dates.
UPDATE finding SET resolved_at = updated_date WHERE status = 'REMOVED' AND resolved_at IS NULL;
UPDATE finding SET suppressed_at = updated_date WHERE status = 'SUPRESSED' AND suppressed_at IS NULL;
UPDATE finding SET last_seen_at = updated_date WHERE status <> 'REMOVED' AND last_seen_at IS NULL;
CREATE INDEX IF NOT EXISTS idx_finding_coderepo_status ON finding (coderepo_id, status);
CREATE INDEX IF NOT EXISTS idx_finding_cloud_subscription_status ON finding (cloud_subscription_id, status);
CREATE INDEX IF NOT EXISTS idx_finding_inserted_date ON finding (inserted_date);
CREATE INDEX IF NOT EXISTS idx_finding_resolved_at ON finding (resolved_at);

--changeset siewer:finding-event
-- Every change of a finding's status, kept to measure what was fixed, suppressed and reopened over time.
CREATE TABLE finding_event (
    id BIGSERIAL PRIMARY KEY,
    finding_id BIGINT NOT NULL REFERENCES finding (id) ON DELETE CASCADE,
    coderepo_id BIGINT,
    coderepo_branch_id BIGINT,
    cloud_subscription_id BIGINT,
    source VARCHAR(20) NOT NULL,
    severity VARCHAR(20) NOT NULL,
    from_status VARCHAR(20) NOT NULL,
    to_status VARCHAR(20) NOT NULL,
    suppressed_reason VARCHAR(20),
    occurred_at TIMESTAMP NOT NULL
);
CREATE INDEX idx_finding_event_finding ON finding_event (finding_id);
CREATE INDEX idx_finding_event_occurred_at ON finding_event (occurred_at);
CREATE INDEX idx_finding_event_coderepo_occurred_at ON finding_event (coderepo_id, occurred_at);

--changeset siewer:sla-policy
-- Days within which a finding of a severity is to be fixed; a team row overrides the global one (team_id NULL).
CREATE TABLE sla_policy (
    id BIGSERIAL PRIMARY KEY,
    team_id BIGINT REFERENCES team (id) ON DELETE CASCADE,
    severity VARCHAR(20) NOT NULL,
    days INTEGER NOT NULL CHECK (days > 0),
    at_risk_days INTEGER NOT NULL CHECK (at_risk_days >= 0)
);
CREATE UNIQUE INDEX ux_sla_policy_team_severity ON sla_policy (COALESCE(team_id, 0), severity);
INSERT INTO sla_policy (team_id, severity, days, at_risk_days) VALUES (NULL, 'CRITICAL', 15, 3);
INSERT INTO sla_policy (team_id, severity, days, at_risk_days) VALUES (NULL, 'HIGH', 30, 6);
INSERT INTO sla_policy (team_id, severity, days, at_risk_days) VALUES (NULL, 'MEDIUM', 90, 18);
INSERT INTO sla_policy (team_id, severity, days, at_risk_days) VALUES (NULL, 'LOW', 180, 36);

--changeset siewer:finding-daily-snapshot
-- Open findings of each repository (default branch) and cloud subscription per day, source and severity.
CREATE TABLE finding_daily_snapshot (
    id BIGSERIAL PRIMARY KEY,
    snapshot_date DATE NOT NULL,
    coderepo_id BIGINT REFERENCES coderepo (id) ON DELETE CASCADE,
    cloud_subscription_id BIGINT REFERENCES cloud_subscription (id) ON DELETE CASCADE,
    source VARCHAR(20) NOT NULL,
    severity VARCHAR(20) NOT NULL,
    open_count INTEGER NOT NULL,
    exploitable_open INTEGER NOT NULL DEFAULT 0,
    breached_open INTEGER NOT NULL DEFAULT 0,
    age_0_7 INTEGER NOT NULL DEFAULT 0,
    age_8_30 INTEGER NOT NULL DEFAULT 0,
    age_31_90 INTEGER NOT NULL DEFAULT 0,
    age_91_180 INTEGER NOT NULL DEFAULT 0,
    age_over_180 INTEGER NOT NULL DEFAULT 0,
    -- Rebuilt from the older per-repository statistics: counts only, without ages, exploitability or SLA.
    backfilled BOOLEAN NOT NULL DEFAULT FALSE,
    CHECK ((coderepo_id IS NULL) <> (cloud_subscription_id IS NULL))
);
CREATE INDEX idx_finding_daily_snapshot_date ON finding_daily_snapshot (snapshot_date);
CREATE INDEX idx_finding_daily_snapshot_coderepo_date ON finding_daily_snapshot (coderepo_id, snapshot_date);
CREATE INDEX idx_finding_daily_snapshot_cloud_date ON finding_daily_snapshot (cloud_subscription_id, snapshot_date);
-- History from code_repo_finding_stats: the last snapshot of each repository and day, LOW standing for "rest".
INSERT INTO finding_daily_snapshot (snapshot_date, coderepo_id, source, severity, open_count, backfilled)
SELECT s.day, s.coderepo_id, c.source, c.severity, c.open_count, TRUE
FROM (SELECT DISTINCT ON (coderepo_id, CAST(date_inserted AS DATE)) *, CAST(date_inserted AS DATE) AS day
      FROM code_repo_finding_stats
      ORDER BY coderepo_id, CAST(date_inserted AS DATE), date_inserted DESC) s
CROSS JOIN LATERAL (VALUES
    ('SAST', 'CRITICAL', s.sast_critical), ('SAST', 'HIGH', s.sast_high), ('SAST', 'MEDIUM', s.sast_medium), ('SAST', 'LOW', s.sast_rest),
    ('SCA', 'CRITICAL', s.sca_critical), ('SCA', 'HIGH', s.sca_high), ('SCA', 'MEDIUM', s.sca_medium), ('SCA', 'LOW', s.sca_rest),
    ('IAC', 'CRITICAL', s.iac_critical), ('IAC', 'HIGH', s.iac_high), ('IAC', 'MEDIUM', s.iac_medium), ('IAC', 'LOW', s.iac_rest),
    ('SECRETS', 'CRITICAL', s.secrets_critical), ('SECRETS', 'HIGH', s.secrets_high), ('SECRETS', 'MEDIUM', s.secrets_medium), ('SECRETS', 'LOW', s.secrets_rest),
    ('GITLAB_SCANNER', 'CRITICAL', s.gitlab_critical), ('GITLAB_SCANNER', 'HIGH', s.gitlab_high), ('GITLAB_SCANNER', 'MEDIUM', s.gitlab_medium), ('GITLAB_SCANNER', 'LOW', s.gitlab_rest),
    ('DAST', 'CRITICAL', s.dast_critical), ('DAST', 'HIGH', s.dast_high), ('DAST', 'MEDIUM', s.dast_medium), ('DAST', 'LOW', s.dast_rest)
) AS c (source, severity, open_count)
WHERE c.open_count > 0;
-- History from cloud_subscription_finding_stats, which counted critical and high findings only.
INSERT INTO finding_daily_snapshot (snapshot_date, cloud_subscription_id, source, severity, open_count, backfilled)
SELECT s.day, s.cloud_subscription_id, 'CLOUD_SCANNER', c.severity, c.open_count, TRUE
FROM (SELECT DISTINCT ON (cloud_subscription_id, CAST(date_inserted AS DATE)) *, CAST(date_inserted AS DATE) AS day
      FROM cloud_subscription_finding_stats
      ORDER BY cloud_subscription_id, CAST(date_inserted AS DATE), date_inserted DESC) s
CROSS JOIN LATERAL (VALUES ('CRITICAL', s.critical_findings), ('HIGH', s.high_findings)) AS c (severity, open_count)
WHERE c.open_count > 0;

--changeset siewer:vulnerability-cwe
-- The CWE weaknesses a vulnerability is an instance of, as the scanners report them.
CREATE TABLE vulnerability_cwe (
    vulnerability_id BIGINT NOT NULL REFERENCES vulnerability (id) ON DELETE CASCADE,
    cwe_id INTEGER NOT NULL,
    PRIMARY KEY (vulnerability_id, cwe_id)
);
CREATE INDEX idx_vulnerability_cwe_cwe ON vulnerability_cwe (cwe_id);
-- OWASP Top 10 2021 category of each CWE it maps; the categories are named in the statistics code.
CREATE TABLE cwe_owasp (
    cwe_id INTEGER PRIMARY KEY,
    category VARCHAR(3) NOT NULL
);
INSERT INTO cwe_owasp (cwe_id, category) VALUES
(2, 'A05'),
(11, 'A05'),
(13, 'A05'),
(15, 'A05'),
(16, 'A05'),
(20, 'A03'),
(22, 'A01'),
(23, 'A01'),
(35, 'A01'),
(59, 'A01'),
(73, 'A04'),
(74, 'A03'),
(75, 'A03'),
(77, 'A03'),
(78, 'A03'),
(79, 'A03'),
(80, 'A03'),
(83, 'A03'),
(87, 'A03'),
(88, 'A03'),
(89, 'A03'),
(90, 'A03'),
(91, 'A03'),
(93, 'A03'),
(94, 'A03'),
(95, 'A03'),
(96, 'A03'),
(97, 'A03'),
(98, 'A03'),
(99, 'A03'),
(100, 'A03'),
(113, 'A03'),
(116, 'A03'),
(117, 'A09'),
(138, 'A03'),
(183, 'A04'),
(184, 'A03'),
(200, 'A01'),
(201, 'A01'),
(209, 'A04'),
(213, 'A04'),
(219, 'A01'),
(223, 'A09'),
(235, 'A04'),
(255, 'A07'),
(256, 'A04'),
(257, 'A04'),
(259, 'A07'),
(260, 'A05'),
(261, 'A02'),
(264, 'A01'),
(266, 'A04'),
(269, 'A04'),
(275, 'A01'),
(276, 'A01'),
(280, 'A04'),
(284, 'A01'),
(285, 'A01'),
(287, 'A07'),
(288, 'A07'),
(290, 'A07'),
(294, 'A07'),
(295, 'A07'),
(296, 'A02'),
(297, 'A07'),
(300, 'A07'),
(302, 'A07'),
(304, 'A07'),
(306, 'A07'),
(307, 'A07'),
(310, 'A02'),
(311, 'A04'),
(312, 'A04'),
(313, 'A04'),
(315, 'A05'),
(316, 'A04'),
(319, 'A02'),
(321, 'A02'),
(322, 'A02'),
(323, 'A02'),
(324, 'A02'),
(325, 'A02'),
(326, 'A02'),
(327, 'A02'),
(328, 'A02'),
(329, 'A02'),
(330, 'A02'),
(331, 'A02'),
(335, 'A02'),
(336, 'A02'),
(337, 'A02'),
(338, 'A02'),
(340, 'A02'),
(345, 'A08'),
(346, 'A07'),
(347, 'A02'),
(352, 'A01'),
(353, 'A08'),
(359, 'A01'),
(377, 'A01'),
(384, 'A07'),
(402, 'A01'),
(419, 'A04'),
(425, 'A01'),
(426, 'A08'),
(430, 'A04'),
(434, 'A04'),
(441, 'A01'),
(444, 'A04'),
(451, 'A04'),
(470, 'A03'),
(471, 'A03'),
(472, 'A04'),
(494, 'A08'),
(497, 'A01'),
(501, 'A04'),
(502, 'A08'),
(520, 'A05'),
(521, 'A07'),
(522, 'A04'),
(523, 'A02'),
(525, 'A04'),
(526, 'A05'),
(532, 'A09'),
(537, 'A05'),
(538, 'A01'),
(539, 'A04'),
(540, 'A01'),
(541, 'A05'),
(547, 'A05'),
(548, 'A01'),
(552, 'A01'),
(564, 'A03'),
(565, 'A08'),
(566, 'A01'),
(579, 'A04'),
(598, 'A04'),
(601, 'A01'),
(602, 'A04'),
(610, 'A03'),
(611, 'A05'),
(613, 'A07'),
(614, 'A05'),
(620, 'A07'),
(639, 'A01'),
(640, 'A07'),
(642, 'A04'),
(643, 'A03'),
(644, 'A03'),
(646, 'A04'),
(650, 'A04'),
(651, 'A01'),
(652, 'A03'),
(653, 'A04'),
(656, 'A04'),
(657, 'A04'),
(668, 'A01'),
(706, 'A01'),
(720, 'A02'),
(756, 'A05'),
(757, 'A02'),
(759, 'A02'),
(760, 'A02'),
(776, 'A05'),
(778, 'A09'),
(780, 'A02'),
(784, 'A08'),
(798, 'A07'),
(799, 'A04'),
(807, 'A04'),
(818, 'A02'),
(829, 'A08'),
(830, 'A08'),
(840, 'A04'),
(841, 'A04'),
(862, 'A01'),
(863, 'A01'),
(913, 'A01'),
(915, 'A08'),
(916, 'A02'),
(917, 'A03'),
(918, 'A10'),
(922, 'A01'),
(927, 'A04'),
(937, 'A06'),
(940, 'A07'),
(942, 'A05'),
(1004, 'A05'),
(1021, 'A04'),
(1032, 'A05'),
(1035, 'A06'),
(1104, 'A06'),
(1173, 'A04'),
(1174, 'A05'),
(1216, 'A07'),
(1275, 'A01');

--changeset siewer:asset-criticality
-- How much a repository or cloud subscription matters to the business; weighs its risk and may tighten its SLA.
ALTER TABLE coderepo ADD COLUMN IF NOT EXISTS criticality VARCHAR(10) NOT NULL DEFAULT 'NORMAL';
ALTER TABLE cloud_subscription ADD COLUMN IF NOT EXISTS criticality VARCHAR(10) NOT NULL DEFAULT 'NORMAL';
-- A global SLA row may hold for assets of one criticality only; a team's own SLA still comes first.
ALTER TABLE sla_policy ADD COLUMN IF NOT EXISTS criticality VARCHAR(10);
ALTER TABLE sla_policy ADD CONSTRAINT ck_sla_policy_team_or_criticality CHECK (team_id IS NULL OR criticality IS NULL);
DROP INDEX IF EXISTS ux_sla_policy_team_severity;
CREATE UNIQUE INDEX ux_sla_policy_scope_severity ON sla_policy (COALESCE(team_id, 0), COALESCE(criticality, ''), severity);
-- Looking up whether a finding of a feature branch reached the default branch.
CREATE INDEX IF NOT EXISTS idx_finding_coderepo_vulnerability ON finding (coderepo_id, vulnerability_id);

--changeset siewer:name-secrets-after-their-rule
-- Gitleaks gives no description for custom rules, and a secret's vulnerability was named by its description, so such
-- secrets shared one blank-named vulnerability. Scans now name them "Secret matched by rule <rule>"; the existing ones
-- move to the same vulnerabilities here, keeping their status, suppression, comments and tickets, so the next scan
-- recognises them instead of reporting them fixed and found again. The rule is read from the Gitleaks fingerprint the
-- explanation ends with ([commit:]file:rule:line), as FindingSql.SECRET_RULE does.
INSERT INTO vulnerability (name, inserted_date)
SELECT DISTINCT 'Secret matched by rule ' || left(substring(f.explanation from ':([^:[:space:]]+):[0-9]+[[:space:]]*$'), 150), now()
  FROM finding f
  JOIN vulnerability v ON v.id = f.vulnerability_id
 WHERE f.source = 'SECRETS' AND btrim(v.name) = ''
   AND substring(f.explanation from ':([^:[:space:]]+):[0-9]+[[:space:]]*$') IS NOT NULL
ON CONFLICT (name) DO NOTHING;
UPDATE finding f
   SET vulnerability_id = named.id
  FROM vulnerability v, vulnerability named
 WHERE v.id = f.vulnerability_id
   AND f.source = 'SECRETS' AND btrim(v.name) = ''
   AND named.name = 'Secret matched by rule ' || left(substring(f.explanation from ':([^:[:space:]]+):[0-9]+[[:space:]]*$'), 150);

--changeset siewer:github-advanced-security
-- Whether scans of GitHub repositories also import the repository's code scanning, secret scanning and Dependabot alerts.
ALTER TABLE settings ADD COLUMN IF NOT EXISTS enable_github_advanced_security BOOLEAN NOT NULL DEFAULT FALSE;

--changeset siewer:provider-sync-interval
-- How often a saved connection pulls new repositories. 0 means it is not synced on a schedule.
ALTER TABLE repository_providers ADD COLUMN IF NOT EXISTS sync_interval_hours INT NOT NULL DEFAULT 24;

--changeset siewer:secrets-llm-triage
-- The severity the scanner reported, kept while an AI assessment holds the finding at a lower one; null when they are the same.
ALTER TABLE finding ADD COLUMN IF NOT EXISTS original_severity VARCHAR(20);
-- What the AI assessment found the flagged value to be.
ALTER TABLE finding ADD COLUMN IF NOT EXISTS ai_classification VARCHAR(30);
-- The suppression in force was made by the AI assessment, not by a person.
ALTER TABLE finding ADD COLUMN IF NOT EXISTS suppressed_by_ai BOOLEAN NOT NULL DEFAULT FALSE;
-- A person re-activated a finding the AI had suppressed; the AI no longer suppresses it or lowers its severity.
ALTER TABLE finding ADD COLUMN IF NOT EXISTS ai_overridden_by_user BOOLEAN NOT NULL DEFAULT FALSE;
-- Suppressions the AI made so far are recognised by the comment it left, in either wording used.
UPDATE finding f
   SET suppressed_by_ai = TRUE
 WHERE f.status = 'SUPRESSED' AND f.suppressed_reason = 'FALSE_POSITIVE'
   AND EXISTS (SELECT 1 FROM comment c
                WHERE c.finding_id = f.id
                  AND c.message IN ('Assessed and suppressed by AI', 'Ocenione przez AI'));
-- Whether secret values go to the Secrets LLM unmasked; meant for a model hosted locally.
ALTER TABLE settings ADD COLUMN IF NOT EXISTS secrets_llm_send_raw_value BOOLEAN NOT NULL DEFAULT FALSE;

--changeset siewer:secret-value-fingerprint
-- Identifies a secret's value within its repository whatever file or rule it was found by. Filled by the next scan.
ALTER TABLE finding ADD COLUMN IF NOT EXISTS value_fingerprint VARCHAR(64);
