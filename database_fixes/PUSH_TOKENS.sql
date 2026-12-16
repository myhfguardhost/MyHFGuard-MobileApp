create table if not exists public.push_tokens (
  token text primary key,
  patient_id uuid not null references auth.users (id) on delete cascade,
  updated_at timestamptz not null default now()
);

create index if not exists push_tokens_patient_id_idx
  on public.push_tokens (patient_id);

alter table public.push_tokens enable row level security;

revoke all on public.push_tokens from anon, authenticated;
grant select, insert, update, delete on public.push_tokens to service_role;

create or replace function public.register_push_token(p_token text)
returns void
language plpgsql
security definer
set search_path = ''
as $$
begin
  if auth.uid() is null then
    raise exception 'Login required';
  end if;

  if p_token is null or length(p_token) not between 20 and 4096 then
    raise exception 'Invalid token';
  end if;

  insert into public.push_tokens (token, patient_id, updated_at)
  values (p_token, auth.uid(), now())
  on conflict (token) do update
    set patient_id = excluded.patient_id,
        updated_at = excluded.updated_at;
end;
$$;

revoke execute on function public.register_push_token(text) from public, anon;
grant execute on function public.register_push_token(text) to authenticated;
