alter table public.profiles
  add column if not exists water_limit_ml integer;

alter table public.profiles
  drop constraint if exists profiles_water_limit_ml_range;

notify pgrst, 'reload schema';
