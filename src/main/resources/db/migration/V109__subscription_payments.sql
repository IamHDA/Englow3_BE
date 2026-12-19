create table payment_orders (
 id uuid primary key,
 user_id uuid references users(id) on delete set null,
 client_key uuid not null,
 order_code bigint not null unique check(order_code between 1 and 9007199254740991),
 billing_period varchar(10) not null check(billing_period in('MONTHLY','YEARLY')),
 amount bigint not null check(amount>0),
 status varchar(20) not null check(status in('CREATING','PENDING','PAID','CANCELLED','EXPIRED')),
 payment_link_id varchar(100) unique,
 checkout_url varchar(1000),
 creation_token uuid not null,
 lease_until timestamptz not null,
 created_at timestamptz not null,
 expires_at timestamptz not null,
 paid_at timestamptz,
 checked_at timestamptz,
 version bigint not null default 0,
 constraint uq_payment_orders_request unique(user_id,client_key),
 constraint ck_payment_paid_time check((status='PAID')=(paid_at is not null))
);
create index idx_payment_orders_user_created on payment_orders(user_id,created_at desc);
create index idx_payment_orders_unsettled on payment_orders(status,created_at) where status in('CREATING','PENDING');
create table payment_receipts (
 id uuid primary key,
 order_id uuid not null unique references payment_orders(id),
 provider_reference varchar(200) not null unique,
 amount bigint not null check(amount>0),
 received_at timestamptz not null
);
