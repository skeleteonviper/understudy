-- A second opinion on a case where the challenger and the person disagreed: who was right, who says so and why.
ALTER TABLE prediction ADD COLUMN review VARCHAR(16); -- PERSON or CHALLENGER
ALTER TABLE prediction ADD COLUMN review_note VARCHAR(1024);
ALTER TABLE prediction ADD COLUMN reviewed_by VARCHAR(255);
ALTER TABLE prediction ADD COLUMN reviewed_at TIMESTAMP WITH TIME ZONE;

-- Who changed a challenger's status; NULL for changes recorded before this column existed.
ALTER TABLE challenger_status_change ADD COLUMN changed_by VARCHAR(255);
