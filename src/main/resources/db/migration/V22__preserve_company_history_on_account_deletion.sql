-- Creator references are attribution, not ownership. Vehicle/workspace ownership stays unchanged.
-- Existing rows are untouched; only a later user deletion removes their creator reference.
ALTER TABLE damage_inspections ALTER COLUMN user_id DROP NOT NULL;
ALTER TABLE damage_inspections DROP CONSTRAINT fk_inspection_user;
ALTER TABLE damage_inspections ADD CONSTRAINT fk_inspection_user
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE SET NULL;

ALTER TABLE maintenance_records ALTER COLUMN created_by_user_id DROP NOT NULL;
ALTER TABLE maintenance_records DROP CONSTRAINT fko3vq8jhaakqmbvlhn7oo0x7y3;
ALTER TABLE maintenance_records ADD CONSTRAINT fko3vq8jhaakqmbvlhn7oo0x7y3
    FOREIGN KEY (created_by_user_id) REFERENCES users(id) ON DELETE SET NULL;

ALTER TABLE vehicle_reminders ALTER COLUMN created_by_user_id DROP NOT NULL;
ALTER TABLE vehicle_reminders DROP CONSTRAINT fkgmvvf9r7uytrd3i1dnx9h9wml;
ALTER TABLE vehicle_reminders ADD CONSTRAINT fkgmvvf9r7uytrd3i1dnx9h9wml
    FOREIGN KEY (created_by_user_id) REFERENCES users(id) ON DELETE SET NULL;

ALTER TABLE vehicle_mileage_records ALTER COLUMN recorded_by_user_id DROP NOT NULL;
ALTER TABLE vehicle_mileage_records DROP CONSTRAINT fklx3m4spa4ddqanx99t3lwfpnn;
ALTER TABLE vehicle_mileage_records ADD CONSTRAINT fklx3m4spa4ddqanx99t3lwfpnn
    FOREIGN KEY (recorded_by_user_id) REFERENCES users(id) ON DELETE SET NULL;
