-- §22.2 BOOTSTRAP ONLY; this is NOT the complete, release-approved ISO catalog.
-- Stable codes/scope: project design §4.3 lists CN, US, GB, DE, FR, CA, RU, JP
-- and §22.2 gives CN-GD. Standards: ISO 3166-1 alpha-2 / ISO 3166-2:CN
-- (https://www.iso.org/iso-3166-country-codes.html and
-- https://www.iso.org/obp/ui/#iso:code:3166:CN); display labels are local labels.
-- Source version: qpf-design-section22-bootstrap-v1.
-- SHA-256: 56fdc4e66492c81a8c2cf6670629e23e6094082651fda77817fd8e0cc4cce763
-- Canonical payload: the country_code|name_zh|name_en values in INSERT order,
-- then country_code|admin_region_code|display_name; UTF-8, LF after each row.
-- RELEASE GATE: obtain approval for the authoritative snapshot, territorial scope
-- and first-wave policy; import the approved data in a subsequent migration.
-- No approved seminar market/asset/action registrations are in the repository.
-- Intentionally insert NO capability rows: absence denies every capability, not
-- even a documented venue, market-data adapter or ready trading day grants it.
-- No outbound fetches and no updates to existing business data.

START TRANSACTION;
INSERT INTO quantpf_reference_country (pk_id, country_code, name_zh, name_en, source_version)
VALUES
    (1761400000000026001, 'CN', '中国', 'China', 'qpf-design-section22-bootstrap-v1'),
    (1761400000000026002, 'US', '美国', 'United States', 'qpf-design-section22-bootstrap-v1'),
    (1761400000000026003, 'GB', '英国', 'United Kingdom', 'qpf-design-section22-bootstrap-v1'),
    (1761400000000026004, 'DE', '德国', 'Germany', 'qpf-design-section22-bootstrap-v1'),
    (1761400000000026005, 'FR', '法国', 'France', 'qpf-design-section22-bootstrap-v1'),
    (1761400000000026006, 'CA', '加拿大', 'Canada', 'qpf-design-section22-bootstrap-v1'),
    (1761400000000026007, 'RU', '俄罗斯', 'Russian Federation', 'qpf-design-section22-bootstrap-v1'),
    (1761400000000026008, 'JP', '日本', 'Japan', 'qpf-design-section22-bootstrap-v1');

INSERT INTO quantpf_reference_province (pk_id, country_code, admin_region_code, display_name, source_version)
VALUES (1761400000000026101, 'CN', 'CN-GD', '广东省', 'qpf-design-section22-bootstrap-v1');
COMMIT;
