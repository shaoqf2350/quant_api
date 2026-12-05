-- Rename the seminar menu only. Keep menu_id, path, component, permissions and role grants unchanged.
-- This migration is intentionally a new version; do not edit V1_27_1 after it has been applied.
UPDATE sys_menu
SET menu_name = '云端投研室',
    update_time = UTC_TIMESTAMP()
WHERE menu_id = 1761400000000002800
  AND menu_name = '智能体研讨会';
