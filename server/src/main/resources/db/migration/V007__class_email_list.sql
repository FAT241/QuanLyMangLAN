CREATE TABLE class_email_members (
 class_id BIGINT NOT NULL REFERENCES class_sessions(id) ON DELETE CASCADE,
 email TEXT NOT NULL,
 PRIMARY KEY(class_id,email)
);
