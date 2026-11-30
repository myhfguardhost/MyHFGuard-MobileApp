-- Stops two patient profiles from using the same IC (MyKad) number.
-- "850312-14-5678", "850312145678" and "850312 14 5678" count as the same number.
-- Run in the Supabase SQL editor in two steps.

-- STEP 1: check for numbers that are already used more than once.
-- If this returns rows, fix those profiles first (ask the patient or staff which one is right),
-- otherwise STEP 2 will fail.
select upper(regexp_replace(ic, '[\s-]', '', 'g')) as ic_number,
       count(*) as profiles,
       array_agg(user_id) as user_ids
from public.profiles
where coalesce(trim(ic), '') <> ''
group by 1
having count(*) > 1;

-- STEP 2: run only when STEP 1 returns no rows.
create unique index if not exists profiles_ic_unique
    on public.profiles (upper(regexp_replace(ic, '[\s-]', '', 'g')))
    where coalesce(trim(ic), '') <> '';
