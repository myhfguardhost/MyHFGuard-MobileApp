create table if not exists public.admin_handled_alerts (
  alert_key text primary key,
  patient_id uuid not null references auth.users (id) on delete cascade,
  status text not null check (status in ('Opened', 'Done', 'Sent')),
  handled_by uuid references auth.users (id) on delete set null,
  handled_at timestamptz not null default now()
);

create index if not exists admin_handled_alerts_handled_at_idx
  on public.admin_handled_alerts (handled_at);

create index if not exists admin_handled_alerts_patient_id_idx
  on public.admin_handled_alerts (patient_id);

alter table public.admin_handled_alerts enable row level security;

revoke all on public.admin_handled_alerts from anon, authenticated;
grant select, insert, update, delete on public.admin_handled_alerts to service_role;
