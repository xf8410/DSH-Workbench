"""Expose the first build diagnostics to the Checks API without publishing a log."""
import os
import re
import sys
from pathlib import Path

ANSI = re.compile(r'\x1b\[[0-9;]*[A-Za-z]')
LOCATION = re.compile(r'^e: (?:file://)?(.*?\.kts?):(\d+):(\d+)\s+(.*)$')
GENERAL = re.compile(r'^(?:error:|e: |Execution failed for task|> Task \S+ FAILED$|> (?:Could not|Failed to|Process |There were failing tests|Could not resolve)|\S+ > \S+ FAILED$|\d+ tests completed, \d+ failed)')
PRIVATE = re.compile(r'(?:\b(?:token|password|secret|authorization|bearer)\s*[:=]|://[^ /]*@|[?&](?:token|signature)=)', re.I)


def escape(value):
    return value.replace('%', '%25').replace('\r', '%0D').replace('\n', '%0A')


def annotate(paths, root):
    seen = set()
    for path in paths:
        if not path.is_file():
            continue
        with path.open(encoding='utf-8', errors='replace') as stream:
            for raw in stream:
                line = ANSI.sub('', raw).strip()
                if not GENERAL.match(line) or line in seen or PRIVATE.search(line):
                    continue
                seen.add(line)
                if len(seen) > 10:
                    return
                loc = LOCATION.fullmatch(line)
                if loc:
                    name, row, col, message = loc.groups()
                    filename = Path(name)
                    try:
                        rel = filename.resolve().relative_to(root).as_posix()
                    except ValueError:
                        rel = ''
                    if rel and re.fullmatch(r'[a-zA-Z0-9_./-]+', rel):
                        print(f'::error file={rel},line={row},col={col}::{escape(message[:400])}')
                        continue
                print('::error title=Gradle::' + escape(line.replace(str(root) + '/', '')[:420]))


if __name__ == '__main__':
    annotate((Path(arg) for arg in sys.argv[1:]), Path(os.environ.get('GITHUB_WORKSPACE', '.')).resolve())