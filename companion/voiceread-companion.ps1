# VoiceRead PC companion (Windows).
# Downloads the speech model on first run, shows the address and pairing code to type into the
# phone app, and starts the speech server for devices on the local network only.
#
# Optional settings (environment variables):
#   VOICEREAD_PORT    port to listen on                      (default 8765)
#   VOICEREAD_MODEL   1.7b (better voice) or 0.6b (lighter)   (default 1.7b)
#   VOICEREAD_QUANT   Q8_0 (better) or Q4_K_M (smaller)       (default Q8_0)
#   VOICEREAD_DEVICE  Vulkan0, CPU, ...                       (default: best available)
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot

$port   = if ($env:VOICEREAD_PORT)  { $env:VOICEREAD_PORT }  else { '8765' }
$size   = if ($env:VOICEREAD_MODEL) { $env:VOICEREAD_MODEL } else { '1.7b' }
$quant  = if ($env:VOICEREAD_QUANT) { $env:VOICEREAD_QUANT } else { 'Q8_0' }
$device = $env:VOICEREAD_DEVICE

$talker  = "qwen-talker-$size-base-$quant.gguf"
$codec   = 'qwen-tokenizer-12hz-Q8_0.gguf'
$baseUrl = 'https://huggingface.co/Serveurperso/Qwen3-TTS-GGUF/resolve/main'

New-Item -ItemType Directory -Force -Path models | Out-Null
foreach ($f in @($talker, $codec)) {
    $target = Join-Path 'models' $f
    if (-not (Test-Path $target) -or (Get-Item $target).Length -eq 0) {
        Write-Host "Downloading $f (one time)..."
        & curl.exe -L --fail --retry 3 -C - -o "$target.part" "$baseUrl/$f"
        if ($LASTEXITCODE -ne 0) { throw "Download of $f failed (curl exit code $LASTEXITCODE)." }
        Move-Item -Force "$target.part" $target
    }
}

# The pairing code is made once and kept, so the phone only needs it typed in once.
$codeFile = 'pairing-code.txt'
if (-not (Test-Path $codeFile) -or (Get-Item $codeFile).Length -eq 0) {
    $alphabet = 'ABCDEFGHJKMNPQRSTUVWXYZ23456789'
    $rng   = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    $bytes = New-Object byte[] 10
    $rng.GetBytes($bytes)
    $chars = foreach ($b in $bytes) { $alphabet[$b % $alphabet.Length] }
    [System.IO.File]::WriteAllText((Join-Path $PSScriptRoot $codeFile), (-join $chars))
}
$code = (Get-Content $codeFile -Raw).Trim()

# The address this computer uses on the local network.
$lanIp = $null
try {
    $route = Get-NetRoute -DestinationPrefix '0.0.0.0/0' -ErrorAction Stop | Sort-Object RouteMetric | Select-Object -First 1
    $lanIp = (Get-NetIPAddress -InterfaceIndex $route.InterfaceIndex -AddressFamily IPv4 -ErrorAction Stop | Select-Object -First 1).IPAddress
} catch { }
if (-not $lanIp) { $lanIp = "<this computer's address>" }

Write-Host ''
Write-Host '  VoiceRead PC companion'
Write-Host '  ----------------------'
Write-Host '  In the phone app: Models -> PC companion'
Write-Host "      Address       ${lanIp}:$port"
Write-Host "      Pairing code  $code"
Write-Host ''
Write-Host '  Only devices on your local network are answered. Press Ctrl+C to stop.'
Write-Host '  If Windows asks about the firewall, allow access on Private networks only.'
Write-Host ''

$env:TTS_API_KEY = $code
$serverArgs = @('--model', (Join-Path 'models' $talker), '--codec', (Join-Path 'models' $codec),
                '--host', '0.0.0.0', '--port', $port, '--lan-only', '--lang', 'auto', '--alias', $talker)
if ($device) { $serverArgs += @('--device', $device) }
& (Join-Path $PSScriptRoot 'tts-server.exe') @serverArgs
exit $LASTEXITCODE
