-- V2 verified a conditional DELETE for exact directories. A bound-root probe did not supply that proof.
ALTER TABLE tb_file_cleanup_grant_verification ADD legacy_exact_scope_verified BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE tb_file_cleanup_grant_verification
SET legacy_exact_scope_verified=TRUE
WHERE protocol_version=2 AND JSON_SCHEMA_VALID(
    '{"type":"array","minItems":1,"items":{"type":"object","required":["projectId","bindingVersion","prefix","exactDirectory"],"properties":{"projectId":{"type":"integer","minimum":1},"bindingVersion":{"type":"integer","minimum":0},"prefix":{"type":"string","minLength":1},"exactDirectory":{"enum":[true]}}}}',
    verified_scope);
