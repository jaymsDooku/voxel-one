"""Check that the release JARs contain the compiled modules and their entry points."""
from pathlib import Path
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
ARTIFACT = 'voxel-one-1.0-SNAPSHOT'
MODULES = ('voxel-core', 'voxel-city', 'voxel-sandbox', 'voxel-physics')
ENTRY_POINTS = {
    'client': 'dev.jayms.Main',
    'server': 'dev.jayms.net.MultiplayerServer',
    'launcher': 'dev.jayms.launcher.Launcher',
}


def main():
    for classifier, entry in ENTRY_POINTS.items():
        with ZipFile(ROOT / 'target' / f'{ARTIFACT}-{classifier}.jar') as jar:
            entries = set(jar.namelist())
            manifest = jar.read('META-INF/MANIFEST.MF').decode().splitlines()
            if f'Main-Class: {entry}' not in manifest or entry.replace('.', '/') + '.class' not in entries:
                raise SystemExit(f'{classifier} JAR is missing its entry point {entry}')
            if classifier == 'client':
                for module in MODULES:
                    classes = ROOT / module / 'target/classes'
                    if not classes.is_dir():
                        raise SystemExit(f'Missing build output for {module}')
                    for file in classes.rglob('*'):
                        if file.is_file() and file.relative_to(classes).as_posix() not in entries:
                            raise SystemExit(f'Client JAR is missing {file.relative_to(ROOT)}')


if __name__ == '__main__':
    main()
