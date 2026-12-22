#Requires -Version 7.4
# Verify the decoded file itself, independent of playback hardware and renderer latency.
param(
    [string]$FFmpeg = 'ffmpeg',
    [string]$Sample = "$PSScriptRoot/../build/artifacts/FlowLight-Check-720p30.mp4"
)
$ErrorActionPreference = 'Stop'
$clip = (Resolve-Path -LiteralPath $Sample).Path
$culture = [Globalization.CultureInfo]::InvariantCulture
$times = 1,3,5,49,51,53,55,57,59
$video = "crop=32:32:'if(lt(n,180),920,620)':400,signalstats,metadata=mode=print:key=lavfi.signalstats.YAVG:file=-"
$rows = & $FFmpeg -hide_banner -loglevel error -xerror -i $clip -an -vf $video -f null -
if ($LASTEXITCODE -ne 0) { throw 'Video decode failed' }
$frame = -1
$white = 0
foreach ($row in $rows) {
    if ($row -match '^frame:(\d+)\s+.*pts_time:(\S+)') {
        $frame++
        if ([int]$Matches[1] -ne $frame -or
            [Math]::Abs([double]::Parse($Matches[2], $culture) - $frame / 30) -gt 0.0001) {
            throw "Unexpected timestamp at frame $frame"
        }
    } elseif ($row -match '^lavfi.signalstats.YAVG=(\S+)' -and ($frame -lt 180 -or $frame -ge 1440)) {
        $lit = [double]::Parse($Matches[1], $culture) -gt 200
        if ($lit) { $white++ }
        if ($lit -ne (($frame % 60) -in 30,31,32)) { throw "Unexpected marker at frame $frame" }
    }
}
if ($frame -ne 1799 -or $white -ne 27) { throw 'Incomplete video or missing white markers' }

$audio = 'silencedetect=noise=-40dB:d=0.02,ametadata=mode=print:file=-'
$rows = & $FFmpeg -hide_banner -loglevel error -xerror -i $clip -vn -af $audio -f null -
if ($LASTEXITCODE -ne 0) { throw 'Audio decode failed' }
$starts = @($rows | ForEach-Object {
    if ($_ -match '^lavfi.silence_end=(\S+)') { [double]::Parse($Matches[1], $culture) }
})
$ends = @($rows | ForEach-Object {
    if ($_ -match '^lavfi.silence_start=(\S+)') { [double]::Parse($Matches[1], $culture) }
})
if ($starts.Count -ne $times.Count -or $ends.Count -ne ($times.Count+1) -or $ends[0] -ne 0) {
    throw 'Unexpected tone count'
}
$maxMs = 0.0
for ($i=0; $i -lt $times.Count; $i++) {
    $delta = [Math]::Abs($starts[$i] - $times[$i])
    $maxMs = [Math]::Max($maxMs, 1000*$delta)
    if ($delta -gt 0.003 -or [Math]::Abs($ends[$i+1] - $times[$i] - 0.1) -gt 0.003) {
        throw "Unexpected tone timing at second $($times[$i])"
    }
}
"1800 frames at 30 fps, $white white frames, 9 tones. Largest source onset offset at -40 dB: $([Math]::Round($maxMs,3)) ms."
