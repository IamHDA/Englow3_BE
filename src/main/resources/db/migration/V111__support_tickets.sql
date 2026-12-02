CREATE TABLE support_tickets (
 id UUID PRIMARY KEY,
 reporter_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
 title VARCHAR(200) NOT NULL CHECK (length(trim(title)) > 0),
 description VARCHAR(10000) NOT NULL CHECK (length(trim(description)) > 0),
 image_key VARCHAR(500),
 status VARCHAR(20) NOT NULL CHECK (status IN ('OPEN', 'IN_PROGRESS', 'RESOLVED', 'CLOSED')),
 response VARCHAR(5000),
 handled_by UUID REFERENCES users(id) ON DELETE SET NULL,
 created_at TIMESTAMPTZ NOT NULL,
 updated_at TIMESTAMPTZ NOT NULL,
 version BIGINT NOT NULL DEFAULT 0
);
CREATE INDEX support_tickets_reporter_created_idx ON support_tickets (reporter_id, created_at DESC, id);
CREATE INDEX support_tickets_status_created_idx ON support_tickets (status, created_at DESC, id);
