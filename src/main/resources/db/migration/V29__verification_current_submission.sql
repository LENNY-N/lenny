ALTER TABLE marketplace_verifications ADD COLUMN current_submission_id UUID
    REFERENCES verification_submissions(id) DEFERRABLE INITIALLY DEFERRED;

-- The pre-V29 submit transaction wrote the same timestamp to the attempt and its parent.
-- Assign the pointer only when that recorded timestamp identifies exactly one attempt.
WITH matches AS (
    SELECT v.id AS verification_id, s.id AS submission_id,
           count(*) OVER (PARTITION BY v.id) AS candidate_count
    FROM marketplace_verifications v
    JOIN verification_submissions s ON s.verification_id = v.id AND s.submitted_at = v.submitted_at
)
UPDATE marketplace_verifications v
SET current_submission_id = matches.submission_id
FROM matches
WHERE v.id = matches.verification_id AND matches.candidate_count = 1;
