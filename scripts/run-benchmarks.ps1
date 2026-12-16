$ErrorActionPreference = "Stop"

$RootDir = Split-Path -Parent $PSScriptRoot
$ResultsDir = Join-Path $RootDir "results"
$CsvPath = Join-Path $ResultsDir "benchmark_results.csv"
New-Item -ItemType Directory -Force -Path $ResultsDir | Out-Null

Write-Host "Ensuring Docker Compose stack is up and built..."
Push-Location $RootDir
try {
    docker compose up -d --build
    if ($LASTEXITCODE -ne 0) {
        throw "docker compose up -d --build failed"
    }
} finally {
    Pop-Location
}

Write-Host "Waiting for Spring Boot app to become healthy on http://localhost:8080/actuator/health..."
$healthy = $false
for ($i = 0; $i -lt 90; $i++) {
    try {
        $resp = Invoke-RestMethod -Uri "http://localhost:8080/actuator/health" -TimeoutSec 2
        if ($resp.status -eq "UP") {
            $healthy = $true
            break
        }
    } catch {
    }
    Start-Sleep -Seconds 2
}
if (-not $healthy) {
    throw "Application did not become healthy in time."
}

Write-Host "Capturing EXPLAIN ANALYZE outputs..."
& (Join-Path $PSScriptRoot "capture-explain.ps1")

$cursorPage = Invoke-RestMethod -Uri "http://localhost:8080/api/payments/pagination/slow?page=1799&size=50"
$cursorCreatedAt = [Uri]::EscapeDataString($cursorPage.nextCursorCreatedAt)
$cursorId = $cursorPage.nextCursorId

$networkName = (docker inspect querylab-app --format '{{range $k,$v := .NetworkSettings.Networks}}{{$k}}{{end}}').Trim()
if (-not $networkName) {
    throw "Could not detect Docker network for querylab-app"
}
Write-Host "Using Docker network: $networkName"

$scenarios = @(
    @{ case = "n_plus_one";    variant = "slow";  endpoint = "/api/payments/n-plus-one/slow?limit=50" },
    @{ case = "n_plus_one";    variant = "fixed"; endpoint = "/api/payments/n-plus-one/fixed?limit=50" },
    @{ case = "missing_index"; variant = "slow";  endpoint = "/api/payments/index/slow?eventType=DISPUTE_OPENED&limit=50" },
    @{ case = "missing_index"; variant = "fixed"; endpoint = "/api/payments/index/fixed?eventType=DISPUTE_OPENED&limit=50" },
    @{ case = "pagination";    variant = "slow";  endpoint = "/api/payments/pagination/slow?page=1800&size=50" },
    @{ case = "pagination";    variant = "fixed"; endpoint = "/api/payments/pagination/fixed?cursorCreatedAt=$cursorCreatedAt&cursorId=$cursorId&size=50" }
)

$runs = @(
    @{ label = "warmup";   vus = 10; duration = "5s";  durationSec = 5 },
    @{ label = "repeat_1"; vus = 10; duration = "10s"; durationSec = 10 },
    @{ label = "repeat_2"; vus = 10; duration = "10s"; durationSec = 10 },
    @{ label = "repeat_3"; vus = 10; duration = "10s"; durationSec = 10 }
)

"endpoint,case_name,variant,run_label,vus,duration_s,requests,rps,p50_ms,p95_ms,avg_ms,max_ms,query_count,error_rate" | Out-File -Encoding utf8 $CsvPath

function Get-MetricValues {
    param($MetricObj)
    if ($null -eq $MetricObj) { return $null }
    if ($MetricObj.PSObject.Properties["values"]) {
        return $MetricObj.values
    }
    return $MetricObj
}

foreach ($sc in $scenarios) {
    foreach ($run in $runs) {
        $summaryFileName = "$($sc.case)_$($sc.variant)_$($run.label).json"
        $summaryHostPath = Join-Path $ResultsDir $summaryFileName
        $targetUrl = "http://app:8080$($sc.endpoint)"

        Write-Host ("Running k6: case={0} variant={1} run={2} vus={3} duration={4}" -f $sc.case, $sc.variant, $run.label, $run.vus, $run.duration)
        docker run --rm `
            --network $networkName `
            -v "${RootDir}\k6:/scripts:ro" `
            -v "${ResultsDir}:/results" `
            -e "TARGET_URL=$targetUrl" `
            -e "VUS=$($run.vus)" `
            -e "DURATION=$($run.duration)" `
            grafana/k6 run `
            --quiet `
            --summary-export "/results/$summaryFileName" `
            /scripts/benchmark.js

        if ($LASTEXITCODE -ne 0) {
            throw "k6 failed for $($sc.case) $($sc.variant) $($run.label)"
        }

        $json = Get-Content $summaryHostPath -Raw | ConvertFrom-Json
        $dur = Get-MetricValues $json.metrics.http_req_duration
        $reqs = Get-MetricValues $json.metrics.http_reqs
        $failed = Get-MetricValues $json.metrics.http_req_failed
        $qCount = Get-MetricValues $json.metrics.sql_query_count

        $p50 = [math]::Round([double]$dur.med, 3)
        $p95 = [math]::Round([double]$dur.'p(95)', 3)
        $avg = [math]::Round([double]$dur.avg, 3)
        $max = [math]::Round([double]$dur.max, 3)
        $reqCount = [int]$reqs.count
        $rps = [math]::Round([double]$reqs.rate, 2)
        $errRate = if ($failed.PSObject.Properties["value"]) { [math]::Round([double]$failed.value, 4) } else { [math]::Round([double]$failed.rate, 4) }
        $queries = [math]::Round([double]$qCount.avg, 2)

        "$($sc.endpoint),$($sc.case),$($sc.variant),$($run.label),$($run.vus),$($run.durationSec),$reqCount,$rps,$p50,$p95,$avg,$max,$queries,$errRate" |
            Add-Content -Encoding utf8 $CsvPath
    }
}

Write-Host "Generating PNG charts via Docker Python + Matplotlib..."
docker run --rm `
    -v "${RootDir}:/workspace" `
    -w /workspace `
    python:3.12-slim `
    bash -c "pip install -q --no-cache-dir matplotlib && python /workspace/scripts/generate-charts.py"

if ($LASTEXITCODE -ne 0) {
    throw "Chart generation failed"
}

Write-Host "Benchmarks complete!"
Write-Host "CSV saved to: $CsvPath"
Write-Host "Charts saved to: $(Join-Path $RootDir 'docs\charts')"
