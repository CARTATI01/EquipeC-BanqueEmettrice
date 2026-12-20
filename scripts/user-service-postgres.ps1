function Invoke-UserServiceProvisioning {
    param([string]$Database, [string]$Action)

    $preflight = @'
DO $check$
BEGIN
  IF current_setting('server_version_num')::int / 10000 <> 16 THEN
    RAISE EXCEPTION 'PostgreSQL 16 requis';
  END IF;
  IF EXISTS (
    SELECT FROM pg_roles r WHERE rolname IN ('user_service_app','user_service_flyway')
      AND (shobj_description(r.oid,'pg_authid') IS DISTINCT FROM 'CARTATI User Service v1'
        OR NOT rolcanlogin OR rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls
        OR EXISTS (SELECT FROM pg_auth_members m WHERE m.member=r.oid OR m.roleid=r.oid))
  ) THEN RAISE EXCEPTION 'Role User Service existant non reconnu'; END IF;
END
$check$;
'@
    Invoke-DatabaseSql $Database $preflight
    if ($Action -eq 'SealUserService') {
        Invoke-DatabaseSql $Database @'
BEGIN;
DO $check$
BEGIN
  IF NOT EXISTS (SELECT FROM pg_stat_activity WHERE datname=current_database() AND usename='user_service_app' AND backend_type='client backend')
     OR EXISTS (SELECT FROM pg_stat_activity WHERE datname=current_database() AND usename=current_user AND backend_type='client backend' AND pid<>pg_backend_pid())
     OR NOT EXISTS (
       SELECT FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
       WHERE n.nspname='public' AND c.relname='flyway_schema_history' AND pg_get_userbyid(c.relowner)='user_service_flyway'
     ) OR (SELECT count(*) FROM public.flyway_schema_history WHERE success AND version IN ('1','2','3')) <> 3
     OR NOT has_database_privilege('user_service_app',current_database(),'CONNECT')
     OR NOT has_database_privilege('user_service_flyway',current_database(),'CONNECT') THEN
    RAISE EXCEPTION 'Bascule User Service non confirmee ou connexion administrative encore active';
  END IF;
END
$check$;
SELECT format('REVOKE CONNECT ON DATABASE %I FROM PUBLIC',current_database())
\gexec
COMMIT;
'@
        Write-Host 'CONNECT retire a PUBLIC sur la base User Service.'
        return
    }

    $envPath = Join-Path (Get-Location) '.env'
    $entries = Get-Content -LiteralPath $envPath
    $passwords = @{}
    $pending = @()
    foreach ($role in @('user_service_app','user_service_flyway')) {
        $key = if ($role -eq 'user_service_app') { 'USER_SERVICE_DB_PASSWORD' } else { 'USER_SERVICE_FLYWAY_PASSWORD' }
        $existing = @($entries -match "^\s*(?:export\s+)?$key\s*=")
        if ($existing.Count -gt 1) { throw "Variable dupliquee : $key" }
        if ($existing.Count -eq 1) {
            if ($existing[0] -cnotmatch "^$key=([0-9a-f]{64})$") { throw "Format inattendu pour $key." }
            $passwords[$role] = $Matches[1]
        } else {
            if (Invoke-DatabaseSql $Database "SELECT 1 FROM pg_roles WHERE rolname='$role'") {
                throw "Secret local absent pour $role."
            }
            $passwords[$role] = New-DatabasePassword
            $pending += "$key=$($passwords[$role])"
        }
        $override = [Environment]::GetEnvironmentVariable($key)
        if ($null -ne $override -and $override -cne $passwords[$role]) { throw "Variable de session concurrente : $key." }
    }
    if ($pending.Count) {
        $nl = [Environment]::NewLine
        [IO.File]::AppendAllText($envPath,$nl+($pending -join $nl)+$nl,[Text.UTF8Encoding]::new($false))
    }

    $sql = @'
BEGIN;
SET LOCAL lock_timeout = '5s';
DO $check$
DECLARE managed_count integer;
BEGIN
  SELECT count(*) INTO managed_count FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
  WHERE n.nspname='public' AND c.relname IN ('users','flyway_schema_history') AND c.relkind='r'
    AND pg_get_userbyid(c.relowner) IN (current_user,'user_service_flyway') AND NOT c.relrowsecurity;
  IF managed_count NOT IN (0,2) OR
    (managed_count=0 AND (to_regclass('public.users') IS NOT NULL OR to_regclass('public.flyway_schema_history') IS NOT NULL)) THEN
    RAISE EXCEPTION 'Objets User Service inattendus';
  END IF;
END
$check$;
SELECT format('CREATE ROLE %I LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD %L',role_name,role_password)
FROM (VALUES ('user_service_app','__APP__'),('user_service_flyway','__FLYWAY__')) wanted(role_name,role_password)
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname=role_name)
\gexec
COMMENT ON ROLE user_service_app IS 'CARTATI User Service v1';
COMMENT ON ROLE user_service_flyway IS 'CARTATI User Service v1';
SELECT format('GRANT CONNECT ON DATABASE %I TO user_service_app,user_service_flyway',current_database())
\gexec
GRANT USAGE ON SCHEMA public TO user_service_app;
GRANT USAGE,CREATE ON SCHEMA public TO user_service_flyway;
SELECT 'ALTER TABLE public.users OWNER TO user_service_flyway'
WHERE to_regclass('public.users') IS NOT NULL
\gexec
SELECT 'ALTER TABLE public.flyway_schema_history OWNER TO user_service_flyway'
WHERE to_regclass('public.flyway_schema_history') IS NOT NULL
\gexec
SELECT 'GRANT SELECT,INSERT,UPDATE ON TABLE public.users TO user_service_app'
WHERE to_regclass('public.users') IS NOT NULL
\gexec
COMMIT;
'@
    Invoke-DatabaseSql $Database ($sql.Replace('__APP__',$passwords.user_service_app).Replace('__FLYWAY__',$passwords.user_service_flyway)) -Sensitive
    foreach ($role in $passwords.Keys) {
        $passwords[$role] | & docker compose exec -T postgres sh -c 'PGPASSWORD=$(head -c 64); export PGPASSWORD; exec psql -X -w -h postgres -U $1 -d $2 -f /dev/null' sh $role $Database 2>$null | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "Connexion PostgreSQL refusee pour $role." }
    }
    Write-Host 'Roles User Service prepares. CONNECT a PUBLIC conserve jusqu a la validation applicative.'
}
