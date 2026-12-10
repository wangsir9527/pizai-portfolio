param(
    [string]$Ffmpeg = 'D:/Tools/ffmpeg/bin/ffmpeg.exe',
    [string]$Ffprobe = 'D:/Tools/ffmpeg/bin/ffprobe.exe'
)
$ErrorActionPreference = 'Stop'
$pizaiRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
foreach ($pizaiTool in @($Ffmpeg, $Ffprobe)) {
    if (-not (Test-Path -LiteralPath $pizaiTool -PathType Leaf)) { throw "Missing tool: $pizaiTool" }
}
'Mechanical audio inspection only; actual listening/device/OEM behavior NOT VERIFIED.'
'Observed_at=' + (Get-Date).ToString('o')
& $Ffmpeg -version | Select-Object -First 1
& $Ffprobe -version | Select-Object -First 1
'License=https://creativecommons.org/publicdomain/zero/1.0/'
'Source845517=https://freesound.org/people/steprock/sounds/845517/'
'Download845517=https://cdn.freesound.org/previews/845/845517_789424-hq.mp3'
'Source412017=https://freesound.org/people/skymary/sounds/412017/'
'Download412017=https://cdn.freesound.org/previews/412/412017_3652520-hq.mp3'
$pizaiExpectedSources = @(
    @{ Name='845517-hq.mp3'; Sha256='83376130D41400AED17EE0A07CC4B1801EEFAF6FD1A092749733B7B2F3E7D97B' },
    @{ Name='412017-hq.mp3'; Sha256='F03862BBF71599E324B4091381ACB34915F38FB459F0A3AE62413BD05C6EE4B5' }
)
$pizaiSourceDir = Join-Path $PSScriptRoot 'sources'
foreach ($pizaiSource in $pizaiExpectedSources) {
    if (-not (Test-Path -LiteralPath (Join-Path $pizaiSourceDir $pizaiSource.Name) -PathType Leaf)) { throw "Missing required source: $($pizaiSource.Name)" }
}
$pizaiActualSourceNames = @(Get-ChildItem -LiteralPath $pizaiSourceDir -File -Force | ForEach-Object { $_.Name })
if ($pizaiActualSourceNames.Count -ne $pizaiExpectedSources.Count -or @(Compare-Object -CaseSensitive ($pizaiExpectedSources | ForEach-Object { $_.Name }) $pizaiActualSourceNames).Count -ne 0) { throw 'Source set differs from the two required files' }
$pizaiDecodedSources = 0
foreach ($pizaiSource in $pizaiExpectedSources) {
    $pizaiSourcePath = Join-Path $pizaiSourceDir $pizaiSource.Name
    $pizaiSourceHash = (Get-FileHash -LiteralPath $pizaiSourcePath -Algorithm SHA256).Hash
    if ($pizaiSourceHash -ne $pizaiSource.Sha256) { throw "Source hash mismatch: $($pizaiSource.Name)" }
    'SOURCE=' + $pizaiSource.Name + ' SHA256=' + $pizaiSourceHash
    & $Ffprobe -v error -show_entries stream=codec_name,sample_rate,channels -show_entries format=duration -of json $pizaiSourcePath
    if ($LASTEXITCODE -ne 0) { throw "Source probe failed: $($pizaiSource.Name)" }
    & $Ffmpeg -hide_banner -v error -xerror -i $pizaiSourcePath -f null -
    if ($LASTEXITCODE -ne 0) { throw "Source decode failed: $($pizaiSource.Name)" }
    $pizaiDecodedSources++
    'SOURCE_DECODE_EXIT=0'
}
$pizaiSegments = @(
    @{ Name='greeting'; Source='845517-hq.mp3'; Start=0.16; End=0.54; Gain=8; Fade=0.368; Duration=0.38 },
    @{ Name='affection'; Source='412017-hq.mp3'; Start=0.27; End=1.28; Gain=1.5; Fade=0.998; Duration=1.01 },
    @{ Name='protest'; Source='845517-hq.mp3'; Start=1.18; End=1.86; Gain=12; Fade=0.668; Duration=0.68 }
)
$pizaiClipHashes = @()
foreach ($pizaiSegment in $pizaiSegments) {
    $pizaiName = 'pet_meow_' + $pizaiSegment.Name + '.ogg'
    $pizaiClip = Join-Path $PSScriptRoot ('clips/' + $pizaiName)
    $pizaiRaw = Join-Path $pizaiRoot ('app/src/main/res/raw/' + $pizaiName)
    $pizaiClipHash = (Get-FileHash -LiteralPath $pizaiClip -Algorithm SHA256).Hash
    $pizaiClipHashes += $pizaiClipHash
    $pizaiRawHash = (Get-FileHash -LiteralPath $pizaiRaw -Algorithm SHA256).Hash
    if ($pizaiClipHash -ne $pizaiRawHash) { throw "Clip/runtime mismatch: $pizaiName" }
    'CLIP=' + $pizaiName + ' SHA256=' + $pizaiClipHash + ' RUNTIME_SHA256=' + $pizaiRawHash
    'SOURCE=' + $pizaiSegment.Source + ' START=' + $pizaiSegment.Start + ' END=' + $pizaiSegment.End + ' GAIN_DB=' + $pizaiSegment.Gain
    'FILTER=atrim=start={0}:end={1},asetpts=PTS-STARTPTS,volume={2}dB,alimiter=limit=0.398:level=false,afade=t=in:d=0.006,afade=t=out:st={3}:d=0.012; -ac 1 -ar 44100 -c:a libvorbis -q:a 5' -f $pizaiSegment.Start,$pizaiSegment.End,$pizaiSegment.Gain,$pizaiSegment.Fade
    $pizaiProbeText = & $Ffprobe -v error -show_entries stream=codec_name,sample_rate,channels -show_entries format=duration -of json $pizaiClip
    if ($LASTEXITCODE -ne 0) { throw "Clip probe failed: $pizaiName" }
    $pizaiProbeText
    $pizaiProbe = ($pizaiProbeText -join "`n") | ConvertFrom-Json
    if ($pizaiProbe.streams.Count -ne 1 -or $pizaiProbe.streams[0].codec_name -ne 'vorbis' -or $pizaiProbe.streams[0].sample_rate -ne '44100' -or $pizaiProbe.streams[0].channels -ne 1 -or [Math]::Abs([double]$pizaiProbe.format.duration - $pizaiSegment.Duration) -gt 0.001) { throw "Audio format/duration mismatch: $pizaiName" }
    'COMMAND=ffmpeg -hide_banner -xerror -i ' + $pizaiClip + ' -af volumedetect,silencedetect=noise=-40dB:d=0.02 -f null -'
    & $Ffmpeg -hide_banner -xerror -i $pizaiClip -af 'volumedetect,silencedetect=noise=-40dB:d=0.02' -f null - 2>&1
    if ($LASTEXITCODE -ne 0) { throw "Clip full decode failed: $pizaiName" }
    'FORMAT_DURATION_DECODE_RUNTIME=PASS'
}
if (@($pizaiClipHashes | Sort-Object -Unique).Count -ne 3) { throw 'Adopted clips must have 3 distinct hashes' }
'PASS {0}/{1} required source files hash/probe/decoded; 3 distinct Vorbis mono 44100Hz clips with fixed duration and matching runtime SHA256.' -f $pizaiDecodedSources,$pizaiExpectedSources.Count
'Peak/silence detection describes measured samples, not perceived softness, naturalness, emotion, or clipping acceptability.'
