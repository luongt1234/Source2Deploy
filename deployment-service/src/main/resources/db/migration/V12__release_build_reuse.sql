-- Keep provenance separate from new attempts. Approval and child writes are atomic.
alter table release_approvals add column reuse_json text;
