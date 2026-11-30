-- MyHFGuard: find patient profiles whose saved IC is not a valid MyKad number,
-- and mark them as NOT complete so the patient must fill in the profile again.
--
-- Uses the same rules as the mobile app (app/src/main/java/com/vitalink/app/util/MalaysianIc.kt):
--   * 12 digits (dashes and spaces are ignored)
--   * the first 6 digits are a real birth date (YYMMDD, 19xx or 20xx, not in the future)
--   * digits 7-8 are a place-of-birth code that JPN issues
--   * if a date of birth is saved, it matches the date in the IC
--
-- What the patient sees: next time they open the app it asks them to finish the
-- profile. Their old answers are filled in; the IC field shows what to fix.
-- After they submit, the profile is locked again.
-- Note: while the profile is not complete, the patient can also change the other
-- baseline fields (BP, weight, height...), exactly like a new patient.
--
-- Run in Supabase Dashboard -> SQL Editor, one step at a time.
-- STEP 3 needs ADMIN_CAN_EDIT_LOCKED_PROFILE.sql to have been run before. If STEP 3
-- says "Profile baseline is locked and cannot be edited", run that file first.


-- STEP 1: the checking function (safe, changes no data). Returns NULL when the IC
-- is valid, otherwise the reason.
create or replace function public.myhfguard_mykad_problem(p_ic text, p_birth_date date)
returns text
language plpgsql
stable
as $$
declare
  digits text := upper(regexp_replace(coalesce(p_ic, ''), '[\s-]', '', 'g'));
  today date := (now() at time zone 'Asia/Kuala_Lumpur')::date;
  yy int; mm int; dd int; place int;
  candidate date;
  dates date[] := '{}';
  century int;
begin
  if digits = '' then return 'empty'; end if;
  if digits !~ '^[0-9]{12}$' then return 'not 12 digits'; end if;

  yy := substr(digits, 1, 2)::int;
  mm := substr(digits, 3, 2)::int;
  dd := substr(digits, 5, 2)::int;
  foreach century in array array[1900, 2000] loop
    begin
      candidate := make_date(century + yy, mm, dd);
      if candidate <= today then dates := dates || candidate; end if;
    exception when others then
      null; -- not a real date (e.g. 30 Feb)
    end;
  end loop;
  if cardinality(dates) = 0 then return 'birth date in IC is not valid'; end if;

  place := substr(digits, 7, 2)::int;
  if not (place between 1 and 16 or place between 21 and 59 or place between 60 and 68
          or place in (71, 72) or place between 74 and 79 or place between 82 and 93
          or place in (98, 99)) then
    return 'place-of-birth code is not valid';
  end if;

  if p_birth_date is not null and not (p_birth_date = any(dates)) then
    return 'IC does not match date of birth';
  end if;

  return null;
end;
$$;


-- STEP 2: preview (changes no data). Lists the completed profiles that will be
-- unlocked. Only the first 4 characters of the IC are shown.
select user_id,
       left(coalesce(ic, ''), 4) || '…' as ic_start,
       date_of_birth,
       public.myhfguard_mykad_problem(ic, date_of_birth) as problem
from public.profiles
where (coalesce(profile_completed, false) or coalesce(baseline_locked, false))
  and public.myhfguard_mykad_problem(ic, date_of_birth) is not null
order by user_id;


-- STEP 3: mark those profiles as not complete (this changes data).
-- Run only after checking the STEP 2 list.
update public.profiles
set profile_completed = false,
    baseline_locked = false
where (coalesce(profile_completed, false) or coalesce(baseline_locked, false))
  and public.myhfguard_mykad_problem(ic, date_of_birth) is not null
returning user_id, public.myhfguard_mykad_problem(ic, date_of_birth) as problem;
