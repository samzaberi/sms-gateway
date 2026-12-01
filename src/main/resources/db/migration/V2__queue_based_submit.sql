-- Submits are now queued in RabbitMQ and a row is only written after the SMSC accepts the message.

-- Rows that never reached the SMSC (PENDING / SUBMITTING / FAILED / SUBMIT_UNKNOWN) have no place
-- in the new model: they must be re-sent through the API if still wanted.
delete from sms_message where message_id is null or submitted_at is null;

drop index if exists ix_sms_message_pending;

alter table sms_message
    drop column attempts,
    drop column next_attempt_at,
    alter column message_id set not null,
    alter column submitted_at set not null;
