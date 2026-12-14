ALTER TABLE class_sessions ADD COLUMN restricted BIGINT NOT NULL DEFAULT 0;
ALTER TABLE class_sessions ADD COLUMN notes TEXT NOT NULL DEFAULT '';
CREATE TABLE class_members (
 class_id BIGINT NOT NULL REFERENCES class_sessions(id) ON DELETE CASCADE,
 account_id BIGINT NOT NULL REFERENCES accounts(id),
 blocked BIGINT NOT NULL DEFAULT 0,
 PRIMARY KEY(class_id,account_id)
);
INSERT INTO class_members(class_id,account_id)
SELECT DISTINCT class_id,account_id FROM student_sessions ON CONFLICT DO NOTHING;
