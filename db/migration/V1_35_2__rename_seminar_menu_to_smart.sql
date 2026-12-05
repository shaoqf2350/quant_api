-- Rename the seminar menu display name from the V1_35_1 value to the new display name.
-- New versioned migration only; do not edit the already-applied V1_35_1 or V1_27_1.
-- Keep menu_id, path, component, permissions and role grants unchanged.
UPDATE sys_menu
SET menu_name = '智能投研室',
    update_time = UTC_TIMESTAMP()
WHERE menu_id = 1761400000000002800
  AND menu_name IN ('云端投研室', '智能体研讨会');
