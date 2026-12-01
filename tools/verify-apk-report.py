"""Validate stdout of a successful apksigner verify -v --print-certs command."""
import re
import sys
from pathlib import Path

PIN = 'e957d35ffea785ef707adca8620b41395d93b3e539be7c58be54b93ed9229bae'
SCHEMES = ('JAR signing', 'APK Signature Scheme v2', 'APK Signature Scheme v3')
CERT = re.compile(r'(?:Signer #1|V[123](?:\.0)? Signer:) certificate SHA-256 digest: (\S+)')
DIGEST = re.compile(r'(?:[0-9a-f]{64}|[0-9a-f]{2}(?::[0-9a-f]{2}){31})', re.I)


def digest(value):
    if not DIGEST.fullmatch(value):
        raise ValueError('malformed SHA-256 digest')
    return value.replace(':', '').lower()


def verify_report(text, build_cert):
    if digest(build_cert) != PIN:
        raise ValueError('keystore does not match fixed certificate')
    lines = text.splitlines()
    def require_one(prefix, exact):
        if [s for s in lines if s.startswith(prefix)] != [exact]:
            raise ValueError(f'missing or conflicting verifier result: {exact}')
    require_one('Number of signers:', 'Number of signers: 1')
    for i, scheme in enumerate(SCHEMES, 1):
        prefix = f'Verified using v{i} scheme '
        require_one(prefix, f'{prefix}({scheme}): true')
    signers = set()
    for line in lines:
        if ' certificate SHA-256 digest:' not in line or line.startswith(('Source Stamp Signer:', 'Source Stamp Signer ')):
            continue
        match = CERT.fullmatch(line)
        if not match:
            raise ValueError('unexpected or additional APK signer label')
        signers.add(digest(match[1]))
    if signers != {PIN}:
        raise ValueError(f'APK signer mismatch: {len(signers)} distinct certificate(s): {sorted(signers)}')
    return PIN


if __name__ == '__main__':
    if len(sys.argv) != 3:
        sys.exit('usage: verify-apk-report.py REPORT BUILD_CERT_SHA256')
    try:
        cert = verify_report(Path(sys.argv[1]).read_text(encoding='utf-8'), sys.argv[2])
    except (OSError, ValueError) as exc:
        sys.exit(f'APK signature check failed: {exc}')
    print(f'APK certificate SHA-256: {cert}; verified v1/v2/v3')