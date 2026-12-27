# Idempotent: ensure Chinook MySQL mda_read + AdventureWorks Postgres mda_read exist.
$ErrorActionPreference = "Continue"
$Root = Split-Path -Parent $PSScriptRoot

$mysqlSql = Join-Path $Root "docker\mysql\03-readonly.sql"
if (-not (Test-Path $mysqlSql)) {
    Write-Output "[db-readonly] missing $mysqlSql"
    exit 1
}

Write-Output "[db-readonly] ensuring Chinook mda_read ..."
Get-Content -Raw $mysqlSql | docker exec -i mda-mysql mysql -uroot -proot 2>$null
if ($LASTEXITCODE -ne 0) {
    Write-Output "[db-readonly] WARN Chinook grant failed (mysql may still be starting)"
} else {
    Write-Output "[db-readonly] Chinook mda_read OK"
}

$awSql = Join-Path $Root "docker\postgres\adventureworks-readonly.sql"
if (-not (Test-Path $awSql)) {
    Write-Output "[db-readonly] missing $awSql"
    exit 1
}

Write-Output "[db-readonly] ensuring AdventureWorks mda_read ..."
Get-Content -Raw $awSql | docker exec -i mda-adventureworks psql -U postgres -d postgres -v ON_ERROR_STOP=1 2>$null
if ($LASTEXITCODE -ne 0) {
    # Fallback: container name from older manual runs
    Get-Content -Raw $awSql | docker exec -i mda-adventureworks-check psql -U postgres -d postgres -v ON_ERROR_STOP=1 2>$null
}
if ($LASTEXITCODE -ne 0) {
    Write-Output "[db-readonly] WARN AdventureWorks grant failed"
    exit 1
}
Write-Output "[db-readonly] AdventureWorks mda_read OK"
exit 0
