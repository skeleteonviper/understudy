-- Camunda may hand out a route job again when it did not take the answer. The case then keeps the route it was given, and
-- the audit trail shows it once; NULL for cases routed before this version.
ALTER TABLE routing ADD COLUMN job_key BIGINT;
CREATE UNIQUE INDEX uq_routing_job ON routing (job_key);
