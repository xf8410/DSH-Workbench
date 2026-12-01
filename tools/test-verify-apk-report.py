import runpy
import unittest
from pathlib import Path

verify = runpy.run_path(str(Path(__file__).with_name('verify-apk-report.py')))['verify_report']
PIN = 'e957d35ffea785ef707adca8620b41395d93b3e539be7c58be54b93ed9229bae'
OTHER = '0' * 64
SCHEMES = ['Verified using v1 scheme (JAR signing): true', 'Verified using v2 scheme (APK Signature Scheme v2): true', 'Verified using v3 scheme (APK Signature Scheme v3): true']
HEAD = '\n'.join([*SCHEMES, 'Number of signers: 1', ''])
OLD = 'Signer #1 certificate SHA-256 digest: ' + PIN
NEW = 'V3.0 Signer: certificate SHA-256 digest: ' + PIN
STAMP = 'Source Stamp Signer: certificate SHA-256 digest: ' + OTHER


class SignatureTest(unittest.TestCase):
    def test_formats(self):
        colon = ':'.join(PIN[i:i + 2] for i in range(0, 64, 2)).upper()
        for row in (OLD, NEW, NEW + '\n' + STAMP, OLD + '\n' + NEW, NEW.replace(PIN, colon)):
            with self.subTest(row=row):
                self.assertEqual(PIN, verify(HEAD + row, colon))

    def test_malformed_or_different_identity(self):
        good = HEAD + NEW
        cases = [(good, OTHER), (HEAD + NEW.replace(PIN, OTHER), PIN),
                 (HEAD + STAMP.replace(OTHER, PIN), PIN), (HEAD + NEW.replace('certificate', 'public key'), PIN),
                 (good.replace('signers: 1', 'signers: 2'), PIN), (good + '\n' + OLD.replace('#1', '#2'), PIN),
                 (good + '\n' + OLD.replace(PIN, OTHER), PIN), (HEAD + NEW + '0', PIN),
                 (good.replace('Number of signers: 1\n', ''), PIN), (HEAD + NEW.replace('V3.0', 'V3.1'), PIN)]
        for line in SCHEMES:
            cases.extend([(good.replace(line, ''), PIN), (good.replace(line, line.replace('true', 'false')), PIN),
                          (good + '\n' + line.replace('true', 'false'), PIN)])
        for report, build in cases:
            with self.subTest(report=report, build=build), self.assertRaises(ValueError):
                verify(report, build)


if __name__ == '__main__':
    unittest.main()