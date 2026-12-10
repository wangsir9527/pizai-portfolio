"""Check the private source snapshot without exposing candidate secret values."""
from pathlib import Path
import argparse
import csv
import hashlib
import json
import os
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
TEXT = {'.kt', '.kts', '.py', '.cjs', '.ps1', '.md', '.txt', '.json', '.xml', '.csv', '.properties', '.yml', '.yaml'}
IGNORE = {'.git', '.gradle', '.kotlin', 'build', '__pycache__', '.venv'}
TOKEN_PATTERNS = {
    'model-token': re.compile(r'\bsk-(?:or-v1-)?[A-Za-z0-9_-]{24,}'),
    'github-token': re.compile(r'\b(?:gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{50,})'),
    'private-key': re.compile(r'-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----'),
    'cloud-access-key': re.compile(r'\b(?:AKIA|ASIA)[A-Z0-9]{16}\b'),
    'google-api-key': re.compile(r'\bAIza[A-Za-z0-9_-]{35}\b'),
    'slack-token': re.compile(r'\bxox[baprs]-[A-Za-z0-9-]{24,}'),
}

def files():
    for base, dirs, names in os.walk(ROOT):
        dirs[:] = [d for d in dirs if d not in IGNORE]
        for name in sorted(names):
            yield Path(base) / name

def sha(path):
    h = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(chunk)
    return h.hexdigest()

def audit(media=False):
    result = {'files': 0, 'bytes': 0, 'largest_bytes': 0, 'imported_hash_checks': 0,
              'media_checks': 0, 'findings': []}
    for path in files():
        rel = path.relative_to(ROOT).as_posix()
        size = path.stat().st_size
        result['files'] += 1; result['bytes'] += size
        result['largest_bytes'] = max(result['largest_bytes'], size)
        if size > 100 * 1024**2:
            result['findings'].append({'path': rel, 'type': 'git-file-over-100MiB'})
        if path.name == 'local.properties' or path.name.startswith('.env') or path.suffix.lower() in {'.key', '.jks', '.keystore', '.pem', '.db', '.sqlite', '.apk', '.hprof', '.log'}:
            result['findings'].append({'path': rel, 'type': 'local-private-or-build-file'})
        if path.suffix.lower() in TEXT or path.name in {'gradlew', '.gitignore', '.gitattributes'}:
            text = path.read_text('utf-8-sig', errors='replace')
            for n, line in enumerate(text.splitlines(), 1):
                for kind, pattern in TOKEN_PATTERNS.items():
                    if pattern.search(line):
                        result['findings'].append({'path': rel, 'line': n, 'type': kind})
    manifest = ROOT / 'docs/inventory/imported-files.csv'
    with manifest.open(encoding='utf-8-sig', newline='') as stream:
        for row in csv.DictReader(stream):
            path = ROOT / row['path']
            if not path.is_file() or sha(path) != row['sha256']:
                result['findings'].append({'path': row['path'], 'type': 'imported-file-missing-or-changed'})
            result['imported_hash_checks'] += 1
    if media:
        from PIL import Image
        for pack, count, suffix in [('static-main-24', 24, '.png'), ('static-extra-16', 16, '.png'), ('animated-24', 24, '.gif')]:
            folder = ROOT / 'assets/stickers/current' / pack / '01-主图-240x240'
            images = sorted(folder.glob('*' + suffix))
            if len(images) != count:
                result['findings'].append({'path': str(folder.relative_to(ROOT)), 'type': 'sticker-count'})
            for path in images:
                with Image.open(path) as image:
                    image.load()
                    if image.size != (240, 240) or (suffix == '.gif' and getattr(image, 'n_frames', 1) <= 1):
                        result['findings'].append({'path': str(path.relative_to(ROOT)), 'type': 'sticker-dimensions-or-animation'})
                result['media_checks'] += 1
    return result

if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--media', action='store_true', help='Also validate the 64 current sticker images (requires Pillow)')
    parser.add_argument('--report', type=Path, help='Optional JSON evidence output; do not put runtime logs in Git')
    args = parser.parse_args()
    result = audit(args.media)
    rendered = json.dumps(result, ensure_ascii=False, indent=2)
    if args.report:
        args.report.write_text(rendered + '\n', encoding='utf-8')
    print(rendered)
    sys.exit(1 if result['findings'] else 0)
