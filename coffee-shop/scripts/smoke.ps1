<#
.SYNOPSIS
    End-to-end smoke test for the coffee-shop service (Windows PowerShell 5.1+).

.DESCRIPTION
    Mirrors scripts/smoke.sh using Invoke-RestMethod only, so it does not depend
    on Git Bash, python, base64 or the 'curl' alias (in Windows PowerShell,
    'curl' resolves to Invoke-WebRequest and does not accept the curl flags used
    by the Bash script).

    The service must already be running with the local profile, e.g.:
        java -jar app\target\app-1.0.0-SNAPSHOT.jar --spring.profiles.active=local

.PARAMETER Base
    Base URL of the running service. Defaults to $env:BASE, then http://localhost:8080.

.EXAMPLE
    .\scripts\smoke.ps1
    .\scripts\smoke.ps1 -Base http://localhost:18080
#>
[CmdletBinding()]
param(
    [string]$Base = $(if ($env:BASE) { $env:BASE } else { 'http://localhost:8080' })
)

Set-StrictMode -Version 2.0
$ErrorActionPreference = 'Stop'

try {
    Write-Host '== health =='
    $health = Invoke-RestMethod -Uri "$Base/actuator/health" -TimeoutSec 15 -ErrorAction Stop
    Write-Host ("status {0}" -f $health.status)

    Write-Host '== menu =='
    $menu = Invoke-RestMethod -Uri "$Base/api/v1/menu" -TimeoutSec 15 -ErrorAction Stop
    Write-Host ("items {0} offers {1} currency {2}" -f $menu.items.Count, $menu.comboOffers.Count, $menu.currency)

    Write-Host '== create order =='
    $createBody = '{"customerName":"Alex","items":[{"itemId":"cappuccino","quantity":2},{"itemId":"croissant","quantity":1}]}'
    $create = Invoke-RestMethod -Uri "$Base/api/v1/orders" -Method Post `
        -ContentType 'application/json' -Headers @{ 'Idempotency-Key' = 'smoke-create-001' } `
        -Body $createBody -TimeoutSec 15 -ErrorAction Stop
    Write-Host ("id {0} total {1} discount {2}" -f $create.id, $create.totalMinor, $create.discountMinor)
    $orderId = $create.id

    Write-Host '== pay =='
    $pay = Invoke-RestMethod -Uri "$Base/api/v1/orders/$orderId/payments/mock" -Method Post `
        -ContentType 'application/json' -Headers @{ 'Idempotency-Key' = 'smoke-pay-001' } `
        -Body '{"outcome":"APPROVE"}' -TimeoutSec 15 -ErrorAction Stop
    Write-Host ("{0} {1} {2}" -f $pay.outcome, $pay.order.status, $pay.order.paidAt)

    Write-Host '== receipt =='
    $receipt = Invoke-RestMethod -Uri "$Base/api/v1/orders/$orderId/receipt" -TimeoutSec 15 -ErrorAction Stop
    Write-Host ("{0} {1} {2}" -f $receipt.orderNumber, $receipt.totalMinor, $receipt.paidAt)

    Write-Host '== owner queue =='
    $token = [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes('owner:demo-pass-2026'))
    $queue = Invoke-RestMethod -Uri "$Base/api/v1/owner/orders" `
        -Headers @{ 'Authorization' = "Basic $token" } -TimeoutSec 15 -ErrorAction Stop
    Write-Host ("paid orders {0}" -f $queue.orders.Count)

    Write-Host 'SMOKE OK'
}
catch {
    Write-Host ("SMOKE FAILED: {0}" -f $_.Exception.Message) -ForegroundColor Red
    exit 1
}
