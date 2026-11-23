ALTER TABLE email_verification_challenges
    ADD COLUMN otp_attempt_count INTEGER,
    ADD CONSTRAINT ck_email_verification_otp_attempt_count CHECK (otp_attempt_count BETWEEN 0 AND 5);
