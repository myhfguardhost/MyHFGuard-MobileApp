-- Shared notification bell
-- The app saves every reminder it shows to patient_notifications, so the same
-- patient sees the same bell (and the same read / cleared state) on every phone.
-- Run once in the Supabase SQL editor. Safe to run again.

alter table public.patient_notifications add column if not exists read_at timestamptz;
alter table public.patient_notifications add column if not exists cleared_at timestamptz;
alter table public.patient_notifications add column if not exists metadata jsonb;

-- Two phones showing the same reminder must save only one row.
create unique index if not exists patient_notifications_dedupe_key_key
  on public.patient_notifications (dedupe_key);

alter table public.patient_notifications enable row level security;

drop policy if exists "Patients read own notifications" on public.patient_notifications;
create policy "Patients read own notifications"
  on public.patient_notifications for select to authenticated
  using (patient_id = auth.uid());

-- Patients may only add reminders made by the app (type starts with app_),
-- never care-team messages.
drop policy if exists "Patients add own app reminders" on public.patient_notifications;
create policy "Patients add own app reminders"
  on public.patient_notifications for insert to authenticated
  with check (patient_id = auth.uid() and notification_type like 'app\_%');

drop policy if exists "Patients mark own notifications" on public.patient_notifications;
create policy "Patients mark own notifications"
  on public.patient_notifications for update to authenticated
  using (patient_id = auth.uid())
  with check (patient_id = auth.uid());

-- Patients can change only the read and cleared times, not the message itself.
revoke update on public.patient_notifications from authenticated;
grant update (read_at, cleared_at) on public.patient_notifications to authenticated;
grant select, insert on public.patient_notifications to authenticated;
