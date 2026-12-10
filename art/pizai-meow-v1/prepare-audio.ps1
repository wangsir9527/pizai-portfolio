param([string]$Ffmpeg = 'ffmpeg')
$ErrorActionPreference = 'Stop'
$pizaiClips = Join-Path $PSScriptRoot 'clips'
New-Item -ItemType Directory -Force -Path $pizaiClips | Out-Null
$pizaiSegments = @(
    @{ File='845517-hq.mp3'; Name='greeting'; Start=0.16; End=0.54; Gain=8; Fade=0.368 },
    @{ File='412017-hq.mp3'; Name='affection'; Start=0.27; End=1.28; Gain=1.5; Fade=0.998 },
    @{ File='845517-hq.mp3'; Name='protest'; Start=1.18; End=1.86; Gain=12; Fade=0.668 }
)
foreach ($pizaiSegment in $pizaiSegments) {
    $pizaiSource = Join-Path $PSScriptRoot ('sources/' + $pizaiSegment.File)
    $pizaiOutput = Join-Path $pizaiClips ('pet_meow_' + $pizaiSegment.Name + '.ogg')
    $pizaiFilter = 'atrim=start={0}:end={1},asetpts=PTS-STARTPTS,volume={2}dB,alimiter=limit=0.398:level=false,afade=t=in:d=0.006,afade=t=out:st={3}:d=0.012' -f $pizaiSegment.Start,$pizaiSegment.End,$pizaiSegment.Gain,$pizaiSegment.Fade
    & $Ffmpeg -hide_banner -loglevel error -y -i $pizaiSource -af $pizaiFilter -ac 1 -ar 44100 -c:a libvorbis -q:a 5 $pizaiOutput
    if ($LASTEXITCODE -ne 0) { throw ('Audio preparation failed: ' + $pizaiSegment.Name) }
}
