-- The process model a graduation was approved for, as one hash per element (JSON); NULL for graduations before this.
ALTER TABLE challenger ADD COLUMN approved_process VARCHAR(1000000);

-- Set while a graduated challenger is paused because another process model was deployed.
ALTER TABLE challenger ADD COLUMN paused_version INT;
ALTER TABLE challenger ADD COLUMN paused_reason VARCHAR(1000);

-- The policy's learn-from date the challenger was trained with; NULL when it learned from every decision.
ALTER TABLE challenger ADD COLUMN learn_from TIMESTAMP WITH TIME ZONE;
