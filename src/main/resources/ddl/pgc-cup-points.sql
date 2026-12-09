-- DDL: PGC Cup points by event type and multiplier, and saved season standings (design 2026-12-09).
-- Run this on the production database (pgc) before deploying the WAR that contains it.
-- Existing events become REGULAR x1, so standings are unchanged.

ALTER TABLE event
  ADD COLUMN event_type     VARCHAR(16) NOT NULL DEFAULT 'REGULAR',  -- REGULAR, PLAYOFF or PRACTICE
  ADD COLUMN point_multiple INT         NOT NULL DEFAULT 1;          -- event points = (16 - rank) x this

-- A season's final standings, saved when the next season's first event is started.
CREATE TABLE IF NOT EXISTS season_points (
  season_id  INT          NOT NULL,
  player_id  INT          NOT NULL,
  points     INT          NOT NULL,
  rank_no    INT          NOT NULL,
  saved_at   DATETIME(3)  NOT NULL,
  PRIMARY KEY (season_id, player_id),
  CONSTRAINT fk_season_points_season FOREIGN KEY (season_id) REFERENCES season (id),
  CONSTRAINT fk_season_points_player FOREIGN KEY (player_id) REFERENCES player (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Rollback (the previous WAR ignores both):
-- DROP TABLE season_points;
-- ALTER TABLE event DROP COLUMN point_multiple, DROP COLUMN event_type;
