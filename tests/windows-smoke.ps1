# Windows smoke test: the real injection path. Starts the fake game in a JVM, loads prism_agent.dll
# with LoadLibraryW (prism_inject::inject), waits for the core to start, unloads it through the
# unload file, and checks the DLL left the game while the game kept running.
#   tests/windows-smoke.ps1   (after `gradle build` in java/ and `cargo build --release -p prism-agent`)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$w = Join-Path ([IO.Path]::GetTempPath()) "prism-smoke-$PID"
$home_ = Join-Path $w 'home'
$bin = Join-Path $home_ 'bin'
New-Item -ItemType Directory -Force $bin, "$w\game", "$w\launcher", "$w\net" | Out-Null
function Fail($why) {
    Write-Host "FAIL: $why"
    foreach ($f in "$home_\logs\agent.log", "$home_\logs\prism.log", "$w\out.txt", "$w\err.txt") {
        if (Test-Path $f) { Write-Host "--- $f"; Get-Content $f -Tail 40 }
    }
    if ($game -and -not $game.HasExited) { $game.Kill() }
    exit 1
}
function WaitFor($what, $seconds, [scriptblock]$ok) {
    for ($i = 0; $i -lt $seconds * 5; $i++) { if (& $ok) { return }; Start-Sleep -Milliseconds 200 }
    Fail "timed out waiting for $what"
}
function AgentLoaded { (Get-Process -Id $game.Id).Modules | Where-Object { $_.ModuleName -like 'prism_agent*' } }

# the fake game, as tests/run.sh builds it
# Gradle's cache (CI sets GRADLE_USER_HOME), else Maven Central, tried a few times
$gradleHome = if ($env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME } else { "$env:USERPROFILE\.gradle" }
$netty = Get-ChildItem "$gradleHome\caches\modules-2" -Recurse -Filter 'netty-all-4.0.23.Final.jar' -ErrorAction SilentlyContinue | Select-Object -First 1
if ($netty) { $netty = $netty.FullName } else {
    $netty = "$w\netty.jar"
    for ($try = 1; ; $try++) {
        try {
            Invoke-WebRequest -UseBasicParsing -Uri 'https://repo1.maven.org/maven2/io/netty/netty-all/4.0.23.Final/netty-all-4.0.23.Final.jar' -OutFile $netty
            break
        } catch {
            if ($try -ge 4) { throw }
            Start-Sleep -Seconds (5 * $try)
        }
    }
}
$src = Join-Path $root 'tests\fake-game\src'
$files = Get-ChildItem "$src\net", "$src\org", "$src\com" -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& javac -nowarn -d "$w\game" -cp $netty @files 2>&1 | Out-Null
if ($LASTEXITCODE -ne 0) { Fail 'fake game did not compile' }
& jar cf "$w\game.jar" -C "$w\game" .
& javac -d "$w\launcher" "$src\launcher\Launcher.java"
Copy-Item (Join-Path $root 'target\release\prism_agent.dll') "$bin\prism_agent.dll"
Copy-Item (Join-Path $root 'java\core\build\libs\prism-core.jar') "$bin\prism-core.jar"

$game = Start-Process java -PassThru -NoNewWindow -RedirectStandardOutput "$w\out.txt" -RedirectStandardError "$w\err.txt" -ArgumentList @(
    '-Djava.awt.headless=true', "-Dfake.net=$w\net", "-Dfake.keys=$w\keys", '-cp', "$w\launcher", 'launcher.Launcher', "$w\game.jar", $netty)
Start-Sleep -Seconds 1
WaitFor 'the JVM to load jvm.dll' 30 { (Get-Process -Id $game.Id).Modules | Where-Object { $_.ModuleName -eq 'jvm.dll' } }

cargo run -q --release --locked -p prism-inject --example inject -- $game.Id "$bin\prism_agent.dll"
if ($LASTEXITCODE -ne 0) { Fail 'inject failed' }
WaitFor 'core started' 60 { (Test-Path "$home_\logs\agent.log") -and (Select-String -Quiet -Path "$home_\logs\agent.log" -Pattern 'core started') }
WaitFor 'the started status' 10 { (Test-Path "$bin\status-$($game.Id)") -and ((Get-Content "$bin\status-$($game.Id)" -Raw).Trim() -eq 'started') }
Write-Host "ok  injected with LoadLibraryW, core started"

# the settings layouts this run wrote are the website demo's data (release asset prism-demo.json)
if ($env:PRISM_DEMO_OUT) {
    WaitFor 'the settings layouts' 30 { (Test-Path "$home_\config\visuals.schema.json") -and (Test-Path "$home_\config\prism.sources.state.json") -and (Test-Path "$home_\config\prism.settings.schema.json") }
    Start-Sleep -Seconds 2   # the last layouts are saved a moment after
    node (Join-Path $root 'tools\prism-demo.mjs') $root "$home_\config" $env:PRISM_DEMO_OUT
    if ($LASTEXITCODE -ne 0) { Fail 'the demo data could not be made' }
}

New-Item -ItemType File "$bin\unload-$($game.Id)" | Out-Null
WaitFor 'the unloaded status' 30 { ((Get-Content "$bin\status-$($game.Id)" -Raw).Trim() -eq 'unloaded') }
WaitFor 'the DLL to leave the game' 15 { -not (AgentLoaded) }
Start-Sleep -Seconds 2
if ($game.HasExited) { Fail 'the game closed after the unload' }
Write-Host "ok  unloaded: DLL freed, game still running"

# and in again: a second inject after an unload works (the app's Inject button after Unload)
cargo run -q --release --locked -p prism-inject --example inject -- $game.Id "$bin\prism_agent.dll"
if ($LASTEXITCODE -ne 0) { Fail 'second inject failed' }
WaitFor 'core started again' 60 { (Select-String -Path "$home_\logs\agent.log" -Pattern 'core started').Count -ge 2 }
Write-Host "ok  injected again after the unload"
$game.Kill()
Remove-Item -Recurse -Force $w -ErrorAction SilentlyContinue
