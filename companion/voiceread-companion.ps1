# VoiceRead PC companion (Windows).
# Downloads the speech model on first run, shows the address and pairing code to type into the
# phone app or a browser, and starts the speech server for devices on the local network only.
#
# Optional settings (environment variables):
#   VOICEREAD_PORT    port to listen on                      (default 8765)
#   VOICEREAD_MODEL   1.7b (better voice) or 0.6b (lighter)   (default 1.7b)
#   VOICEREAD_QUANT   Q8_0 (better) or Q4_K_M (smaller)       (default Q8_0)
#   VOICEREAD_DEVICE  Vulkan0, CPU, ...                       (default: best available)
#   VOICEREAD_DESIGN  0 turns "Describe a voice" off and skips its 2 GB model   (default 1)
#   VOICEREAD_DESIGN_DEVICE  where a described voice is made   (default CPU; e.g. Vulkan0 if the
#                            graphics card has room for a second model)
#   VOICEREAD_NAME    name phones see when they search for PCs (default: this computer's name)
#   VOICEREAD_DISCOVERY  0 stops answering phones that search the local network   (default 1)
#   VOICEREAD_WEB     0 turns the web reader (the page browsers open) off      (default 1)
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot

$port   = if ($env:VOICEREAD_PORT)  { $env:VOICEREAD_PORT }  else { '8765' }
$size   = if ($env:VOICEREAD_MODEL) { $env:VOICEREAD_MODEL } else { '1.7b' }
$quant  = if ($env:VOICEREAD_QUANT) { $env:VOICEREAD_QUANT } else { 'Q8_0' }
$device = $env:VOICEREAD_DEVICE
$design       = ($env:VOICEREAD_DESIGN -ne '0')
$designDevice = if ($env:VOICEREAD_DESIGN_DEVICE) { $env:VOICEREAD_DESIGN_DEVICE } else { 'CPU' }
$pcName       = $env:VOICEREAD_NAME
$discovery    = ($env:VOICEREAD_DISCOVERY -ne '0')
# the web reader's files come in the "web" folder next to this script
$web          = ($env:VOICEREAD_WEB -ne '0') -and (Test-Path (Join-Path 'web' 'index.html'))

$talker  = "qwen-talker-$size-base-$quant.gguf"
$codec   = 'qwen-tokenizer-12hz-Q8_0.gguf'
# "Describe a voice" uses a separate model, which only exists in the 1.7b size.
$designTalker = "qwen-talker-1.7b-voicedesign-$quant.gguf"
$baseUrl = 'https://huggingface.co/Serveurperso/Qwen3-TTS-GGUF/resolve/main'

New-Item -ItemType Directory -Force -Path models | Out-Null
$files = @($talker, $codec)
if ($design) { $files += $designTalker }
foreach ($f in $files) {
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
if ($web) {
    Write-Host "  In a browser on this network:  http://${lanIp}:$port   (asks for the same pairing code)"
    Write-Host "  In a browser on this computer: http://localhost:$port"
    Write-Host ''
}
Write-Host ("  Describe a voice: {0}    Found by phones searching this network: {1}" -f $(if ($design) { 'on' } else { 'off' }), $(if ($discovery) { 'yes' } else { 'no' }))
Write-Host '  Only devices on your local network are answered. Press Ctrl+C to stop.'
Write-Host '  If Windows asks about the firewall, allow access on Private networks only.'
Write-Host ''

$env:TTS_API_KEY = $code
$serverArgs = @('--model', (Join-Path 'models' $talker), '--codec', (Join-Path 'models' $codec),
                '--host', '0.0.0.0', '--port', $port, '--lan-only', '--lang', 'auto', '--alias', $talker)
if ($device) { $serverArgs += @('--device', $device) }
if ($design) { $serverArgs += @('--design-model', (Join-Path 'models' $designTalker), '--design-device', $designDevice) }
if ($discovery) { $serverArgs += '--discovery' }
if ($pcName) { $serverArgs += @('--name', $pcName) }
if ($web) { $serverArgs += @('--web-root', 'web') }
& (Join-Path $PSScriptRoot 'tts-server.exe') @serverArgs
exit $LASTEXITCODE
