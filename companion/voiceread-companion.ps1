# VoiceRead PC companion (Windows).
# Downloads the speech model on first run, shows the address and pairing code to type into the
# phone app or a browser, and starts the speech server for devices on the local network only.
#
# Optional settings. Put them in settings.txt next to this file (one NAME=value per line), or set
# them as environment variables, which win over the file:
#   VOICEREAD_PAIRING 0 switches the pairing code off: any device on your network can then use this PC  (default 1)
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
#   VOICEREAD_DIRECTOR  0 turns the director off and skips its 2.7 GB model    (default 1)
#   VOICEREAD_DIRECTOR_DEVICE  CPU keeps the director off the graphics card    (default: graphics card)
#   VOICEREAD_DIRECTOR_MODEL   another GGUF language model you have put in the models folder
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot

# settings.txt: lines such as VOICEREAD_PAIRING=0. Only names starting VOICEREAD_ are read, nothing in
# the file is run, and a setting already given in the environment is left alone.
$settingsFile = Join-Path $PSScriptRoot 'settings.txt'
if (Test-Path $settingsFile) {
    foreach ($line in Get-Content -LiteralPath $settingsFile) {
        if ($line -cmatch '^\s*(VOICEREAD_[A-Z_]+)\s*=\s*(\S.*?)\s*$') {
            $settingName = $Matches[1]
            $settingValue = $Matches[2]
            if (-not [Environment]::GetEnvironmentVariable($settingName)) {
                [Environment]::SetEnvironmentVariable($settingName, $settingValue, 'Process')
            }
        }
    }
}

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
$pairing      = ($env:VOICEREAD_PAIRING -ne '0')
# The director: a language model that works out who is speaking each line of a book for the phone app.
# It is a second program (llama.cpp's llama-server, in the "director" folder) that only this computer can reach.
$directorExe  = Join-Path $PSScriptRoot 'director\llama-server.exe'
$director     = ($env:VOICEREAD_DIRECTOR -ne '0') -and (Test-Path $directorExe)
$directorDevice = $env:VOICEREAD_DIRECTOR_DEVICE
$defaultDirectorModel = 'Qwen3.5-4B-Q4_K_M.gguf'
$directorModel = if ($env:VOICEREAD_DIRECTOR_MODEL) { $env:VOICEREAD_DIRECTOR_MODEL } else { $defaultDirectorModel }
$directorUrl  = 'https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/main'

$talker  = "qwen-talker-$size-base-$quant.gguf"
$codec   = 'qwen-tokenizer-12hz-Q8_0.gguf'
# "Describe a voice" uses a separate model, which only exists in the 1.7b size.
$designTalker = "qwen-talker-1.7b-voicedesign-$quant.gguf"
$baseUrl = 'https://huggingface.co/Serveurperso/Qwen3-TTS-GGUF/resolve/main'

New-Item -ItemType Directory -Force -Path models | Out-Null
# each entry: file name, then where it comes from
$files = @(@($talker, $baseUrl), @($codec, $baseUrl))
if ($design) { $files += , @($designTalker, $baseUrl) }
if ($director) {
    if ($directorModel -eq $defaultDirectorModel) {
        $files += , @($directorModel, $directorUrl)
    } elseif (-not (Test-Path (Join-Path 'models' $directorModel))) {
        Write-Host "The director is off: models\$directorModel (VOICEREAD_DIRECTOR_MODEL) is not there."
        $director = $false
    }
}
foreach ($entry in $files) {
    $f = $entry[0]
    $from = $entry[1]
    $target = Join-Path 'models' $f
    if (-not (Test-Path $target) -or (Get-Item $target).Length -eq 0) {
        Write-Host "Downloading $f (one time)..."
        & curl.exe -L --fail --retry 3 -C - -o "$target.part" "$from/$f"
        if ($LASTEXITCODE -ne 0) { throw "Download of $f failed (curl exit code $LASTEXITCODE)." }
        Move-Item -Force "$target.part" $target
    }
}

# The pairing code is made once and kept, so the phone only needs it typed in once.
# With VOICEREAD_PAIRING=0 none is asked for (a code made earlier is kept for when it is switched back on).
$code = ''
if ($pairing) {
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
}
$codeShown = if ($code) { $code } else { 'off (any device on this network can use this PC)' }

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
Write-Host "      Pairing code  $codeShown"
Write-Host ''
if ($web) {
    Write-Host ("  In a browser on this network:  http://${lanIp}:$port" + $(if ($code) { '   (asks for the same pairing code)' } else { '' }))
    Write-Host "  In a browser on this computer: http://localhost:$port"
    Write-Host ''
}
Write-Host ("  Describe a voice: {0}    Director (who is speaking): {1}" -f $(if ($design) { 'on' } else { 'off' }), $(if ($director) { 'on' } else { 'off' }))
Write-Host ("  Found by phones searching this network: {0}" -f $(if ($discovery) { 'yes' } else { 'no' }))
Write-Host '  Only devices on your local network are answered. Press Ctrl+C to stop.'
Write-Host '  If Windows asks about the firewall, allow access on Private networks only.'
Write-Host ''

# an empty key means no pairing code is asked for
if ($code) { $env:TTS_API_KEY = $code } else { Remove-Item Env:TTS_API_KEY -ErrorAction SilentlyContinue }
$serverArgs = @('--model', (Join-Path 'models' $talker), '--codec', (Join-Path 'models' $codec),
                '--host', '0.0.0.0', '--port', $port, '--lan-only', '--lang', 'auto', '--alias', $talker)
if ($device) { $serverArgs += @('--device', $device) }
if ($design) { $serverArgs += @('--design-model', (Join-Path 'models' $designTalker), '--design-device', $designDevice) }
if ($discovery) { $serverArgs += '--discovery' }
if ($pcName) { $serverArgs += @('--name', $pcName) }
if ($web) { $serverArgs += @('--web-root', 'web') }

$directorProc = $null
if ($director) {
    $directorPort = [int]$port + 1
    # a director left over from an earlier run of this folder would still hold the port
    Get-Process llama-server -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $directorExe } | Stop-Process -Force -ErrorAction SilentlyContinue
    # a key made for this run only: the director answers the speech server and nothing else
    $keyBytes = New-Object byte[] 24
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($keyBytes)
    $directorKey = ([Convert]::ToBase64String($keyBytes)) -replace '[^A-Za-z0-9]', 'x'
    $directorArgs = @('-m', (Join-Path 'models' $directorModel), '--host', '127.0.0.1', '--port', "$directorPort", '-c', '8192', '-np', '1',
                      '--reasoning', 'off', '--no-ui', '--offline', '--sleep-idle-seconds', '300', '--log-file', 'director.log')
    if ($directorDevice -eq 'CPU') { $directorArgs += @('--device', 'none') }
    $env:LLAMA_API_KEY = $directorKey
    # in this same window, so closing the window stops it too
    $directorProc = Start-Process -FilePath $directorExe -ArgumentList $directorArgs -WorkingDirectory $PSScriptRoot -NoNewWindow -PassThru `
        -RedirectStandardOutput (Join-Path $PSScriptRoot 'director-out.log') -RedirectStandardError (Join-Path $PSScriptRoot 'director-err.log')
    Remove-Item Env:LLAMA_API_KEY
    $env:TTS_DIRECTOR_KEY = $directorKey
    $serverArgs += @('--director-port', "$directorPort")
}

$exitCode = 1
try {
    & (Join-Path $PSScriptRoot 'tts-server.exe') @serverArgs
    $exitCode = $LASTEXITCODE
} finally {
    if ($directorProc -and -not $directorProc.HasExited) { Stop-Process -Id $directorProc.Id -Force -ErrorAction SilentlyContinue }
}
exit $exitCode
