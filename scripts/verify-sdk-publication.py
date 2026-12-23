#!/usr/bin/env python3
"""Verify generated Maven metadata and actual sources/AAR; no credentials or signing."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET
import zipfile
import argparse


def verify(root, repository):
    pom = ET.parse(root / 'sdk/build/publications/release/pom-default.xml').getroot()
    ns = {'p': 'http://maven.apache.org/POM/4.0.0'}
    def text(path):
        value = pom.findtext('/'.join('p:' + part for part in path.split('/')), namespaces=ns)
        if not value:
            raise ValueError('Missing POM field: ' + path)
        return value
    assert text('groupId') == 'io.github.bytejuno.theta'
    assert text('artifactId') == 'theta-sdk'
    assert text('version') == '0.1.0-SNAPSHOT'
    assert text('packaging') == 'aar'
    assert text('licenses/license/name') == 'MIT + NO CLAUDE License (MITNC-1.0)'
    assert text('licenses/license/url') == 'https://github.com/the-shop/mitnc/blob/main/LICENSE'
    assert text('developers/developer/id') == 'ByteJuno'
    for field in ('name', 'description', 'url', 'scm/url', 'scm/connection', 'scm/developerConnection'):
        text(field)
    expected = {
        'androidx.compose.runtime:runtime': 'compile',
        'androidx.compose.foundation:foundation': 'compile',
        'androidx.compose.ui:ui': 'compile',
        'org.jetbrains.kotlinx:kotlinx-coroutines-android': 'compile',
        'org.jetbrains.kotlinx:kotlinx-serialization-json': 'compile',
    }
    actual = {}
    for dep in pom.findall('p:dependencies/p:dependency', ns):
        key = dep.findtext('p:groupId', namespaces=ns) + ':' + dep.findtext('p:artifactId', namespaces=ns)
        assert key not in actual, 'Duplicate POM dependency: ' + key
        scope = dep.findtext('p:scope', namespaces=ns)
        assert scope in ('compile', 'runtime'), 'Invalid dependency scope: ' + key
        assert not any(word in key for word in ('scanner', 'junit', 'apksig', 'dexlib', 'thetacore:app'))
        actual[key] = scope
    assert all(actual.get(key) == scope for key, scope in expected.items()), actual
    bom = pom.find('p:dependencyManagement/p:dependencies/p:dependency', ns)
    assert bom is not None
    assert bom.findtext('p:artifactId', namespaces=ns) == 'compose-bom'
    assert bom.findtext('p:scope', namespaces=ns) == 'import'
    assert bom.findtext('p:type', namespaces=ns) == 'pom'
    sources = list((root / 'sdk/build/intermediates/source_jar/release').glob('*sources.jar'))
    assert len(sources) == 1, sources
    with zipfile.ZipFile(sources[0]) as archive:
        assert any(name.endswith('/ThetaPlugin.kt') for name in archive.namelist())
    with zipfile.ZipFile(root / 'sdk/build/outputs/aar/sdk-release.aar') as archive:
        assert 'classes.jar' in archive.namelist()
    published = repository / 'io/github/bytejuno/theta/theta-sdk/0.1.0-SNAPSHOT'
    for suffix, original in {
        '.pom': root / 'sdk/build/publications/release/pom-default.xml',
        '.aar': root / 'sdk/build/outputs/aar/sdk-release.aar',
        '-sources.jar': sources[0],
    }.items():
        installed = published / ('theta-sdk-0.1.0-SNAPSHOT' + suffix)
        assert installed.is_file() and installed.read_bytes() == original.read_bytes(), installed
    print('SDK publication verified: io.github.bytejuno.theta:theta-sdk:0.1.0-SNAPSHOT; MITNC-1.0; API scopes; sources; AAR')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repository', type=Path, default=Path.home() / '.m2/repository')
    verify(Path(__file__).resolve().parents[1], parser.parse_args().repository)
