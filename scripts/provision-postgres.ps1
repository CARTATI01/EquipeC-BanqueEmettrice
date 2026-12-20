#requires -Version 5.1
[CmdletBinding()]
param(
    [ValidateSet('EquipeC','PrepareUserService','SealUserService')]
    [string]$Action = 'EquipeC',
    [string]$ProjectDirectory = (Split-Path -Parent $PSScriptRoot),
    [switch]$AuthenticationVerified
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath $ProjectDirectory).Path
. (Join-Path $PSScriptRoot 'user-service-postgres.ps1')
$targets = @(
    @{ Database = 'issuer_core'; Prefix = 'ISSUER_CORE' }
    @{ Database = 'reconciliation'; Prefix = 'RECONCILIATION' }
)
$marker = 'CARTATI Equipe C provisioning v1'

function Invoke-DatabaseSql {
    param([string]$Database, [string]$Sql, [switch]$Sensitive)
    $arguments = @('compose', 'exec', '-T', 'postgres', 'sh', '-c',
        'exec psql -X -qAt -v ON_ERROR_STOP=1 -U $POSTGRES_USER -d "$1"', 'sh', $Database)
    if ($Sensitive) {
        $Sql | & docker @arguments 2>$null | Out-Null
    } else {
        $Sql | & docker @arguments
    }
    if ($LASTEXITCODE -ne 0) {
        throw "Controle PostgreSQL en echec dans $Database. Aucun secret SQL n'est affiche."
    }
}

function New-DatabasePassword {
    $bytes = New-Object byte[] 32
    $random = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $random.GetBytes($bytes) } finally { $random.Dispose() }
    return [BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant()
}

Push-Location $root
try {
    $legacy = & docker compose exec -T postgres printenv POSTGRES_DB
    if ($LASTEXITCODE -ne 0 -or $legacy -cnotmatch '^[a-z_][a-z0-9_]*$' -or
        $legacy -in @('postgres', 'issuer_core', 'reconciliation', 'template0', 'template1')) {
        throw 'Base historique introuvable ou inattendue. Verifier le projet Compose et son volume.'
    }
    $objects = Invoke-DatabaseSql $legacy @'
BEGIN READ ONLY;
SELECT n.nspname || '.' || c.relname
FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname NOT LIKE 'pg_%' AND n.nspname <> 'information_schema'
  AND c.relkind IN ('r','p','v','m','S','f')
  AND NOT (n.nspname = 'public' AND c.relname IN ('users','flyway_schema_history'));
ROLLBACK;
'@
    if ($objects) {
        throw 'Objets historiques non reconnus. Faire examiner leur origine avant de continuer.'
    }

    $preflight = @'
BEGIN READ ONLY;
DO $check$
BEGIN
  IF current_setting('server_version_num')::int / 10000 <> 16 THEN
    RAISE EXCEPTION 'PostgreSQL 16 requis';
  END IF;
  IF EXISTS (
    SELECT FROM pg_roles r
    WHERE rolname IN ('issuer_core_app','issuer_core_flyway','reconciliation_app','reconciliation_flyway')
      AND (shobj_description(r.oid,'pg_authid') IS DISTINCT FROM '__MARKER__'
        OR r.rolsuper OR r.rolcreatedb OR r.rolcreaterole OR r.rolreplication OR r.rolbypassrls
        OR NOT r.rolcanlogin OR EXISTS (SELECT FROM pg_auth_members m WHERE m.member=r.oid))
  ) THEN RAISE EXCEPTION 'Role cible existant non reconnu ou trop privilegie'; END IF;
  IF EXISTS (
    SELECT FROM pg_database d WHERE datname IN ('issuer_core','reconciliation')
      AND (shobj_description(d.oid,'pg_database') IS DISTINCT FROM '__MARKER__'
        OR pg_get_userbyid(d.datdba) <> current_user OR NOT d.datallowconn
        OR EXISTS (
          SELECT FROM aclexplode(coalesce(d.datacl, acldefault('d',d.datdba))) a
          WHERE a.grantee <> d.datdba AND
            (a.grantee = 0 OR pg_get_userbyid(a.grantee) NOT IN (d.datname||'_app', d.datname||'_flyway')
              OR a.privilege_type <> 'CONNECT' OR a.is_grantable)
        ))
  ) THEN RAISE EXCEPTION 'Base cible existante non reconnue ou privileges inattendus'; END IF;
END
$check$;
ROLLBACK;
'@
    Invoke-DatabaseSql 'postgres' ($preflight.Replace('__MARKER__', $marker))

    $backup = Join-Path $env:LOCALAPPDATA ('CARTATI-PostgreSQL-' + [Guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $backup | Out-Null
    $principal = [Security.Principal.WindowsIdentity]::GetCurrent().Name
    & icacls $backup /inheritance:r /grant:r "$($principal):(OI)(CI)F" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Dossier de sauvegarde non protege.' }
    $archive = Join-Path $backup "$legacy.dump"
    & cmd.exe /d /c ('docker compose exec -T postgres sh -c "exec pg_dump -U $POSTGRES_USER -d $POSTGRES_DB -Fc" > "' + $archive + '"')
    if ($LASTEXITCODE -ne 0 -or (Get-Item -LiteralPath $archive).Length -le 0) {
        throw 'Sauvegarde PostgreSQL echouee.'
    }
    & cmd.exe /d /c ('docker compose exec -T postgres pg_restore --list < "' + $archive + '" > NUL')
    if ($LASTEXITCODE -ne 0) { throw 'Sauvegarde PostgreSQL illisible.' }
    Write-Host "Archive PostgreSQL verifiee : $archive"

    $envPath = Join-Path $root '.env'
    if (Test-Path -LiteralPath (Join-Path (Split-Path -Parent $PSScriptRoot) '.git')) {
        if ($root -eq (Split-Path -Parent $PSScriptRoot)) {
            & git check-ignore -q -- .env
            if ($LASTEXITCODE -ne 0) { throw 'Le fichier .env doit etre ignore par Git.' }
        }
    }
    if (-not (Test-Path -LiteralPath $envPath -PathType Leaf)) { throw 'Fichier .env local requis.' }

    if ($Action -ne 'EquipeC') {
        if ($Action -eq 'SealUserService' -and -not $AuthenticationVerified) {
            throw 'Valider une authentification reelle avant SealUserService.'
        }
        Invoke-UserServiceProvisioning $legacy $Action
        return
    }
    $currentEnv = Get-Content -LiteralPath $envPath
    $newEntries = @()
    foreach ($target in $targets) {
        foreach ($kind in @('app', 'flyway')) {
            $suffix = if ($kind -eq 'app') { 'DB_PASSWORD' } else { 'FLYWAY_PASSWORD' }
            $key = $target.Prefix + '_' + $suffix
            $name = $target.Database + '_' + $kind
            $roleExists = Invoke-DatabaseSql 'postgres' "SELECT 1 FROM pg_roles WHERE rolname='$name';"
            $entries = @($currentEnv -match "^\s*(?:export\s+)?$key\s*=")
            if ($entries.Count -gt 1) { throw "Variable dupliquee : $key" }
            if ($entries.Count -eq 1) {
                if ($entries[0] -cnotmatch "^$key=([0-9a-f]{64})$") {
                    throw "Format local inattendu pour $key. Attendu : 64 caracteres hexadecimaux."
                }
                $target[$kind] = $Matches[1]
            } else {
                if ($roleExists) { throw "Role $name existant sans secret local. Recuperer le secret avant de continuer." }
                $target[$kind] = New-DatabasePassword
                $newEntries += "$key=$($target[$kind])"
            }
            $override = [Environment]::GetEnvironmentVariable($key)
            if ($null -ne $override -and $override -cne $target[$kind]) {
                throw "La variable de session $key masque le fichier .env."
            }
        }
        $database = $target.Database
        $target['Exists'] = [bool](Invoke-DatabaseSql 'postgres' "SELECT 1 FROM pg_database WHERE datname='$database';")
        if ($target.Exists) {
            $schemaCheck = @'
DO $check$
BEGIN
  IF NOT EXISTS (
    SELECT FROM pg_namespace n WHERE nspname = 'public'
      AND pg_get_userbyid(n.nspowner) = '__DB___flyway'
      AND NOT EXISTS (
        SELECT FROM aclexplode(coalesce(n.nspacl, acldefault('n',n.nspowner))) a
        WHERE a.grantee <> n.nspowner AND (a.grantee = 0 OR pg_get_userbyid(a.grantee) <> '__DB___app'
          OR a.privilege_type <> 'USAGE' OR a.is_grantable)
      )
  ) THEN RAISE EXCEPTION 'Schema cible non reconnu ou privileges inattendus'; END IF;
END
$check$;
'@
            Invoke-DatabaseSql $database ($schemaCheck.Replace('__DB__', $database))
        }
    }
    if ($newEntries.Count) {
        $lines = [Environment]::NewLine
        [IO.File]::AppendAllText($envPath, $lines + ($newEntries -join $lines) + $lines, [Text.UTF8Encoding]::new($false))
    }

    foreach ($target in $targets) {
        $database = $target.Database
        # The generated values are hex only. SQL is sent through stdin, never as a process argument.
        $createRoles = @'
BEGIN;
SELECT format('CREATE ROLE %I LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD %L', role_name, role_password)
FROM (VALUES ('__DB___app','__APP__'), ('__DB___flyway','__FLYWAY__')) wanted(role_name,role_password)
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = role_name)
\gexec
COMMENT ON ROLE __DB___app IS '__MARKER__';
COMMENT ON ROLE __DB___flyway IS '__MARKER__';
COMMIT;
'@
        Invoke-DatabaseSql 'postgres' ($createRoles.Replace('__DB__', $database).Replace('__APP__', $target.app).Replace('__FLYWAY__', $target.flyway).Replace('__MARKER__', $marker)) -Sensitive

        if (-not $target.Exists) {
            $createDatabase = @'
CREATE DATABASE __DB__ ALLOW_CONNECTIONS false;
BEGIN;
REVOKE ALL ON DATABASE __DB__ FROM PUBLIC;
GRANT CONNECT ON DATABASE __DB__ TO __DB___app, __DB___flyway;
ALTER DATABASE __DB__ ALLOW_CONNECTIONS true;
COMMIT;
'@
            Invoke-DatabaseSql 'postgres' ($createDatabase.Replace('__DB__', $database))
            $setupSchema = @'
BEGIN;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
ALTER SCHEMA public OWNER TO __DB___flyway;
GRANT USAGE ON SCHEMA public TO __DB___app;
COMMENT ON DATABASE __DB__ IS '__MARKER__';
COMMIT;
'@
            Invoke-DatabaseSql $database ($setupSchema.Replace('__DB__', $database).Replace('__MARKER__', $marker))
        }

        $verify = @'
SELECT 'app_limited=' ||
  (has_database_privilege('__DB___app',current_database(),'CONNECT')
   AND NOT has_database_privilege('__DB___app',current_database(),'CREATE')
   AND NOT has_database_privilege('__DB___app',current_database(),'TEMP')
   AND has_schema_privilege('__DB___app','public','USAGE')
   AND NOT has_schema_privilege('__DB___app','public','CREATE')),
  'flyway_can_migrate=' ||
  (has_database_privilege('__DB___flyway',current_database(),'CONNECT')
   AND has_schema_privilege('__DB___flyway','public','CREATE')),
  'other_service_denied=' ||
  (NOT has_database_privilege('__OTHER___app',current_database(),'CONNECT')
   AND NOT has_database_privilege('__OTHER___flyway',current_database(),'CONNECT'));
'@
    }
    foreach ($target in $targets) {
        $database = $target.Database
        $other = ($targets | Where-Object Database -ne $database).Database
        $result = Invoke-DatabaseSql $database ($verify.Replace('__DB__', $database).Replace('__OTHER__', $other))
        if ($result -ne 'app_limited=true|flyway_can_migrate=true|other_service_denied=true') {
            throw "Droits inattendus dans $database."
        }
        foreach ($kind in @('app', 'flyway')) {
            $role = $database + '_' + $kind
            $target[$kind] | & docker compose exec -T postgres sh -c 'PGPASSWORD=$(head -c 64); export PGPASSWORD; exec psql -X -w -h postgres -U $1 -d $2 -f /dev/null' sh $role $database 2>$null | Out-Null
            if ($LASTEXITCODE -ne 0) {
                throw "Connexion PostgreSQL refusee pour $role. Verifier le secret local sans le divulguer."
            }
        }
        Write-Host "$database : $result"
    }
} finally {
    Pop-Location
}

