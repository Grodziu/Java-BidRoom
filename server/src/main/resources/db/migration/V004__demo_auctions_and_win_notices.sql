ALTER TABLE app_user ADD COLUMN demo_seller BOOLEAN NOT NULL DEFAULT false;
CREATE UNIQUE INDEX app_user_demo_seller ON app_user(demo_seller) WHERE demo_seller;

ALTER TABLE auction ADD COLUMN demo_product_key TEXT;
CREATE UNIQUE INDEX auction_live_demo_product ON auction(demo_product_key)
 WHERE demo_product_key IS NOT NULL AND status IN ('SCHEDULED','ACTIVE');

CREATE TABLE auction_win_ack (
 auction_id UUID PRIMARY KEY REFERENCES auction(id),
 acknowledged_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX auction_finished_winner ON auction(leader_id,finished_at,id)
 WHERE status='FINISHED' AND leader_id IS NOT NULL;

-- Notifications start with results confirmed after this version is installed.
INSERT INTO auction_win_ack(auction_id,acknowledged_at)
 SELECT id,CURRENT_TIMESTAMP FROM auction
 WHERE status='FINISHED' AND leader_id IS NOT NULL;
