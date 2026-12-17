begin;

create table if not exists public.medicine_history (
  id uuid primary key default gen_random_uuid(),
  patient_id uuid not null references auth.users (id) on delete cascade,
  medicine_name text not null,
  dose text,
  timing text,
  effective_from timestamptz not null default now(),
  effective_to timestamptz
);

create index if not exists medicine_history_patient_idx
  on public.medicine_history (patient_id, effective_from);

create unique index if not exists medicine_history_current_idx
  on public.medicine_history (patient_id, lower(medicine_name))
  where effective_to is null;

alter table public.medicine_history enable row level security;
revoke all on public.medicine_history from anon, authenticated;
grant select, insert, update, delete on public.medicine_history to service_role;

create or replace function public.myhfguard_parse_medicines(raw text)
returns table (medicine_name text, dose text, timing text)
language plpgsql
immutable
set search_path = ''
as $$
declare
  unit constant text := '(?:mg|mcg|ug|µg|g|ml|iu|units?|tablets?|tabs?|capsules?|caps?|pills?|puffs?|drops?|biji)';
  num constant text := '\d+(?:\.\d+)?';
  dose_pattern text := num || '(?:\s*/\s*' || num || ')?\s*' || unit || '(?:\s*/\s*(?:' || num || ')?\s*' || unit || ')?\M';
  bare_pattern text := '\s(' || num || '(?:\s*/\s*' || num || ')?)\s*$';
  names text[] := '{}';
  doses text[] := '{}';
  noons boolean[] := '{}';
  nights boolean[] := '{}';
  line text;
  item text;
  found_dose text;
  at_noon boolean;
  at_night boolean;
  at_row int;
  last_row int;
begin
  for line in select regexp_split_to_table(coalesce(raw, ''), '[\n\r;]+') loop
    line := replace(btrim(line, E' \t-•*'), '|', ',');
    last_row := null;
    for item in select m[1] from regexp_matches(line, '((?:[^,(]|\([^)]*\))+)', 'g') as m loop
      at_noon := item ~* '\m(noon|morning|breakfast|lunch|afternoon|both|once daily|once a day|twice daily|twice a day|\d+ times (?:daily|a day)|od|qd|bd|bid|tds|tid|pagi|tengah\s*hari|petang)\M|早上|早晨|中午|下午|காலை|மதியம்'
        or item ~* '\m\d{1,2}(?::\d\d)?\s*am\M|\m(?:12|[1-5])(?::\d\d)?\s*pm\M';
      at_night := item ~* '\m(on|night|evening|bedtime|both|twice daily|twice a day|\d+ times (?:daily|a day)|bd|bid|tds|tid|malam)\M|傍晚|晚上|மாலை|இரவு'
        or item ~* '\m(?:[6-9]|10|11)(?::\d\d)?\s*pm\M';
      item := regexp_replace(item, '\m\d{1,2}(?::\d\d)?\s*(am|pm)\M', ' ', 'gi');
      item := regexp_replace(item, '\m(once daily|once a day|twice daily|twice a day|\d+ times (?:daily|a day)|od|qd|on|bd|bid|tds|tid|prn)\M', ' ', 'gi');
      item := regexp_replace(item, '\m(morning|breakfast|pagi|noon|lunch|tengah\s*hari|afternoon|petang|evening|night|both|bedtime|malam)\M|早上|早晨|中午|下午|傍晚|晚上|காலை|மதியம்|மாலை|இரவு', ' ', 'gi');
      if at_noon or at_night then
        item := regexp_replace(item, '\m(at|every|daily|and|dan|in the|before|after|sebelum|selepas)\M|&|\+', ' ', 'gi');
      end if;

      select string_agg(lower(m[1]), ' ') into found_dose
        from regexp_matches(item, '\m(' || dose_pattern || ')', 'gi') as m;
      item := regexp_replace(item, '\m' || dose_pattern, ' ', 'gi');
      item := btrim(regexp_replace(regexp_replace(item, '\(\s*[,/]?\s*\)', ' ', 'g'), '\s+', ' ', 'g'), E' \t-:.()');
      if (select count(*) from regexp_matches(item, '\(', 'g')) < (select count(*) from regexp_matches(item, '\)', 'g')) then
        item := replace(item, ')', '');
      elsif (select count(*) from regexp_matches(item, '\(', 'g')) > (select count(*) from regexp_matches(item, '\)', 'g')) then
        item := item || ')';
      end if;
      if found_dose is null then
        if item ~ ('^' || num || '(\s*/\s*' || num || ')?$') then
          found_dose := item;
          item := '';
        elsif item ~ bare_pattern then
          found_dose := (regexp_match(item, bare_pattern))[1];
          item := btrim(regexp_replace(item, bare_pattern, ''));
        end if;
      end if;
      found_dose := regexp_replace(regexp_replace(found_dose, '\s*/\s*', '/', 'g'), '(\d)\s*([a-zµ])', '\1 \2', 'g');

      if item = '' then
        if last_row is not null then
          doses[last_row] := coalesce(doses[last_row], found_dose);
          noons[last_row] := noons[last_row] or at_noon;
          nights[last_row] := nights[last_row] or at_night;
        end if;
        continue;
      end if;

      select i into at_row from generate_subscripts(names, 1) as i where lower(names[i]) = lower(item) limit 1;
      if at_row is null then
        names := names || item;
        doses := array_append(doses, found_dose);
        noons := array_append(noons, at_noon);
        nights := array_append(nights, at_night);
        last_row := array_length(names, 1);
      else
        if doses[at_row] is distinct from found_dose then
          doses[at_row] := concat_ws(' + ', doses[at_row], found_dose);
        end if;
        noons[at_row] := noons[at_row] or at_noon;
        nights[at_row] := nights[at_row] or at_night;
        last_row := at_row;
      end if;
    end loop;
  end loop;

  return query
    select u.n, u.d, nullif(concat_ws(', ', case when u.noon then 'Noon' end, case when u.night then 'Night' end), '')
      from unnest(names, doses, noons, nights) as u(n, d, noon, night);
end;
$$;

create or replace function public.myhfguard_save_medicine_history()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
  if new.user_id is null or (tg_op = 'UPDATE' and new.current_medication is not distinct from old.current_medication) then
    return new;
  end if;

  begin
    update public.medicine_history h
       set effective_to = now()
     where h.patient_id = new.user_id
       and h.effective_to is null
       and not exists (
         select 1
           from public.myhfguard_parse_medicines(new.current_medication) p
          where lower(p.medicine_name) = lower(h.medicine_name)
            and p.dose is not distinct from h.dose
            and p.timing is not distinct from h.timing
       );

    insert into public.medicine_history (patient_id, medicine_name, dose, timing)
    select new.user_id, p.medicine_name, p.dose, p.timing
      from public.myhfguard_parse_medicines(new.current_medication) p
     where not exists (
       select 1
         from public.medicine_history h
        where h.patient_id = new.user_id
          and h.effective_to is null
          and lower(h.medicine_name) = lower(p.medicine_name)
     );
  exception when others then
    raise warning 'medicine_history was not saved: %', sqlerrm;
  end;

  return new;
end;
$$;

revoke all on function public.myhfguard_parse_medicines(text) from public, anon, authenticated;
revoke all on function public.myhfguard_save_medicine_history() from public, anon, authenticated;

drop trigger if exists myhfguard_save_medicine_history_trigger on public.profiles;
create trigger myhfguard_save_medicine_history_trigger
after insert or update of current_medication on public.profiles
for each row
execute function public.myhfguard_save_medicine_history();

delete from public.medicine_history h
 where not exists (
   select 1 from public.medicine_history e where e.patient_id = h.patient_id and e.effective_to is not null
 )
   and exists (
   select 1
     from public.medicine_history x
     join public.profiles f on f.user_id = x.patient_id
    where x.patient_id = h.patient_id
      and not exists (
        select 1
          from public.myhfguard_parse_medicines(f.current_medication) p
         where lower(p.medicine_name) = lower(x.medicine_name)
           and p.dose is not distinct from x.dose
           and p.timing is not distinct from x.timing
      )
 );

insert into public.medicine_history (patient_id, medicine_name, dose, timing)
select f.user_id, p.medicine_name, p.dose, p.timing
  from public.profiles f
  join auth.users u on u.id = f.user_id
 cross join lateral public.myhfguard_parse_medicines(f.current_medication) p
 where not exists (select 1 from public.medicine_history h where h.patient_id = f.user_id);

commit;

notify pgrst, 'reload schema';
