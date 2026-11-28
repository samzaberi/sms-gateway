create table sms_message (
    id              bigserial    primary key,
    request_id      varchar(64)  not null,
    msisdn          varchar(20)  not null,
    sender_name     varchar(16)  not null,
    message         text         not null,
    message_id      varchar(64),
    status          varchar(20)  not null,
    error_code      varchar(32),
    attempts        int          not null default 0,
    next_attempt_at timestamptz  not null default now(),
    created_at      timestamptz  not null default now(),
    submitted_at    timestamptz,
    dlr_received_at timestamptz,
    updated_at      timestamptz  not null default now(),
    constraint uk_sms_message_request_id unique (request_id),
    constraint uk_sms_message_message_id unique (message_id)
);

create index ix_sms_message_pending on sms_message (status, next_attempt_at);

-- DLRs that arrived before the submit result was persisted (or for unknown ids)
create table unmatched_dlr (
    id          bigserial   primary key,
    message_id  varchar(64) not null,
    stat        varchar(16) not null,
    err         varchar(16),
    received_at timestamptz not null default now()
);

create index ix_unmatched_dlr_message_id on unmatched_dlr (message_id);
